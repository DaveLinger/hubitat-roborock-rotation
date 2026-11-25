# Roborock Room Rotation (Hubitat)

A Hubitat app that vacuums one room at a time while you're out. It keeps track of where it stopped, so short trips don't keep cleaning the same rooms first.

Apple Home sees one virtual switch:

- **On** (you left) → start the next room
- **Off** (you're home) → dock now, or finish the current room and then dock

## How rooms are picked

1. **Never clean**: rooms you exclude, such as closets or stale map labels.
2. **Always first**: rooms cleaned at the start of every departure, in the order you set (for example, the entryway). You can skip them if they were cleaned within N hours.
3. **Everything else**: cleaned oldest-first by when this app last finished them. A room that gets cut off keeps its old time, so it's first in line next trip.

Each room is cleaned at most once per departure. When every room is done, the session ends and the app turns the trigger switch off, so the next "on" from Apple Home counts as a new departure.

Each room is sent as its own job (`app_segment_clean`). A room counts as finished in either case:

- the robot heads home with healthy battery
- the cleaning job ends while the robot isn't cleaning

The next room is sent right away, so the robot turns around instead of docking. Other behavior:

- **Low battery:** it waits for a recharge before starting the next room.
- **Failed start:** it retries once.
- **While cleaning:** it polls the robot every 20 s.

## Requirements

- Hubitat hub (built and tested on a C-7, firmware 2.5.3)
- [bloodtick's Roborock Robot Vacuum driver](https://github.com/bloodtick/Hubitat/tree/main/roborockRobotVacuum), v1.1.12 or newer (needed for email-code sign-in)
- Two virtual switches: a trigger ("Vacuum While Away") and, optionally, a "Finish Room First" toggle
- HomeKit Bridge (built-in app) to expose the switches to Apple Home

## Setup

1. **Install the driver** and create a device with it.
   1. Enter your Roborock email, then run `zRequestEmailCode`.
   2. Run `zAuthorizeEmailCode` with the code Roborock emails you.

   Password-only sign-in fails because Roborock requires 2FA. If the account has more than one robot, use `selectDevice` until the right one shows up and the `rooms` attribute fills in.
2. **Install the app.** Add `roborock-room-rotation.groovy` under Apps code, then add the app under Apps.
3. **Configure the app.** Pick the robot, the trigger switch, and optionally the finish-first switch. Then set your always-first and never-clean rooms.
4. **Expose the switches.** Add them to HomeKit Bridge.
5. **Create two Apple Home automations:**
   - When the last person leaves (during your hours) → turn on the trigger switch
   - When the first person arrives → turn off the trigger switch

## Defaults

| Setting | Default |
|---|---|
| Minimum battery to start a room | 30% |
| Resume after recharge at | 80% |
| Robot counts as "home for low battery" below | 25% |
| Poll interval while active | 20 s |
| Start timeout (then retry once) | 240 s |

## Testing without the robot

`simulated-roborock.groovy` is a driver that mimics the Roborock driver's attributes and commands. It does a fake mop pre-wash, cleans each room in 30 s, drains battery, returns, and docks. It also has commands to simulate:

- errors
- a low-battery return mid-room
- a late "job ended" signal

The app passed 8 scenarios against it:

- dock-now
- finish-first
- full lap
- waiting for a recharge
- mid-room recharge
- error
- priority and excluded rooms
- a stale-signal race

Delete the simulator once the real robot is set up.

## Verified on a real Qrevo Edge (2026-11-25)

- Status updates arrive live over MQTT. The hand-off to the next room happened in the same second the robot started heading home.
- Mid-room mop washes (states 26, 33, 23) are not counted as a finished room.
- Dock-now on arrival works, and the unfinished room stays next in line.

## Driver patch

`driver-patches/roborock-states-33-34.patch` names two states the Qrevo reports that the driver doesn't know:

- 33: "Attaching the mop"
- 34: "Detaching the mop"

It's submitted upstream as [bloodtick/Hubitat#34](https://github.com/bloodtick/Hubitat/pull/34). Until that's merged, re-apply it after updating the driver. It only changes log text; the app works with or without it.
