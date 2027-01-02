---
idPrefix: EVENTHOOK
---

# Event hooks — profiles of event → action lists (sound, beep, program, notification, TTS, focus)

> **Status:** ✅ done (2026-12-31, built + tests green; user smoke test in progress)
> **Technical home:** `org.sterl.llmpeon.parts.notifications` (+ `parts.config`, `parts.tab`,
> `parts.toolbar`); Tests in `org.sterl.llmpeon.test`.

## What

The agent runs long tasks while the user works elsewhere (or Eclipse sits in the background).
This feature gives the agent lifecycle events **audible or visible signals** — configurable
as an **ordered action list per event**:

```
Event "task finished"  →  1. play sound
                          2. run program (e.g. notify-script)
                          3. focus window
```

Each event's list lives in a named **profile** — a situation-shaped set of action lists
("office: quiet", "home: playful", "presenter: actions only, no sounds"). At most one
profile is active — the one that fires — and the default state is **NONE**: no profile
selected, nothing sounds until the user picks one (or cycles to one with the quick
switcher).

## Events (PeonEvent)

| Event | Fires when | Hook |
|---|---|---|
| `QUESTION` | Agent waits for user input — `AskUserTool` **and** shell approval (both run through `ChatSessionPanel.showQuestion`) | `showQuestion()` |
| `DONE` | An agent turn completed successfully (`aiService.call` returns normally). **Not** on compaction. | `submitAiJob()` |
| `ERROR` | The turn's call terminates with an error — a provider failure or a tool exception that aborts the run; recovered tool failures do NOT fire it (compaction failures also run through `handleChatException`) | `handleChatException()` |
| `ABORT` | User stop / cancel (`isCanceled()` resp. `ExceptionUtil.isCanceled`) | `handleChatException()` |
| `RATE_LIMIT` | `ExceptionUtil.isRateLimit(e)` | `handleChatException()` |

