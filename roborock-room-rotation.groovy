/**
 *  Roborock Room Rotation
 *
 *  Cleans rooms one at a time while you're away, and remembers where it stopped so the next
 *  departure starts with the room that didn't get finished.
 *
 *  - Trigger switch ON  (you left)        -> start the next room in the rotation
 *  - A room finishes while still away     -> mark it done, start the next room
 *  - Robot already on a job you started   -> leave it alone for this whole departure
 *  - Trigger switch OFF (you came home)   -> either finish the current room then dock,
 *                                            or dock right away (the unfinished room goes first next time)
 *
 *  A room counts as done only when the robot's cleaning job ends (the driver's switch = in_cleaning
 *  goes off). Trips back to the dock partway through a room (mop swap/wash, bin empty, recharge)
 *  keep in_cleaning on, so they don't end the room. A job that covered almost no floor (door closed,
 *  room unreachable) isn't counted, so that room stays first in line.
 *
 *  Optional vacuum-only mode sends each room with the mop water set to Off, which the robot treats as
 *  Vacuum mode (confirmed on a Qrevo Edge 2026-11-25). That setting stays on the robot afterwards.
 *
 *  Everything is stored by the robot's room numbers. Remapping can give rooms new numbers, so the app also
 *  remembers each room's name and stops, with an alert, if a number no longer goes with the same name.
 *
 *  Works with bloodtick's "Roborock Robot Vacuum" driver (attributes: state, switch, battery, rooms,
 *  healthStatus, error, cleanArea, cleanTime; commands: appRoomClean, appDock, refresh).
 */
import groovy.json.JsonSlurper
import groovy.transform.Field

@Field static final String APP_VERSION = "1.4.2"
// Robot states (driver reports them lowercased)
@Field static final List CLEANING_STATES = ["room clean", "cleaning"]
// Anything at or heading to the dock. Mid-room these come with in_cleaning still on.
@Field static final List DOCK_STATES     = ["returning dock", "docking", "charging", "charged", "idle", "sleeping",
                                            "emptying dust bin", "going to wash the mop", "washing the mop",
                                            "attaching the mop", "detaching the mop", "33", "34"]
@Field static final List PARKED_STATES   = ["charging", "charged", "idle", "sleeping"]
@Field static final List ERROR_STATES    = ["in error", "charging error"]
@Field static final List ACTIVE_PHASES   = ["starting", "cleaning", "finishing"]

definition(
    name: "Roborock Room Rotation",
    namespace: "davelinger",
    author: "Dave (written with Claude)",
    description: "Clean rooms one at a time while away; resume the rotation where it left off.",
    category: "Convenience",
    iconUrl: "", iconX2Url: "",
    singleThreaded: true
)

preferences { page(name: "mainPage") }

