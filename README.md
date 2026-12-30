<div align="center">

# 🧹 Roborock Room Rotation

**Leave the house and a room gets cleaned. Next time, the next room.**

A [Hubitat](https://hubitat.com) app that cleans with a Roborock one room at a time while you're out.
It remembers where it stopped, so quick trips don't clean the same rooms first every time.

![Hubitat](https://img.shields.io/badge/Hubitat-C--7%20%C2%B7%202.5.3-1A73E8)
![Groovy](https://img.shields.io/badge/language-Groovy-4298B8?logo=apachegroovy&logoColor=white)
![Driver](https://img.shields.io/badge/driver-bloodtick%201.1.12%2B-6f42c1)
![Robot](https://img.shields.io/badge/tested%20on-Roborock%20Qrevo%20Edge-success)
![Status](https://img.shields.io/badge/status-in%20daily%20use-brightgreen)

[What it does](#what-it-does) · [Examples](#examples) · [How it works](#how-it-works) ·
[Picking rooms](#how-rooms-are-picked) · [Edge cases](#when-a-room-counts-as-done) · [Setup](#setup) ·
[Settings](#settings) · [Testing](#testing-without-the-robot) · [Status](#status)

</div>

---

## What it does

Robot vacuum schedules clean the whole house, or the same rooms in the same order. If you're
usually out for 30 minutes, the rooms near the start of the list get cleaned every day and the ones
at the end never do.

This app sends the robot **one room at a time** while you're away and keeps track of when each room
was last cleaned:

- **You leave:** it cleans the room that's waited longest, then the next, and so on.
- **You come back:** the robot either docks right away or finishes the room it's in. You choose
  which with a switch.
- **You leave again:** it carries on where it stopped.

It's started by an Apple Home presence automation through one virtual switch, so there's nothing
to remember to press.

---

## Examples

A house with a Foyer set as "always clean first", the rest rotating:

| What happens | What the robot does |
| --- | --- |
| 🚶 You leave for 40 minutes | Cleans the **Foyer**, then the **Kitchen** (cleaned longest ago), then starts the **Living room** |
| 🏠 You get home partway through the Living room | **Docks now**, and the Living room stays first in line for next time. Or, with *Finish room first* on, finishes it and then docks |
| 🚶 You leave again that afternoon | Skips the Foyer (cleaned within the last 8 hours, if you set that), picks up the **Living room**, then the **Office** |
| 🚪 The Bedroom door is shut | The robot gives up after about a minute. Logged as **"Couldn't clean Bedroom"**, it's not counted, and it's tried first next trip |
| 🔋 Battery is down to 25% | Waits on the dock until it's back to 80%, then carries on if you're still out |
| 🧽 You start a mopping run in the Roborock app, then head out | **Leaves it alone** for that whole trip, and doesn't dock it when you get home |
| ✅ You're out long enough for every room | The session ends and the app turns the away switch off, so the next departure starts fresh |

The app page shows the queue and a log of what happened:

```text
Now: idle   Next room: Foyer   Robot: charging, 100% battery

Queue  Room          Type           Last cleaned by this app
1      Foyer         always first   Fri Nov 27, 11:52 AM   ← next
2      Bedroom       rotation       never
3      Office        rotation       Thu Nov 26, 9:14 AM
4      Living room   rotation       Thu Nov 26, 9:41 AM
5      Kitchen       rotation       Fri Nov 27, 11:59 AM
–      Closet        never cleaned

Recent activity
11/27 12:03:10 PM: Session ended: you came home
11/27 12:03:10 PM: You came home; docking now (Office not finished)
11/27 12:00:35 PM: Cleaning Office
11/27 12:00:32 PM: Couldn't clean Bedroom: the job ended after 0 ft² (door closed or room blocked?). It stays first in line
11/27 11:59:14 AM: Finished Kitchen (cleaning job ended, 65 ft²)
11/27 11:52:44 AM: Finished Foyer (cleaning job ended, 131 ft²)
11/27 11:40:04 AM: You left; starting session
```

---

## How it works

```mermaid
flowchart LR
    A["📱 Apple Home<br/><small>last person leaves /<br/>first person arrives</small>"] -- "on / off" --> B["🔘 Virtual switch<br/><small>Vacuum While Away</small>"]
    B --> C["🧠 Room Rotation<br/><small>Hubitat app</small>"]
    F["🔘 Finish Room First<br/><small>optional switch</small>"] -.-> C
    C -- "clean room 4" --> D["🔌 Roborock driver<br/><small>bloodtick</small>"]
    D <-- "commands · live status<br/>(MQTT)" --> E["🤖 Roborock robot"]
    D -- "state · cleaning flag ·<br/>area · clock · battery" --> C
    C -.-> N["🔔 Notifications<br/><small>optional</small>"]
```

1. **Apple Home** turns the virtual switch on when the last person leaves and off when the first
   person gets home. Hubitat's built-in HomeKit integration shares the switch with Apple Home.
2. **The app** picks the next room and tells the robot to clean just that room, through
   [bloodtick's Roborock driver](https://github.com/bloodtick/Hubitat/tree/main/roborockRobotVacuum).
3. **The robot reports back** over Roborock's cloud: its state, whether a cleaning job is running,
   the area covered, and battery.
4. **When the job ends**, the app records the room as cleaned and sends the next one in the same
   second, so the robot turns around instead of docking.

---

## How rooms are picked

| Group | What it's for | Order |
| --- | --- | --- |
| 🚫 **Never clean** | Closets, rooms you clean by hand, leftover map labels | Skipped |
| ⭐ **Always first** | Rooms that need it every time, like the entryway | Your order, at the start of every departure. Optionally skipped if cleaned in the last N hours |
| 🔄 **Everything else** | The rest of the house | Whichever this app cleaned longest ago goes first |

- Each room is cleaned **at most once per departure**.
- A room that gets **cut off** (you came home, the robot couldn't get in) keeps its old time, so it's
  first in line next trip.
- Rooms and their names come from the robot's map in the Roborock app.

---

## When a room counts as done

Only when the robot's cleaning job actually ends, meaning Roborock's "cleaning" flag (the driver's
`switch`) turns off. That one rule covers most of the awkward cases. The details:

<details open>
<summary><b>Trips back to the dock in the middle of a room</b></summary>

In vacuum-then-mop mode the robot goes back to the dock partway through a room to empty its bin,
wash its mops or swap them. A robot that runs low on battery also goes back to recharge. During
those trips it reports states like `returning dock`, `emptying dust bin` or `charging`, but the
cleaning flag stays on. The app waits, logs "Robot went back to the dock partway through Master
bedroom; waiting for it to finish the room", and counts the room only when the job ends.

</details>

<details>
<summary><b>Rooms the robot can't get into</b></summary>

A job that ends having covered less than the minimum area (default 5 ft²) isn't counted. That
usually means a closed door. The room is logged as **"Couldn't clean"**, skipped for the rest of
that trip, and stays first in line. If a door is closed half the time, leaving the room in the
rotation is fine: a blocked try costs about a minute.

</details>

<details>
<summary><b>Commands the robot ignores</b></summary>

A room sent while the robot is busy at the dock can be accepted and then ignored, with the robot
carrying on with its previous job. The app checks: a new job's cleaning clock starts near zero.
If the clock keeps counting up from the old job, the app logs it and sends the room again once that
job ends.

</details>

<details>
<summary><b>A run you started yourself</b></summary>

If the robot is already cleaning when you leave, the app leaves it alone for that whole trip. It
sends no rooms and doesn't dock the robot when you get home.

</details>

<details>
<summary><b>Rooms that change on the map</b></summary>

Remapping your home can give rooms new numbers, and the robot is told which room to clean by number.
The app remembers which name goes with each number. If one no longer matches, or a room is gone, it
sends nothing more and alerts you. The app page then shows what changed and lets you choose:

- **Match by room name**, when rooms got new numbers. Your room choices and clean times move with them.
- **Keep the same numbers**, when you only renamed or removed rooms.
- **Start over** with no room choices or clean times.

A room that's simply new joins the rotation without stopping anything. If the robot's room list goes
missing for a while, the app uses the last one it saw.

</details>

<details>
<summary><b>Everything else</b></summary>

- **Low battery:** below 30% it waits on the dock for a recharge to 80% before starting the next room.
- **Failed start:** if the robot hasn't started a room after 4 minutes, it's sent once more. If that
  fails too, the session ends and you're notified.
- **Missed "job ended" signal:** if the robot sits fully charged on the dock for 30 minutes while
  still showing as cleaning, the room is ended.
- **Late signals:** a "job ended" signal that arrives after the robot has already started the next
  room is ignored.
- **Errors** (stuck wheels, and so on) are logged and sent to your notification devices.
- **Status:** while cleaning, the app asks the robot for fresh status every 20 seconds, on top of the
  live updates.

</details>

---

## Setup

> **Requires** a Hubitat hub, a Roborock robot with a room map, and Apple Home with a home hub (an
> Apple TV or HomePod) for presence automations. Built and tested on a Hubitat C-7 (firmware 2.5.3)
> with a Roborock Qrevo Edge.

### 1. Install the Roborock driver

Install [bloodtick's Roborock Robot Vacuum driver](https://github.com/bloodtick/Hubitat/tree/main/roborockRobotVacuum)
(v1.1.12 or newer) and create a device with it. In Hubitat Package Manager (HPM), it's listed as
**Roborock Robot Vacuum**. This app doesn't include the driver, so install it first.

Roborock sign-in needs an emailed code; a password alone fails.

1. Enter your Roborock email on the device page, then run **zRequestEmailCode**.
2. Run **zAuthorizeEmailCode** with the code Roborock emails you.
3. If your account has more than one robot, run **selectDevice** until the right one appears and the
   `rooms` attribute fills in.

### 2. Create two virtual switches

| Switch | Purpose |
| --- | --- |
| **Vacuum While Away** | The trigger: on = you left, off = you're home |
| **Vacuum Finish Room First** (optional) | On = finish the current room before docking; off = dock right away |

### 3. Install the app

**With Hubitat Package Manager** (it can tell you about updates):

1. In HPM, choose **Install → From a URL** and paste:

   ```text
   https://raw.githubusercontent.com/DaveLinger/hubitat-roborock-rotation/main/packageManifest.json
   ```

2. Leave the optional **Simulated Roborock (test)** driver unselected unless you want to
   [test without the robot](#testing-without-the-robot).

**Or by hand:** go to **Apps Code → New App**, paste in
[`roborock-room-rotation.groovy`](roborock-room-rotation.groovy) and save.

Then, either way:

1. Go to **Apps → Add User App → Roborock Room Rotation**.
2. Pick the robot and the two switches, then set your never-clean and always-first rooms.

<details>
<summary><b>Already installed it by hand?</b></summary>

Version 1.4.1 changed the app's namespace from `dave` to `davelinger`. Paste the new code over your
existing entry in **Apps Code** and save, which keeps your settings. Then use **Match Up** in HPM to
link that copy, so HPM can update it without installing a second one.

If Match Up doesn't find it, go to HPM's **Package Manager Settings**, choose **Add a Custom
Repository**, and paste the address below. Then run Match Up again with **Fast Match** turned off.

```text
https://raw.githubusercontent.com/DaveLinger/hubitat-roborock-rotation/main/repository.json
```

</details>

### 4. Connect Apple Home

1. Add both switches to Hubitat's HomeKit integration.
2. In the Home app, create two automations:

| When | Do |
| --- | --- |
| The last person leaves home (limit it to the hours you want) | Turn on **Vacuum While Away** |
| The first person arrives home | Turn off **Vacuum While Away** |

That's it. The next time everyone leaves, the first room gets cleaned.

---

## Settings

| Setting | Default | What it does |
| --- | --- | --- |
| Never clean these rooms | none | Rooms the app always skips |
| Always clean first | none | Rooms cleaned at the start of every departure, in order |
| Cleaning mode for away runs | Robot's current mode | **Vacuum only** forces vacuum-only on every away run (see below) |
| Skip "always first" rooms cleaned within | 0 h (never skip) | Avoids redoing the entryway on back-to-back trips |
| Skip rotating rooms cleaned within | 0 h (never skip) | The same for the rest of the house |
| Don't start a room below | 30% battery | Waits on the dock instead |
| Continue once battery reaches | 80% | When to carry on after a charging wait |
| Count a room as cleaned only above | 5 ft² (or m²) | Below this the room counts as "couldn't clean" |
| Ask the robot for status every | 20 s | While cleaning; 0 turns it off |
| Retry a room that hasn't started after | 240 s | Sent once more; a second failure ends the session with a notification |
| Finish the current room before docking | off | Used only when no Finish Room First switch is chosen |
| Send notifications to | none | Problems, and optionally a summary when a session ends |

<details>
<summary><b>Vacuum-only away runs</b></summary>

With **Vacuum only**, each room is sent with the robot's mop water set to Off, which the robot treats
as Vacuum mode. On the Qrevo Edge the Roborock app switches from "Vac then Mop" to "Vacuum", and the
robot leaves its mops on the dock.

The setting stays on the robot afterwards. To mop by hand, pick a mopping mode in the Roborock app
before you start; the next away run switches it back.

</details>

**Maintenance** (bottom of the app page):

- **Skip the next room:** marks it cleaned now, so the one after it is next.
- **Mark these rooms as not cleaned:** clears their clean times, so they go back to the front.
- **Reset:** forgets every clean time.

---

## Testing without the robot

[`simulated-roborock.groovy`](simulated-roborock.groovy) is a test driver with the same attributes
and commands as the Roborock driver. Point a second copy of the app at it, with two test switches,
and every scenario runs in seconds without the robot moving.

| Simulates | How |
| --- | --- |
| A normal room | Cleans in 30 s, uses battery, returns, docks |
| Vacuum-then-mop | Preference: goes back to the dock mid-room with the cleaning flag still on, and ignores rooms sent during that visit |
| A blocked room | Preference: the job for one room ends after 0 ft² |
| A low-battery recharge mid-room | Command |
| The robot ignoring a room | Command: the old job carries on instead |
| A late "job ended" signal | Command |
| Rooms renumbered, renamed, added or removed | Command: set a new room list |
| An error | Command |

Scenarios that passed against it: dock now and finish first on arrival, a full lap of the house,
waiting for a recharge, a mid-room recharge, errors, always-first and never-clean rooms, a blocked
room, an ignored room that gets sent again, arriving during a mid-room dock visit, leaving during a
run you started, vacuum-only mode, and rooms renumbered, renamed, removed or added, including
mid-run. Delete the simulator and test switches when you're done.

---

## Status

| Piece | State |
| --- | --- |
| Room picking: always first, never clean, oldest first, once per departure | ✅ Live |
| Live status from the robot (MQTT), hand-off to the next room in the same second | ✅ Live on a Qrevo Edge (2026-11-25) |
| Dock now / finish room first on arrival; leaving again mid-session | ✅ Live (2026-11-27, 28) |
| Mid-room dock trips not counted as done | ✅ Live: a mid-room trip to the dock during the Master bedroom; the room was counted only when it really finished, at 166 ft² (2026-11-27) |
| Blocked rooms ("couldn't clean") | ✅ Live: the laundry room (door shut), 0 ft², not counted and first in line next trip (2026-11-27) |
| Vacuum-only away runs | ✅ Live: the robot leaves its mops on the dock (2026-11-27) |
| Runs you started yourself are left alone | ✅ Simulator. On the real robot, one manual run was left alone with no departure overlapping it |
| Stopping when room numbers or names change | ✅ Simulator |
| Ignored-command detection and re-send | ✅ Simulator, plus the real-robot behavior it's based on (2026-11-25) |

### Mop state names

The Qrevo reports two states that older driver versions didn't name: 33 "Attaching the mop" and 34
"Detaching the mop". They were proposed in
[bloodtick/Hubitat#34](https://github.com/bloodtick/Hubitat/pull/34) and added to the driver in
v1.1.14. They only affect log text; the app works with any driver from v1.1.12 on.

---

## Project layout

```text
hubitat-roborock-rotation/
├── roborock-room-rotation.groovy   # the Hubitat app
├── simulated-roborock.groovy       # test driver that stands in for the robot
├── packageManifest.json            # what Hubitat Package Manager installs
├── repository.json                 # package listing for Hubitat Package Manager
├── LICENSE
└── README.md
```

## Credits

- [bloodtick](https://github.com/bloodtick/Hubitat) for the Roborock driver this app drives.
- [python-roborock](https://github.com/Python-roborock/python-roborock) for documenting Roborock's
  state codes.

## License

[Apache 2.0](LICENSE)