`ERROR`/`ABORT`/`RATE_LIMIT` are deliberately **path-shared**: they hang off
`handleChatException` so the classification stays in exactly one place ("one behaviour, one
implementation"). A tool failure INSIDE the run is NOT one of them: the tools report problems
as descriptive text (the agent sees them and retries another way — the turn then ends with
`DONE`), and guardrail/argument denials (`IllegalArgumentException` in the cause chain) are
converted to tool-result text by `SmartToolExecutor`; only an exception that TERMINATES the
turn — a provider failure or a tool exception that is neither denial nor cancellation — fires
`ERROR`. Compaction failures therefore also fire — documented decision, not a bug.

Tab close mid-turn: `dispose()` cancels the monitor → the resulting `ABORT` is
**suppressed** (panel disposed → no sound when closing a tab).

### R-EVENTHOOK-1 — An event fires the active profile's action list ✅ done

Each of the five events runs the ACTIVE profile's action list for that event —
in configured order, one list per event (R-EVENTHOOK-13/14: gate and repeat sit on
top). `ERROR`/`ABORT`/`RATE_LIMIT` share the classification path
(`handleChatException`); a tool failure INSIDE a turn is not an event; a tab close
suppresses its `ABORT`.

#### UC-EVENTHOOK-1 — actionsRunInListOrder ✅

- GIVEN a profile with an ordered list WHEN the event fires THEN the actions run
  in list order.

#### UC-EVENTHOOK-2 — emptyListRunsNothing ✅

- GIVEN an event without a configured list WHEN it fires THEN nothing runs.

#### UC-EVENTHOOK-3 — failingActionDoesNotSilenceTheRest ✅

- GIVEN a list with a failing action WHEN it fires THEN the remaining actions
  keep running (log and continue).

#### UC-EVENTHOOK-4 — beepActionRuns ✅

- GIVEN a list with BEEP WHEN it fires THEN the system beep dispatches (UI-thread path).

#### UC-EVENTHOOK-5 — hooksFireFromTheChatPath ✅ (manuell — user smoke test in progress)

- GIVEN a running chat view WHEN AskUserTool/shell approval, turn success or
  abort occur THEN the configured event fires (wiring in `showQuestion`/
  `submitAiJob`/`handleChatException`).

## Action types (ActionType) — one numbered list per event, sequential

| Type | Parameters | Execution |
|---|---|---|
| `SOUND` | `sound`: `bundled:<name>` or absolute path | The platform's NATIVE audio player — Linux: `paplay`/`pw-play` (PulseAudio/PipeWire, the API every other desktop program uses) with `aplay` as last resort; macOS: `afplay`; Windows: `System.Media.SoundPlayer` (PlaySync). Bundled sounds are extracted to temp files (cached — finite key space); playback is awaited (job thread). Java Sound is deliberately NOT used: its direct ALSA access fights PipeWire for the card (user bug 2027-01-01). The SAME sound is dropped twice over: within ONE notification it plays once no matter how often the list repeats it (the list runs sequentially — user report 2027-01-01), and a second request while it is playing or queued is dropped as well (one sound cannot pile up or spam the system); a DIFFERENT sound always plays, after the current one |
| `BEEP` | — | SWT `Display.beep()` via `asyncExec` — the system bell, no configuration (job thread marshals to the UI thread like `FOCUS`) |
| `PROGRAM` | `command`: command line | `sh -c` (Unix) / `cmd /c` (Windows), output cap 8 KiB in log, 30 s timeout |
| `NOTIFY` | `title`, `message` (empty = event default) | Linux: `notify-send`, else freedesktop D-Bus directly (`dbus-send`, argument order detected via introspection — Plasma 6 swaps `app_name`/`replaces_id`); `osascript` (macOS); PowerShell balloon (Windows) |
| `TTS` | `message` (empty = event default), `language` (ISO code, empty = the system voice) | Linux: `spd-say -l` / `espeak-ng -v` / `espeak -v`; macOS: `say -v <voice>` resolved from `say -v '?'` by locale; Windows: `System.Speech` `SelectVoice` by culture — no matching voice anywhere → the system voice (macOS logs a warning) |
| `FOCUS` | — | `Shell.forceActive()` via `asyncExec` — brings the Eclipse window of the event owner to the front |

**Empty means unset:** an empty `sound`/`command`/`message` field = action skipped
(resp. default text), never a fabricated value.

### R-EVENTHOOK-2 — SOUND runs through the native player, never Java Sound ✅ done

Java Sound is deliberately NOT used (its direct ALSA access fights for the card —
user bug 2027-01-01); playback goes through the platform's native audio player.
Bundled sounds are extracted as temp files (cache with finite key space), a custom
`.wav` path goes as-is, a missing/empty file never reaches the player.

#### UC-EVENTHOOK-6 — bundledSoundIsExtractedAndHandedToThePlayer ✅

- GIVEN a `bundled:<name>` WHEN fired THEN the file is extracted and handed to the
  player; a replay reuses the extracted file.

#### UC-EVENTHOOK-7 — customWavPathGoesAsIs ✅

- GIVEN a custom `.wav` WHEN fired THEN the path goes to the player unchanged.

#### UC-EVENTHOOK-8 — missingSoundNeverReachesThePlayer ✅

- GIVEN a missing/empty sound entry WHEN fired THEN nothing reaches the player.

#### UC-EVENTHOOK-9 — linuxPlayerCommandTakesTheFilePath ✅

- GIVEN Linux WHEN the player command is built THEN it takes the file path
  (paplay/pw-play, aplay as last resort).

#### UC-EVENTHOOK-10 — windowsScriptPlaysSyncAndQuotesThePath ✅

- GIVEN Windows WHEN the PowerShell script is built THEN it plays synchronously and
  quotes the path.

#### UC-EVENTHOOK-11 — bundledDefaultsExistAndParse ✅

- GIVEN the three bundled WAVs WHEN checked THEN they exist and parse as
  PCM WAV streams (headless-safe).

### R-EVENTHOOK-3 — The same sound is dropped twice over, a different one queues ✅ done

The SAME sound is dropped twice over: within ONE notification it plays once (the
list runs sequentially — user report 2027-01-01), and a second request while it is
playing or queued is dropped (one sound must not pile up or spam the system). A
DIFFERENT sound is not dropped — it queues behind the current one and plays after it.

#### UC-EVENTHOOK-12 — sameSoundWhileInFlightIsDropped ✅

- GIVEN a playing/queued sound WHEN the same file is requested again THEN it is
  dropped; a different sound queues and plays after it (blocking-player test, three
  threads).

#### UC-EVENTHOOK-13 — sameSoundWithinOneFirePlaysOnce ✅

- GIVEN a list repeating the same sound WHEN it fires THEN it plays once;
  different sounds in the same list all play.

### R-EVENTHOOK-4 — NOTIFY: notify-send first, then D-Bus with detected argument order ✅ done

Linux: `notify-send`, else freedesktop D-Bus directly (`dbus-send`). The daemon
families disagree about the argument order of `Notify` (spec: `replaces_id` first;
KDE's plasmashell: `app_name` first) — the exported signature is detected at runtime
via introspection instead of hard-wiring one order; every detection problem falls
back to the spec order. `--print-reply` makes rejected calls visible (without it
`dbus-send` exits 0 even though the daemon rejected).

#### UC-EVENTHOOK-14 — kdeExportYieldsSwappedOrder ✅

- GIVEN KDE plasmashell's QtDBus export WHEN evaluated THEN the first input
  argument is the `app_name` string → swapped call order.

#### UC-EVENTHOOK-15 — specOrderYieldsSpecCall ✅

- GIVEN a spec-order export (GDBus style) WHEN evaluated THEN the first input argument
  is `replaces_id` (uint32) → spec call order.

#### UC-EVENTHOOK-16 — attributeOrderInsideATagIsIrrelevant ✅

- GIVEN an `<arg>` tag with swapped attribute order THEN the input argument is
  still found and its type read.

#### UC-EVENTHOOK-17 — missingNotifyMethodFallsBackToSpec ✅

- GIVEN introspection XML without a `Notify` method THEN the detection yields "" →
  the caller falls back to the spec order.

#### UC-EVENTHOOK-18 — otherMethodsAreNotMistakenForNotify ✅

- GIVEN an interface with other methods before `Notify` THEN `Notify`'s own
  input argument is read, not the other method's.

### R-EVENTHOOK-5 — TTS: explicit language per platform, empty = system voice ✅ done

Each platform maps the optional ISO language differently (spd-say `-l`, espeak `-v`,
macOS a voice name resolved by locale, Windows `SelectVoice` by culture); without a
language the system voice applies exactly as before. No matching language anywhere →
system voice (macOS logs a warning).

#### UC-EVENTHOOK-19 — linuxLanguageFlags ✅

- GIVEN Linux WHEN the spd-say/espeak command is built THEN it carries the language as
  the `-l`/`-v` flag; without language no flag.

#### UC-EVENTHOOK-20 — windowsVoiceByCulture ✅

- GIVEN Windows WHEN the script is built THEN `SelectVoice` by culture; without
  language the default voice.

#### UC-EVENTHOOK-21 — macVoiceResolvedByLocale ✅

- GIVEN macOS WHEN the voice is resolved from `say -v '?'` THEN region variants match
  the base language, longer languages sharing the prefix do not, multi-word names are
  kept, descriptions are never mistaken for voices; unknown language → null (caller
  falls back).

#### UC-EVENTHOOK-22 — blankLanguageMeansUnset ✅

- GIVEN an empty language entry THEN it normalizes to unset (roundtrip keeps
  unset; no fabricated default).

## Defaults (bundled)

Three programmatically generated WAV chimes (no licensed assets) in `resources/sounds/` —
44.1 kHz, 16-bit PCM mono; recipe: sine + 0.3× 2nd harmonic, linear fades, 20 ms pause
between tones (the generation script was one-off, `.agents/tmp/` is gitignored):

| File | Pattern | Default event |
|---|---|---|
| `question.wav` | D5→A5 ascending (0.16 s + 0.24 s) | `QUESTION` |
| `done.wav` | C5-E5-G5 arpeggio (0.14/0.14/0.30 s) | `DONE` |
| `error.wav` | Eb4→Bb3 descending (0.20 s + 0.30 s) | `ERROR` |

`ABORT` and `RATE_LIMIT` start **empty** (no default sound). The initializer writes the
default profiles blob to `DefaultScope` with **`active: null` — first run is SILENT**:
the `Default` profile exists but nothing is active until the user picks one. The stored
InstanceScope value is authoritative once present (clean break — no merging, missing
events in stored profiles = empty).

### R-EVENTHOOK-6 — First run is silent: default profile seeded, nothing active ✅ done

The initializer writes the default blob with `active: null` — nothing fires until a
profile is picked. The stored InstanceScope value is authoritative once present
(clean break — no merging, missing events in stored profiles = empty).

#### UC-EVENTHOOK-23 — defaultsCarryBundledSounds ✅

- GIVEN the defaults WHEN checked THEN QUESTION/DONE/ERROR carry the bundled sounds;
  editing them leaves the immutable defaults untouched; the blob roundtrips.

#### UC-EVENTHOOK-24 — addProfileSeedsDefaultsAndStaysSilent ✅

- GIVEN New… WHEN it runs THEN the defaults are seeded and nothing becomes active.

## Profiles (EventProfiles)

A profile = one name + one event → action-list map. The user's scenarios are just
different action lists — "office (quiet)" simply carries no SOUND actions; there is no
per-action mute mechanism to build.

### R-EVENTHOOK-7 — Profiles alphabetical, case-insensitive — one order everywhere ✅ done

**Profiles are ALPHABETICALLY ordered — CASE-INSENSITIVE** (user request 2027-01-01):
the page's combo, the quick switcher's menu and its `next()` cycle, and the serialized
blob all follow that one order — a stored order is irrelevant (`load()` sorts). Names
differing only in case can coexist (the page's duplicate check is case-sensitive); they
sort adjacently, the tie broken by the natural string order — a plain case-insensitive
map would silently drop one of them.

#### UC-EVENTHOOK-25 — alphabeticalOrderRegardlessOfStoredOrder ✅

- GIVEN profiles in any stored order WHEN loaded THEN the names come back
  alphabetically (case-insensitive).

#### UC-EVENTHOOK-26 — caseOnlyDistinctNamesSurviveAsAdjacentTies ✅

- GIVEN "home" and "Home" WHEN loaded THEN both survive as adjacent ties.

### R-EVENTHOOK-8 — NONE is first-class, switching takes effect at the next fire ✅ done

**At most one active profile — and NONE is a first-class state**: `active` is a
nullable name; `null` (NONE) means `fire()` runs NOTHING. First run is silent until a
profile is picked. Switching takes effect at the next event (config is read on every
fire, no cache).

#### UC-EVENTHOOK-27 — unknownActiveMeansNoneNotAFallback ✅

- GIVEN an unknown/missing `active` WHEN loaded THEN it means NONE — never a
  silent fallback to a profile the user did not pick.

### R-EVENTHOOK-9 — The page edits, the quick switcher fires ✅ done

**The preference page never changes what fires** (user rule 2027-01-01): the combo
picks the profile to EDIT — always a real profile, default the first one, selection
NOT persisted; the firing profile is set ONLY by the quick switcher, and OK/Apply
preserves the stored `active`. The one exception: removing the firing profile on the
page drops it to NONE (the quick switcher falls back to "None").

#### UC-EVENTHOOK-28 — comboSelectsFirstProfileRegardlessOfFiring ✅

- GIVEN the page opens WHEN the firing profile is not the first THEN the combo shows
  the first profile (editing target, not firing).

#### UC-EVENTHOOK-29 — pickingSwitchesEditingTargetOnly ✅

- GIVEN the user picks a profile in the combo THEN only the editing target changes —
  the firing profile stays.

#### UC-EVENTHOOK-30 — savingPreservesTheStoredFiringProfile ✅

- GIVEN the page saves (OK/Apply) THEN the stored `active` is preserved.

#### UC-EVENTHOOK-31 — removingFiringProfileOnPageFallsToNone ✅

- GIVEN the firing profile is removed on the page (confirmed) THEN `active` falls to
  NONE; removing another leaves it firing; declining the question keeps the profile.

### R-EVENTHOOK-10 — Profile operations never activate ✅ done

**Operations** (preference page): **New…** (seeded with the bundled defaults),
**Rename…**, **Remove** (asks for confirmation first — the deletion erases the profile's
action lists for good, and the question names the firing-profile consequence),
**Duplicate** (copy of the edited profile — "office as the
template for home"). All operate on the profile the combo SELECTS; New… and Duplicate
select the new profile for editing — none of them activate anything. The last profile
cannot be removed.

#### UC-EVENTHOOK-32 — duplicateCopiesIndependentlyWithoutActivating ✅

- GIVEN Duplicate WHEN it runs THEN the copy is independent and nothing becomes active.

#### UC-EVENTHOOK-33 — renameFollowsTheFiringProfile ✅

- GIVEN the firing profile is renamed THEN `active` follows it and the order re-sorts;
  renaming another leaves it alone.

#### UC-EVENTHOOK-34 — removingTheFiringProfileFallsToNone ✅

- GIVEN the firing profile is removed (model) THEN `active` falls to NONE — no
  sister takes over; removing another leaves it firing.

#### UC-EVENTHOOK-35 — lastProfileCanBeNeverRemoved ✅

- GIVEN the last profile WHEN Remove is attempted THEN it stays; unknown names are
  ignored.

#### UC-EVENTHOOK-36 — setActiveIgnoresUnknownNames ✅

- GIVEN setActive with an unknown name THEN it is ignored; NONE is accepted.

### R-EVENTHOOK-11 — Duration gate: short turnarounds stay silent ✅ done

**Duration gate — short turnarounds stay silent** (user request 2027-01-01): a profile
may carry a minimum turn duration ("play sound only when the task takes longer than N").
A fire whose turn is YOUNGER than the threshold is suppressed COMPLETELY — no sound, no
beep, no notification, including QUESTION (user clarification: a quick question is
visible in the chat anyway; the gate exists so short turnarounds do not answer with
sounds). The turn's age is measured from its start (the claim in `submitAiJob`);
`minDurationMillis` 0 = no gate, and a fire whose duration is unknown never gates.

#### UC-EVENTHOOK-37 — belowMinimumIsSuppressedCompletely ✅

- GIVEN a fire whose turn is younger than the threshold THEN EVERYTHING is suppressed
  — QUESTION included.

#### UC-EVENTHOOK-38 — atMinimumFires ✅

- GIVEN a turn EXACTLY at the threshold WHEN it fires THEN it fires (the boundary is
  inclusive).

#### UC-EVENTHOOK-39 — unknownDurationIsNeverGated ✅

- GIVEN unknown duration (negative) THEN never a gate.

#### UC-EVENTHOOK-40 — timingSettingsRoundtripPerProfile ✅

- GIVEN the three timing keys per profile WHEN roundtrip THEN they survive; written
  only when > 0; garbage/negative read as unset; empty interval = 60-s default.

#### UC-EVENTHOOK-41 — timingFormEditsSelectedProfileOnly ✅

- GIVEN the timing form is edited THEN it mirrors the SELECTED profile and saves per
  profile (office's gate never touches home's).

### R-EVENTHOOK-12 — Repeat until the user is back ✅ done

**Repeat until the user is back** (user request 2027-01-01, option A — ONE toggle per
profile, in the timing form; timer semantics per the user's correction the SAME DAY): a
profile may carry `"repeatUntilActive": true`. Then its **SOUND** actions keep ringing
while the user stays away: the timer starts WHEN THE SOUND STARTS PLAYING; if no Eclipse
input event arrives during the interval, the sound plays again and the timer restarts
(`UserActivityTracker`: mouse move, mouse click, key down, window activation — ECLIPSE-API
ONLY, no native probes, per user decision) — until the first activity since the last
play, the time cap, or job cancel (Eclipse shutdown). The INTERVAL is a per-profile
setting (default 60 s — the old 10 s was a trial value, user agreement 2027-01-01); the
repeat may carry a TIME CAP ("for Y", measured from the FIRST playback) — when set it
REPLACES the attempt cap; without one, an attempt cap of 10 is the "never forever"
guarantee. PROGRAM never repeats (running it twice is dangerous), FOCUS never (repeated
focus theft), NOTIFY/TTS run once. Only ONE repeat runs at a time — a newer fire cancels
the older one. Known limit (accepted): activity in OTHER apps is invisible — a user
working in the browser still counts as away until they touch Eclipse; the cap bounds the
noise. The tracker starts assuming "active" (opening the chat view is itself interaction).

#### UC-EVENTHOOK-42 — repeatsOnlySoundsUntilActivity ✅

- GIVEN Repeat on WHEN the user stays away THEN only the SOUND actions repeat,
  until the first Eclipse activity since the last play arrives.

#### UC-EVENTHOOK-43 — noRepeatWhenUserIsBack ✅

- GIVEN activity during the interval THEN no repeat.

#### UC-EVENTHOOK-44 — noRepeatWithoutToggleOrSounds ✅

- GIVEN without the toggle or without sounds in the list THEN no repeat.

#### UC-EVENTHOOK-45 — attemptCapEndsTheLoop ✅

- GIVEN no time cap WHEN the attempts (10) are exhausted THEN the loop ends — never
  forever.

#### UC-EVENTHOOK-46 — timeCapEndsTheLoop ✅

- GIVEN a time cap THEN the loop ends at it — far beyond the attempt-cap rounds
  (an ignored cap would hit the 10).

#### UC-EVENTHOOK-47 — repeatReplaysTheDeduplicatedList ✅

- GIVEN the dedup list WHEN repeated THEN every round plays the deduplicated sounds.

#### UC-EVENTHOOK-48 — repeatFlagRoundtripsPerProfile ✅

- GIVEN `repeatUntilActive` per profile WHEN roundtrip THEN it survives Rename/Duplicate
  and is absent on new profiles (written only when true).

#### UC-EVENTHOOK-49 — repeatToggleEditsSelectedProfileOnly ✅

- GIVEN the repeat checkbox is edited THEN it mirrors the SELECTED profile and saves
  per profile (office's toggle never touches home's flag).

#### UC-EVENTHOOK-50 — activeSinceQuery ✅

- GIVEN `hasActivitySince` WHEN queried with a strict "since" bound THEN only activity
  after it counts; `recordActivity` stamps the present; the filters install once on
  the real display.

### R-EVENTHOOK-13 — Quick switcher: cycle + menu, saved immediately ✅ done

**Quick switcher** (built, 2026-12-31): a toolbar button LEFT of the Agent Memory
button in the chat view's toolbar (`AIChatView`'s MToolBar). It is a real DROP-DOWN
button like the Console view's "Display Selected Console": the tool item model carries
an `MMenu` whose transient widget slot holds the view's own SWT `Menu` — the e4
renderer then styles the ToolItem `SWT.DROP_DOWN` (arrow) and opens the menu ANCHORED
BELOW THE BUTTON on an arrow click (`AbstractContributionItem.dropdownEvent`), no
command involved. **Clicking the body cycles to the NEXT entry** — NONE is part of the
cycle (NONE → first profile → … → last profile → NONE, `EventProfiles.next`) — routed
through the command `org.sterl.llmpeon.command.switchEventProfile` →
`EventProfileSwitchHandler` → `AIChatView.cycleEventProfile`. Its label IS the active
entry's name ("None" when NONE) and its icon swaps to the OFF variant
(`event-hooks_off.svg`: the colored bolt alone — no branch, no action rings)
while NONE is active. Both are re-read from the store on view creation and on every
switch — AND on every save of the profiles preference: an `IPreferenceChangeListener`
on the `event.profiles` node (equinox fires it when a value changes) so a profile added
on the preference page shows up in the menu right after OK/Apply. (No `@Focus` hook:
e4's PartRenderingEngine.focusGui invokes `@Focus` for contributions only, never for a
part's service object — verified in the 4.42 sources, so a lifecycle method would be
dead code.) The menu body (NONE entry, separator, one radio entry per profile, active
checked) is refilled on the same occasions, deferred via asyncExec so the refill never
touches a menu the renderer still has open. Both the cycle and picking an entry save
IMMEDIATELY — no working copy, there is no page context.

#### UC-EVENTHOOK-51 — nextWalksTheCycle ✅

- GIVEN `next()` WHEN cycled THEN NONE → first profile → … → last profile → NONE;
  with one profile it alternates with NONE.

#### UC-EVENTHOOK-52 — quickSwitcherPathPersists ✅

- GIVEN load→next→setActive→save WHEN reloaded THEN the cycled profile stands — the
  quick-switcher path survives the reload.

#### UC-EVENTHOOK-53 — switcherCommandHandlerWired ✅

- GIVEN fragment.e4xmi WHEN the structure is checked THEN the quick switcher's command
  and handler pair are wired (headless XML check).

#### UC-EVENTHOOK-54 — quickSwitcherUiShowsLabelIconAndMenu ✅ (manuell — user smoke test in progress)

- GIVEN the toolbar button WHEN active THEN label = active entry, icon swaps to the
  OFF variant on NONE, the arrow opens the menu below the button.

## Persistence

One key `event.profiles` (InstanceScope, like `mcp.servers`): JSON blob
`{ "active": "<NAME>|null", "profiles": { "<NAME>": { "<EVENT>": [ { "type": …, "sound": …, "command": …, "title": …, "message": …, "language": … } ], "repeatUntilActive": <true>?, "minDurationMillis": <n>?, "repeatIntervalMillis": <n>?, "repeatDurationMillis": <n>? } } }` —
`active: null` is NONE; `repeatUntilActive` is the optional per-profile repeat flag
(written only when true — absent = false); the three timing keys are millis, each written
only when > 0 — absent = unset (no gate / 60 s default interval / no cap); no key can be
named like them, the event keys are the fixed enum names.
`EventProfiles.load()` reads on every fire (events are rare — no
RAM cache, no bounding question; a fresh instance each time, so instances are never
shared across threads). Corrupt JSON → log + defaults, **never** an exception into the
chat path. Lenient per profile: one corrupt profile is skipped while the others survive;
unknown event keys are filtered; a missing or unknown `active` means NONE — never a
silent fallback to a profile the user did not pick. Action-level leniency: a list entry
WITHOUT a type is rendered as "(invalid)", skipped at runtime, and the edit dialog opens
it with the default type instead of crashing. Clean break: the pre-profiles
`event.actions` key is orphaned and ignored (the feature is unreleased — no migration, no
alias). Profiles are stored as a JSON object, but object order plays no role: `load()`
puts every profile into a case-insensitively ordered `TreeMap`, so whatever order was
saved, the profiles come back ALPHABETICALLY ordered (case-insensitive; case-only
distinct names survive as adjacent ties) — one order, shared by combo, quick-switcher
menu, `next()` cycle and serialization.

### R-EVENTHOOK-14 — One blob, lenient per profile, clean break ✅ done

Reading is lenient (corrupt → defaults, one corrupt profile does not sink the
others, unknown event keys are filtered, missing/unknown `active` = NONE), writing
is atomic under one key. The old `event.actions` key is orphaned (no merge, no
alias).

#### UC-EVENTHOOK-55 — savedProfilesSurviveRoundtrip ✅

- GIVEN saved profiles WHEN roundtrip THEN they come back unchanged.

#### UC-EVENTHOOK-56 — corruptJsonFallsBackToDefaults ✅

- GIVEN corrupt/empty JSON WHEN loaded THEN log + defaults — never an exception into
  the chat path.

#### UC-EVENTHOOK-57 — oneCorruptProfileDoesNotSinkTheOthers ✅

- GIVEN one corrupt profile WHEN loaded THEN it is skipped, the others survive.

#### UC-EVENTHOOK-58 — unknownEventKeysIgnored ✅

- GIVEN unknown event keys WHEN loaded THEN they are filtered, missing events stay
  empty.

#### UC-EVENTHOOK-59 — preferenceKeyIsPinned ✅

- GIVEN the store key WHEN checked THEN it is pinned as the literal `event.profiles`.

## Threading & errors

- `PeonNotifier.fire()` is callable from the UI **and** job threads (only `Job.schedule`).
- Actions run sequentially on a "Peon notification" job; each action in its own
  try/catch → **log and continue** (one broken sound does not stop the list). "Log OR throw" —
  here always log, because a notification failure must never endanger the agent turn.
- `FOCUS` and `BEEP` are the UI-thread paths (`asyncExec` + disposed-check).

### R-EVENTHOOK-15 — Lists run sequentially, log and continue ✅ done

`fire()` is callable from UI and job threads; every action runs in its own try/catch —
one broken action does not silence the list (notification failures never endanger the
agent turn). Evidenced via R-EVENTHOOK-1 (dispatch) and R-EVENTHOOK-3 (blocking player).

## Config UI

Dedicated preference page `Peon event hooks` (category `AI Peon`, like Voice/MCP):
a **profile bar** (combo — the PROFILES ONLY, NONE is a quick-switcher state and not a
page entry — + New…/Rename…/Remove/Duplicate), below it a **timing form** (user request
2027-01-01): "Play sound only when the task takes longer than **[N] [unit]**" (0 = play
immediately) and the **"Repeat sounds until I'm back"** checkbox with
"Repeat every **[N] [unit]** for **[N] [unit]**" — the unit is a seconds/minutes/hours
combo per field (the form shows the largest unit that divides the stored value evenly;
switching re-expresses the value), and the interval/cap fields live or die with the
checkbox — above the table (event · # · action ·
details) of the profile the combo SELECTS FOR EDITING, plus Add…/Edit…/Remove/▲/▼/**Test**.
The combo always shows a real profile (default the first one alphabetically) — the page's selection is
an editing target, NOT the firing profile, and is not persisted; the quick switcher is
the only way to change what fires. Profile changes are part of the page's working copy —
saved on OK/Apply (preserving the stored `active` — except removing the firing profile,
which drops it to NONE), discarded on Cancel, like the action lists. A store failure
on save shows an error dialog and keeps the page open — the working copy survives for a
retry.
The Add/Edit dialog has an **event selection** (prefilled with the selected row's event
resp. Question) — so empty events are reachable too, and when editing, the action can be
moved to another event. The dialog carries its own **Test** button: it auditions the
action being edited (for the dialog's selected event) without closing the dialog.
`Test` on the page fires the selected row's event immediately — the user hears
the configuration before leaving the page. It fires the page's **working copy**
(`fireActions`), not the stored configuration (`fire`) — otherwise the default
configuration would always be tested before saving.

### R-EVENTHOOK-16 — The action dialog carries its own test button and event selection ✅ done

The Add/Edit dialog selects the event (prefilled, empty events reachable, moving to
another event while editing possible) and auditions the action being edited for the
dialog's event with its own **Test** button — without closing the dialog. Page test
and dialog test fire the **working copy** (`fireActions`), never the stored
configuration.

#### UC-EVENTHOOK-60 — testButtonAuditionsCurrentActionAndStaysOpen ✅

- GIVEN the dialog Test button WHEN clicked THEN it auditions the CURRENT dialog state
  and stays open.

#### UC-EVENTHOOK-61 — testButtonFiresTheEditedActionType ✅

- GIVEN the edited action type WHEN the test fires THEN it is the real type (TTS
  carries its language, BEEP roundtrips fieldless) — no placeholder.

#### UC-EVENTHOOK-62 — actionWithoutTypeOpensWithDefault ✅

- GIVEN a config action WITHOUT a type WHEN the dialog opens THEN it shows the default
  panel (SOUND) and yields a configured action instead of crashing.

#### UC-EVENTHOOK-63 — auditionRunsTheGivenListNotTheStoredConfig ✅

- GIVEN the working copy WHEN the test fires THEN THIS list runs — not the stored
  configuration (otherwise the default configuration would always be tested).

## Verification

Automated coverage carries the UC-IDs as test markers (`// UC-EVENTHOOK-…`) — the docs
linter maps doc ↔ test, renaming a test never lets this doc go stale. Manual: user smoke
test in progress (R-EVENTHOOK-1 hooks, R-EVENTHOOK-13 quick-switcher UI). SWT page tests
run on the PDE runtime's display; the removal confirmation is a package-private seam (the
modal dialog would block the test's UI-thread call).

## Not in scope

- MP3/AAC — playback is delegated to the platform's player and only WAV is guaranteed
  across all three (the Windows `SoundPlayer` plays WAV only) — documented limit, own
  files = WAV.
- Per-tab configuration (instance-wide, like all plugin preferences).
- Events on tool activity/streaming (too noisy — deliberately no events).