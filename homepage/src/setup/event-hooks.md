---
title: Event Hooks
description: Play sounds, run programs or show notifications when the AI agent asks a question or finishes
---

# Event Hooks

Long agent runs happen while you work on something else — or while Eclipse sits in the background.
**Event hooks** let the agent notify you when it needs you or when it is done: as a sound or a
system beep, a program run, an OS notification, spoken text, or by focusing the Eclipse window.

Each event has its own **ordered action list** — everything configured for one event runs
in order, top to bottom. The lists live in named **profiles**: one set per situation
(office, home, …). At most one profile is **active** at a time — and that is the one that
runs. The default is **None**: no profile active, nothing sounds, until you pick one.

## Setup

Open **Window → Preferences → AI Peon → Peon event hooks**.

The `Default` profile comes with three bundled sounds configured — but **None** is active
out of the box, so pick a profile (or click the toolbar button) to turn sounds on:

| Event | Default action |
|---|---|
| **Question** — the agent asks a question or requests shell approval | bundled `question` chime |
| **Task finished** — the agent completed its task | bundled `done` chime |
| **Error** — the agent run failed | bundled `error` chime |
| **Stopped** — you stopped the run | *(none)* |
| **Rate limit** — the provider answered with a rate limit | *(none)* |

## Profiles

A **profile** is a named set of action lists for one situation. At most one profile is
**active** at a time — and that is the one that runs; **None** (the default) runs nothing:

- **Office** — quiet: just the `question` chime, nothing else.
- **Home** — playful: the `done` arpeggio + spoken "Task finished" + your smart-home script.
- **Presenting** — actions only: no sounds at all, just notifications.

The profile bar at the top of the page manages them:

| Combo / Button | Effect |
|---|---|
| **New…** | Creates a profile seeded with the three bundled default sounds and selects it for editing |
| **Rename…** | Renames the selected profile |
| **Remove** | Deletes the selected profile — after a confirmation that names the consequence (if it is the running one, the quick switch falls back to **None**; the deletion cannot be undone). The last profile cannot be removed |
| **Duplicate** | Copies the selected profile under a new name and selects it for editing — "office as the template for home" |

Pick a profile in the combo to **edit** it — the table below immediately shows its action
lists. The combo always shows a real profile (the page starts on the first one
alphabetically); which profile **runs** is set only by the quick switch below, and saving
the page never changes it — **None** is not an entry on this page. Profile changes are
saved with **OK/Apply** and discarded with **Cancel**, like the action edits. A switch
takes effect from the next event on. Profiles appear in **alphabetical order
(case-insensitive)** everywhere — combo, quick-switch menu and cycle — no matter in what
order they were created; a profile saved on the preferences page shows up in the quick
switcher immediately after **OK/Apply**, no restart needed.

Below the profile bar, the **timing form** belongs to the edited profile:

- **Play sound only when the task takes longer than [N] [unit]** — a quiet threshold for
  short turnarounds. A task that finishes faster than the threshold triggers **nothing at
  all** (no sound, no notification — including questions, which you can see in the chat
  anyway). `0` = play immediately. The unit is selectable (seconds/minutes/hours).
- **Repeat sounds until I'm back** — when checked, the profile's **sounds** keep ringing
  while you are away: the timer starts with each play, and if no mouse or keyboard input
  arrives in Eclipse during the interval, the sound plays again. **Repeat every [N]
  [unit]** sets the interval (60 seconds by default); **for [N] [unit]** sets an optional
  time limit measured from the first ring — without one, the repeat gives up on its own
  after a few rounds, so it never rings forever. It stops the moment you touch Eclipse.
  Only sounds repeat: programs never run twice, notifications and speech stay one-shot.
  The two fields are only active while the checkbox is checked.

### Quick switch

The chat view's toolbar has a profile button left of the Agent Memory button — its label
is the active profile's name, and while **None** is active the button shows the OFF icon
(the colored bolt alone). **Clicking the button switches to the next entry** — the cycle
runs None → your first profile → … → your last profile → None — saved immediately; that
is the fast way between "office" and "home" when you move (and the fast way to silence
everything). The dropdown arrow opens a menu with **None** and all profiles right below
the button — pick one directly.

## Events

| Event | Fires when |
|---|---|
| **Question** | The agent pauses for your input — both clarifying questions and shell command approvals. |
| **Task finished** | An agent turn completed successfully. |
| **Error** | The run terminated with an error — a provider failure or an unrecovered tool exception (also: compaction failures).<br>Tool failures that don't end the turn do not fire it. |
| **Stopped** | You stopped the run with the Stop button. |
| **Rate limit** | The API rate limit was reached. |

## Action types

Add actions with **Add…**, reorder with **Up/Down**, remove with **Remove**, change with
**Edit…** (or double-click a row). The dialog lets you pick the **event** the action belongs
to — when editing, switching the event there moves the action to that event's list. **Test**
fires the selected event immediately so you can hear the result before leaving the page; the
edit dialog has its own **Test** button, so you can audition an action while editing it.

| Type | Configuration | How it runs |
|---|---|---|
| **Play sound** | A bundled sound (`question`, `done`, `error`) or any `.wav` file | Played through your system's audio (PulseAudio/PipeWire on Linux) and awaited — the next action starts after the sound. The same sound never piles up: listed more than once in one notification it plays once, and firing it again while it plays (or is queued) is ignored. Different sounds play after each other |
| **System beep** | — | The system bell sounds — no configuration needed |
| **Run program** | A command line | `sh -c` on Linux/macOS, `cmd /c` on Windows; 30 s timeout |
| **Show notification** | Title + message (empty message = the event's default text) | `notify-send` or the D-Bus notification API directly (Linux), `osascript` (macOS), balloon tip (Windows) |
| **Speak text** | Text (empty = the event's default message) + language (ISO code, empty = the system voice) | `spd-say`/`espeak-ng`/`espeak` (Linux), `say` (macOS), `System.Speech` (Windows) |
| **Focus window** | — | Brings the Eclipse window to the front |

::: tip Example — "Task finished"
1. **Play sound** → `done` (bundled)
2. **Show notification** → title `Peon AI`, message *(empty → "The agent finished its task.")*
3. **Run program** → `~/bin/peon-done.sh` (your own script, e.g. for a smart-home light)
:::

## Notes

- **Sound files** should be WAV (PCM) — the format guaranteed on all three platforms (the
  built-in Windows player plays WAV only). Convert MP3/AAC first if you want custom sounds.
- **Empty fields are skipped** — an action with an empty sound/command/text does nothing at
  runtime ("empty = unset").
- **Speak text language**: without a language the system voice is used — on a German desktop
  that means English text is read with a German voice. Enter an ISO code (`en`, `fr`, …) to
  speak with a voice of that language instead; if no voice for it is installed, the system
  voice is used (macOS logs a warning).
- A failing action never stops the rest of the list; problems are logged to the Eclipse error
  log (**Window → Show View → Error Log**).
- A corrupt or hand-edited configuration never crashes the UI: broken profiles are skipped,
  an action without a type shows as "(invalid)" and is ignored at runtime, and a failed
  save reports an error message instead of losing your edits.
- The configuration is stored per Eclipse **workspace** (like the other Peon AI preferences)
  — a different workspace starts from the defaults.
