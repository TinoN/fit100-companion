# Fit100 Companion

A standalone, local-first, clean-room companion app for the Decathlon Fit100 M watch, for Android.

Your training belongs to you.
Fit100 Companion reads the watch directly over Bluetooth and keeps everything on your phone.
There is no account and no cloud, and nothing is ever sent to Decathlon or anyone else.

Fit100 Companion is an independent interoperability project.
It is not affiliated with, endorsed by, sponsored by, or connected to Decathlon.
"Decathlon" and "Fit100" are trademarks of Decathlon; they are used here only descriptively, to say which watch the app works with.
See [NOTICE](NOTICE).

## Features

- **Sync with the watch** over Bluetooth: workouts with their GPS routes, steps, sleep, heart rate, blood oxygen and stress, including the earlier days the watch still holds.
  Sync now with one tap, or once a day in the background.
- **The watch in your language**: every sync checks the watch's language and, when it differs, sets the phone's (when the watch has it, otherwise English), with the phone's clock format.
- **Dashboard** with daily steps, calories, distance, active time and goals, for today or any earlier day.
- **Session analysis**: heart-rate, pace, cadence and speed curves, per-kilometre splits, heart-rate zones, and a map of outdoor routes.
- **Calendar** of your training history, and editable daily goals.
- **Sleep, heart rate and VO2max** trends from the watch's own values.
- **Live heart rate** from the watch, with recordings kept on the phone.
- **Meditation timer** with gongs in one of two tones, an optional Metta part, and every sit in the calendar.
- **Import** of GPX, TCX and FIT files, one, many or a whole folder, so history recorded elsewhere lives on the phone too.
- **Complete export** of a session as FIT, TCX, GPX or a lossless JSON archive, not just the route.
- **Several activities at once**: pick them in the list and share one file each, in one format - all at once, or one by one for apps such as Signal that take only one file.
- **Export of everything at once**, and a **full backup** the app restores without loss.
- **GPS assist data** for faster GPS fixes, sent to the watch after a sync when the last update is a day old, or when you tap "Update now".

## Your data stays on your phone

The app uses the network in two optional ways only:

- **Map background**: when you turn it on, route maps load OpenStreetMap tiles, so the tile server sees which map area is shown, never your track.
- **GPS assist data**: once a download address is set up, when you tap "Update now" or after a sync that finds the data a day old or never sent, the app downloads four public satellite-orbit prediction files anonymously over HTTPS; nothing about you or your watch is sent, and the request carries no app name.
  The source is Rx Networks' StarCourse service, a third-party commercial service; it is not an official free source and may change or stop working.
  - The feature needs a data source first: the app comes without one.
    In Profile, on the GPS assist card, "Read address from IDO's SDK" reads it with one tap from IDO's own public SDK on GitHub, or "Enter address by hand" takes it pasted in.
    The app keeps it on the phone from then on, and says plainly when GitHub cannot be reached or the file no longer holds the expected address.
  - This address is the device maker IDO's own publicly published endpoint for that service, in its open-source SDK.
    Using it is your own choice; this project does not include, host or redistribute it.
  - Reading the address fetches one public file from GitHub (raw.githubusercontent.com), only when you tap the button.

Without either, the app makes no network requests at all.

## Install the APK

1. On your Android phone (Android 8 or newer), allow installing apps from unknown sources: Settings, then Apps, then Special app access, then "Install unknown apps", and allow your browser or file manager.
   Android may instead ask for this permission when you open the APK in step 3.
2. Download the latest APK (`fit100-companion-<version>.apk`) from the [Releases page](https://github.com/TinoN/fit100-companion/releases) to the phone.
3. Open the downloaded file and tap "Install".
4. Open Fit100 Companion.
5. In Profile, tap "Pair watch", choose your Fit100 M, and confirm the PIN shown on the watch.

The APK is a release build signed with the project's own key, not a Play Store release.
To update, install the newer APK over the old one: your data stays.
An APK signed with another key, such as an earlier debug build, cannot be updated in place: make a full backup in Profile, uninstall it, install the new APK and restore the backup.
Profile, under About, shows the version and its build date, for example "Version 1.0.0 (2026-01-31)".

## Bluetooth security of the watch

The Fit100 M gives up data over Bluetooth without any pairing.
In a test, a device that had never been paired with the watch could read its live heart rate, with no pairing and no authorization.
So the watch's Bluetooth data is readable by nearby devices.

## Building

Requirements: JDK 17 and an Android SDK with platform 37.

```sh
./gradlew build                 # all tests, lint, debug and release builds
./gradlew assembleDebug         # app/build/outputs/apk/debug/app-debug.apk
./gradlew test                  # unit tests only
```

The version name follows semantic versioning; the version code is the build date (`yyyyMMdd`).
A signed release APK needs a properties file outside the repository with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`: `./gradlew assembleRelease -Pfit100.releaseSigning=/path/to/signing.properties` (or the environment variable `FIT100_RELEASE_SIGNING`); without it the release build is unsigned.
The FIT tests decode every file with Garmin's reference FIT SDK, used only as a test dependency and never shipped in the app.
[`docs/development.md`](docs/development.md) has the detailed feature notes, the rules that keep the watch safe, and the project layout; [`docs/fit100-protocol.md`](docs/fit100-protocol.md) describes the watch's protocol.

## Clean room

All code, text and images in this repository are written for this project.
The record layouts come from our own written description of the watch's data, and the export formats from their public specifications.
No code, schema files, images, branding or design elements of the official app are used.
The activity pictograms are drawn in code for this project, and the sample routes are made-up loops.

## License

The source code is available under the [PolyForm Noncommercial License 1.0.0](LICENSE): you may use, change and share it for any noncommercial purpose.
Commercial use is not permitted under this license.
The bundled assets are listed with their licenses in [ASSET-LICENSES.md](ASSET-LICENSES.md).

🤖 built in cooperation with Claude
