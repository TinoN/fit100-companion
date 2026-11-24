# Asset licenses

Fit100 Companion is our own work.
Each bundled asset is listed below with where it came from and under which license it ships; an asset from a third party is checked to be free to bundle before it is added.

## Gong sound

- **File in the app:** `app/src/main/res/raw/gong.wav`, played for the meditation timer's gongs.
- **What it is:** a struck singing bowl, synthesized: a fundamental of 392 Hz and two of a bowl's inharmonic partials, each a slowly beating pair of sines dying away exponentially, with a soft 6 ms strike and a smooth fade to silence; WAV, 16-bit PCM, mono, 44.1 kHz, 2.8 s.
- **Author:** our own work, made by `tools/make_gong.py`, which uses only the Python standard library and no randomness, so it writes the same bytes every time.
- **License:** the same as the app; no third-party material is in it.
- **Checksum of the bundled file:** SHA-256 `00e025021103821a1e4320311d93042bc40419ec48d09d2d369f853140740ba9`.
- **History:** it replaces a public-domain recording of a singing bowl from Wikimedia Commons (`SingingBowl1.ogg`), which was 12.8 s long and noisy on a phone speaker; that recording is no longer bundled.

## App and notification icons

- **Files in the app:** `app/src/main/res/drawable/ic_launcher_foreground.xml` (with `app/src/main/res/mipmap-anydpi/ic_launcher.xml`), `app/src/main/res/drawable/ic_stat_watch.xml` and `app/src/main/res/drawable/ic_stat_meditation.xml`.
- **What they are:** vector drawables of a few lines each: a ring with a pulse line (the launcher icon), a watch outline and a seated figure (the status bar icons).
- **Author:** our own work, drawn as path data for this project; no icon set, font or third-party artwork is used.
- **License:** the same as the app.

## Activity pictograms

- **Where:** drawn in Kotlin code at run time for this project; no image files are bundled for them.
- **License:** the same as the app.
