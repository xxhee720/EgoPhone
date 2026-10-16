# EgoPhone

**A smartphone self-exam for pneumonia.** EgoPhone turns a phone into a physician's hands and ears: it measures key chest-exam findings (egophony, crackles, respiratory rate) with the phone's own microphones and motion sensors.

CSED404 Mobile & Ubiquitous Computing (POSTECH, Fall 2026) term project, Team CSH.

> Research prototype. EgoPhone does not diagnose pneumonia.

## Core idea: dual-mic self-calibration

When the phone's bottom edge is pressed on the chest, the bottom mic hears the voice **through the body** and the top mic hears the **original voice in the air**. The per-band ratio between them (the transfer gain) cancels how loudly or at what pitch the user speaks, so measurements at different sites, sides and days become comparable. Pneumonia (consolidation) is usually one-sided, so the app compares symmetric left/right sites of the same person.

Prior work on vocal resonance (Thomas et al., IEEE EMBC 2018) used an electronic stethoscope, compared patients against healthy people, and set voice loudness aside because it varies across speakers. EgoPhone addresses that with a per-recording reference from the second mic.

## Repository layout

```
android/     EgoPhone Recorder app (Kotlin, Android Studio)
analysis/    Python analysis pipeline + synthetic tests
docs/        Test protocols and notes
```

## Android app (`android/`)

Open the `android/` folder in Android Studio and run on a phone (minSdk 26).

- Records 48 kHz 16-bit **stereo** audio (selectable source: UNPROCESSED, VOICE_RECOGNITION, CAMCORDER, MIC)
- Mic check with live per-channel levels to find the channel touching the skin
- Logs linear acceleration, gravity, gyroscope and accelerometer at the fastest rate on a `HandlerThread`, in the Assignment #1 CSV format `class,timestamp_us,x,y,z`
- Guided tasks (`ee`, `ah`, `hum`, `deep`, `quiet`, `rr`, `background`) with a 3-s delayed start, a sync beep, and early stop
- Saves one folder per recording and exports all sessions as a zip

Session folder:

```
<yyyyMMdd_HHmmss>_<participant>_<position>_<side>_<task>/
    audio.wav     stereo PCM
    meta.json     task, position, side, chest_channel, audio source, device, mic list, timing
    linear.csv, gravity.csv, gyro.csv, accel.csv
```

## Analysis (`analysis/`)

Requires Python 3.10+, numpy, scipy, matplotlib.

```
cd analysis
python -m tests.test_pipeline                    # synthetic checks
python -m egophone.report <sessions_dir> <out>   # analyse exported sessions
```

Features per recording: voiced segments (from the air mic), H1 transfer function air→chest with coherence gating, band gains (100–3200 Hz), per-band chest SNR, an egophony index (400–1600 Hz gain minus 100–400 Hz gain), LPC formants, and respiratory rate from the IMU. Left/right pairs give per-band asymmetry.

On synthetic signals, changing the speaker's pitch and loudness moves the dual-mic egophony index by about 0.1 dB, while a chest-only, max-normalised spectrum (as in prior work) moves by about 15 dB. This is a simulation check of the method, not a physiological result.

## Status

- [x] Recorder app (first version)
- [x] Analysis pipeline with synthetic tests
- [ ] Feasibility recordings on real phones (`docs/feasibility_test.md`)
- [ ] Crackle detector (ICBHI / KAUH)
- [ ] On-device analysis and finding-level report