def mainPage() {
    dynamicPage(name: "mainPage", title: "Roborock Room Rotation v${APP_VERSION}", install: true, uninstall: true) {
        section("Status") { paragraph statusHtml() }

        section("Devices") {
            input "vac", "capability.battery", title: "Roborock vacuum", required: false, submitOnChange: true
            input "triggerSw", "capability.switch", title: "Away switch (ON = start cleaning, OFF = come home)", required: false
            input "finishSw", "capability.switch", title: "\"Finish room first\" switch (ON = finish the current room before docking; OFF = dock right away)", required: false
            input "finishFirstDefault", "bool", title: "If no \"finish room first\" switch is chosen: finish the current room before docking", defaultValue: false
            input "notifyDevs", "capability.notification", title: "Send notifications to", multiple: true, required: false
            input "notifySummary", "bool", title: "Also notify when a session ends (not just on problems)", defaultValue: false
        }

        section("Rooms") {
            Map rooms = roomsMap()
            if (!vac) {
                paragraph "Pick the vacuum first."
            } else if (!rooms) {
                paragraph "No rooms yet. They appear once the vacuum is signed in to Roborock and its <b>rooms</b> attribute is filled in."
            } else if (roomChanges()) {
                paragraph roomChangesHtml()
                input "roomFix", "enum", title: "What should the app do? (applies when you click Done)", required: false, options: [
                    "names": "The rooms got new numbers: match my settings and clean times by room name",
                    "keep": "I only renamed or removed rooms: keep everything on the same numbers",
                    "reset": "Start over: clear my room choices and clean times"]
            } else {
                input "excludeRooms", "enum", title: "Never clean these rooms (closets, etc.)", options: rooms, multiple: true, required: false, submitOnChange: true
                Map eligible = rooms.findAll { k, v -> !(k in excludedList()) }
                input "priorityCount", "number", title: "How many \"always clean first\" rooms?", range: "0..${eligible.size()}", defaultValue: 0, submitOnChange: true
                Integer pc = (priorityCount ?: 0) as Integer
                if (pc > 0) (1..pc).each { i ->
                    input "priority${i}", "enum", title: "Always clean first #${i}", options: eligible, required: false
                }
                paragraph "<small>Every other room rotates: each time you leave, the rooms go in order of whichever was cleaned longest ago. Each room is cleaned at most once per departure.</small>"
            }
        }

        section("Behavior") {
            input "cleanMode", "enum", title: "Cleaning mode for away runs", options: ["robot": "Use the robot's current mode (set in the Roborock app)", "vacuum": "Vacuum only (the robot stays in Vacuum mode afterwards)"], defaultValue: "robot", required: true
            input "prioritySkipHours", "number", title: "Skip the \"always first\" rooms if this app cleaned them within the last N hours (0 = every time you leave)", defaultValue: 0, range: "0..168"
            input "minStartBattery", "number", title: "Don't start a room below this battery % (waits to charge)", defaultValue: 30, range: "5..100"
            input "resumeBattery", "number", title: "When waiting to charge, continue once battery reaches %", defaultValue: 80, range: "5..100"
            input "minRoomArea", "number", title: "Count a room as cleaned only if the robot covered at least this much floor (ft² or m², as the robot reports)", defaultValue: 5, range: "0..1000"
            input "skipHours", "number", title: "Skip rotating rooms this app cleaned within the last N hours (0 = never skip)", defaultValue: 0, range: "0..168"
            input "pollSecs", "number", title: "While cleaning, ask the robot for fresh status every N seconds (0 = off)", defaultValue: 20, range: "0..300"
            input "startTimeoutSecs", "number", title: "If the robot hasn't started a room after N seconds, retry once", defaultValue: 240, range: "60..900"
        }

        section("Maintenance") {
            input "btnSkip", "button", title: "Skip the next room (mark it cleaned now)"
            input "btnReset", "button", title: "Reset (forget all clean times)"
            if (roomsMap() && !roomChanges()) input "forgetRooms", "enum", title: "Mark these rooms as not cleaned (applies when you click Done)", options: roomsMap(), multiple: true, required: false
            input "logEnable", "bool", title: "Log activity", defaultValue: true
        }
    }
}

// ---------------------------------------------------------------- lifecycle

def installed() { initialize() }

def updated() {
    unsubscribe()
    unschedule()
    List forget = (forgetRooms ?: []).collect { it.toString() }
    if (forget) {
        Map lc = state.lastCleaned ?: [:]
        forget.each { lc.remove(it) }
        state.lastCleaned = lc
        addHistory("Marked as not cleaned: ${forget.collect { roomName(it) }.join(', ')}")
        app.removeSetting("forgetRooms")
    }
    if (roomFix) {
        if (roomChanges()) applyRoomFix(roomFix as String)
        app.removeSetting("roomFix")
    }
    initialize()
    runIn(2, "updateLabel")      // again once any settings changed above have been saved
}

