# Fit100 M protocol reference

The single source of truth for how this app talks to the Decathlon Fit100 M over Bluetooth LE, what the watch sends back, and what must never be done to it.
It consolidates our own observations of a Fit100 M over Bluetooth, our on-device test notes, and the current `core/protocol` code.
The connect and sync layer is rebuilt on this document; when code and document disagree, find out which is right and fix the other.

- Watch: Fit100 M, regulatory model code GTS1.
- Example bytes: every example record in this document is synthetic, with invented values in the layouts observed on a Fit100 M; none of it is anyone's data.
- Code state: the connect and sync layer is rebuilt on this document (section 11).

## How to read this document

### Confidence labels

Every fact carries one of these labels.

| Label | Meaning |
| --- | --- |
| **Confirmed** | Observed in traffic or records of a Fit100 M. |
| **Derived** | From our static analysis of the official app, consistent with our observations, but not exercised on this watch. |
| **Provisional** | Implemented in our code from our written spec, never seen in data from a watch. |
| **Unknown** | Not known; listed so nobody guesses. |

### Conventions

- Bytes are hex; multi-byte values are little-endian unless stated otherwise.
- `p` offsets count from the start of a frame's payload.
- `r` offsets are **record coordinates**: a V3 frame without its leading `0x33` marker and without its 2-byte CRC.
  The magic `DA AD DA AD` sits at `r0`, the frame id at `r7`, the payload from `r11`, so `r = p + 11`.
  The raw-records export, the sync log's `record bytes` lines and every parser use these coordinates.
- `h` offsets count from the start of a record's head block (`h0` is `r25`).

### Clean room and privacy

