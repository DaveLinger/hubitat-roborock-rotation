/**
 *  Simulated Roborock (test only)
 *  Mimics the attributes and commands of bloodtick's Roborock driver so Roborock Room Rotation
 *  can be tested without moving the real robot. Delete once you're done testing.
 *
 *  Vacuum-then-mop mode copies what a Qrevo Edge did on 2026-11-25: it detaches its mops, vacuums,
 *  goes back to the dock with in_cleaning still on (empties the bin, attaches and washes the mops),
 *  then mops and only then ends the job. A room command sent during that dock visit is accepted but
 *  ignored; the robot carries on with the old job and its clock keeps counting.
 */
metadata {
    definition(name: "Simulated Roborock (test)", namespace: "davelinger", author: "Dave (written with Claude)") {
        capability "Actuator"
        capability "Battery"
        capability "Switch"
        capability "Refresh"
        attribute "state", "string"
        attribute "rooms", "JSON_OBJECT"
        attribute "healthStatus", "string"
        attribute "error", "string"
        attribute "cleanArea", "number"
        attribute "cleanTime", "number"
        command "appRoomClean", [[name: "Room IDs*", type: "STRING"], [name: "MopWater", type: "STRING"]]
        command "appDock"
        command "setBatteryLevel", [[name: "Level*", type: "NUMBER"]]
        command "simulateError"
        command "simulateLowBatteryReturn"
        command "simulateStaleOff"
        command "simulateSwallowNext"
        command "setRooms", [[name: "Rooms*", type: "STRING", description: "New room list as JSON, e.g. {\"16\":\"Kitchen\"}"]]
    }
    preferences {
        input "roomSecs", "number", title: "Seconds to clean one room", defaultValue: 30
        input "drainPerRoom", "number", title: "Battery % used per room", defaultValue: 10
        input "vacThenMop", "bool", title: "Vacuum-then-mop mode (mid-room dock visit)", defaultValue: false
        input "blockedRoom", "string", title: "Segment ID the robot can't reach (ends after 0 ft²)", defaultValue: ""
    }
}

def installed() {
    sendEvent(name: "rooms", value: '{"16":"Kitchen","17":"Living Room","18":"Office","19":"Master Bedroom","20":"Guest Bedroom"}')
    sendEvent(name: "battery", value: 100, unit: "%")
    sendEvent(name: "healthStatus", value: "online")
    sendEvent(name: "error", value: "none")
    sendEvent(name: "switch", value: "off")
    sendEvent(name: "state", value: "charged")
    sendEvent(name: "cleanArea", value: 0, unit: "ft²")
    sendEvent(name: "cleanTime", value: 0, unit: "min")
}

def updated() {}
def refresh() {}
def on()  { appRoomClean("16") }
def off() { appDock() }

// Each new command starts a new "job"; timers left over from an earlier job see a stale token and do nothing.
private Integer newJob() { state.job = ((state.job ?: 0) as Integer) + 1; unschedule(); return state.job }
private Boolean stale(data) { return (data?.job as Integer) != (state.job as Integer) }
private void later(Integer secs, String method) { runIn(secs, method, [data: [job: state.job], overwrite: true]) }
private Integer half() { Math.max(4, ((roomSecs ?: 30) as Integer).intdiv(2)) }
private void clock(Integer v) { sendEvent(name: "cleanTime", value: v, unit: "min") }
private void area(Integer v)  { sendEvent(name: "cleanArea", value: v, unit: "ft²") }