def initialize() {
    // settings and state from v1.0 (fixed ordered list + pointer)
    ["roomCount", "room1", "room2", "room3", "room4", "room5", "room6", "room7", "room8", "room9", "room10"].each { app.removeSetting(it) }
    state.remove("pointer"); state.remove("sessionCount")
    app.removeSetting("lowBattery")       // v1.1: replaced by the in_cleaning check

    if (state.phase == null) state.phase = "idle"
    if (state.lastCleaned == null) state.lastCleaned = [:]
    if (state.sessionDone == null) state.sessionDone = []
    if (state.history == null) state.history = []
    trackRooms()
    if (triggerSw) subscribe(triggerSw, "switch", triggerHandler)
    if (vac) {
        subscribe(vac, "state", vacStateHandler)
        subscribe(vac, "switch", vacSwitchHandler)
        subscribe(vac, "cleanTime", cleanTimeHandler)
    }
    // re-arm timers lost by unschedule()
    if (state.phase == "starting") runIn(timeoutSecs(), "checkStarted")
    if (state.verifyStart) runIn(120, "verifyTimeout")
    if (state.phase == "waitCharge") runIn(300, "checkBattery")
    if (state.phase in ACTIVE_PHASES) schedulePoll()
    updateLabel()
}

def appButtonHandler(String btn) {
    switch (btn) {
        case "btnSkip":
            if (roomChanges()) { addHistory("Can't skip a room until the changed rooms are sorted out (see Rooms)"); break }
            String id = pickNextRoom([])
            if (id) {
                Map lc = state.lastCleaned ?: [:]
                lc[id] = now()
                state.lastCleaned = lc
                addHistory("Skipped ${roomName(id)}; next is ${nextRoomName()}")
            }
            break
        case "btnReset":
            state.lastCleaned = [:]
            addHistory("Reset: all clean times forgotten")
            break
    }
    updateLabel()
}

// ---------------------------------------------------------------- trigger switch

def triggerHandler(evt) {
    if (evt.value == "on") {
        state.ignoreNextOff = false
        startSession()
    } else {
        if (state.ignoreNextOff) { state.ignoreNextOff = false; return }   // our own off()
        stopSession()
    }
}

void startSession() {
    String phase = state.phase
    if (phase == "finishing") {                       // left again before the last room finished
        state.phase = "cleaning"
        addHistory("Left again; continuing the rotation")
        updateLabel()
        return
    }
    if (phase != "idle") { logInfo "Already running (${phase}); ignoring"; return }
    if (!vac) { problem("No vacuum selected"); endSession("not set up"); return }
    if (!priorityList() && !rotationList()) { problem("No rooms to clean (room list empty or everything excluded)"); endSession("not set up"); return }
    if (vac.currentValue("healthStatus") == "offline") { problem("Vacuum is offline"); endSession("vacuum offline"); return }
    if (vac.currentValue("switch") == "on") {         // in_cleaning: a run you started yourself
        addHistory("You left, but the robot is already running a job you started ('${vac.currentValue("state")}'); leaving it alone this time")
        return                                        // stays idle, so coming home won't touch the robot either
    }

    state.sessionDone = []
    state.sessionStart = now()
    addHistory("You left; starting session")
    nextOrFinish()
}

void stopSession() {
    String phase = state.phase
    if (phase == "idle") return
    Boolean finishFirst = finishSw ? (finishSw.currentValue("switch") == "on") : (finishFirstDefault ?: false)

    if (phase == "cleaning" && finishFirst) {
        state.phase = "finishing"
        addHistory("You came home; finishing ${roomName(state.currentRoom)} before docking")
        updateLabel()
        return
    }
    if (phase in ACTIVE_PHASES) {
        sendDock()
        addHistory("You came home; docking now (${roomName(state.currentRoom)} not finished)")
    }
    endSession("you came home")
}

// ---------------------------------------------------------------- robot events

