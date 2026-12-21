# EgoPhone

**A smartphone pneumonia self-exam for people with chronic lung disease.** EgoPhone measures key chest-exam findings (egophony, crackles, respiratory rate) with the phone's own two microphones and motion sensors, and compares each day with the user's **own baseline** instead of with other people.

CSED404 Mobile & Ubiquitous Computing (POSTECH, Fall 2026) term project, Team CSH.

> Research prototype. EgoPhone does not diagnose pneumonia.

## Core idea: dual-mic self-calibration

When the phone's bottom edge is pressed on the chest, the bottom mic hears the voice **through the body** and the top mic hears the **original voice in the air**. The per-band ratio between them (the transfer gain) cancels how loudly or at what pitch the user speaks, so measurements at different sites, sides and days become comparable. Pneumonia (consolidation) is usually one-sided, so the app compares symmetric left/right sites of the same person.

Prior work on vocal resonance (Thomas et al., IEEE EMBC 2018) used an electronic stethoscope, compared patients against healthy people, and set voice loudness aside because it varies across speakers. EgoPhone addresses that with a per-recording reference from the second mic.

## v0.3: on-device flip check (December)

The app now runs the whole loop on the phone: guided recording, analysis, quality check,
personal baseline and result.

- **Home** (`HomeActivity`): choose who is checked (myself, or my child with a caregiver holding
  the phone), last result, baseline progress, trend chart.
- **Flip check** (`FlipCheckActivity`): "ee" with the bottom edge on the chest, the phone detects
  the 180° turn with its rotation sensor, "ee" with the top edge, then the result. Spoken guide,
  per-recording quality gate (too short, too quiet, distorted).
- **Analysis on the phone** (`Dsp`, `FlipAnalyzer`, `Baseline`): the same band gains, flip
  correction (`Hb = (normal + flipped) / 2`, `k = (normal - flipped) / 2`) and baseline rule as
  the Python pipeline. On the same synthetic recordings the two agree within 0.1 dB.
- **Research recorder** (`MainActivity`): the v0.2 screen, unchanged, one tap from Home.
- English by default, Korean when the phone is set to Korean.

The child mode shortens the recording and leaves out the 100-200 Hz band (children's voices are
higher). Because a caregiver holds the phone, it also offers two sites on the lower back, where
the lower lobes are heard and which a person cannot reach alone. It has not been tested on children.

Study protocol and analysis: `docs/flip_study.md`, `python -m egophone.flip <sessions> out/`.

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
- **Daily exam** (v0.2): a guided 11-step sequence (about 5 min) that records every site and task in a fixed order, with a "usual / unwell" flag for the personal baseline
- Remembers the audio source and chest channel found with Mic check
- Tasks (`ee`, `ah`, `hum`, `deep`, `quiet`, `rr`, `background`, `cough`, `blow`) with a 3-s delayed start, a sync beep, and early stop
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

Also: crackle candidates per minute (deep breathing), cough features (number of coughs, chest-minus-air level that tells the user's own cough from someone else's, and a transfer index with the cough as a broadband test signal).

**Personal baseline** (`python -m egophone.baseline <sessions_dir> <out>`): averages each day's recordings per site and task, builds a baseline from the days marked "usual", and flags a day as *changed* when it leaves the 95% day-to-day range (smallest detectable change, SDC = 1.96 · sd · √(1 + 1/n)). See `docs/daily_exam.md`.

The tests in `analysis/tests` run on synthetic signals only. They check that the code does what it should; they are not physiological results.

## Status

- [x] Recorder app (first version)
- [x] Analysis pipeline with synthetic tests
- [x] Galaxy S10 5G: two mics record separately (CAMCORDER source)
- [x] App v0.2: daily exam mode; analysis: personal baseline, crackle candidates, cough features
- [ ] Daily recordings for at least 7 days (`docs/daily_exam.md`)
- [ ] Crackle detector (ICBHI / KAUH)
- [ ] On-device analysis and finding-level report