def appRoomClean(String rooms, String mopWater = null) {
    if (mopWater) log.info "SIM: mop water set to ${mopWater}"
    if (state.midDock) {                                   // real robot: accepted, then ignored
        log.info "SIM: command for ${rooms} accepted, but carrying on with the current job"
        return
    }
    if (state.swallowNext) {                               // test: act as if an unfinished old job resumes instead
        state.swallowNext = false
        log.info "SIM: command for ${rooms} accepted, but resuming the previous job instead"
        newJob()
        later(3, "resumeOld")
        sendEvent(name: "state", value: "washing the mop")
        return
    }
    newJob()
    state.room = rooms
    log.info "SIM: cleaning segment(s) ${rooms}"
    if (vacThenMop) {
        later(3, "beginRoom")
        sendEvent(name: "state", value: "detaching the mop")
    } else {
        later(3, "beginRoom")
        sendEvent(name: "state", value: "washing the mop")  // Qrevo pre-washes mops before a job
    }
}
def beginRoom(data) {
    if (stale(data)) return
    sendEvent(name: "switch", value: "on")
    sendEvent(name: "state", value: "room clean")
    clock(0); area(0)
    if (blockedRoom && state.room == blockedRoom) { later(4, "giveUp"); return }
    later(vacThenMop ? half() : ((roomSecs ?: 30) as Integer), vacThenMop ? "vacuumDone" : "finishRoom")
    runIn(2, "progress", [data: [job: state.job, a: 20, c: 1]])
}
def progress(data) {
    if (stale(data) || device.currentValue("state") != "room clean") return
    area(data.a as Integer); clock(data.c as Integer)
}
def giveUp(data) {                                         // can't reach the room: job ends, nothing cleaned
    if (stale(data)) return
    later(8, "docked1")
    sendEvent(name: "state", value: "returning dock")
    sendEvent(name: "switch", value: "off")
}
// vacuum-then-mop: mid-room dock visit with in_cleaning still on
def vacuumDone(data) {
    if (stale(data)) return
    area(40); clock(5)
    state.midDock = true
    later(4, "midEmpty")
    sendEvent(name: "state", value: "returning dock")
}
def midEmpty(data) { if (stale(data)) return; later(3, "midWash"); sendEvent(name: "state", value: "emptying dust bin") }
def midWash(data)  { if (stale(data)) return; later(4, "mopPass"); sendEvent(name: "state", value: "washing the mop") }
def mopPass(data) {
    if (stale(data)) return
    state.midDock = false
    later(half(), "finishRoom")
    sendEvent(name: "state", value: "room clean")
    runIn(2, "progress", [data: [job: state.job, a: 45, c: 6]])
}
def finishRoom(data) {
    if (stale(data)) return
    Integer b = Math.max(0, (device.currentValue("battery") as Integer) - ((drainPerRoom ?: 10) as Integer))
    later(8, "docked1")
    area(60); clock(vacThenMop ? 9 : 4)
    sendEvent(name: "battery", value: b, unit: "%")
    sendEvent(name: "state", value: "returning dock")
    sendEvent(name: "switch", value: "off")                // job over (real robot: same second)
}
def appDock() {
    newJob()
    state.midDock = false
    log.info "SIM: docking"
    later(8, "docked1")
    sendEvent(name: "state", value: "returning dock")
    sendEvent(name: "switch", value: "off")
}
def docked1(data) {
    if (stale(data)) return
    later(3, "docked2")
    sendEvent(name: "state", value: "docking")
}
def docked2(data) {
    if (stale(data)) return
    sendEvent(name: "state", value: "charging")
}

def setBatteryLevel(level) { sendEvent(name: "battery", value: level as Integer, unit: "%") }
def simulateError() {
    newJob()
    sendEvent(name: "error", value: "main wheels stuck")
    sendEvent(name: "state", value: "in error")
}
def simulateLowBatteryReturn() {   // mid-room recharge: returns at low battery, cleaning flag stays on, resumes later
    newJob()
    later(5, "lowBatCharging")
    sendEvent(name: "battery", value: 15, unit: "%")
    sendEvent(name: "state", value: "returning dock")
}
def lowBatCharging(data) {
    if (stale(data)) return
    later(20, "lowBatResume")
    sendEvent(name: "state", value: "charging")
}
def lowBatResume(data) {
    if (stale(data)) return
    sendEvent(name: "battery", value: 85, unit: "%")
    later(10, "finishRoom")
    sendEvent(name: "state", value: "room clean")
}
def setRooms(String json) { sendEvent(name: "rooms", value: json) }   // e.g. after a remap
def simulateSwallowNext() { state.swallowNext = true }
def resumeOld(data) {
    if (stale(data)) return
    Integer c = ((device.currentValue("cleanTime") ?: 0) as Integer) + 3
    sendEvent(name: "switch", value: "on")
    sendEvent(name: "state", value: "room clean")
    runIn(2, "progress", [data: [job: state.job, a: 50, c: c]])
    later(half(), "finishRoom")
}
def simulateStaleOff() {           // a late "job ended" from the previous room, arriving mid-room
    sendEvent(name: "switch", value: "off")
    sendEvent(name: "switch", value: "on")
}