def vacStateHandler(evt) {
    String s = evt.value?.toLowerCase()
    String phase = state.phase
    if (!(phase in ACTIVE_PHASES)) return

    if (phase == "starting") {
        if (s in CLEANING_STATES) {
            state.phase = "cleaning"
            state.startAttempts = 0
            unschedule("checkStarted")
            addHistory("Cleaning ${roomName(state.currentRoom)}")
            beginVerify()
            updateLabel()
        }
        return
    }
    // cleaning / finishing
    if (s in ERROR_STATES) {
        problem("Robot reports '${s}' (${vac.currentValue('error') ?: 'no detail'}) while cleaning ${roomName(state.currentRoom)}")
    } else if (s in CLEANING_STATES) {
        state.dockedSince = null
        state.midRoomNoted = false
    } else if (s in DOCK_STATES) {
        if (vac.currentValue("switch") == "off") {
            roomEnded("robot is '${s}' and its cleaning job ended")
            return
        }
        // in_cleaning is still on: either the job-ended signal is a moment behind, or this is a
        // mid-room trip (mop swap/wash, bin empty, recharge). Wait for the switch to decide.
        if (s in PARKED_STATES && !state.dockedSince) state.dockedSince = now()
        runIn(45, "noteMidRoom")
    }
}

def vacSwitchHandler(evt) {
    // the driver's switch mirrors Roborock's in_cleaning flag: off = the cleaning job is over
    // Updates can arrive out of order: a late "off" from the previous room's job must not end the room
    // that just started, so only trust it when the robot isn't still reporting that it's cleaning.
    if (evt.value == "off" && state.phase in ["cleaning", "finishing"]) {
        String s = vac.currentValue("state")?.toLowerCase()
        if (s in CLEANING_STATES) logInfo "Ignoring a stale 'cleaning job ended' signal (robot still reports '${s}')"
        else roomEnded("cleaning job ended")
    }
}

// A new room's clock should start near 0. If it keeps counting up from the previous job, the robot
// carried on with that job and ignored the new room.
def cleanTimeHandler(evt) {
    if (!state.verifyStart || !(state.phase in ["cleaning", "finishing"])) return
    Integer v = safeInt(evt.value)
    if (v == null) return
    if (v <= 2) {
        state.verifyStart = false
        unschedule("verifyTimeout")
    } else if (v > ((state.prevClock ?: 0) as Integer)) {
        state.verifyStart = false
        unschedule("verifyTimeout")
        state.resendCurrent = true
        addHistory("Robot is still on its previous job (clock at ${v} min), not ${roomName(state.currentRoom)}; will send it again when that job ends")
    }   // equal or lower than the old clock: a late update from the previous job; keep waiting
}

void beginVerify() {
    Integer ct = safeInt(vac.currentValue("cleanTime"))
    if (ct == null || ct <= 2) { state.verifyStart = false; return }
    state.verifyStart = true
    runIn(120, "verifyTimeout")
}

def verifyTimeout() { state.verifyStart = false }

def noteMidRoom() {
    if (!(state.phase in ["cleaning", "finishing"]) || state.midRoomNoted) return
    String s = vac.currentValue("state")?.toLowerCase()
    if (vac.currentValue("switch") == "on" && !(s in CLEANING_STATES)) {
        state.midRoomNoted = true
        addHistory("Robot went back to the dock partway through ${roomName(state.currentRoom)} ('${s}', ${battery()}%); waiting for it to finish the room")
    }
}