Everything here is written in our own words from our own analysis and observations.
No vendor code, no vendor schema file and no Gadgetbridge (GPL) source is reproduced; the rebuild must keep it that way.
All example bytes are synthetic records in the layouts observed on a Fit100 M, not anyone's data: record sizes, item counts and field positions are what the watch sends, the values are invented, and the dates are in 2015.
The absolute GPS position in the track example is a placeholder at 47 N, 9 E.
See [Sources](#13-sources).

## Contents

1. [Freeze safety: hard rules](#1-freeze-safety-hard-rules)
2. [BLE layer](#2-ble-layer)
3. [Short packets and the connect sequence](#3-short-packets-and-the-connect-sequence)
4. [Feature tables](#4-feature-tables)
5. [Framed V3 protocol](#5-framed-v3-protocol)
6. [The sync round](#6-the-sync-round)
7. [Record layouts with example bytes](#7-record-layouts-with-example-bytes)
8. [Empty answers, silence, and the data-held indicator](#8-empty-answers-silence-and-the-data-held-indicator)
9. [What the watch does not provide](#9-what-the-watch-does-not-provide)
10. [A workout is handed over only once](#10-a-workout-is-handed-over-only-once)
11. [Code map and where the code differs](#11-code-map-and-where-the-code-differs)
12. [Open questions](#12-open-questions)
13. [Sources](#13-sources)

## 1. Freeze safety: hard rules

The Fit100 M firmware can hang.
When it does, the BLE link drops for good, the screen goes black, and the watch stops reacting to buttons, touch and rotation.
A reboot on the charger recovers it completely, with normal brightness: it is a soft firmware hang, not damage and not a stored setting.
BLE commands cannot change the signed firmware, so they cannot brick the watch, but every hang is a broken experience for the user and must never be caused by this app.

### 1.1 What froze the watch

| When | What was sent | Outcome | Confidence |
| --- | --- | --- | --- |
| Gadgetbridge test build 3 | Framed traffic regardless of the watch's framed bit: the framed function-table query (frame `0x001A`) at every connect, the framed health sync, and after the first framed answer every framed feature (alarms, app list, music, cycle data, weather). Also every setting written back to back at connect, plus each change with its read-back, as writes without response. | After a working sync (106 steps read correctly) the link dropped, could not be restored, and the screen went black. Build 1, which sent no framed requests apart from notifications, was stable on the same watch. | **Confirmed** (incident), leading cause **Derived**, exact trigger **Unknown** |
| This app's earlier "Get all workouts" | A spray of request variants in one session: training as `0x04` flag 0, `0x04` flag 1, `0x0D`, `0x0E` and `0x15`, then GPS as `0x05` flag 0 and flag 1, each followed by a close, two of them blind closes after 15 s of silence. | It was reported to freeze the watch. It ran at least twice back to back, and the log of the second run shows its shape: 15 framed writes in 70 s, two codes the watch never answers (`0x0D`, `0x15`), and closes for exchanges the watch never opened. | **Confirmed** (report), exact trigger **Unknown** |

The common thread is many framed requests the watch did not ask for or does not use, in quick succession, combined with bursts of writes.
No BLE trace of either hang exists, so no single frame can be named as the trigger; the rules below remove every candidate.

### 1.2 What is known to be safe

The gentle framed sync round described in [section 6](#6-the-sync-round) ran on this watch again and again (**Confirmed**: records from many syncs), and the only hang reported in that period followed the "Get all workouts" spray.
It synced steps, a training record, a GPS track, heart rate and SpO2.
So the freeze lesson is not "never send frames": the watch accepts framed V3 sync even though its feature table says it does not speak frames.
The lesson is: only the gentle round, one request at a time, nothing speculative.

Decathlon's own app syncs this firmware much faster, in the same shape (**Confirmed**, Hub 1.25.0, from a Bluetooth bug report of one of its syncs).
It fetched eight types, today and the stored records, with 22 framed requests in 3.5 s, strictly one in flight, each sent 70 to 160 ms after the answer before it.
Its code ends an answer as soon as the frame holds the bytes its length field declares (`FRAME_LENGTH`), drops anything beyond, waits at most 4 s, and has no settle time between requests.
It closes only a record that held data: an empty answer ends that type without a close.
The watch accepted a watch-face install a minute later.

What this means for the freeze rules (**Derived**):

- The two hangs on the sync path were not plain read-only retrieval in the documented shape.
  The first hang followed framed features outside the sync and configuration writes back to back ([section 1.1](#11-what-froze-the-watch)); the "Get all workouts" spray sent unknown codes, flag cycling and closes for exchanges never opened, at 15 framed writes in 70 s, about 30 times slower per record than Hub's sync.
- Three further hangs were on the watch-face path, and slowness caused them: pieces dribbled out every 750 ms under the sync's pacing hung the watch, and Hub's fast flow fixed it.
- So the request shape is what keeps the sync safe (rules 2, 3, 5, 7, 8, 10, 12), and it stays.
  The timer values of rules 3 and 4 do not protect read-only retrieval, so they were brought towards Hub's, each change checked on the watch first.
  Pipelined or parallel requests stay forbidden: Hub does not use them, and nothing shows they are safe.

How the app ends a fetch answer (rule 4) rests on two on-device checks (**Confirmed**, the app's sync logs):

- A build that still waited the full 3 s logged, for every fetch, when the record reached the size its header declares: all 13 fetches of the sync were complete by length 35 to 376 ms after the fetch, and not one frame arrived in the 3 s after that.
- A build that ends the answer at that point: all 13 fetches ended complete by length 100 to 120 ms after the fetch, none fell back to the 3 s of quiet, no frame came late, and 75 records synced, a fresh workout among them; the whole sync took about 40 s instead of about 85 s.

The pause of rule 3 is 300 ms, a design decision, and the quiet before a fetch is that same pause: about twice Hub's slowest gap between requests.

### 1.3 The rules

These are hard requirements for the rebuild.
Each one is enforced in code and covered by a test, and none may be relaxed without a new on-device result that justifies it.

1. **Connect only when the user asks.**
   Connect on "Sync now" (or an equivalent explicit action), and always disconnect when the round ends.
   No background polling, no auto-reconnect loops.
   The one standing permission is the user's opt-in "Sync every day" (off by default): once a day it starts the very same sync as "Sync now", never while a sync runs, with the same limits; it changes who starts the sync, not what goes over the air.
   The GPS assist update ([section 3.5](#35-gps-assist-data-the-file-transfer-d1)) connects on the user's "Update now"; a due update also follows a complete sync on a connection of its own, at most once a day.
2. **Only the trialled framed traffic.**
   The Fit100 M lists the V3 sync in its feature tables ([section 4](#4-feature-tables)), but a framed feature is safe here only once it was trialled on this watch.
   The only framed traffic allowed is the sync round of [section 6](#6-the-sync-round): announce, fetch, close.
   Never send the framed function-table query (`0x001A`) or any other framed feature (alarms, watch faces, contacts, weather, music, sport order, training plans).
   A new framed feature needs its own on-device trial first: one single, bounded, abortable request, not a burst.
   Never store a framed answer as a reason to turn framed features on later.
3. **Exactly one request in flight.**
   Framed or short, a second request is rejected, never queued behind the first.
   The next request goes out only after the previous answer is complete (or its timeout expired), after a quiet pause of at least 300 ms (it was 750 ms before, [section 1.2](#12-what-is-known-to-be-safe)).
4. **Wait for the whole answer, then settle.**
   A fetch answer is complete when its record holds exactly the bytes its own header declares (25 + head size + detail size, [section 6.4](#64-the-sync-answer-header)), Hub's `FRAME_LENGTH` rule applied to the record, so a record over several frames ends only with its last one.
   An answer that never gets there (no readable header, a record shorter or longer than declared, a second record, a corrupt piece) is complete only after 3 s with no further frame.
   A frame that still arrives after an answer complete by length is logged and not collected, and nothing is written until the watch has been quiet for 3 s and the pause.
   Before a fetch, leave the same pause after the exchange before it as before any other request (it was 1.5 s before; Hub leaves no more).
   After a type stalls, write one close for it, then send nothing for 4 s.
5. **Never write into the watch's stream.**
   No acknowledgement, close or request may land between the pieces of an answer the watch is still sending, or between the pieces of our own request.
   A corrupt piece does not end an exchange early: keep listening until the watch is quiet, then report it.
6. **Every exchange is abortable and bounded.**
   Every write and every answer is awaited under a timeout.
   Stop aborts the running exchange at once and sends at most one closing write for the record being fetched.
   One fetch gets at most 60 s, however busy the watch keeps the link.
7. **Never resend within an exchange.**
   A timeout, corrupt answer, lost link or abort latches the client; nothing more is sent until the sync logic deliberately resets it.
   There are no automatic retries inside an exchange.
8. **Never spray request variants.**
   Ask each type once per round, with the one code and today flag known to work ([section 6.3](#63-type-codes-and-today-flags)).
   Workouts and tracks are asked again only while the answer to their close says "has next" 1, at most 8 more times in the round: that is their queue, not a variant.
   When the 8 are used up while the close answer still says "has next" 1, the history phase goes on with the rest of that queue, by its rules (at most 14 more per type and sync).
   Never probe unknown type codes (`0x0D`, `0x0E`, `0x15`, `0x09` or anything else) and never cycle through flags or codes hoping for data.
   A type the watch says is empty is empty; asking again differently does not bring back a workout ([section 10](#10-a-workout-is-handed-over-only-once)).
   The one documented exception is the history phase of [section 6.5](#65-the-history-phase-stored-days-and-nights): after a round that finished on its first connection, on that connection, each daily type the round announced is asked with today flag 0 for its stored days or nights, a further one only while the answer to the close before it said "has next" 1, at most 14 per type and sync; workouts and tracks join it only to go on with a queue the round left at "has next" 1.
   The trial types, stress (`0x02`) and pool swims (`0x06`), are asked the same way as the known types, but last in the round, with no second attempt in a sync, and a watch that leaves one unanswered or stalls on it is never asked it again (rule 2: one bounded attempt).
   The app notes a trial type as not served right before its first fetch, and only an answer clears that, so a sync cut off on it never asks it again either.
9. **Recover gently, and within limits.**
   A lost link, or two stalls in a row, may be met with a fresh connection: close, wait 3 s, run the full connect sequence, announce again.
   At most 3 fresh connections per sync, and a type that stalled gets at most one more attempt after every other type had its turn.
   When the link drops, drop everything with it: queued and in-flight requests and the half-collected frame.
10. **Never write configuration aggressively.**
    The connect sequence writes only the host system (`03 23`), the clock (`03 01`) and, when the watch shows another language than the phone, the language with the units as Decathlon's app sets them (`03 11`, [section 3.6](#36-language-and-units-03-11)); nothing else is written unless the user changed a setting.
    The language is read back from the watch (`02 22`) on every connection, by design: the watch, never anything the app remembers, says whether it needs setting.
    A setting is written one at a time, only after the previous write was acknowledged, starting from the watch's own current values read back first, changing only the fields the user changed.
    Repeated changes of one setting (a slider) are coalesced so only the last value goes out, followed by its read-back.
11. **Keep the screen from blanking.**
    Never write a brightness level or a night-dimming level below 20, the watch's lowest stop.
    The floor also applies to stored values and to values taken over from the watch's read-back (a reported night level of 0 is written back as 20).
    Brightness is the short `03 32` write with ten fields; read them first with `02 B0` and write them back unchanged except for the user's change.
    The current app never writes brightness.
12. **Acknowledge every watch event.**
    Answer each `07 40` event with `07 40 01` ([section 3.4](#34-watch-events-07-40-and-their-acknowledgement)) after the current answer is complete and before the next request.
13. **Keep writes small.**
    No phone write of the sync so far exceeded 114 bytes, and the watch never sent a notification larger than 244 bytes.
    Cut every framed request into pieces of at most 244 bytes, even when the link would allow more, until a larger write is proven safe.
    The GPS assist transfer's pieces are short packets of at most 244 bytes too (`D1 02 00` and up to 241 file bytes); they are the largest writes the app sends.
14. **Log everything the user might need to share.**
    Every request, answer, silence, stall and recovery goes into the shareable sync log, with every byte of training and GPS answers, so a problem can be diagnosed without another sync.

### 1.4 Current timing values

These are the values of the rebuilt layer, fixed in `sync/Pacing.kt` unless an on-device result says otherwise.

| Value | Current | Where |
| --- | --- | --- |
| Quiet pause between exchanges of the sync | 300 ms (was 750 ms) | `Pacing.PAUSE` |
| Quiet time before each fetch (pause included) | the pause, 300 ms (was 1.5 s) | `Pacing.QUIET_BEFORE_FETCH` |
| Quiet pause before each command of the GPS assist push (its pieces are not paced) | 150 ms (was 750 ms, before every write) | `Pacing.ASSIST_PAUSE` |
| First frame of a fetch answer | 15 s | `Pacing.FETCH_FIRST_FRAME` |
| First frame of any other framed answer | 10 s | `Pacing.FRAMED_FIRST_FRAME` |
| End of a fetch answer | when its record holds the bytes its header declares | `DeclaredRecordSize` |
| Quiet time that completes any other fetch answer, and after a frame that came late | 3 s | `Pacing.ANSWER_QUIET` |
| Answer to a short connect command | 3 s | `Pacing.SHORT_ANSWER` |
| One BLE write accepted by the stack | 5 s | `Pacing.WRITE` |
| Settle after a stalled type | 4 s | `Pacing.SETTLE_AFTER_STALL` |
| Budget for one fetch | 60 s | `Pacing.TYPE_BUDGET` |
| Fresh connections per sync | 3, each after a 3 s pause | `Pacing.MAX_RECONNECTS`, `Pacing.RECONNECT_PAUSE` |
| Stalls in a row before a fresh connection | 2 | `Pacing.STALLS_BEFORE_RECONNECT` |
| Further fetches of workouts, and of tracks, while the close answer says "has next" 1 | at most 8 each per sync | `Pacing.MAX_FOLLOW_UPS` |
| Stored days or nights per daily type, and further workouts or tracks, per sync (history phase) | at most 14 | `Pacing.MAX_STORED_RECORDS` |
| History phase | no fetch starts later than 5 min after it began | `Pacing.HISTORY_BUDGET` |
| Connect, discover, pair, other GATT steps | 20 s, 15 s, 60 s, 10 s | `ConnectTimeouts` |
| GPS assist transfer: answer to its start; to a connection mode or PRN request; notice after a batch; answer to its end; watch event after that | 10 s; 4 s; 5 s; 10 s; 3 s | `Pacing.ASSIST_START_ANSWER`, `ASSIST_ANSWER`, `ASSIST_NOTICE`, `ASSIST_END_ANSWER`, `ASSIST_EVENT` |
| GPS assist transfer, whole push | at most 60 s | `Pacing.ASSIST_BUDGET` |

For comparison, the stable Gadgetbridge build 4 kept one command in flight, sent the next after the answer or after at most 2 s, and left 150 ms between commands; its sync gave each type 30 s.

## 2. BLE layer

### 2.1 Advertisement and pairing

- The advertised name starts with `FIT100 M` (**Confirmed**: the app finds the watch by it).
- Manufacturer id `0x1F54` in the advertisement (**Derived**); the same value opens the watch's own device-info answer (**Confirmed**, [section 3.3](#33-the-connect-sequence)).
- The watch bonds through the system pairing dialog with a PIN confirmation (**Confirmed**).
  The official app triggers bonding by subscribing to `0x0AF2`; this app bonds through the system instead and never subscribes there (**Derived** and **Confirmed** to work).
- Until the connect sequence of [section 3.3](#33-the-connect-sequence) has run, the watch's own Bluetooth icon stays red; after it, the icon turns white and the watch treats the phone as its companion (**Confirmed**).
- The watch does not secure its data channel (**Confirmed** on the device): a Mac that was never paired or bonded with it connected cold and got the device info answer to `02 01` at once, with no pairing and no authorization.
  The bind and the device info's bound flag (`p6`, [section 3.2](#32-binding-once-for-a-watch-that-is-not-bound)) gate nothing.
  So any device in range (about 10 m) can read the watch's stored data on the `0x0AF0` service on demand, whenever the watch is free (not connected to the user's phone); this is the watch, not the app, and the app says so on its watch card.
- Live heart rate is separate (**Confirmed** on the device): the standard heart rate measurement `0x2A37` can be subscribed to without bonding, but carries real values only while the watch is actively measuring (live heart rate started on the watch, a workout, or a scheduled measurement); otherwise it reads 0.
  The watch does not broadcast heart rate continuously, so a nearby device can follow it only while the watch measures.
- The watch takes one connection at a time (**Confirmed** on the device): while another device holds it (there, a Mac with a BLE tool), the phone's connect gets no answer at all and ends at its 20 s limit, `CONNECTING: timed out`; once the Mac let go, the same connect worked at once.
  The app reports such a connect as "not reachable" (`ConnectException.unreachable`: the failure came before the watch answered the connection), says in the log what it means, and offers to try again; nothing is retried on its own.

### 2.2 GATT map

The live GATT map of a Fit100 M (**Confirmed**, read on the device):

| Service | Characteristic | Role | Used by this app |
| --- | --- | --- | --- |
| `0x0AF0` (IDO protocol) | `0x0AF6` write | Channel A requests: short packets and V3 frames | yes, written without response |
| | `0x0AF7` notify | Channel A answers and watch events | yes, the sync's only subscription |
| | `0x0AF1` write | Channel B | no |
| | `0x0AF2` notify | Channel B; the official app's bonding trigger | no |
| `0x180D` Heart Rate | `0x2A37` Heart Rate Measurement, read and notify | Live heart rate, about once a second while the watch's heart rate broadcast ("Herzfrequenzübertragung") is on (**Confirmed**, read on the device) | only by the live heart-rate screen, on a connection of its own that is never open during a sync |
| `0x180A` Device Information | standard strings | Read live: manufacturer `DECATHLON`, a firmware version string, hardware `1.01.02` | no |
| SiFli OTA (DFU) service | vendor | Firmware update path | never |

The model-number string was not recorded; the regulatory model code is GTS1.
16-bit UUIDs expand on the Bluetooth base: `0x0AF0` is `00000af0-0000-1000-8000-00805f9b34fb`.
Notifications are enabled by writing the client configuration descriptor `0x2902` of `0x0AF7`.
What channel B carries on this watch is **Unknown**; nothing in our observations needed it.
The SiFli update path is signed and checked on the watch; this app never goes near it.

### 2.3 Connection setup and MTU

The app connects in this order, each step under its own timeout: connect (LE transport), discover services and check that `0x0AF6` and `0x0AF7` exist, make sure the watch is bonded, negotiate the MTU, enable notifications on `0x0AF7`.
A failure at any step closes the connection, so the next attempt starts from scratch.

The app asks for an ATT MTU of 247; on the phone used for testing the stack reported 517 (514 bytes per write) (**Confirmed**).
The watch never sent a notification larger than 244 bytes, which matches an MTU of 247 on its side (**Confirmed**).
The largest phone write so far was the 114-byte announcement; whether the watch accepts larger writes is **Unknown** (see rule 13).

## 3. Short packets and the connect sequence

### 3.1 Short-packet layout

A short packet is one BLE write or notification: `[command][key][payload...]` (**Confirmed**).
The watch answers a short request with a packet that starts with the same command and key (**Confirmed**).
Command `0x33` is never a short packet: it is reserved as the V3 frame marker.
An empty payload in the answer is a plain acknowledgement (for example `03 01` after setting the time).

Command groups seen or used: `02` queries, `03` settings, `04` binding, `07` watch events and their acknowledgements.

### 3.2 Binding: once, for a watch that is not bound

Earlier versions of the app sent `04 01 02 02 01 03` (bind) as the first step of every connect.
**Confirmed:** the Fit100 M never answered it, in any connect, with a 6 s wait or a 3 s wait.
Everything after it worked regardless: the watch answers every query, takes the clock and serves the sync.
Those bytes are not Hub's bind and are never sent again.

Decathlon's Hub binds once, right after pairing, and never on a later connection (`postPairingCapabilities` of Hub's device definition for the Fit100 M: bind, set OS, set time, set default sports; **Derived** from its definition and code):

| Step | Phone writes | Watch answers |
| --- | --- | --- |
| Bind | `04 01 F1 01 01 02 <API level> 01 11`: Android (`02`), the phone's Android API level (`Build.VERSION.SDK_INT`), "clean data" `01` (Hub always sends true) | `04 01 <state> <authorization length> [...]` within 15 s |

The state is 0 success, 1 failure, 2 already bound, 3 to 7 timeouts and account conflicts; Hub accepts 0 and 2 (**Derived** from Hub's code).
A nonzero authorization length asks for an encrypted authorization (`04 05`), which the Fit100 M's tables say it does not use: `BIND_AUTH`, `BIND_CODE_AUTH`, `SUPPORT_ENCRYPTED_CODE_RESEND_04_05` in `02 02` and `ENCRYPTED_AUTH` in `02 07` are all clear (**Confirmed**, the watch's own tables).

The app does the same, gated on the watch's own word:

- device info `p6` = 1 (bound, a watch that was set up, on every connection): no bind, no bind wait;
- device info `p6` = 0 (a watch never set up with a phone, or reset): Hub's bind right after the device info, awaited up to 15 s, then the rest of the connect sequence with the host system and the clock, Hub's next two setup steps; a state other than 0 or 2, or an authorization request, is noted as refused and the sequence goes on, with no authorization sent;
- a device info too short to carry `p6`, or left unanswered: no bind;
- the bind goes out at most once per sync: a reconnect within the sync does not send it again, and a bind the watch took makes it report itself bound from then on.

Hub's fourth setup step, its default sport list, is the framed `0x3300` request (`SET_SORT_SPORT_V3`, 117 bytes, the 17 Fit100 M sports padded to 99 slots with 48).
It has never been trialled on this watch, so rule 2 keeps it out: a new watch keeps the sport list its firmware ships with.
Whether the bind works on a never-bound watch as Hub's code says is **Derived**: the watch used for testing is bound, and a factory reset to test it would wipe its data.
The one confirming check: connect a new or freshly reset watch (device info `p6` = 0), sync, and see the bind answered with state 0 in the sync log, the watch's Bluetooth icon turn white, the next connection report `p6` = 1 with no bind, and the data sync.

### 3.3 The connect sequence

Run before every sync, one short request at a time, each awaited under 3 s (the one-time bind of [section 3.2](#32-binding-once-for-a-watch-that-is-not-bound) under 15 s), with the pause of rule 3 between them.
A request the watch leaves unanswered is noted and passed over; stopping the sequence early left the watch without the rest of it.
Example bytes of a connect (**Confirmed**: identical in every connect except battery and time), without the bind that connects once began with ([section 3.2](#32-binding-once-for-a-watch-that-is-not-bound)):

| Step | Phone writes | Watch answers |
| --- | --- | --- |
| Device info | `02 01` | `02 01 54 1f 01 01 00 56 01 00 01 00 62 02 02 03 06 00 00 03` |
| Main feature table | `02 02` | `02 02 fb 0a ff 43 3f 6f 68 15 3f 0a 88 00 02 00 51 cf 63 3f` |
| Extended feature table | `02 07` | `02 07 24 00 40 bf 38 2c b3 ff 0b 99 00 60 95 df 06 01 00 14` |
| Firmware version | `02 eb` | `02 eb 01 02 03 00 01 00 01 01 00 01` |
| Battery | `02 05` | `02 05 00 87 10 00 56 00 00 00 00 00 00 00 01` |
| Host system | `03 23 02 00` (now `03 23 02 <API level>`, as Hub sends it) | `03 23` |
| Set time | `03 01 df 07 0b 0f 12 0b 08 06 00 00 00 00 64 00` (older builds sent `01 00`, see below) | `03 01` |
| Units and language, read (since 1.0.0, [section 3.6](#36-language-and-units-03-11)) | `02 22` | `02 22 <distance> <temperature> <pool unit> <language>` (**Derived**: Hub's schema; not yet observed) |
| Language and units, set only when the watch shows another language | `03 11 01 01 01 50 04 01 50 01 01` (German, 24 hours, Monday) | `03 11` (**Derived**: Hub's schema; not yet observed) |

Each answer arrived about 50 to 150 ms after the request.
The sequence took about 6 s with the 750 ms pause (9 s with the 3 s bind wait, 12 s with the earlier 6 s wait); with today's shorter pause it takes about 3 s.

What the answers mean:

- **Device info** `02 01`, with the official app's field names (**Confirmed** by name and, for the battery, by its equality with `02 05` in every observation): `p0..1` = `0x1F54`, the device id (the manufacturer id from the advertisement), `p2` firmware field, `p3` mode, `p4` battery state, `p5` = `0x56` (86) the battery level in percent, `p6` = 1 bound, `p7` reboot flag, `p8` version info.
- **Feature tables** `02 02` and `02 07`: see [section 4](#4-feature-tables).
- **Firmware** `02 EB`: `p0.p1.p2` is the firmware version, `01 02 03` = 1.2.3 in the example (**Confirmed**); `p3` says whether a Bluetooth firmware is present, `p4..6` is its version and `p7..9` the Bluetooth version it matches (**Confirmed** by name).
- **Battery** `02 05`: `p0` is the charging status, `p4` is the charge in percent, `0x56` = 86 % (**Confirmed**).
  `p1..2` = `0x1087` = 4231 moved between about 4195 and 4231 across sessions and looks like the cell voltage in mV (**Unknown**).
- **Host system** `03 23 02 <API level>`: tells the watch its companion runs Android and its API level, as Hub sends it (**Derived** from Hub's code); earlier builds sent `02 00`, which the watch acknowledged as well.
- **Set time** `03 01`: 14-byte payload, watch local time (**Confirmed**):
  `p0..1` year, `p2` month, `p3` day, `p4` hour, `p5` minute, `p6` second, `p7` weekday with Monday = 0 (2015-11-15 was a Sunday, `06`, as in the example), `p8..11` zero, `p12..13` the UTC offset, little-endian, in hundredths of an hour: UTC+1 is 100 (`64 00`), UTC+2 is 200 (`c8 00`), west of UTC 1200 plus the hundredths (UTC-5 is 1700).
  That is how Decathlon's Hub sends it to every Fit100 M (**Derived** from Hub's code); earlier versions of the app sent whole hours (`01 00`), which reads as UTC+0.01 h on a firmware that takes hundredths.
  Hub sends the weekday with Sunday = 0, while both IDO SDKs send Monday = 0, as the app does; which one this firmware reads is **Unknown** (does the watch face show the right weekday after a sync?).
  Every daily record is dated by this clock, so it is set on every connect.

### 3.4 Watch events (`07 40`) and their acknowledgement

The watch sends unsolicited 14-byte events on `0x0AF7`: `07 40`, the event type (little-endian, packet bytes 2..3), then flags, a parameter, an error index, an ignored command and key (**Confirmed**: the bytes; names from the official app's schema).
The phone acknowledges every event with `07 40 01`, "success", exactly as Decathlon's Hub does after each one (**Derived** from Hub's code).
Earlier versions of the app echoed `07 40` with the event's first 12 payload bytes; the watch read its first byte as "success" and showed no difference.
Treat the acknowledgement as mandatory (rule 12).

Events seen:

| Event | When | Acknowledged by the earlier code |
| --- | --- | --- |
| `07 40 18 00 00 00 00 00 00 00 00 00 00 00` (event type `0x0018`) | During the bind wait of the first connect after pairing, 0.77 s after the bind | yes, echoed as `07 40 18 00 00 00 00 00 00 00 00 00 00 00` once the bind timed out |
| `07 40 37 00 00 00 00 00 00 00 00 00 00 00` (event type `0x0037`) | 0.6 to 1.4 s after the announcement answer on the first connection of every observed sync (not after the announcements on reconnects) | **no**: it arrives in the pause between exchanges, when nothing listens, and the current link drops it |

The meaning of the event codes `0x18` and `0x37` is **Unknown**.
The missed `0x37` acknowledgement did not visibly disturb any sync, but the rebuild must listen for events at all times on a connection and acknowledge each one before the next request ([section 11](#11-code-map-and-where-the-code-differs)).

### 3.5 GPS assist data: the file transfer (`D1`)

The Fit100 M reports IDO's GNSS platform 3 ("ICOE") in its device info (`02 01` byte 19 of the frame, `0x03`; byte 12 is the SoC platform, `0x62` = SiFli) (**Confirmed** value, meaning **Derived** from IDO's SDK).
For that platform the watch maker's SDK merges four 3-day orbit prediction files (`f1e1{J,G,E,C}3.pgl`) into one `EPO.DAT`: a header `10 <count> <total size u32>`, one 38-byte index entry per file (30-byte zero-padded name, offset u32, size u32), then the files unchanged (**Confirmed** against IDO's own native merge on the same files).
The phone sends it with the watch's file transfer, as the official app does for this watch.
The flow below is the fast one (**Confirmed** on the device with the app's own push: the whole file goes over very quickly).
What else it rests on:

- **Confirmed** on the device with the app's earlier slow push (one piece per acknowledgement, 750 ms before every write): all 289 pieces of a 69,466-byte file acknowledged, and the watch's "assist valid" went from 0 to 1. It took minutes.
- **Confirmed** by a capture of the official app pushing the same file (6.5 s for the whole job): batches of 10 pieces with one notice each, a final partial batch without one, `D1 03` 0.1 s later, then a `07 40 2c` event that it acknowledges with `07 40 01`. The capture holds only the end of the push, not its opening commands.
- **Confirmed** on the device for a watch face, with a test tool: the same commands (`03 35 00`, `03 35 01`, `D1 01`, `D1 05 0A`) and batched flow carried a whole file.
- **Derived** from the official app's code: it opens the assist transfer with these commands too. It also reads the MTU (`02 F0`), which the app leaves out because the link already tells it the write size.

| Step | Write to `0x0AF6` | Answer on `0x0AF7` |
| --- | --- | --- |
| GPS status, read only | `02 A5` | `02 A5 <gps state> <assist valid u16>` |
| Connection mode: check, then fast | `03 35 00` and `03 35 01`, each padded with zeros to 12 bytes | `03 35 ...` (its bytes are only logged) |
| Start | `D1 01 FF <size u32> 00 <"EPO.DAT", 12 bytes zero-padded>` (20 bytes) | `D1 01 <error>` |
| Pieces per acknowledgement | `D1 05 0A` | `D1 05 <error> <granted>` |
| Pieces, written without response | `D1 02 00 <up to 241 bytes>` | `D1 02 <error> <check 4 B> <offset 4 B>` after every granted-th piece |
| End | `D1 03 <unsigned sum of all file bytes, u32>` | `D1 03 <error>`, then a `07 40` event |

The app follows a granted count from 1 to 10; with any other it sends no piece.
It writes one batch at once, each write only after the phone's BLE stack took the one before, and waits for the notice, whose offset must equal the bytes sent.
After a final partial batch the watch sends no notice, so the end follows at once.
Any missing or refusing answer ends the transfer there and nothing is resent; Stop ends it at once.
It runs on a connection of its own, after the connect sequence and never after a sync round, at most once per connection.
The user starts it with "Update now", and a complete sync (by hand or daily) starts it by itself when a download address is set up and no update was ever sent or the last successful one is at least a day old.
The automatic one follows a 3 s pause after the sync's connection closed, and writes nothing but the status query unless the GPS state is the one an earlier update found at rest (`0` while none is recorded, an assumption).
It never changes the sync's outcome; a failure shows on the card and the next sync tries again.
The watch itself warns when its GPS data is old; the app's GPS assist card shows how long the data on the watch is valid.

### 3.6 Language and units (`03 11`)

A watch set up only by this app kept its firmware's language (English after a factory reset), while Decathlon's app sets the phone's language: it sends IDO's set-units command, `SET_UNIT` in its schema (**Derived** from Hub's code and schema; Hub 1.25.0, `hz8.J0`, the arguments built in `cri` from `bhi` and `eui.f`).
At the end of every connect sequence, after the clock, the app reads the watch's units and language with `GET_UNIT` (`02 22`; answer `02 22 <distance> <temperature> <pool length unit> <language>`, the language as its IDO code in packet byte 5) and sends the set-units command only when the watch shows another language than the phone's, or does not answer the read.
The app keeps no flag of its own: the watch says what it shows, so a watch set up before this version, reset to its default language, changed in its own menu, or a phone whose language changed, is put right by an ordinary sync, and a watch already right gets no write.

Payload, one byte each, in Hub's schema order (**Derived** from Hub's schema, and from both IDO SDKs for the codes):

| Byte | Field | Value sent |
| --- | --- | --- |
| `p0` | distance unit | 1, km (2 would be miles) |
| `p1` | weight unit | 1, kg |
| `p2` | temperature unit | 1, Celsius |
| `p3` | walking stride, cm | 80, Hub's fixed value |
| `p4` | language | IDO code: 1 Chinese, 2 English, 3 French, 4 German, 5 Italian, 6 Spanish, 7 Japanese, 8 Polish, 9 Czech, 12 Dutch, 23 Portuguese, ... |
| `p5` | clock format | 1, 24 hours; 2, 12 hours, from the phone's setting |
| `p6` | running stride, cm | 80, Hub's fixed value |
| `p7` | GPS stride calibration | 1, on, as Hub always sends it |
| `p8` | first day of the week | the phone's locale, Hub's numbering: Sunday 0, Monday 1 to Saturday 6 |

The app shows metric units only, so it always sends metric units; Hub sends imperial ones for a user who chose them.
The weekday numbering of `p8` is Hub's; IDO's older Android library numbers it Monday 0, Sunday 1, and its current demo Monday 1 to Sunday 7, so for any day but Monday which one this firmware reads is **Unknown**; Monday (1) is the same in Hub and the demo.

**The language** is chosen as Hub chooses it: the phone's language when the watch lists it, a regional variant first (traditional Chinese for Taiwan, Hong Kong, Macao or the Hant script), then the plain language (Brazilian Portuguese falls back to Portuguese), and English otherwise.
Hub takes the Fit100 M's list from its own device definition (`getSupportedLanguages`: English, German, Spanish, French, Italian, Portuguese, Dutch, Polish, Chinese); the app takes it from the watch's feature tables, which list exactly these nine on a Fit100 M (**Confirmed**):

- main table (`02 02`) payload byte 17: bit 0 Chinese, 1 English, 2 French, 3 German, 4 Italian, 5 Spanish, 6 Japanese, 7 Czech (`3f` on the Fit100 M);
- extended table (`02 07`) payload byte 0: bit 0 Romanian, 1 Lithuanian, 2 Dutch, 3 Slovenian, 4 Hungarian, 5 Polish, 6 Russian, 7 Ukrainian (`24`); byte 2: bit 0 Slovak, 1 Danish, 2 Croatian, 3 Indonesian, 4 Korean, 5 Hindi, 6 Portuguese, 7 Turkish (`40`); byte 10: bit 0 Thai, 1 Vietnamese, 2 Burmese, 3 Filipino, 4 traditional Chinese, 5 Greek, 6 Arabic (`00`).

The other IDO languages (Swedish, Finnish, Persian, Norwegian, Malay, Brazilian Portuguese, Bengali, Khmer) are listed only in the framed function table `0x001A`, which the app never reads (rule 2), so it never sets them.
The command goes out only when the main table lists the units setting (`UNIT_SET`, payload byte 14, bit 4, set on the Fit100 M) and at least English; a watch that does not answer it within 3 s is passed over like any connect step.
The one on-device check: set up a watch with the phone in German and see the watch show German after the first sync.

## 4. Feature tables

### 4.1 What the Fit100 M reports

The main feature table (`02 02`, 18 payload bytes) and the extended table (`02 07`) never changed across observations (**Confirmed**):

```
02 02 payload:  fb 0a ff 43 3f 6f 68 15 3f 0a 88 00 02 00 51 cf 63 3f
02 07 payload:  24 00 40 bf 38 2c b3 ff 0b 99 00 60 95 df 06 01 00 14
```

Bit positions count from the first payload byte (byte 0) and bit 0 is the least significant.

| Bit | Meaning | Fit100 M | Confidence |
| --- | --- | --- | --- |
| `02 02` byte 5, bit 7 | Unnamed in the official app's schema; byte 5 holds notification bits ([section 4.2](#42-no-framed-bit)) | clear (`0x6F` = `0110 1111`) | **Confirmed** |
| `02 02` byte 0, bit 0 | Steps (daily activity) | set (`0xFB`) | **Confirmed**: answered |
| `02 02` byte 0, bit 1 | Sleep | set | **Derived**: answered only with silence so far |
| `02 02` byte 0, bit 5 | Heart rate | set | **Confirmed**: answered |
| `02 02` byte 5, bit 2 | SpO2 all day | set | **Confirmed**: answered (empty) |
| `02 02` byte 1 | Alarm slots | 10 | **Derived** |

The current code builds the sync plan from these four daily bits (`syncPlanFor`); workouts and GPS tracks are always asked for because no bit of these tables is known to list them.

The watch maker's own SDK names more bits of both tables; applied to the bytes above (**Derived** from the SDK's parser and the official app's schema):

| Bit | IDO name | Fit100 M |
| --- | --- | --- |
| `02 02` byte 0, bit 7 | `timeLine` | 1 |
| `02 02` byte 3, bit 5 | `fastSync` | 0 |
| `02 02` byte 4, bit 3 | `v3_get_health_size_by_offset` | 1 |
| `02 02` byte 14, bit 5 | `BloodPressure` | 0 |
| `02 07` byte 3, bit 4 | `v3_pressure_data` (stress) | 1 |
| `02 07` byte 5, bit 2 | `v3_hr_data` | 1 |
| `02 07` byte 12, bit 7 | `v3_sleep` | 1 |
| `02 07` byte 13, bit 6 | `v3_sports` | 1 |
| `02 07` byte 13, bit 7 | `v3_activity_exchange_data` | 1 |
| `02 02` byte 4, bit 5 | `V3_FUNCTION_TABLE_33_1A` | 1 |
| `02 02` byte 3, bits 4 and 7, byte 4, bit 7 | `BIND_AUTH`, `BIND_CODE_AUTH`, `SUPPORT_ENCRYPTED_CODE_RESEND_04_05` | 0 |
| `02 07` byte 5, bit 3 | `V3_SWIM` | 1 |
| `02 07` byte 12, bit 6 | `ENCRYPTED_AUTH` | 0 |

Stress is asked for when `02 07` byte 3, bit 4 is set, pool swims for any watch that answered its tables, both as trial types (rule 8).

### 4.2 No framed bit

Earlier versions of this document and of the app read `02 02` byte 5, bit 7 as "framed (V3) protocol supported", found it clear, and logged `claims frames: false` while the watch served the framed sync without fault.
There is no such contradiction (**Confirmed**): that bit is unnamed in the official app's schema and byte 5 holds notification bits, while every V3 bit the official app checks before a sync type is set on the Fit100 M.
The app no longer reads the bit; rule 2 keeps every framed feature but the trialled sync round off on its own terms.

## 5. Framed V3 protocol

### 5.1 Frame layout

```
offset  size  field
0       1     0x33           frame marker
1       4     DA AD DA AD    magic
5       1     0x01           frame version
6       2     length L       11 + payload size (magic through sequence, plus payload)
8       2     frame id       0x0004 sync data, 0x0005 sync announcement
10      2     sequence       the phone's running counter; the watch echoes it
12      n     payload
12+n    2     CRC-16         over bytes 1 up to the CRC, stored little-endian
```

The whole frame is `L + 3` bytes; in record coordinates (no marker, no CRC) it is exactly `L` bytes (**Confirmed** on every frame).

Example, the phone's fetch for steps (**Confirmed**):

```
33 | da ad da ad | 01 | 10 00 | 04 00 | 01 00 | 00 08 01 00 00 | 4e f3
mk   magic        ver  L=16    id=4    seq=1   payload (5 B)    CRC 0xF34E
```

- **Sequence**: the phone starts at 0 on every new connection (the announcement is always sequence 0) and adds 1 per framed request, closes included.
  The watch's answer carries the sequence of the request it answers (**Confirmed**).
- **CRC**: CRC-16 with polynomial `0x1021` and initial value `0xFFFF`, no reflection, **no final XOR** (CRC-16/CCITT-FALSE; check value for ASCII `123456789` is `0x29B1`).
  **Confirmed**: every phone frame and every watch frame carries CCITT-FALSE, for example the announcement answer `... 92 07 00 00 00 db 21` (CRC `0x21DB`).
  The official app's description names the variant "Genibus" (the same CRC with a final XOR of `0xFFFF`, check value `0xD64E`); the watch never sent that variant.
  The current decoder accepts both and records which matched; sending CCITT-FALSE is required.

### 5.2 Pieces: one frame over several notifications

A frame larger than one notification arrives in pieces (**Confirmed**):

- the first piece is the start of the frame, marker and magic included;
- every further piece starts with `0x33` (not followed by the magic), and the rest of that piece continues the frame;
- the length field says when the frame is complete.

The Fit100 M cuts at 244 bytes, so a frame of `S` bytes arrives as one 244-byte piece and then pieces carrying 243 frame bytes each after their marker.
Example, a steps answer, an 834-byte frame (`L` = `0x033F` = 831):

```
<- notify 244 B: 33 da ad da ad 01 3f 03 04 00 01 00 00 08 01 00 00 4d 00 24 ...
<- notify 244 B: 33 00 00 00 00 00 00 10 00 00 00 00 00 00 00 00 00 10 00 00 ...                  (243 frame bytes)
<- notify 244 B: 33 00 00 00 10 00 00 00 00 00 00 00 00 00 10 00 00 88 00 00 ...                  (243 frame bytes)
<- notify 105 B: 33 34 00 00 f9 02 06 22 00 33 02 32 00 00 69 00 00 01 00 49 ...         (104 frame bytes, ending with the CRC)
```

244 + 243 + 243 + 104 = 834.
By the same rule the 1503-byte GPS frame of the example run arrives as six 244-byte pieces and a 45-byte last piece.
The phone cuts its own frames the same way (first piece the frame start, every later piece `0x33` plus the next bytes), at most 244 bytes per piece (rule 13).

A short packet (a `07 40` event) may arrive between two pieces of a frame; it is a complete message of its own and does not disturb the frame being collected.
A notification that starts with `0x33` and the magic while a frame is still open means the old frame was lost; drop it and report it.

### 5.3 Frame ids

| Frame id | Direction | Use | Confidence |
| --- | --- | --- | --- |
| `0x0005` | phone, then watch | Announce the types of a sync round; the watch answers with a 5-byte payload | **Confirmed** |
| `0x0004` | phone, then watch | Fetch and close one data type; the watch answers with the data, then with the close confirmation | **Confirmed** |
| `0x001A` | - | Framed function table: **never send** (part of the build 3 hang) | **Derived** |

Every other framed id the official app knows (alarms, watch faces, contacts, weather, music, sport lists, heart-rate mode, training plans) is off limits on this watch (rule 2).

## 6. The sync round

### 6.1 Sequence

After the connect sequence:

1. **Announce** (frame `0x0005`): the payload is 20 slots of 5 bytes; slot `i` starts with the code of the i-th type to sync, everything else is zero.
   The watch answers with a 5-byte payload, the data-held indicator ([section 8.3](#83-the-data-held-indicator)).
2. For each type in turn:
   1. **Fetch** (frame `0x0004`, payload `00 <code> <today flag> 00 00`).
      The watch answers with one data frame for the type, collected until the record holds the bytes its header declares (else until 3 s of quiet, rule 4).
   2. Hand the record to the parsers and save it at once.
   3. **Close** (frame `0x0004`, payload `01 <code> <today flag> 00 00`).
      The watch confirms with a close answer, whose byte 13 says whether another record of the type waits ("has next", [section 6.4](#64-the-sync-answer-header)).
   4. Workouts and tracks only: while that close answer says "has next" 1, fetch the type again (step 1).
3. **History phase** ([section 6.5](#65-the-history-phase-stored-days-and-nights)): each daily type's stored days or nights, with today flag 0, and the rest of a workout or track queue the round's follow-ups left, on the same connection.
4. Disconnect.

A type the watch does not answer within 15 s gets one blind close (written without awaiting an answer), the client is reset, and the round goes on after a 4 s settle.

### 6.2 An example exchange

Steps, from an early build (**Confirmed**):

```
+0.000  -> 33 da ad da ad 01 6f 00 05 00 00 00 08 00 00 00 00 04 00 00 00 00 05 00 00 00 00 09 ... (114 B, announce: 08 04 05 09 03 01)
+0.113  <- 33 da ad da ad 01 10 00 05 00 00 00 92 07 00 00 00 db 21                (announce answer)
+0.706  <- 07 40 37 00 00 00 00 00 00 00 00 00 00 00                                (watch event)
+1.628  -> 33 da ad da ad 01 10 00 04 00 01 00 00 08 01 00 00 4e f3                 (fetch steps, today)
+1.731  <- 33 da ad da ad 01 3f 03 04 00 01 00 00 08 01 00 00 4d 00 24 ...      (data, 4 pieces, 834 B)
+4.752     answer complete after 3 s of quiet
+5.511  -> 33 da ad da ad 01 10 00 04 00 02 00 01 08 01 00 00 9d 81                 (close steps)
+5.597  <- 33 da ad da ad 01 19 00 04 00 02 00 01 08 01 00 00 4d 00 24 00 00 00 00 00 00 00 aa ad  (close answer)
```

Data answers start 46 to 240 ms after the fetch, close answers 60 to 100 ms after the close.
This exchange is from before the end by declared size: each fetch then cost at least the 3 s quiet window, which today only ends an answer whose record does not reach its declared size.
The round of six types of that build took 60 s: 15 s of it waited out the sleep fetch asked as `0x09`, a code this watch does not answer ([section 8.2](#82-total-silence)), and 11 s went to the flag-1 repeats for training and GPS.

### 6.3 Type codes and today flags

| Type | Code | Round flag | Fit100 M behaviour | Confidence |
| --- | --- | --- | --- | --- |
| Steps (daily activity) | `0x08` | 1 | Answers with the whole current day | **Confirmed** |
| Heart rate | `0x03` | 1 | Answers with the whole current day | **Confirmed** |
| SpO2 | `0x01` | 1 | Answered with an empty head all day | **Confirmed** (empty only) |
| Sleep | `0x07` | 1 | The night; flag 0 answered with a stored night | **Confirmed** for flag 0, **Derived** for flag 1 (the official app's) |
| Training | `0x04` | 0 | Answers with one workout, or an empty 112-byte head | **Confirmed** |
| GPS track | `0x05` | 0 | Answers with one track, or an empty 21-byte head | **Confirmed** |
| Stress | `0x02` | 1 | Trial type: listed in the extended table, asked last; answered with the day's readings | **Confirmed** |
| Pool swim | `0x06` | 0 | Trial type: asked last like workouts, drained while the close says "has next" 1; decoded in the official app's layout ([section 7.8](#78-pool-swim-0x06)), only an empty answer seen so far | **Confirmed** (empty only) |

Flag 1 asks for the running day; flag 0 for the records the watch keeps stored and has not handed over yet.
For workouts and tracks flag 0 is the round's own flag; for the daily types it asks for their stored past days or nights, which only the history phase does ([section 6.5](#65-the-history-phase-stored-days-and-nights)).

Earlier versions asked for sleep as `0x09` with flag 0, and this watch never answered that code, not once: it is not this watch's sleep code ([section 8.2](#82-total-silence)).
The official app announces and fetches sleep as `0x07` (**Derived**), and `00 07 00 00 00` was answered with a night (**Confirmed**, [section 7.4](#74-sleep-0x07)).

A workout and its track arrive with today flag 0 (the first training fetch of a round).
Flag 1 was asked only after an empty flag-0 answer and was itself always empty (**Confirmed**, at least eight times), so it adds requests without adding data.

Training answer codes: the answer echoes the requested code at `p1` (`r12`).
The code accepts `0x04`, `0x0D` and `0x0E` as training answers and knows two head layouts (112 and 118 bytes).
What the Fit100 M actually did with the other codes (**Confirmed**):

| Request | Answer |
| --- | --- |
| `0x04` flag 0 | the training answer, 112-byte head |
| `0x0D` flag 0 | nothing for 15 s |
| `0x0E` flag 0 | an empty answer coded `0x0E` with a 14-byte head |
| `0x15` flag 0 | nothing for 15 s |

So on this watch workouts come only as `0x04` with the 112-byte layout; `0x0D`, `0x0E` and `0x15` must not be sent (rule 8).
The 118-byte layout has never been seen from this watch.

### 6.4 The sync answer header

Every `0x0004` answer, data or close, starts with the same 14-byte header (**Confirmed** on every answer):

| p | r | Field |
| --- | --- | --- |
| 0 | 11 | operation echoed: `00` data answer, `01` close answer |
| 1 | 12 | type code echoed |
| 2 | 13 | today flag echoed |
| 3..4 | 14..15 | start offset of this frame's content (0 in every answer) |
| 5..6 | 16..17 | item count (per type: daily items, GPS points; 0 for training) |
| 7..8 | 18..19 | head size in bytes |
| 9..12 | 20..23 | detail size in bytes |
| 13 | 24 | "has next": always 0 in a data answer; in a close answer 1 while another record of the type waits |
| 14.. | 25.. | head, then detail |

In every answer, 25 + head size + detail size equals the record size.
The close answer repeats the header of the data answer with the item count and head size, but with detail size 0 and no head bytes, for example `01 08 01 00 00 4d 00 24 00 00 00 00 00 00` (77 items, 36-byte head).

**"Has next" comes with the close answer** (**Confirmed**).
The data answer's byte 13 was 0 in every answer, whatever the watch held.
The close answer's byte 13 was 0 when the official app had just emptied the watch, and 1 for every type after two days without a sync, as in this example:

| Close | Answer (p0..13) | Has next |
| --- | --- | --- |
| steps, flag 1 | `01 08 01 00 00 40 00 24 00 00 00 00 00 01` | 1 |
| training (the first queued workout) | `01 04 00 00 00 00 00 70 00 00 00 00 00 01` | 1 |
| GPS | `01 05 00 00 00 57 03 15 00 00 00 00 00 01` | 1 |
| heart rate, flag 1 | `01 03 01 00 00 6d 02 1f 00 00 00 00 00 01` | 1 |
| SpO2, flag 1 | `01 01 01 00 00 00 00 0d 00 00 00 00 00 01` | 1 |

The next sync received the next workout (2015-11-18 13:46:51 in the example records), and its close answer said 0: the training queue held exactly those two.
For workouts, tracks and stored days, "has next" 1 means another record of the type waits that has not been handed over (**Confirmed** for workouts and stored days).
What it points at on a flag-1 close is **Derived**: there it was 1 exactly while stored past days waited.
Each fetch answers one record; the close is the acknowledgement after which the watch does not serve that record again.

Every answer seen so far was a single frame.
How a record would continue over several frames (by the start offset) has never been seen (**Provisional**: the code appends a frame whose start offset equals the content collected so far).
The phone ends a fetch answer when the record holds exactly the bytes its header declares (rule 4); a first frame shorter than that waits for the next one.
The sync log notes for every fetch when its record was complete by length, or why it was not and the answer ended by 3 s of quiet.

### 6.5 The history phase: stored days and nights

The phone is the complete, growing archive; the watch is a rolling window that ages old data out.
Every sync brings what the watch holds that the phone does not have yet, whatever its date.
There is no request by date, index or range, and no inventory request (**Derived**, consistent with every observation): the watch serves the records it has not handed over, one per fetch, oldest first, each with its date in its head, and the close acknowledges each one.
So the sync drains each type's queue and decides per record, by the identity in its head, what the phone keeps.

After a round that finished on its first connection, on that same connection, each daily type the round announced (steps, sleep, heart rate, SpO2, in plan order) drains its stored records.
Workouts and tracks drain their queue in the round already; only when the round's 8 follow-ups are used up while the last close answer still says "has next" 1 does the phase go on with the rest of that queue, in plan order with the daily types, with the round's own requests `00 04 00 00 00` and `00 05 00 00 00` (flag 0 is their round flag), by the same rules and the same cap of 14.
A queue the round drained (its last close answer said "has next" 0, its last answer was empty or a repeat) is not asked again (rule 8, [section 10](#10-a-workout-is-handed-over-only-once)):

| Type | Fetch | Close | Identity of a record | Saved as |
| --- | --- | --- | --- | --- |
| Steps | `00 08 00 00 00` | `01 08 00 00 00` | its date (`h1..4`) | the day of that date |
| Sleep | `00 07 00 00 00` | `01 07 00 00 00` | falling asleep (`h2..7`) | the night of the day it ended (`h8..11`) |
| Heart rate | `00 03 00 00 00` | `01 03 00 00 00` | its date (`h0..3`) | the heart rate of that day |
| SpO2 | `00 01 00 00 00` | `01 01 00 00 00` | its date (`h0..3`) | the SpO2 of that day |
| Stress | `00 02 00 00 00` | `01 02 00 00 00` | its date (`h0..3`) | the stress of that day |

Each fetch follows the round's pacing: the pause before it, the first frame within 15 s, complete when its record holds the bytes its header declares (else after 3 s of quiet), at most 60 s of its own.
What arrives is saved first, every byte of it kept raw and logged, then closed with the flag-0 close, and the type is fetched again, after the usual pause only, while that close answer says "has next" 1.
A type ends when:

- the close answer says "has next" 0, or the answer is empty (no detail, or a zero date): closed, as an empty answer always is;
- a record repeats one received before in this drain (the watch did not drop it), is a daily record dated today or later (the running day; a night ending after today), or its date (a workout's or track's start) cannot be read: saved, closed, and nothing more asked of the type;
- 14 records of it arrived: what is left is not fetched, so the watch keeps it for the next sync, and the sync says more is waiting;
- not one frame came within 15 s: the round's one blind close and 4 s of silence, and the next type; a second such silence in a row ends the phase.

No close on doubt: a broken or too slow answer, a record shorter than its header announces, a lost link, a failed save or an unconfirmed close end the whole phase, and the record that was open is not closed, so the watch keeps it.
No fetch starts later than 5 minutes after the phase began; what is left waits for the next sync.
Stop ends the running fetch at once with at most one closing write, with flag 0.
A round that did not finish, or needed a fresh connection, is not followed by the phase; the stored records then wait for the next sync, and the sync says so.
The ledger admits a flag-0 fetch only for a daily type of the sync, only after the round, a further one only while the last flag-0 close answer said "has next" 1, within the cap, and never again once one of the type stalled; a workout or track fetch after the round only when the last thing the round heard of the type was a close answer saying "has next" 1, then by the same rules; a request can carry only a type's round flag or, for a daily type, flag 0 (`SyncRequest`), so a spray stays impossible.

**What the phone keeps** (the same rules for the round's records): the phone saves a record under its identity when it holds nothing there, and replaces what it holds only with a copy that holds at least as much: for a day, at least as many items and no total smaller; for a night, at least as many stages and no shorter night; for heart rate and SpO2, at least as many readings and a range at least as wide; for a workout, the same session, keeping the user's title and its track.
So the partial "today" snapshot of a day is replaced by the watch's final copy of that day when the watch serves it as a stored day, and an older or shorter copy never replaces a better one.
Nothing is ever deleted by a sync; days the watch has aged out stay on the phone.
Every record's bytes are kept once (deduplicated by SHA-256), decoded or not.

What no code can lift, and the app tells the user: a record another app acknowledged first (the official app, if it still syncs the same watch) is not served again; what the watch aged out before the first sync is gone; a reinstall starts from an empty archive, unless the user restores a full backup.
When the stored steps drained to the end and still brought none of the days between the last finished sync and today (at most 7 days back, since older days may have aged out), the sync names those days as missed: another app most likely collected them, and any workouts of those days, first ([section 10](#10-a-workout-is-handed-over-only-once)).
This is local logic on what the sync received; it sends nothing (`sync/MissedDays.kt`).

Cost: each stored record takes about a second (the pause, the answer, the pause, the close).
An everyday sync with nothing stored adds four empty answers, about 4 s.

**How it was found**: an evidence sync asked, after a finished round on the same connection, `00 08 00 00 00` and `00 07 00 00 00` once each (the "history test" of earlier versions, now retired).
The first was answered with the stored steps day 2015-11-15, 96 items, 1021 bytes; the second with the stored night of 2015-11-16 ([section 7.4](#74-sleep-0x07)); both close answers said "has next" 1 (**Confirmed**).
The records that test kept raw only (kind `OTHER`) are given their proper kind and decoded when the app starts, so the day and the night it pulled are on the phone.

## 7. Record layouts with example bytes

All examples are synthetic records (invented values in the layouts and sizes observed on a Fit100 M), in record coordinates, as in the raw-records export.
Their dates are in 2015.

### 7.1 Steps (`0x08`)

Head 36 bytes, then items of 10 bytes, one item per 15 minutes from midnight; the item count grows with the time of day (77 items cover 00:00 to 19:15).
**Confirmed** layout:

| h | Field | Example (77 items) |
| --- | --- | --- |
| 0 | unknown | `00` |
| 1..2 | year | `df 07` = 2015 |
| 3 | month | `0b` = 11 |
| 4 | day | `0f` = 15 |
| 5..6 | unknown | `00 00` |
| 7 | minutes per item | `0f` = 15 |
| 8..11 | day total steps | `17 1d 00 00` = 7447 |
| 12..15 | day total kcal, resting share included | `05 06 00 00` = 1541 |
| 16..19 | day total distance, m | `8f 15 00 00` = 5519 |
| 20..23 | day total active minutes | `35 00 00 00` = 53 |
| 24..25 | item count | `4d 00` = 77 |
| 26..29 | day total active kcal | `35 01 00 00` = 309 |
| 30 | unknown (1 until the evening walk, then 3) | `03` |
| 31..35 | unknown | `00 00 00 00 00` |

The head totals equal the sums over the items (**Confirmed** on every steps record checked, the active kcal of `h26..29` included).
The active kcal are what the watch's own display shows: a record of 41 items, synced right after the watch was put on in the morning, carries 0 steps, 0 m and 2 active kcal, and the watch showed about as much; its total with the resting share was already 658 kcal (16 per quarter hour since midnight, worn or not).
The app's daily calories are the active kcal.

Item layout (10 bytes):

| Byte | Field | Confidence |
| --- | --- | --- |
| 0 | unknown, always 0 | **Unknown** |
| 1..2 | steps | **Confirmed** |
| 3 | active minutes | **Confirmed** (sums to the head total) |
| 4..5 | active kcal: the item's kcal minus its resting share | **Confirmed** (sums to `h26..29`; byte 5 has always been 0, so the width follows the layout) |
| 6..7 | distance, m | **Confirmed** |
| 8..9 | kcal, resting included (16 per idle quarter hour on this watch); read only to tell a counted day from an empty one | **Confirmed** |

Example record (831 bytes): header and head, then six items around midday:

```
r0000  da ad da ad 01 3f 03 04  00 01 00 00 08 01 00 00
r0016  4d 00 24 00 02 03 00 00  00 00 df 07 0b 0f 00 00
r0032  0f 17 1d 00 00 05 06 00  00 8f 15 00 00 35 00 00
r0048  00 4d 00 35 01 00 00 03  00 00 00 00 00

item 46 (11:30)  00 57 00 00 01 00 3c 00 11 00     87 steps, 0 active min, 1 active kcal, 60 m, 17 kcal
item 47 (11:45)  00 59 00 00 01 00 3e 00 11 00     89 steps, 0 active min, 1 active kcal, 62 m, 17 kcal
item 48 (12:00)  00 00 00 00 00 00 00 00 10 00     0 steps, 0 m, 16 kcal
item 49 (12:15)  00 6b 05 0c 41 00 27 04 51 00     1387 steps, 12 active min, 65 active kcal, 1063 m, 81 kcal
item 50 (12:30)  00 cf 03 08 2e 00 c5 02 3e 00     975 steps, 8 active min, 46 active kcal, 709 m, 62 kcal
item 51 (12:45)  00 86 00 00 01 00 5d 00 11 00     134 steps, 0 active min, 1 active kcal, 93 m, 17 kcal
```

### 7.2 Heart rate (`0x03`)

Head 31 bytes, then items of 2 bytes: `[seconds since the previous item][bpm]`.
A step of `0xFF` means "no reading": it advances the clock by 255 s and its value byte is `00`.
**Confirmed**: in every record checked, the series start plus the sum of all steps (`0xFF` counting 255 s) lands shortly before the record was received (between 22 s and 25 min before), for example 19:03:38 for the record received at 19:04:00.

| h | Field (official app's name) | Example |
| --- | --- | --- |
| 0..1 | year | `df 07` = 2015 |
| 2 | month | `0b` = 11 |
| 3 | day | `0f` = 15 |
| 4..7 | series start, seconds after midnight (`SECOND_FROM_MIDNIGHT`) | `53 a1 00 00` = 41299 = 11:28:19 |
| 8 | data type (`HR_DATA_TYPE`) | `01` |
| 9 | the watch's resting heart rate (`SILENT_HEART_RATE`); 0 = none | `3d` = 61 |
| 10..24 | five zones of `[lower bound bpm][minutes LE16]` (`INTERVALS`) | `3c d6 00` `8b 0c 00` `98 04 00` `a5 01 00` `b2 00 00` |
| 25..28 | bytes of readings (`SIZE`) | `60 04 00 00` = 1120 |
| 29..30 | count of 4-byte marks after the readings (`HIGH_LOW_SIZE`) | `00 00` |

The detail is the readings (`SIZE` bytes), then the marks, each `[hour][minute][kind][bpm]` (**Confirmed** by name; every record seen had no marks).
`h9` is the watch's own resting heart rate of the day, the value the official app shows, revised through the day (66 and 61 in two example records of one day; 0 on a day the watch was hardly worn) (**Derived**: the official app reads it as the day's resting heart rate).
The app shows it as is; it no longer computes an estimate of its own, which differed by up to 14 bpm.
The zones read as five lower bounds (60, 139, 152, 165, 178 in every record) with the day's minutes in each; the minutes of the upper zones match the workouts of the day (**Derived**).
The series samples every 5 s during a workout (a workout shows 5-second steps) and sparsely otherwise (**Confirmed**).

Example record (1176 bytes, 560 items): header, head and the first items:

```
r0000  da ad da ad 01 98 04 04  00 09 00 00 03 01 00 00
r0016  30 02 1f 00 60 04 00 00  00 df 07 0b 0f 53 a1 00
r0032  00 01 3d 3c d6 00 8b 0c  00 98 04 00 a5 01 00 b2
r0048  00 00 60 04 00 00 00 00  00 3c 50 4c 15 52 5a 3f
r0064  28 49 50 44 27 3f 56 44  1c 3d 19 41 0e 47 45 4e
r0080  4a 44 4c 3c 20 39 07 40  4b 50 3a 45 1d 4a 48 4a

items: (0 s, 60) (80 s, 76) (21 s, 82) (90 s, 63) (40 s, 73) (80 s, 68) (39 s, 63) (86 s, 68) (28 s, 61) (25 s, 65) (14 s, 71) (69 s, 78) (74 s, 68) (76 s, 60) (32 s, 57) (7 s, 64) ...
```

### 7.3 SpO2 (`0x01`)

Only empty answers were ever seen: a 13-byte head of zeros, item count 0, detail 0 (**Confirmed**), although the feature table lists all-day SpO2.

```
r0000  da ad da ad 01 26 00 04  00 0b 00 00 01 01 00 00
r0016  00 00 0d 00 00 00 00 00  00 00 00 00 00 00 00 00
r0032  00 00 00 00 00 00
```

A non-empty SpO2 record has the 13-byte head `h0..1` year, `h2` month, `h3` day, `h4..7` series start in minutes after midnight, `h8` data type, `h9..12` bytes of readings, and items `[minutes since previous][value]` (**Derived**: the official app's layout; a single reading was seen once).
Stress (`0x02`) has the same head and items (**Confirmed** by records of several days); a step of 255 with the value 0 is a gap.

### 7.4 Sleep (`0x07`)

The stored night the watch answers to `00 07 00 00 00`, 121 bytes: a 40-byte head and 56 bytes of detail (**Confirmed**):

```
r0000  da ad da ad 01 79 00 04  00 0f 00 00 07 00 00 00
r0016  1c 00 28 00 38 00 00 00  00 00 01 df 07 0b 10 16
r0032  3a df 07 0b 11 08 04 22  02 00 00 88 01 3d 00 5d
r0048  00 00 0e 07 07 45 51 1c  00 00 35 00 00 00 00 00
r0064  00 02 1c 03 16 02 13 04  08 02 1c 03 17 02 21 04
r0080  05 02 1e 03 0c 02 21 04  0b 02 1e 03 06 02 1c 04
r0096  0d 02 18 03 08 02 1a 04  05 02 23 03 07 02 1a 04
r0112  0b 02 26 03 0f 02 0e 04  08
```

| Field | Head offset | Bytes | Value |
| --- | --- | --- | --- |
| Version, data type | `h0..1` | `00 01` | version 0: a 40-byte head |
| Falling asleep: year, month, day, hour, minute | `h2..7` | `df 07 0b 10 16 3a` | 2015-11-16 22:58 |
| Waking: year, month, day, hour, minute | `h8..13` | `df 07 0b 11 08 04` | 2015-11-17 08:04 |
| Minutes from falling asleep to waking | `h14..15` | `22 02` | 546 |
| Awake minutes | `h16..17` | `00 00` | 0 |
| Light minutes | `h18..19` | `88 01` | 392 |
| REM minutes | `h20..21` | `3d 00` | 61 |
| Deep minutes | `h22..23` | `5d 00` | 93 |
| Wake count | `h24` | `00` | 0 |
| Light, REM and deep counts | `h25..27` | `0e 07 07` | 14, 7, 7 |
| `AWRR_STATUS` | `h28` | `45` | not read |
| Sleep score | `h29` | `51` | 81 |
| Not read | `h30..31` | `1c 00` | |
| Breath quality | `h32` | `00` | not read |
| Average heart rate asleep | `h33` | `35` | 53 |
| Average SpO2, average respiration, splice support and intervals | `h34..38` | zeros | not read |
| Not read | `h39` | `00` | |

Field names are the official app's (**Derived** from its schema).
A version-1 head is 61 bytes and adds the average HRV; the app reads the fields both share.

The item count (`r16..17`, 28) is the number of detail items: `[stage][minutes]` pairs in the night's order, `02 1c` (light, 28 minutes), `03 16` (deep, 22), and so on.
The stages add up to the head exactly: stage 2 to 392 (light), stage 3 to 93 (deep), stage 4 to 61 (REM), 546 in all, 22:58 to 08:04.
So the stage codes are 2 light, 3 deep, 4 REM (**Confirmed**), and 1 awake (**Derived**, from the official app's order; no awake stretch in this night).
The parser reads the times, the minutes per stage, the wake count, the score and the average heart rate asleep from the head, and the stages from the detail.
As in the official app, which checks nothing between head and stages, a night whose stages disagree with its head is read all the same, with the head's minutes, and the mismatch goes into the sync log; a stage code outside 1..4 reads as "other".
The night is stored under the day it ended, the morning of 2015-11-17.

### 7.5 Training (`0x04`): an example workout

In the example the watch hands over a workout as a 485-byte record: the sync header, a 112-byte head and 348 bytes of detail (**Confirmed** layout), decoded into session `session-1447609989`.
Every field below was checked for consistency: the detail is exactly 116 heart-rate bytes plus 116 two-byte pace values, the average pace equals duration divided by distance, the average step frequency equals steps divided by duration, and the end stamp equals start plus duration within 1 s.

```
r0000  da ad da ad 01 e5 01 04  00 03 00 00 04 00 00 00
r0016  00 00 70 00 5c 01 00 00  00 20 df 07 0b 0f 12 35
r0032  09 05 00 00 02 30 46 04  00 00 41 02 00 00 26 00
r0048  00 00 2c 03 00 00 79 85  52 72 79 00 00 00 00 00
r0064  00 c7 02 78 02 00 00 00  00 55 01 00 00 ec 00 00
r0080  00 00 00 00 00 00 00 00  00 00 00 00 00 00 00 00
r0096  00 00 00 00 00 00 00 00  00 00 00 00 00 74 00 00
r0112  00 74 00 00 00 00 00 00  00 d7 d6 48 56 00 00 00
r0128  00 00 00 00 00 00 00 00  00 52 56 5a 5c 5e 5a 5d
r0144  5d 61 66 64 65 68 68 6c  68 68 6c 6a 71 6f 6f 71
r0160  74 75 70 75 74 73 77 79  74 78 74 77 75 76 76 7b
r0176  7b 77 7a 7d 79 7b 7e 79  7d 7b 80 7d 7d 7f 7c 7d
r0192  7c 80 7c 82 7f 7e 7c 7f  82 81 82 7d 7e 82 82 83
r0208  7f 7d 82 80 83 83 82 81  82 84 83 7f 80 80 82 81
r0224  84 82 81 83 85 7f 82 80  84 85 82 82 84 80 81 83
r0240  84 85 84 84 81 7f 82 84  83 7f 85 80 83 b2 02 ba
r0256  02 c1 02 d9 02 d2 02 fd  02 fe 02 ec 02 ed 02 07
r0272  03 f1 02 0d 03 eb 02 0f  03 15 03 f4 02 04 03 0f
r0288  03 fe 02 10 03 fe 02 f1  02 f7 02 ec 02 ea 02 d5
r0304  02 c0 02 b8 02 c7 02 c7  02 b7 02 b5 02 b1 02 b1
r0320  02 95 02 a9 02 8c 02 8c  02 88 02 78 02 80 02 87
r0336  02 7e 02 7b 02 93 02 95  02 8e 02 9a 02 a9 02 a5
r0352  02 92 02 a8 02 c3 02 b1  02 cd 02 c5 02 db 02 c9
r0368  02 ea 02 e4 02 db 02 e2  02 ed 02 e0 02 0b 03 f8
r0384  02 10 03 15 03 05 03 12  03 0b 03 f9 02 09 03 fa
r0400  02 05 03 04 03 00 03 0e  03 ee 02 fd 02 ea 02 e4
r0416  02 d7 02 df 02 e2 02 d0  02 d5 02 bd 02 b9 02 be
r0432  02 9c 02 9c 02 b0 02 89  02 a2 02 89 02 a7 02 92
r0448  02 86 02 86 02 a0 02 94  02 99 02 99 02 9c 02 a9
r0464  02 ab 02 ae 02 a8 02 a7  02 c8 02 ae 02 c6 02 ce
r0480  02 cc 02 e6 02
```

Head layout for a 112-byte head (the only one this watch sends), with the values of this record:

| r | Field | Value | Confidence |
| --- | --- | --- | --- |
| 11..24 | sync header: data answer, type `0x04`, today flag 0, 0 items, head 112, detail 348, no "has next" | | **Confirmed** |
| 25 | layout version | `0x20` | **Confirmed** |
| 26..32 | start, watch local time: year (2), month, day, hour, minute, second | 2015-11-15 18:53:09 | **Confirmed** |
| 33..34 | heart-rate sample interval, s | 5 | **Confirmed** (116 samples x 5 s = 580 s) |
| 35 | connected to an app during the workout | 0 | **Derived** |
| 36 | start type | 2 | **Unknown** meaning |
| 37 | sport code | `0x30` = 48 | **Confirmed** value; IDO's sport type number (48 outdoor running and 18 yoga confirmed on a Fit100 M) |
| 38..41 | steps | 1094 | **Confirmed** |
| 42..45 | duration, s | 577 (9:37) | **Confirmed** |
| 46..49 | kcal | 38 | **Confirmed** |
| 50..53 | distance, m | 812 | **Confirmed** (the GPS track measures 810 m) |
| 54, 55, 56 | heart rate average, maximum, minimum, bpm | 121, 133, 82 | **Confirmed** (max and min match the series) |
| 57, 58 | step frequency average, maximum, steps per minute | 114, 121 | **Confirmed** (1094 steps / 9.62 min = 114) |
| 59, 60 | stride average, maximum, cm | 0, 0 | **Derived** |
| 61..64 | speed average, maximum (2 each) | 0, 0 | unit **Provisional** (hundredths of km/h) |
| 65..68 | km pace average, fastest, s per km (2 each) | 711, 632 | **Confirmed** (577 s / 0.812 km = 711) |
| 69..72 | pace-speed average, fastest (2 each) | 0, 0 | **Unknown** |
| 73..92 | time in five heart-rate zones, lowest first, s (4 each) | 341, 236, 0, 0, 0 | **Confirmed** (sum equals duration) |
| 93 | training effect | 0 | unit **Provisional** (tenths) |
| 94..95 | VO2max | 0 | **Derived** |
| 96..102 | unknown | zeros | **Unknown** |
| 103..104 | count: minute activity items (6 bytes each) | 0 | **Derived** |
| 105..106 | count: km splits (2 bytes) | 0 | **Derived** |
| 107..108 | count: mile splits (2 bytes) | 0 | **Derived** |
| 109..110 | count: pace items (2 bytes) | 116 | **Confirmed** |
| 111..112 | count: step-frequency items (2 bytes) | 0 | **Derived** |
| 113..114 | count: heart-rate items (1 byte) | 116 | **Confirmed** |
| 115..116 | count: paddle strokes (2 bytes) | 0 | **Derived** |
| 117..118 | count: paddle frequency (2 bytes) | 0 | **Derived** |
| 119..120 | count: treadmill frequency (2 bytes) | 0 | **Derived** |
| 121..124 | end stamp: seconds since 1970 on the watch's wall clock (local time read as UTC) | `0x5648D6D7` = 1447614167 = 19:02:47 local | **Confirmed** |
| 125..126 | count: real-speed items (2 bytes) | 0 | **Derived** |
| 127..136 | unknown | zeros | **Unknown** |

The detail carries the series back to back in this order: heart rate (1 byte), minute activity (6 bytes: steps, kcal, distance, 2 each), km splits, step frequency, mile splits, pace, paddle strokes, paddle frequency, treadmill frequency, real speed (2 bytes each), then interval phases until the end of the detail (4-byte phase head: type, repeat count (2), value count; then 5-byte values: type, value (4)).
Only the heart-rate and pace series have been seen with data (**Confirmed**); the order of the empty series and the interval phases are **Derived**.
The heart-rate and pace series sample every 5 s (the head's interval field says 5); minute activity samples every 60 s (**Derived**).

In this record: heart rate 82, 86, 90, 92, 94, ... 128, 131 bpm (`r137..252`), pace 690, 698, 705, 729, 722, ... 716, 742 s per km (`r253..484`).
The session id is `session-` followed by the start in Unix seconds: 18:53:09 at UTC+1 is 1447609989.

The empty training answer is the same header with a 112-byte head of zeros and no detail (137 bytes, [section 8.1](#81-the-empty-answer)).

### 7.6 GPS track (`0x05`): an example track

In the example the watch hands over the track right after the workout: a 1500-byte record with a 21-byte head and 1454 bytes of points (**Confirmed**).
It decodes into 290 points, one every 2 s (578 s, matching the workout's 577 s), on a closed loop whose length is 810 m against the workout's 812 m; the item bytes consumed equal the head's item size exactly.
That agreement confirms the coordinate encoding below.

Head layout:

| r | Field | Value | Confidence |
| --- | --- | --- | --- |
| 11..24 | sync header: data answer, type `0x05`, today flag 0, 290 items, head 21, detail 1454 | | **Confirmed** |
| 25 | layout version | `0x00` | **Confirmed** |
| 26..32 | start, watch local time | 2015-11-15 18:53:09, the workout's start | **Confirmed** |
| 33 | point interval, s | 2 | **Confirmed** |
| 34..35 | point count | 290 | **Confirmed** |
| 36..39 | size of all point items, bytes | 1454 | **Confirmed** |
| 40..45 | reserved | zeros | **Confirmed** |
| 46.. | point items | | **Confirmed** |

Point items, told apart by their first byte as the official app tells them apart: exactly `01` is an absolute point, `02`, `42`, `82` or `C2` an offset point, anything else no item (**Confirmed**):

```
absolute point, 9 bytes:  type 0x01 | lon word (2) | lon fraction (2) | lat word (2) | lat fraction (2)
    word:     bits 0..14 = degrees x 100 + whole arc minutes (DDDMM), bit 15 set = east (lon) / north (lat)
    fraction: ten-thousandths of an arc minute
offset point, 5 bytes:    type 0x02, bit 6 = longitude direction, bit 7 = latitude direction
                          | lon offset (2) | lat offset (2), ten-thousandths of an arc minute
```

Offsets are relative to the most recent absolute point, not to the previous point.
A set direction bit means east or north while the axis's last position is east or north of zero, and west or south while it is west or south of it: the official app flips the bit's meaning on a negative axis (**Derived** from its code; the example is north and east).
An offset of 0/0 is no position, not the anchor (**Derived** from its code), so the parser repeats the last position there.
The example has one absolute point and 289 offset points (types `0x02`, `0x42`, `0x82` and `0xC2`).
The example's absolute point, 47° 00.4321' N, 9° 00.8765' E (a placeholder position): the longitude word is `0x8000 | 900` = `0x8384` (stored `84 83`) with fraction 8765 = `0x223D`, the latitude word `0x8000 | 4700` = `0x925C` (stored `5C 92`) with fraction 4321 = `0x10E1`.
There is no altitude, no time stamp and no heart rate per point: point i belongs to start + i x interval.
An absolute point at 0/0 would mean no fix yet; the parser drops points before the first fix and repeats the last fix for later gaps (**Provisional**: the example has a fix from its first point).

Example record, header, head and the first points:

```
r0000  da ad da ad 01 dc 05 04  00 05 00 00 05 00 00 00
r0016  22 01 15 00 ae 05 00 00  00 00 df 07 0b 0f 12 35
r0032  09 02 22 01 ae 05 00 00  00 00 00 00 00 00 01 84
r0048  83 3d 22 5c 92 e1 10 42  1d 00 02 00 42 34 00 03
r0064  00 c2 49 00 04 00 c2 68  00 02 00 c2 80 00 00 00
r0080  c2 9a 00 06 00 c2 b1 00  08 00 c2 ca 00 07 00 c2
r0096  eb 00 0a 00 c2 03 01 0d  00 c2 1c 01 0f 00 c2 30
...
r1472  00 02 00 82 64 00 03 00  02 4e 00 02 00 82 31 00
r1488  00 00 82 1e 00 00 00 42  03 00 02 00
```

Read as items: `01 84 83 3d 22 5c 92 e1 10` (the absolute start point), then `42 1d 00 02 00` (29 east, 2 south of it), `42 34 00 03 00`, `c2 49 00 04 00` (73 east, 4 north), ... and finally `42 03 00 02 00` (3 east, 2 south of the start, under a metre from it).

### 7.7 One workout, two records

Training and GPS are separate fetches, linked only by time: a track belongs to the workout whose span contains the track's start, within 120 s, the nearest start winning (`SessionAssembler`).
In the example both records carry exactly the same start, 18:53:09.
GPS must be fetched after training in the same round so the track finds its workout; a track that arrives without its workout is kept until one does.

### 7.8 Pool swim (`0x06`)

The official app reads a pool swim as its own swimming activity, from a head of 34 bytes (version 1) or 48 bytes (version 2, with rests) (**Derived** from its code and schema).
The watch's only swim answer so far was empty: a 48-byte head of version 2, all zero (**Confirmed**).

| r | Field |
| --- | --- |
| 25..31 | start: year (2), month, day, hour, minute, second |
| 32 | version: 1, or 2 with rests |
| 33 | swimming type (pool or open water) |
| 34..35, 36..37, 38..39 | kcal, distance m, confirmed distance m |
| 40..41, 42..43 | lengths, duration s |
| 44..45, 46..47, 48 | average SWOLF, total strokes, stroke style |
| 49..50, 51..52, 53..54 | pool length m, average pace, average stroke frequency |
| 55..58 | bytes of laps |
| 59..60, 61..62, 63..64 | version 2 only: whole duration s, rest s, pool length hundredths |
| 65..72 | version 2 only: reserved |

Laps follow as 15-byte items: SWOLF, stroke style, strokes (2), duration (2), distance (2), stroke frequency, pace (2), stop time (2), difference time (2).
An answer with neither detail nor start is empty; a swim with a start and no laps is a swim.
The app decodes a swim into a pool-swimming session with its laps (`SwimRecordParser`); if the watch also hands over a workout with the same start, the swim's details join that workout instead of making a second session.
Whether the watch sends a workout (`0x04`, sport 54), a swim, or both for one swim is **Unknown**: swim two minutes with "Pool swimming" and sync.

## 8. Empty answers, silence, and the data-held indicator

### 8.1 The empty answer

For a type it holds nothing of, the watch answers normally, with a header that announces a head of the type's usual size and no detail, and a head of zeros (**Confirmed**):

| Type | Empty record | Header (p0..13) |
| --- | --- | --- |
| Training `0x04` | 137 bytes | `00 04 00 00 00 00 00 70 00 00 00 00 00 00` (head 112) |
| GPS `0x05` | 46 bytes | `00 05 00 00 00 00 00 15 00 00 00 00 00 00` (head 21) |
| SpO2 `0x01` | 38 bytes | `00 01 01 00 00 00 00 0d 00 00 00 00 00 00` (head 13) |
| `0x0E` | 39 bytes | `00 0e 00 00 00 00 00 0e 00 00 00 00 00 00` (head 14) |

An answer is empty when its detail size is 0 and, for training and GPS, the start year (`r26..27`) is 0.
A head with a nonzero date and no detail would be a session with a summary and no series, not an empty answer.
An empty answer is a successful sync of that type: record it as "the watch had none", close the type, and move on without asking again.

### 8.2 Total silence

Sleep asked as `0x09` was answered with nothing at all in every observation: zero frames, the link staying up, until the 15 s fetch timeout (**Confirmed**).
It was read as "no sleep recorded" until the watch had been worn two nights and still nothing came; the same night was answered at once when asked as `0x07` ([section 7.4](#74-sleep-0x07)).
So total silence means the watch does not serve that request, not that it holds nothing; `0x09` is no longer asked.

The rule stays: a daily type that gets no frame at all is reported as not answered (never as "none recorded"), gets one blind close, the watch gets 4 s of silence, and the round goes on; it does not reconnect for it.
Only when the watch then also stops answering the next type is the silence taken for a hang after all.
Silence for training or GPS is always a stall: the watch answers those with an empty answer.
In the history phase, a stored fetch left silent ends that type's stored records for the sync; a second silence in a row ends the phase.

### 8.3 The data-held indicator

The watch answers the announcement (frame `0x0005`) with a 5-byte payload whose first bytes are a little-endian count (**Confirmed** values):

| When | Announced types | Answer payload | Value |
| --- | --- | --- | --- |
| First sync | `08 04 05 09 03 01` | `46 07 00 00 00` | 1862 |
| First sync, reconnect | `09` | `46 07 00 00 00` | 1862 |
| A later sync | `08 04 05 09 03 01` | `92 07 00 00 00` | 1938 |
| A later sync, reconnect | `09` | `92 07 00 00 00` | 1938 |
| A "Get all workouts" round | `04 0d 0e 15 05` | `2e 09 00 00 00` | 2350 |

Our reading (**Derived**): it is the size in bytes of the data the watch holds for the app.
It does not depend on which types are announced.
It grows with the day's readings: from the first to the later sync it grew by 76 bytes while the steps and heart-rate records grew by 74 bytes.
It does not drop when data has been fetched and closed: it read 1938 both before the round and at the reconnect 75 s later, after steps and heart rate had been synced, so it counts what the watch holds, not only what is new.
It was never seen while a workout was waiting, so whether a pending workout raises it is **Unknown**; once that is known, it can tell the app whether a workout is waiting before any fetch.
The code reads it (`StoredDataSize`), reports it with the sync and logs it as "the watch reports N byte(s) of stored data"; it never uses it to skip a fetch.

## 9. What the watch does not provide

| Not provided | Evidence | Confidence |
| --- | --- | --- |
| Altitude (per point or as ascent and descent) | No altitude field in the training layout or the GPS items; the official app uploads ascent, descent and point altitude as empty for this watch. | **Derived**, consistent with the observed records |
| Manual laps | No lap field in the training layout; the official app passes no laps for this watch. Splits per km and per mile exist as series. | **Derived** |
| Body energy (battery-style energy score) | The official app's sync capabilities for this watch do not include it. | **Derived** |
| Respiratory rate | Same as body energy. | **Derived** |
| Power and running dynamics | Not in the training layout. | **Derived** |
| Time stamp, heart rate or altitude per GPS point | GPS items carry only position; time follows from start and interval. | **Confirmed** |
| A request for a specific or an already-synced workout | See [section 10](#10-a-workout-is-handed-over-only-once). | **Derived**, consistent with every observation |
| A second way to read handed-over records (V2 health, short command `0x08` on `0x0AF1`) | Not used: the watch maker's SDK selects V3 only for this watch's tables; its "offset" is an item offset inside today's record; the official app never sends it (the same analysis). Whether the firmware still has a V2 handler is **Unknown**; the app never writes to `0x0AF1` (its one-shot V2 diagnostics were removed in 1.0.0). | **Confirmed** for the SDK's choice, **Derived** for the rest |
| External heart-rate straps | The firmware offers no sensor pairing; the "peripherals" feature flags concern scales and similar accessories. | **Derived** |
| Fast GPS fixes without assistance data | The official app pushes satellite prediction data to the watch; without it the first fix is slower, accuracy is unchanged. The app sends it too ([section 3.5](#35-gps-assist-data-the-file-transfer-d1)), from a source that is not an official free one. | **Derived** |

## 10. A workout is handed over only once

When an app fetches a workout and its track, the watch marks them as handed over and never offers them again (**Derived**, consistent with every observation).
No source has a request by index, by date, or for "send everything again": not the official app's full command list, not the watch maker's public developer material, not Gadgetbridge.

Observations line up with this:

- Early syncs: training and GPS answered empty, although the user had recorded an outdoor activity at midday.
  The daily records still show it (a burst of steps within half an hour, and 5-second heart-rate sampling, which the watch uses during workouts).
  The official app had most likely collected it earlier.
- A fresh activity was recorded, and the first training fetch of the next sync returned it (485 bytes in the example) and the GPS fetch its track (1500 bytes).
- The following "Sync now" brought only daily data, and "Get all workouts", run twice with every variant, found no workout and no track.
- The watch's own history screen can still list a workout that was handed over: that list is separate from what the watch hands to an app, which never receives a handed-over record again.

Further observations show the other half: the watch keeps a queue of workouts not handed over yet, and says so in the close answer ([section 6.4](#64-the-sync-answer-header)).
One round received the first queued workout (2015-11-16 in the example records) and its close answer said "has next" 1; the round of that build read "has next" from the data answer, where it is always 0, and asked nothing more.
The next round received the next one, of 2015-11-18, and its close answer said 0.
The round now asks again while the close answer says "has next" 1, so every workout the watch holds for the app comes in one sync, each with its track (up to 9 in the round and 14 more in the history phase, the rest in the next sync); the separate "Get all workouts" mode is retired.

Consequences for the rebuild:

- Save a workout and its track the moment they arrive, raw bytes first, before anything else can fail; there is no second chance.
  The app writes every record to its raw journal and its database, both forced to storage, before the close goes out, and a save that fails ends the sync with no close, so the watch keeps the record.
- Never treat "empty" as a reason to ask again differently (rule 8); it costs requests and cannot bring a workout back.
- Keep every raw record, decoded or not, so a better parser can re-read it later without the watch.
- Tell users that a workout collected by another app (such as the official one) cannot be fetched again.

**Another client takes the records first** (**Derived**, consistent with every record of the syncs that showed it).
The watch serves its queues to whichever client fetches and closes them; a record that client closed is never served again, to this app or any other.
In the case that showed it, several workouts were recorded over a few days since the last finished sync, the last of them shortly before a sync.
That sync received only the last workout: its close answer said "has next" 0 (no follow-up fetch went out: the training answer carried frame sequence 3 and the heart-rate answer 9, as in a round without one), and its history phase received no stored day although the last finished sync was days earlier.
A second sync two minutes later, on a fresh connection, found training, GPS and pool-swim queues empty (`00 04 00 00 00`, `00 05 00 00 00`, `00 06 00 00 00`, each closed with "has next" 0) and every stored queue empty.
So the watch held neither the earlier workouts nor the days in between: another client (most likely the official app, or the watch paired with another phone) had fetched and closed them before the last workout ended.
The daily totals stayed right, because the running day is served whole on every flag-1 fetch.
The last workout's head byte `r35` (connected to an app during the workout, **Derived**, [section 7.5](#75-training-0x04-an-example-workout)) was 1, while every earlier workout had 0: a hint that another app was connected during it, since this app connects only for a sync.
Nothing on the watch can bring such records back; asking again with other flags or codes would only break rule 8.
The app now names the missed days after such a sync ([section 6.5](#65-the-history-phase-stored-days-and-nights)), and `EmptyWorkoutQueueReplayTest` pins the second sync: an empty queue is asked once and never again in that sync.

## 11. Code map and where the code differs

Where each part lives in `core/protocol` today:

| Topic | Code |
| --- | --- |
| GATT UUIDs, name prefix, MTU request | `link/Fit100Gatt.kt` |
| Connection setup, notification pump | `link/WatchConnector.kt`, `link/GattTransport.kt`, app `ble/AndroidGattTransport.kt` |
| Short packets, piece reassembly | `frame/ShortPacket.kt` (`ShortPacket`, `NotificationDecoder`) |
| V3 frames, pieces, CRC | `frame/V3Frame.kt`, `frame/Crc16.kt` |
| Every request that can be expressed, type codes, sync plan | `sync/IdoCommands.kt` (`ConnectCommand`, `SyncRequest`, `SyncDataType`) |
| Connect sequence, feature tables | `sync/WatchHandshake.kt` |
| Language and units (section 3.6): the language codes, their feature-table bits, the choice from the phone's locale | `sync/WatchLanguage.kt` (`WatchLanguage`, `PhonePreferences`), `ConnectCommand.GetUnits` and `SetUnits`, `WatchHandshake` (read, then set only on a difference) |
| Pacing values | `sync/Pacing.kt` |
| One connection: the one gate for every write, timeouts, abort, event listener and acknowledgement, 244-byte cut | `sync/WatchSession.kt` |
| What one sync may ask for: once per type, follow-ups of workouts and tracks only on a close answer's "has next" 1, one retry, the stored days only after the round and only on "has next" 1, at most 14 | `sync/SyncLedger.kt` |
| Sync round, workout and track queues, recovery, empty and silent types | `sync/WatchSync.kt` |
| The history phase after the round (section 6.5) | `sync/HistoryPhase.kt` (`HistoryPhase`, `HistoryResult`) |
| Days the watch no longer held since the last finished sync (another app took them, section 10) | `sync/MissedDays.kt` |
| GPS assist data (section 3.5): the `.pgl` header, the `EPO.DAT` merge, the `D1` transfer's bytes, and the push in batches of pieces | `assist/AssistFiles.kt`, `assist/AssistTransfer.kt`, `WatchSession.pushAssistFile`; app `assist/AssistData.kt` (download, checksum, cache, when an update is due), `sync/WatchSyncManager.kt` |
| What a record is a copy of (its identity), empty answers, the kind a kept record has | `parse/RecordIdentity.kt`, `parse/KeptKind.kt` |
| What the phone keeps: superset rules for days, nights and readings | `core/model` `DailyActivity.kt`, `DailyHealth.kt` (`covers`, `mergedOnto`); `core/data` `TrainingRepository.kt` |
| Sync header, record reassembly | `parse/SyncAnswerHeader.kt`, `parse/SyncRecordAssembler.kt` |
| Daily, training, GPS and pool-swim layouts | `parse/DailyRecordParser.kt`, `parse/ActivityRecordParser.kt`, `parse/GpsRecordParser.kt`, `parse/SwimRecordParser.kt` |
| Track to workout join | `parse/SessionAssembler.kt` |
| Units, sport codes | `core/model`: `WatchUnits.kt`, `Sport.kt` (`IdoSportCatalog`) |

Where the earlier code and the evidence in this document differed; the rebuilt connect and sync layer follows the document (status after each item):

1. **Watch events between exchanges are lost.**
   The link drops notifications that arrive while no exchange listens, so the `07 40 37` event that follows every announcement was never acknowledged.
   Listen for events for the whole connection and acknowledge each one before the next request.
   **Closed**: one listener per connection (`WatchSession`) hears every notification; each event is acknowledged after the answer it came with and before the next request.
2. **Variant retries for workouts and tracks.**
   `SyncDataType.TRAINING` and `GPS` ask once more with today flag 1 after an empty answer; that never returned data on this watch.
   Ask once with flag 0.
   **Closed**: each type has exactly one code and flag, and the ledger admits one fetch per type and sync (follow-ups only while "has next" is set, one more attempt only after a stall).
3. **Training answer codes and the 118-byte layout.**
   The code accepts `0x0D` and `0x0E` answers and decodes a 118-byte head for them; this watch never sends either for a workout (`0x0E` came back as an empty 14-byte head).
   Keep the parser tolerant, but never request those codes.
   **Closed**: `0x0D`, `0x0E` and `0x15` cannot be requested at all; answers carrying them are still accepted and decoded or kept raw.
4. **Write size.**
   Writes are cut at MTU - 3, which was 514 bytes on the test phone; cut at 244 bytes (rule 13).
   **Closed**: requests are cut at 244 bytes whatever the link allows, and a larger piece is refused.
5. **Comments that say "provisional" for facts now confirmed.**
   The observed records confirm the GPS coordinate encoding, the heart-rate daily layout (seconds steps, `0xFF` = 255 s without a reading), the 112-byte training layout including the end stamp, and the CRC variant the watch sends.
   Still unconfirmed: the speed and training-effect units, most sport codes, the SpO2 and stress layouts, and multi-frame records; the sleep layout and the "has next" behaviour are confirmed as well.
   **Closed**: the notes in `GpsRecordParser`, `ActivityRecordParser`, `DailyRecordParser` and `V3Frame` now say what is confirmed.
6. **Fields not read yet.**
   Steps item bytes 4..5 (active kcal) and the steps head totals (`h8..29`) were not read; the data-held indicator was not read on `main`.
   **Closed**: the data-held indicator is read, reported and logged, and the daily calories are the active kcal of item bytes 4..5.
   The head totals stay unread, because they equal the sums the parser already forms.
7. **"Has next" read from the data answer.**
   The round read byte 13 of the data answer, which this watch always sets to 0, so it never asked for a second workout although the close answer said "has next" 1 ([section 6.4](#64-the-sync-answer-header)).
   **Closed**: the close answer is read; workouts and tracks drain their queue, and the stored days and nights follow in the history phase.
8. **Sleep asked as `0x09`.**
   This watch never answers `0x09`; it costs 21 s of every sync and brought no night.
   **Closed**: sleep is asked as `0x07`, and its head and stages are read ([section 7.4](#74-sleep-0x07)).
9. **Sport codes.**
   `IdoSportCatalog` mapped 9, 10, 11 and 12 as the watch's fitness, indoor cycling, elliptical and treadmill, and had no code for Pilates, Cross training and Bodybuilding.
   Seen on a Fit100 M: `0x30` (48, outdoor running) for an outdoor run, and `0x12` (18) for a session started as Yoga, which confirms the numbering.
   **Closed**: the catalog maps the 17 codes Decathlon's Hub sends the watch as its sport list (Fitness 39, Pilates 32, Cross training 101, Bodybuilding 110 among them); 9, 10, 11, 12, 33 and 66 stay mapped by their IDO name only.

## 12. Open questions

Each one needs an on-device observation, gathered within the rules of [section 1](#1-freeze-safety-hard-rules) (a normal, gentle sync), never by probing.

1. What exactly triggered the two hangs.
   A BLE trace (Android's Bluetooth HCI snoop log) of a hang would settle it.
2. Whether the data-held indicator rises when a workout is waiting.
   One sync log of a round that returns a workout answers it.
3. The sport code table: the 17 codes come from the official app's sport list; 18 (yoga) and 48 (outdoor running) are confirmed on the watch, and one workout of each other sport would confirm the rest (code at `r37`).
4. Units of speed, pace speed and training effect: a faster outdoor run with a non-zero training effect.
5. An SpO2 record with readings (all-day SpO2 enabled on the watch), and a night with an awake stretch, to confirm stage code 1.
6. A record that spans several frames, if the watch ever sends one (likely for a long workout).
7. Whether the watch accepts writes larger than 244 bytes (only if a feature ever needs it).
8. The meaning of event types `0x0018` and `0x0037`, the unknown head bytes, and the model-number string of the Device Information service.
9. What the watch answers to sleep asked with flag 1 (`00 07 01 00 00`): last night, or an empty answer once the night is stored.
10. Whether a stored queue ever holds the running day: the history phase saves and closes such a record and asks no more of the type; check on the next day that the day comes again complete.
11. Whether a flag-1 close with "has next" 0 always comes with an empty stored queue; if it does, the history phase may skip such a type and save about 5 s per type and sync.
12. Whether the watch keeps empty stored days (the SpO2 close said "has next" 1 while every SpO2 answer was empty): the phase ends a type at an empty answer, so such days drain one per sync.
13. Whether the caps (14 stored records per type, 8 further workouts, 5 minutes) can be raised once on-watch runs show the longer drain is as gentle.

## 13. Sources

This document rests on our own observations of a Fit100 M over Bluetooth LE: the connect sequence, the sync round and the records the watch hands over, gathered in gentle on-device syncs with this app and its test builds.
It also rests on our own notes on the behaviour of the official app, as described in the sections above, and on the public format specifications of the standards the watch uses (the Bluetooth GATT profiles, CRC-16/CCITT-FALSE and the file formats the app exports and imports).
Example records are synthetic.
