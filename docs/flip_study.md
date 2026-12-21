# Flip study: recording protocol and analysis (final sprint, Dec 21-26)

Goal: answer three questions with real recordings.

1. Is the mic mismatch `k` stable, and does the flip make the index steadier from session to session?
2. Does the index move when the body is changed on purpose (lung volume, load on the chest)?
3. Which frequency bands can be trusted on this phone?

## Recording with the research recorder (v0.2 screen)

Quiet room, case off, source `CAMCORDER`, manual mode, 10 s, one long steady "ee".
Mark the spot on the skin. Type the code below into **Participant**.

| Code | Meaning |
|---|---|
| `s1-N1`, `s1-N2` | repeat session 1, normal (bottom mic on the chest), 1st / 2nd |
| `s1-F1`, `s1-F2` | repeat session 1, flipped 180° (top mic on the chest) |
| `IN1`..`IN3` / `EX1`..`EX3` | right after a full inhale / after breathing out |
| `NL1`..`NL3` / `LD1`..`LD3` | no load / water bottle pressed on the chest |
| `BG-N`, `BG-F` | silent background, normal / flipped |

**A. Repeat session** (8 clips, about 5 min; 3 per day, at least 30 min apart). Lift the phone and
put it back on the mark for every clip.

1. `upper_chest` `L`, `ee`: `s1-N1`, `s1-F1`, `s1-N2`, `s1-F2`
2. `upper_chest` `L`, `ah`: `s1-N1`, `s1-F1`
3. `lower_side` `R`, `ee`: `s1-N1`, `s1-F1`

**B. Induced change** (14 clips, once a day). `upper_chest` `L`, normal orientation, `ee`.
Do not lift the phone inside this block.

1. `IN1`, `EX1`, `IN2`, `EX2`, `IN3`, `EX3`
2. `NL1`, `LD1`, `NL2`, `LD2`, `NL3`, `LD3`
3. task `background`: `BG-N`, then flipped `BG-F`

## Recording with the app (v0.3 flip check)

Each flip check saves a normal and a flipped folder whose `meta.json` carries `orientation`,
`condition`, `flip_id` and `profile`, so no code has to be typed. Test conditions are under
"Test condition (research)" on the first screen of the check.

## Analysis

```
cd analysis
python -m tests.test_flip                      # synthetic check with known answers
python -m egophone.flip <sessions_dir> out/    # real recordings
```

Outputs in `out/`: `summary.md`, `results.json`, `clips.csv`, `fig_bands_*.png` (gains and k),
`fig_idx_*_*.png` (naive vs flip-corrected spread), `fig_induced_*.png`, `fig_reliability.png`.

Reading the result honestly:

- The naive and the flip-corrected spread are compared with **two clips each**, so the flip
  cannot win just by averaging more recordings.
- The index is a difference of bands. A mismatch that is the same in every band (a plain gain
  offset, such as automatic gain control) cancels in the index even without the flip; only a
  mismatch that tilts across frequency can be removed by it. Per-band gains benefit either way.
- Sessions on the same day are sessions, not days. Day-to-day spread needs more days.

## Does the flip really work? Two direct tests

**C. Known mic change (tape).** Stick one layer of paper tape over the bottom mic hole and record
`upper_chest` `L`, `ee`: `t1-N1`, `t1-F1`, `t1-N2`, `t1-F2`. Remove the tape. Do it right after
a normal repeat session. The body did not change, only the mic did, so:

- the naive index should move,
- the estimated `k` should move by about the same amount,
- the flip-corrected index should stay inside its SDC.

**D. Two phones.** Install the app on a second Android phone, run Mic check there (source and
bottom-mic channel), and record one repeat session on the same marks with the same codes
(`s1-N1`, `s1-F1`, ...). The analysis separates phones by `device` in `meta.json`. The naive band
gains of the two phones differ by their mic mismatch; the flip-corrected body path should agree
better. If it does not, the assumption "same body path at both mic positions" fails on that phone.

Outputs: `fig_kshift_*.png`, `fig_devices.png`, and the matching sections of `summary.md`.