void roomEnded(String why) {
    unschedule("noteMidRoom")
    unschedule("verifyTimeout")
    state.dockedSince = null
    state.midRoomNoted = false
    state.verifyStart = false
    String id = state.currentRoom

    if (state.resendCurrent) {                        // that was the previous job ending, not this room
        state.resendCurrent = false
        if (state.phase == "finishing") { endSession("you came home before ${roomName(id)} started"); return }
        addHistory("Previous job ended; sending ${roomName(id)} again")
        state.startAttempts = 0
        startRoom(id)
        return
    }

    Double area = safeNum(vac.currentValue("cleanArea"))
    String unit = vac.currentState("cleanArea")?.unit ?: "ft²"
    Integer minArea = (minRoomArea == null ? 5 : minRoomArea) as Integer
    String areaText = area == null ? "" : ", ${fmt(area)} ${unit}"
    state.sessionDone = ((state.sessionDone ?: []) + [id]).unique()
    Boolean counted = !(area != null && area < minArea)
    if (counted) {
        Map lc = state.lastCleaned ?: [:]
        lc[id] = now()
        state.lastCleaned = lc
        addHistory("Finished ${roomName(id)} (${why}${areaText})")
    } else {
        log.warn "Roborock Room Rotation: couldn't clean ${roomName(id)}"
        addHistory("Couldn't clean ${roomName(id)}: the job ended after ${fmt(area)} ${unit} (door closed or room blocked?). It stays first in line")
    }

    if (state.phase == "finishing") {
        endSession(counted ? "finished the last room after you got home" : "the last room couldn't be cleaned")
    } else {
        nextOrFinish()
    }
}

// ---------------------------------------------------------------- core

void nextOrFinish() {
    if (stoppedForRoomChange()) return
    String id = pickNextRoom(state.sessionDone ?: [])
    if (id == null) {
        endSession("every room is done")
        return
    }
    if (battery() < ((minStartBattery ?: 30) as Integer)) {
        state.phase = "waitCharge"
        state.currentRoom = null
        unschedule("pollVac")
        addHistory("Battery ${battery()}%; waiting to charge before ${roomName(id)}")
        runIn(300, "checkBattery")
        updateLabel()
        return
    }
    startRoom(id)
}

// Priority rooms first (in the order chosen), then rotating rooms oldest-cleaned first.
// Rooms already done this departure are skipped, as are rooms inside their skip window.
String pickNextRoom(List done) {
    for (String id in priorityList()) {
        if (id in done) continue
        if (recentlyCleaned(id, prioritySkipHours)) continue
        return id
    }
    List q = rotationQueue().findAll { !(it in done) && !recentlyCleaned(it, skipHours) }
    return q ? q[0] : null
}

// Rotating rooms sorted by last clean time (never-cleaned first); ties keep the robot's room order.
List rotationQueue() {
    List rot = rotationList()
    Map lc = state.lastCleaned ?: [:]
    return rot.withIndex().sort { a, b ->
        Long ta = (lc[a[0]] ?: 0L) as Long, tb = (lc[b[0]] ?: 0L) as Long
        ta <=> tb ?: a[1] <=> b[1]
    }.collect { it[0] }
}

Boolean recentlyCleaned(String id, def hours) {
    Long windowMs = ((hours ?: 0) as Long) * 3600000L
    Long last = (state.lastCleaned ?: [:])[id] as Long
    return windowMs > 0 && last && (now() - last) < windowMs
}

void startRoom(String id) {
    if (stoppedForRoomChange()) return
    state.phase = "starting"
    state.currentRoom = id
    state.startAttempts = (state.startAttempts ?: 0) + 1
    state.prevClock = safeInt(vac.currentValue("cleanTime")) ?: 0
    state.resendCurrent = false
    state.verifyStart = false
    Boolean vacOnly = (cleanMode == "vacuum")
    logInfo "Sending ${roomName(id)} (segment ${id}${vacOnly ? ', vacuum only' : ''}), attempt ${state.startAttempts}"
    if (vacOnly) vac.appRoomClean(id, "OFF")   // mop water Off = Vacuum mode
    else vac.appRoomClean(id)
    runIn(timeoutSecs(), "checkStarted")
    schedulePoll()
    updateLabel()
}

def checkStarted() {
    if (state.phase != "starting") return
    if ((state.startAttempts ?: 0) < 2) {
        logInfo "${roomName(state.currentRoom)} didn't start yet; retrying"
        startRoom(state.currentRoom)
    } else {
        problem("Robot didn't start ${roomName(state.currentRoom)} after 2 tries")
        state.startAttempts = 0
        endSession("robot didn't start")
    }
}

