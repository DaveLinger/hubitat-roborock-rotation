/**
 *  Simulated Roborock (test only)
 *  Mimics the attributes and commands of bloodtick's Roborock driver so Roborock Room Rotation
 *  can be tested without moving the real robot. Delete once the real robot is set up.
 */
metadata {
    definition(name: "Simulated Roborock (test)", namespace: "dave", author: "Dave (written with Claude)") {
        capability "Actuator"
        capability "Battery"
        capability "Switch"
        capability "Refresh"
        attribute "state", "string"
        attribute "rooms", "JSON_OBJECT"
        attribute "healthStatus", "string"
        attribute "error", "string"
        command "appRoomClean", [[name: "Room IDs*", type: "STRING"]]
        command "appDock"
        command "setBatteryLevel", [[name: "Level*", type: "NUMBER"]]
        command "simulateError"
        command "simulateLowBatteryReturn"
        command "simulateStaleOff"
    }
    preferences {
        input "roomSecs", "number", title: "Seconds to clean one room", defaultValue: 30
        input "drainPerRoom", "number", title: "Battery % used per room", defaultValue: 10
    }
}

def installed() {
    sendEvent(name: "rooms", value: '{"16":"Kitchen","17":"Living Room","18":"Office","19":"Master Bedroom","20":"Guest Bedroom"}')
    sendEvent(name: "battery", value: 100, unit: "%")
    sendEvent(name: "healthStatus", value: "online")
    sendEvent(name: "error", value: "none")
    sendEvent(name: "switch", value: "off")
    sendEvent(name: "state", value: "charged")
}

def updated() {}
def refresh() {}
def on()  { appRoomClean("16") }
def off() { appDock() }

// Each new command starts a new "job"; timers left over from an earlier job see a stale token and do nothing.
private Integer newJob() { state.job = ((state.job ?: 0) as Integer) + 1; unschedule(); return state.job }
private Boolean stale(data) { return (data?.job as Integer) != (state.job as Integer) }
private void later(Integer secs, String method) { runIn(secs, method, [data: [job: state.job], overwrite: true]) }

def appRoomClean(String rooms) {
    newJob()
    log.info "SIM: cleaning segment(s) ${rooms}"
    later(3, "beginRoom")
    sendEvent(name: "state", value: "washing the mop")     // Qrevo pre-washes mops before a job
}
def beginRoom(data) {
    if (stale(data)) return
    later((roomSecs ?: 30) as Integer, "finishRoom")
    sendEvent(name: "switch", value: "on")
    sendEvent(name: "state", value: "room clean")
}
def finishRoom(data) {
    if (stale(data)) return
    Integer b = Math.max(0, (device.currentValue("battery") as Integer) - ((drainPerRoom ?: 10) as Integer))
    later(8, "docked1")
    sendEvent(name: "battery", value: b, unit: "%")
    sendEvent(name: "state", value: "returning dock")
}
def appDock() {
    newJob()
    log.info "SIM: docking"
    later(8, "docked1")
    sendEvent(name: "state", value: "returning dock")
}
def docked1(data) {
    if (stale(data)) return
    later(3, "docked2")
    sendEvent(name: "switch", value: "off")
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
def simulateLowBatteryReturn() {   // mid-room recharge: returns at low battery, cleaning flag stays on
    newJob()
    later(5, "lowBatCharging")
    sendEvent(name: "battery", value: 15, unit: "%")
    sendEvent(name: "state", value: "returning dock")
}
def simulateStaleOff() {           // a late "job ended" from the previous room, arriving mid-room
    sendEvent(name: "switch", value: "off")
    sendEvent(name: "switch", value: "on")
}
def lowBatCharging(data) {
    if (stale(data)) return
    sendEvent(name: "state", value: "charging")
}
