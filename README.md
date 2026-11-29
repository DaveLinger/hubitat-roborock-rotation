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

Each room is sent as its own job (`app_segment_clean`).

**When a room counts as done:** only when the robot's cleaning job ends, meaning the driver's `switch` (Roborock's `in_cleaning` flag) turns off. Robots in vacuum-then-mop mode go back to the dock partway through a room to empty the bin and swap or wash mops. A robot that runs low also goes back to recharge mid-room. During those trips `in_cleaning` stays on, so they don't end the room. On a real finish the flag turns off in the same second the robot heads home. The app sends the next room right then, so the robot turns around instead of docking.

**Rooms the robot couldn't reach:** a job that ends having covered less than the minimum area (default 5 ft²) isn't counted as cleaned. This usually means a closed door or a blocked room. The room is logged as "couldn't clean", skipped for the rest of that departure, and stays first in line.

**Ignored commands:** the app checks that the robot actually started the room. A new job's cleaning clock starts near 0. If the clock keeps counting up from the previous job, the robot ignored the new room, so the app re-sends it once that job ends.

Other behavior:

- **A run you started yourself:** if the robot is already cleaning when you leave, the app leaves it alone for that whole trip. It doesn't send rooms, and it doesn't dock the robot when you get home.
- **Low battery:** it waits for a recharge before starting the next room.
- **Failed start:** it retries once.
- **While cleaning:** it polls the robot every 20 s.

## Requirements

- Hubitat hub (built and tested on a C-7, firmware 2.5.3)
- [bloodtick's Roborock Robot Vacuum driver](https://github.com/bloodtick/Hubitat/tree/main/roborockRobotVacuum), v1.1.12 or newer for email-code sign-in; v1.1.14 or newer also names the mop attach/detach states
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
| Minimum area for a room to count as cleaned | 5 ft² |
| Cleaning mode for away runs | Use the robot's current mode |
| Poll interval while active | 20 s |
| Start timeout (then retry once) | 240 s |

## Testing without the robot

`simulated-roborock.groovy` is a driver that mimics the Roborock driver's attributes and commands, including `cleanArea` and `cleanTime`. It cleans each room in 30 s, drains battery, returns, and docks.

Its preferences add two modes:

- **Vacuum-then-mop:** the robot goes back to the dock mid-room with `in_cleaning` still on. A room sent during that visit is ignored, as on the real robot.
- **Blocked room:** the job for one segment ends after 0 ft².

It also has commands to simulate:

- errors
- a low-battery return mid-room
- a late "job ended" signal
- the robot ignoring the next room and resuming an old job

The app passed 8 scenarios against it:

- dock-now
- finish-first
- full lap
- waiting for a recharge
- mid-room recharge
- error
- priority and excluded rooms
- a stale-signal race

v1.2 passed 4 more scenarios against it:

- a full vacuum-then-mop session with a blocked room
- an ignored room that gets re-sent
- coming home during a mid-room dock visit, with finish-first on
- a low-battery return mid-room plus a stale signal

Delete the simulator once you're done testing.

## Verified on a real Qrevo Edge (2026-11-25)

- Status updates arrive live over MQTT. The hand-off to the next room happened in the same second the robot started heading home.
- Mid-room mop washes (states 26, 33, 23) are not counted as a finished room.
- Dock-now on arrival works, and the unfinished room stays next in line.
- A full afternoon session exposed the v1.1 bug that v1.2 fixes. In vacuum-then-mop mode the robot reports `returning dock`, `going to wash the mop` or `emptying dust bin` mid-room. v1.1 took those as "done", so it marked rooms cleaned too early. One room command sent during a dock visit was ignored. A closed-off room (0 ft²) was counted as cleaned.

## Vacuum-only away runs

Set **Cleaning mode for away runs** to **Vacuum only** to make every away run vacuum-only, whatever mode you last used in the Roborock app. The app sends each room with the mop water set to Off, which the robot treats as Vacuum mode. This was confirmed on a Qrevo Edge: the Roborock app switched from "Vac then Mop" to "Vacuum".

The setting stays on the robot, so after an away run the Roborock app shows Vacuum. Pick your mopping mode in the Roborock app when you start a manual mopping run.

## Maintenance

- **Mark these rooms as not cleaned:** pick rooms and click Done. Their last-cleaned time is cleared, so they go back to the front of the rotation.
- **Skip the next room / Reset:** buttons on the app page.

## Mop state names

The Qrevo reports two states older driver versions didn't name: 33 "Attaching the mop" and 34 "Detaching the mop". They were proposed upstream in [bloodtick/Hubitat#34](https://github.com/bloodtick/Hubitat/pull/34) and added to the driver in v1.1.14. They only change log text, so the app works with any driver version from v1.1.12 on.