def checkBattery() {
    if (state.phase != "waitCharge") return
    if (battery() >= ((resumeBattery ?: 80) as Integer)) {
        addHistory("Battery at ${battery()}%; continuing")
        nextOrFinish()
    } else {
        runIn(300, "checkBattery")
    }
}

void schedulePoll() {
    Integer secs = (pollSecs == null ? 20 : pollSecs) as Integer
    if (secs > 0) runIn(secs, "pollVac")
}

def pollVac() {
    if (!(state.phase in ACTIVE_PHASES)) return
    if (vac?.hasCommand("refresh")) vac.refresh()
    checkStall()
    schedulePoll()
}

// Safety net: parked and fully charged for 30 minutes with the job still "on" means the job-ended
// signal was missed (a robot recharging mid-room resumes well before this).
void checkStall() {
    if (!(state.phase in ["cleaning", "finishing"]) || !state.dockedSince) return
    String s = vac.currentValue("state")?.toLowerCase()
    if (!(s in PARKED_STATES)) { state.dockedSince = null; return }
    if (battery() >= 95 && now() - (state.dockedSince as Long) > 30 * 60000L) {
        addHistory("Robot has sat on the dock for 30 minutes without finishing ${roomName(state.currentRoom)}; treating the job as over")
        roomEnded("robot stayed docked")
    }
}

void sendDock() {
    logInfo "Sending dock"
    vac.appDock()
}

void endSession(String reason) {
    unschedule("noteMidRoom")
    unschedule("verifyTimeout")
    state.dockedSince = null
    state.midRoomNoted = false
    state.verifyStart = false
    state.resendCurrent = false
    unschedule("checkStarted")
    unschedule("checkBattery")
    unschedule("pollVac")
    state.phase = "idle"
    state.currentRoom = null
    state.startAttempts = 0
    addHistory("Session ended: ${reason}")
    if (notifySummary) notify("Session ended: ${reason}. Next up: ${roomChanges() ? 'nothing until the rooms are sorted out' : nextRoomName()}")
    if (triggerSw?.currentValue("switch") == "on") {
        state.ignoreNextOff = true       // so the next "on" from Apple Home registers as a change
        triggerSw.off()
    }
    updateLabel()
}

// ---------------------------------------------------------------- helpers

List excludedList() { (excludeRooms ?: []).collect { it.toString() } }

List priorityList() {
    Integer n = (priorityCount ?: 0) as Integer
    if (n <= 0) return []
    List ex = excludedList()
    return (1..n).collect { settings["priority${it}"]?.toString() }.findAll { it && !(it in ex) }.unique()
}

List rotationList() {
    List skip = excludedList() + priorityList()
    return roomsMap().keySet().findAll { !(it in skip) } as List
}

// The driver clears and refetches its rooms attribute when it reconnects; fall back to the last
// list seen so an empty attribute never looks like "nothing to clean".
Map roomsMap() {
    String raw = vac?.currentValue("rooms")
    if (raw) {
        try {
            Map m = new JsonSlurper().parseText(raw) as Map
            Map rooms = m.collectEntries { k, v -> [(k.toString()): (v ?: "Segment ${k}").toString()] }
            if (rooms) { state.roomsCache = rooms; return rooms }
        } catch (e) { }
    }
    return (state.roomsCache ?: [:]) as Map
}

String roomName(String id) { id ? ((state.knownRooms ?: [:])[id] ?: roomsMap()[id] ?: "segment ${id}") : "none" }

// ---------------------------------------------------------------- room number check

Boolean sameRoom(a, b) { a != null && b != null && a.toString().trim().equalsIgnoreCase(b.toString().trim()) }

// Known rooms (number: name) whose number is gone or now has another name. Empty = safe to go by number.
Map roomChanges() {
    Map live = roomsMap()
    if (!live) return [:]
    return (state.knownRooms ?: [:]).findAll { id, name -> !sameRoom(live[id], name) }
}

