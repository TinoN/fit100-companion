# Development notes

This page is for people working on the app.
The protocol itself is described in [`fit100-protocol.md`](fit100-protocol.md); what the app offers is summed up in the [README](../README.md).

## Status and feature details

This repository is at its third milestone: **live sync with the watch over Bluetooth**, built and tested without a device.
The first run against a Fit100 M is the next step.

Done in the third milestone:

- **Pairing** through Android's own companion-device picker, filtered to the Fit100 M.
  It needs neither the scan permission nor location access, so the app never asks for the phone's location.
  On Android 12 and newer it asks only for "Nearby devices" (`BLUETOOTH_CONNECT`), and it offers to turn Bluetooth on when needed.
- **Connecting**: GATT connection, service check, bonding, MTU, notifications on the answer characteristic only, then the connect sequence as Decathlon's own app runs it on every connection: device info, main and extended feature tables, firmware version, battery, the phone system (Android), and setting the watch clock with its time zone in hundredths of an hour.
  A watch never set up with a phone (its device info reports it not bound, as on a new or reset watch) gets Decathlon's own one-time bind right after the device info, with that app's exact bytes, before the rest of the sequence; a watch that reports itself bound, as on every later connection, gets no bind and no bind wait.
  A step the watch leaves unanswered is noted and passed over after a short wait.
  The app listens to the watch for the whole connection and acknowledges every watch event (`07 40 01`, as Decathlon's app does) before its next request.
  Last, on every connection, the app reads the watch's language (`02 22`) and, only when it differs from the phone's or the watch does not report it, sets the phone's, with metric units, the phone's clock format and first day of the week, as Decathlon's app does (`03 11`, section 3.6 of the protocol reference); a phone language the watch does not have sets English.
  Nothing else on the watch is changed.
- **Sync every day**, opt-in in Profile and off by default: once a day the same sync runs in the background when the watch is in reach, and a notification reminds the user when no sync worked for two days.
- **Sync now** from Home and Profile, with the live step ("Syncing workouts (5 of 7)…"), a Stop button, the outcome in plain words, the last sync time, battery and firmware.
- **A resilient sync**, only after the connect sequence: announce the wanted types, then fetch, save and close each type in turn: steps, workouts and GPS routes, then the other daily types the watch's feature table lists (sleep, heart rate, blood oxygen), and last stress and pool swims, which are asked once and never again if the watch does not serve them.
  Steps come first because their layout is the best understood; workouts follow because they matter most.
  Each type stands on its own: one that stalls is closed and the sync goes on with the next, a lost link or stalls in a row get a fresh connection, and every type that stalled gets one more attempt at the end.
  Each type is asked for with its one documented code and "today" flag; sleep is asked as `0x07`, the code this watch answers.
  Workouts and routes are fetched again while the watch's answer to the close says it holds more ("has next"), each saved and closed first, so every workout the watch still holds comes in one sync, with its route.
  An answer that holds nothing means the watch has none of that type, and it is not asked again in another way; a type the watch leaves silent is reported as not answered, never as "none recorded".
  The watch card lists each type as synced, sent none, not answered, not synced or not reached.
- **Every earlier day and night**: after the round, on the same connection, each daily type's stored days (steps, heart rate, blood oxygen) and nights (sleep) the watch has not handed over yet, one at a time, whatever their date, while the watch says more are waiting; at most 14 per type and 5 minutes per sync, the rest in the next one.
  The phone is the complete archive and the watch a rolling window: what the watch already handed over is not fetched again, and nothing the phone holds is ever deleted or replaced by less (see section 6.5 of the protocol reference).
  The outcome says what came by count ("2 workouts, 3 days, 2 nights"), "nothing new on the watch", or "more is waiting, sync again", and a sync cut off with the app shows as such at the next start.
- **Sleep**: the sleep tile on Home is always there, and opens the Sleep screen for the day shown: asleep and wake times, the watch's sleep score, average heart rate asleep and wake count, the stages through the night, and the seven nights up to it with their average.
- **Heart rate of the day**: the watch's own resting heart rate, as Decathlon's app shows it, never an estimate of ours, and the day's curve.
- **Pool swims**: a swim the watch hands over becomes a pool-swimming session with its lengths, pool length, strokes, SWOLF and laps; if the watch also hands over a workout for it, the swim's details join that workout.
  Home reaches every day with something to show, a workout or meditation sit included, and moves on to the new day at midnight and with a change of time zone.
- **Kept records read again** when the app starts and after every sync, so every workout the phone holds the bytes of is in the activity list, without asking the watch again.
  A workout, route or pool-swim record kept raw becomes a session as soon as the app version can read it, and a route that arrived in a later sync than its workout joins it.
  A session whose saved copy is gone while its records stayed linked to it comes back from those records, under its own id, whatever time zone the phone is in now.
  A session already on the phone keeps its title and its route; deleting a session deletes its records with it.
- **A sync log** in Profile: every request, answer, timeout and recovery of the last sync, with timestamps and raw bytes, kept on the phone and shareable through Android's share sheet, for reporting back.
  Every workout and route answer, and every answer kept raw, is logged with all its bytes and what became of it.
- **Share raw records** in Profile: every raw watch record kept on the phone, one line each with its type, sequence number and all its bytes, as a text file for decoding.
- **Saving as it arrives**, before the watch is told it may move on: sessions with their raw records, GPS routes joined to their workouts, daily activity, and sleep, heart rate, blood oxygen and stress merged per day.
  A copy of a day, a night or a reading replaces the stored one only when it holds at least as much, so the watch's final copy of a day replaces the snapshot taken during it.
  Every record is kept raw, decoded or not, so a later version can read it without syncing again; so is every answer in which the watch sent no workout or route.
- **Careful decoding**: a training answer is decoded by its head layout (112 or 118 bytes), checked for plausibility (date, duration, heart rate) and otherwise kept raw.
  Undocumented bytes that carry data are named on the session as decode gaps, and the raw record stays linked to it.
  A synthetic outdoor run and its route, in the layouts observed on a Fit100 M, decode completely, with no gap; their bytes are test fixtures (`SyntheticRun`).
- **Real data replaces sample data**: pairing a watch turns sample data off; the "Show sample data" switch in Profile stays as a clear way to explore.
  While sample data is on and the phone holds workouts from the watch, the sample banner says how many it hides and offers "Show my data".
- **Protocol corrections** from our protocol specification: the frame length field, the CRC variant, how frames are cut into Bluetooth packets, and the GPS coordinate encoding.

Done in the second milestone:

- App shell with three tabs: Home, Activities and Profile (Jetpack Compose, Material 3, our own theme in light and dark).
- **Dashboard**: daily-goal rings and bars for steps, calories, distance, active time and sleep, a week of steps, recent activities, and cards for heart rate, sleep, stress and SpO2. Everything is computed on the phone.
- **Activity list** with sport filter chips, a date-range filter, period totals, and cards with the sport's image and three key values.
- **Session analysis**: the GPS map (or the sport's image indoors), three key values, all further values, heart-rate, pace, cadence and speed curves where tapping or dragging marks the spot on the map, the km splits (tap one to see it on the map), the heart-rate zones and the training effect.
- **Map** drawn with MapLibre (open source); OpenStreetMap tiles only after the user turns them on. Never Google Maps.
- **Activity images**: our own pictograms for all 17 Fit100 M sports, drawn in code, plus a placeholder and a fallback.
- **Share and export** from the analysis through the Android share sheet: FIT, TCX, GPX with heart rate, and the JSON archive.
- **Sample data**: invented sessions for every sport and six weeks of daily data, generated in memory, clearly labelled on every screen, never stored and never mixed with synced data.

Done in the first milestone:

- Android app scaffold (Kotlin, Jetpack Compose, Material 3, our own visual design).
- Clean-room domain model for a training session: summary, all time series, km and mile splits, interval phases, heart-rate zone times, and the GPS track.
- Common timeline that lays heart rate, pace, cadence and speed (5 s) and GPS points (track interval) onto one time axis.
- Local storage with Room: parsed sessions, the raw watch records behind them (deduplicated), and daily activity.
- Parser for the watch's V3-framed training and GPS records, including frame decoding, CRC check and multi-frame reassembly.
- Export engine for FIT, TCX, GPX and the JSON archive.

Done since, without the watch:

- **GPX import** from Activities: each recorded track in a chosen file becomes a session in the same list, with its map and curves.
  It reads GPX 1.1 and 1.0 tolerantly; heart rate and cadence come from the Garmin TrackPointExtension (`gpxtpx:hr`, `gpxtpx:cad`) where the file has them.
  Distance follows the route within each segment, duration runs from the first to the last timed point, and pace and speed are measured every 5 s over a short window; each point keeps its own time and elevation.
  What a file does not carry stays empty, never estimated: a Decathlon export has no heart rate or cadence, and no GPX file holds calories, steps, km splits, or the limits heart-rate zones need.
  The sport comes from the track's type or name ("Laufen im Freien" is a run), and the session says "Imported from a GPX file" with the program that wrote it.
  Exports of an imported session keep its point times and elevation.
- **Calendar**: the calendar button on Home opens a month of training history.
  Each day shows a dot per workout in its sport's colour and a ring for the share of daily goals it reached; days without daily data from the watch get no ring, since nothing is known about them.
  Tapping a day shows its goals and workouts, and a workout opens its analysis; the arrows browse earlier months, and "Today" comes back.
  It only reads what is on the phone and sends nothing to the watch.
- **Editable daily goals**: "Edit" on the Home goals card (also in Profile and on a calendar day) sets the targets for steps, calories, distance, active time and sleep.
  Each goal has a field and minus and plus buttons, accepts only a sensible range (for example 1,000 to 50,000 steps), and is saved as soon as it is valid; "Reset to defaults" brings back 8,000 steps, 400 kcal, 5 km, 45 min and 8 h.
  The goals are kept in the app's own settings on the phone, applied to the rings, bars, week strip and calendar, and never written to the watch.
- **VO2max trend** at the end of Home: the latest estimate, its change since the first, and a small line chart with one point per workout the watch gave an estimate with.
  Workouts without an estimate (the watch sends 0, and imported files carry none) are left out, and no value is ever estimated or filled in between.
  Sessions carry the estimate in their own database column (added in database version 3), copied once from each stored session when the app updates.
- **TCX and FIT import** alongside GPX, with what these richer formats carry: heart rate, cadence, the device's own distance and speed, calories, and the device's laps.
  TCX (Garmin Training Center XML v2) is read with its track points, laps and the Garmin extensions (`TPX` speed and run cadence, `LX` lap cadence).
  FIT is read by the app's own decoder of the binary format (definitions, compressed timestamps, chained files, checksum) and its common activity messages: `file_id`, `session`, `lap`, `record` and `activity`; each session of a multisport file becomes its own session.
  What the file states for the whole activity or its laps comes first (timer time, distance, calories, heart rate, cadence, top speed); only what it does not state is derived from the samples, as for GPX.
  A file's laps (at least two) show as the analysis's lap table and go into every export; the session says which format it came from and the device or program that wrote it.
  FIT messages beyond those five (events, device information, HRV, power, running dynamics, swimming lengths, developer data) are passed over, so what only they carry stays empty.
- **Importing many files at once**: "Import" offers "Choose files" (several can be picked together) or "Choose a folder", whose GPX, TCX and FIT files, also in folders inside it and also gzip-compressed (`.fit.gz`) as bulk exports hold them, are imported one after another off the main thread, with progress.
  Each file's format is told by its content, not its name; afterwards the import says how many activities it brought, how many were already there, and which files it could not use and why.
- **Importing is idempotent across all three formats**: an imported session's id is `import-` plus the UTC second of its first timed sample, so the same file, the same run from another export or format, or the same run twice in one batch, is found already there and left as it is.
  Runs imported from GPX before kept the older `gpx-` id; the database migration to version 4 renames them, so they are found too.
  Version 4 also brings a database from either earlier preview build that called itself version 3 (one with the VO2max column, one with the renamed ids) to the same final tables, so installing over either keeps every session.
- **Renaming and deleting** an activity: a long press in the list, or the menu on the session screen.
  A new name replaces the default one, the sport's name ("Outdoor run") everywhere, exports included, and a later sync of the same workout keeps it; an empty name brings the default back.
  Deleting asks first, then removes the session with the raw watch records behind it, so reading the kept records again never brings it back; the watch hands each workout over only once, so the dialog says it cannot be synced again.
  Sample sessions cannot be renamed or deleted.
- **Browsing the dashboard by day**: arrows around "Today" at the top of Home move the whole dashboard a day back, as far as the phone holds daily activity or health, and forward again up to today, never into days ahead.
  The goal rings and bars, heart rate, sleep, stress and blood oxygen follow the day shown, each health card with the week up to that day; recent activities and the VO2max trend stay as they are.
  The day is called Today, Yesterday or by its weekday over its date, and tapping its name on an earlier day comes back to today.
  "Steps this week" marks the day shown, and tapping a day there shows it; its weeks are counted back from today, so the strip stays in place within a week and turns over as a whole, titled with its dates.
  Home still opens on today, and moving between days only reads what is on the phone.
- **Syncing in the background**: a sync carries on when the user leaves the app.
  It runs under a foreground service of the connected-device type, with a quiet notification ("Syncing with your watch…") that shows the same step as the app and a Stop action that is the app's own Stop.
  While the sync runs, the service keeps the processor awake, so the sync's pauses and timeouts keep their length with the screen off.
  When the sync ends, the notification goes away; if the user was not in the app, a note says how the sync went.
  On Android 13 and newer the app asks once, at the first sync, whether it may show notifications; the sync runs whatever the answer.
  The service never talks to the watch: the sync, its requests, pacing and Stop are the same code as in the app, and a test checks that a sync under the service writes exactly the same bytes as one without it.
- **Live heart rate**: "Live heart rate" in Profile (and on Home, next to the health cards) shows the watch's heart rate as it measures it, in large figures with a line of the last two minutes.
  It reads the standard Bluetooth Heart Rate Service (0x180D, Heart Rate Measurement 0x2A37), which the Fit100 M offers while its heart rate broadcast ("Herzfrequenzübertragung") is on, about once a second.
  This is a public Bluetooth profile, entirely apart from the watch's own sync protocol: the screen opens a connection of its own when it is shown and closes it when it is left, never connects while a sync runs, and gives the watch back at once when a sync starts.
  It switches the measurement's notifications on, and off again before it disconnects; it writes nothing else to the watch.
  When no reading arrives for 8 s, the screen says to turn on "Herzfrequenzübertragung" on the watch; a watch out of reach or a lost link is tried three times, then "Try again" is offered.
  "Start recording" keeps every reading with its time, written to the phone as it goes, until "Stop and save" or leaving the screen; the recording then shows its duration and its average, lowest and highest heart rate.
  Recordings are listed under the live heart rate, and each opens with its curve, gaps left open, and can be deleted.
  A recording the app could not finish, for example because it was closed, is finished from the readings it kept the next time the screen opens.
  The display stays on while the screen is shown, and turning the phone keeps the connection and the recording.
  They are stored in two new tables (database version 5) and never leave the phone.
- **Export all data** in Profile: one ZIP for other apps, of every day anything is on the phone or the days the user picks.
  It holds a FIT file per training (from the watch or imported, every stream FIT carries), the meditation sits as CSV, and a `README.txt` that says when and by which app version it was made, what it holds, and what each table column means.
  Daily data is left out unless the user ticks "Include daily data": then steps (per day and per interval), heart rate, blood oxygen, sleep and stress come along as CSV tables under `tagesdaten/`, one row per day that has the value.
  Next to the button, a count says how many trainings, sits and days of daily data the ZIP holds, and how many files; it follows the days and the daily-data choice as they change.
  The ZIP is saved where the user picks through Android's file picker, or handed to the share sheet; it is written as it is made, so its size does not matter.
- **Full backup (re-importable)** in Profile: everything the app keeps, without loss, in one ZIP of JSON: each training as the same JSON archive the single-session export writes, with the watch's raw bytes, the raw records that belong to no session, daily activity and health, each live heart-rate recording, and each meditation sit with its heart rate.
  "Restore" in Profile, or "Import" in Activities, reads it back on this phone or another one: whatever is missing is added, and whatever is on the phone stays as it is, the user's renames included, so restoring twice changes nothing.
  The same import also reads a single session's JSON archive.
- **Meditation timer**, the Meditate tab: a settable main sit (Vipassana, from 1 minute to 4 hours), and Metta after it when the user turns it on (off by default, 10 minutes, settable); the last setup is remembered.
  After Start, a settle moment (8 s by default, settable up to a minute) leads to the start gong; without Metta the end gong closes the sit, with Metta a gong in between ends Vipassana and begins Metta.
  The gong is a bell of 3.5 s in one of two tones, Bright or an octave lower (Deep), chosen on the same screen, where a tap sounds it (see `ASSET-LICENSES.md`); it is played softly at the phone's alarm volume so it sounds also when the phone is silent.
  Every gong is due at a fixed moment after Start on a clock that runs while the phone sleeps; a foreground service with a quiet countdown notification and an "End sit" action keeps the processor awake, so the gongs sound on time with the screen off or the app left.
  While the sit runs, the screen stays on and calm, without the tabs, and Do Not Disturb is on once the user has given the app access to it; afterwards the phone is as it was.
  With "Record heart rate" (off on a new phone) and the watch's heart rate broadcast on, the sit records the live heart rate from the start gong to the end over its own connection, as the live heart rate screen does, never while a sync runs; without the watch the timer runs as usual.
  Each sit is kept with its start, its end, and how long Vipassana and Metta ran, also when ended early (a sit ended within its first minute is not kept); it is listed among the activities and in the calendar, which counts sits apart from workouts, and opens with its split and its heart-rate curve.
  The tab sums up this week, all sits, and the streak of days in a row.
  Sits are stored in two new tables (database version 6) and never leave the phone, except in an export or backup the user makes.
- **Visual polish**: one empty state for every screen with nothing to show yet, the list's title and import button at once while it loads, a spinner only when loading takes a moment, the session's name in the top bar once it scrolls away, rows that scroll out to the screen edge, a readable label on the selected tab, and nearly flat curves drawn in a sensible range.

Next:

- A first careful sync against a Fit100 M, to confirm the provisional details below.
- Fetching earlier days (the watch hands out the current day, and last night for sleep).
- An on-watch check of a sync that runs while the app is in the background.
- An on-watch check of the live heart rate and its recordings.
- A check of the meditation timer's gongs with the screen off, and of the heart rate recorded during a sit.
- Possible later: switching the watch's heart rate broadcast on from the app, and recording while the app is in the background.
- A way to fetch history from Decathlon's account without exporting each run.

Nothing so far needs a watch: everything is tested offline against scripted watches.

## Careful with the watch

The Fit100 M firmware can hang when framed requests arrive in quick succession.
A charger reboot recovers it, but the app must never cause this.
So the app:

- connects only when the user taps "Sync now", and always disconnects afterwards;
- keeps a sync going unchanged when the user leaves the app: the foreground service that holds it up never writes to the watch itself;
- reads the live heart rate only over the standard Heart Rate Service, on a connection of its own that is never open while a sync runs;
- sends exactly one request at a time, framed or short, and rejects rather than queues a second one;
- waits for every answer and every Bluetooth write under a timeout, and keeps a quiet pause of 0.75 s between requests (1.5 s before each fetch);
- never writes while the watch is still sending, and cuts every request into pieces of at most 244 bytes, whatever the link allows;
- asks each type once per sync with its one documented code and flag, and can express nothing else: no other type code, no request variant, no framed function-table query, no framed feature, no setting beyond the clock and the language with Decathlon's units;
- acknowledges every watch event before its next request, listening for the whole connection;
- never resends a request within an exchange: a timeout, corrupt answer, lost link or Stop latches the connection's session;
- after a type stalls, sends only one closing request for it, so the watch is not left waiting, then sends nothing for 4 s;
- opens at most 3 fresh connections per sync to recover, each after a 3 s pause and the full connect sequence, and gives a stalled type at most one more attempt, after every other type had its turn;
- stops at once when the user taps Stop, with at most one closing request for the type being fetched;
- gives each fetch at most 60 s, however busy the watch keeps the link.

These rules are how the code is built, not conventions: every write goes through one gate in `WatchSession`, which can only take the documented requests and admits a fetch only when the sync's `SyncLedger` does, and the pacing values are fixed in `Pacing`.
Offline tests replay synthetic rounds, in the layouts observed on a Fit100 M, and check every byte on the wire against each rule; see `docs/fit100-protocol.md` for the reference they implement.

## Provisional protocol details

The protocol code is written from our own protocol specification.
A few details can only be confirmed with a recording from a watch, and each one lives in exactly one place so it is easy to correct:

| Detail | Assumption | Where |
| --- | --- | --- |
| Frame CRC | CRC-16/CCITT-FALSE sent; the Genibus variant also accepted | `V3Frame` |
| Training type code | 0x04, the only code requested (the Fit100 M answers it with a 112-byte head, confirmed on a Fit100 M: summary, then heart rate and pace every 5 s); answers as 0x0D or 0x0E would be decoded by their head layout, a 0x15 record kept raw | `IdoCommands`, `ActivityRecordParser` |
| Today flag for workouts and GPS | 0, the flag the watch's workout and track answers carry | `IdoCommands` |
| Sync order and plan | steps, workouts, GPS, then sleep, heart rate and SpO2 as the feature table lists them, then stress and pool swims as trial types | `IdoCommands` |
| Daily record layouts | steps, heart rate, sleep, SpO2 and stress as Decathlon's app reads them, confirmed on a Fit100 M; heart-rate marks never seen filled | `DailyRecordParser` |
| Pool swims | Decathlon's app's layout of both versions; only an empty answer seen from the watch | `SwimRecordParser` |
| Weekday in the clock | Monday = 0, as both IDO SDKs send it (Decathlon's app sends Sunday = 0) | `ConnectCommand.SetTime` |
| Multi-answer types | further answers collected until 3 s of quiet; while the "more data" flag is set, the type is fetched again, at most 8 times per sync | `WatchSession`, `SyncLedger`, `WatchSync` |
| Announcement answer | payload bytes 0..3 read as the size of the data the watch holds; reported with the sync and noted in the log, never used to skip a fetch | `StoredDataSize` |
| Multi-frame records | continuation content placed at its data start offset | `SyncRecordAssembler` |
| Speed unit | hundredths of km/h | `WatchUnits` |
| Training effect | tenths | `WatchUnits` |
| GPS coordinates | degrees and minutes (DDDMM) plus ten-thousandths of a minute, top bit for north/east, offsets from the latest absolute point; confirmed on a Fit100 M: one absolute point, then 289 offsets drawing a closed loop of 810 m for the workout's 812 m; west of Greenwich and south of the equator, and zero offsets, read as Decathlon's app reads them, never seen on a track | `GpsRecordParser` |
| End timestamp | seconds since 1970 on the watch's wall clock (confirmed on a Fit100 M); read as UTC only when that alone fits start plus duration | `ActivityRecordParser` |
| Sport codes | the 17 IDO codes Decathlon's app sends the watch as its sport list (18 = yoga and 48 = outdoor running confirmed on a Fit100 M); the raw code is always kept, a session saved as unknown gains its sport when a later version maps the code, and an unknown sport reads "Workout" and shows every curve the watch recorded | `IdoSportCatalog`, `SportProfiles` |

The model always stores the watch's raw values, so a correction never requires syncing again.

## Project layout

| Module | Contents | Platform |
| --- | --- | --- |
| `core:model` | Domain model, units, timeline, laps | Kotlin/JVM |
| `core:protocol` | Frames, parsers, the protocol client, the GATT connector, handshake and sync round | Kotlin/JVM |
| `core:export` | FIT, TCX, GPX and JSON archive export | Kotlin/JVM |
| `core:importer` | GPX, TCX and FIT import: tolerant parsers, a FIT decoder, and one set of rules for the session derived from any of them | Kotlin/JVM |
| `core:insights` | Everything the screens compute: splits, zones, curves, filters, totals, dashboard, formatting | Kotlin/JVM |
| `core:heartrate` | Live heart rate over the standard Bluetooth Heart Rate Profile: the measurement decoder, the live connection's rules, recording | Kotlin/JVM |
| `core:sample` | Invented sample data for exploring the app without a watch | Kotlin/JVM |
| `core:data` | Room database and repositories | Android library |
| `app` | The Android app, including the Bluetooth transport, the live heart-rate connection, pairing and the sync manager | Android app |

The core modules are plain Kotlin, so they build and test quickly without Android.