// Remember the rooms while they still match. A room that's only new changes nothing for the others.
void trackRooms() {
    Map live = roomsMap()
    if (!live || roomChanges()) return
    Map known = state.knownRooms ?: [:]
    List added = known ? live.findAll { id, name -> !known.containsKey(id) }.collect { id, name -> name } : []
    if (added) addHistory("New on the robot's map: ${added.join(', ')}. Added to the rotation")
    state.knownRooms = live
}

Boolean stoppedForRoomChange() {
    Map changed = roomChanges()
    if (!changed) { trackRooms(); return false }
    problem("The robot's rooms changed (${changed.values().join(', ')}), so nothing more will be cleaned. Open Roborock Room Rotation in Hubitat to sort it out")
    endSession("the robot's rooms changed")
    return true
}

// Old number -> new number, for rooms whose name appears exactly once before and after.
Map matchByName() {
    Map live = roomsMap(), known = state.knownRooms ?: [:], to = [:]
    known.each { id, name ->
        List hits = live.findAll { k, v -> sameRoom(v, name) }.collect { k, v -> k }
        Integer before = known.count { k, v -> sameRoom(v, name) } as Integer
        if (hits.size() == 1 && before == 1) to[id] = hits[0]
    }
    return to
}

void applyRoomFix(String how) {
    Map live = roomsMap(), known = state.knownRooms ?: [:], to = [:]
    if (how == "names") to = matchByName()
    else if (how == "keep") known.each { id, name -> if (live.containsKey(id)) to[id] = id }

    List prio = priorityList(), excl = excludedList()
    List lost = (prio + excl).findAll { !to[it] }.collect { roomName(it) }
    List newPrio = prio.collect { to[it] }.findAll { it }, newExcl = excl.collect { to[it] }.findAll { it }
    Integer oldCount = (priorityCount ?: 0) as Integer
    if (oldCount > 0) (1..oldCount).each { app.removeSetting("priority${it}") }
    newPrio.eachWithIndex { id, i -> app.updateSetting("priority${i + 1}", [type: "enum", value: id]) }
    app.updateSetting("priorityCount", [type: "number", value: newPrio.size()])
    if (newExcl) app.updateSetting("excludeRooms", [type: "enum", value: newExcl])
    else app.removeSetting("excludeRooms")

    Map lc = [:]
    (state.lastCleaned ?: [:]).each { id, t -> if (to[id]) lc[to[id]] = t }
    state.lastCleaned = lc
    state.sessionDone = (state.sessionDone ?: []).collect { to[it] }.findAll { it }
    if (state.currentRoom && to[state.currentRoom]) state.currentRoom = to[state.currentRoom]
    state.knownRooms = live

    String what = how == "names" ? "matched your settings and clean times by room name" : how == "keep" ? "kept your settings on the same numbers" : "cleared your room choices and clean times"
    addHistory("Rooms changed: ${what}")
    if (lost && how != "reset") addHistory("CHECK YOUR ROOMS: no match for ${lost.join(', ')}, so the always-first or never-clean choice for it is gone")
}

String roomChangesHtml() {
    Map live = roomsMap(), to = matchByName()
    StringBuilder sb = new StringBuilder()
    sb << "<b style='color:#c00'>The robot's rooms changed, so the app won't clean until you choose what to do.</b> "
    sb << "This happens after remapping, or when rooms are renamed, removed, split or merged in the Roborock app.<br>"
    sb << "<table style='margin-top:6px'><tr><th align='left'>Number</th><th align='left'>Was</th><th align='left'>Now</th><th align='left'>That name is now</th></tr>"
    roomChanges().each { id, name ->
        sb << "<tr><td>${id}</td><td>${name}</td><td>${live[id] ?: 'gone'}</td><td>${to[id] ? 'number ' + to[id] : 'not found'}</td></tr>"
    }
    sb << "</table><small>A room with no match loses its always-first or never-clean choice. Check your choices again after clicking Done.</small>"
    return sb.toString()
}

Integer battery() { ((vac?.currentValue("battery") ?: 0) as Integer) }

Integer timeoutSecs() { ((startTimeoutSecs ?: 240) as Integer) }

Integer safeInt(v) { try { return v == null ? null : (v as BigDecimal).intValue() } catch (e) { return null } }
Double safeNum(v)  { try { return v == null ? null : (v as BigDecimal).doubleValue() } catch (e) { return null } }
String fmt(Double d) { d == null ? "?" : (d == Math.floor(d) ? "${d.intValue()}" : String.format("%.1f", d)) }

String nextRoomName() { roomName(pickNextRoom([])) }

void updateLabel() {
    String s
    if (state.phase in [null, "idle"] && roomChanges()) {
        app.updateLabel("Roborock Room Rotation (stopped: rooms changed, open to fix)")
        return
    }
    switch (state.phase) {
        case "starting":   s = "starting ${roomName(state.currentRoom)}"; break
        case "cleaning":   s = "cleaning ${roomName(state.currentRoom)}"; break
        case "finishing":  s = "finishing ${roomName(state.currentRoom)}, then docking"; break
        case "waitCharge": s = "waiting to charge"; break
        default:           s = "idle, next: ${nextRoomName()}"
    }
    app.updateLabel("Roborock Room Rotation (${s})")
}

String statusHtml() {
    StringBuilder sb = new StringBuilder()
    sb << "<b>Now:</b> ${state.phase ?: 'idle'}"
    if (state.currentRoom) sb << " (${roomName(state.currentRoom)})"
    Boolean changed = roomChanges() as Boolean
    sb << "<br><b>Next room:</b> ${changed ? 'none, the robot\'s rooms changed (see Rooms below)' : nextRoomName()}"
    if (vac) sb << "<br><b>Robot:</b> ${vac.currentValue('state') ?: '?'}, ${battery()}% battery"
    List rows = changed ? [] : priorityList().collect { [it, "always first"] } + rotationQueue().collect { [it, "rotation"] } + excludedList().collect { [it, "never cleaned"] }
    if (rows) {
        String next = pickNextRoom([])
        sb << "<br><table style='margin-top:6px'><tr><th align='left'>Queue</th><th align='left'>Room</th><th align='left'>Type</th><th align='left'>Last cleaned by this app</th></tr>"
        Integer pos = 0
        rows.each { r ->
            String id = r[0]; String type = r[1]
            Long t = (state.lastCleaned ?: [:])[id] as Long
            String when = t ? new Date(t).format("EEE MMM d, h:mm a", location.timeZone) : "never"
            String num = type == "never cleaned" ? "&ndash;" : "${++pos}"
            String mark = (id == next) ? " &larr; next" : ""
            sb << "<tr><td>${num}</td><td>${roomName(id)}${mark}</td><td>${type}</td><td>${type == 'never cleaned' ? '' : when}</td></tr>"
        }
        sb << "</table>"
    }
    if (state.history) {
        sb << "<br><b>Recent activity</b><br><small>" << state.history.join("<br>") << "</small>"
    }
    return sb.toString()
}

void addHistory(String msg) {
    logInfo msg
    String stamp = new Date().format("MM/dd h:mm:ss a", location.timeZone)
    List h = state.history ?: []
    state.history = (["${stamp}: ${msg}"] + h).take(25)
}

void problem(String msg) {
    log.warn "Roborock Room Rotation: ${msg}"
    addHistory("PROBLEM: ${msg}")
    notify(msg)
}

void notify(String msg) { notifyDevs?.each { it.deviceNotification("Roborock: ${msg}") } }

void logInfo(String msg) { if (logEnable != false) log.info "Roborock Room Rotation: ${msg}" }
