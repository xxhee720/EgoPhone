"""Check the flip-sensing study analysis on synthetic recordings with known answers.

Run from analysis/:  python -m tests.test_flip

The synthetic phone has two mics whose frequency responses differ (k). From session to
session the mismatch wobbles, both as a flat gain and as a spectral tilt. The body path is
a low-pass filter; "EX" and "LD" clips use a different filter than their controls.
None of this is physiology: it only proves that the code recovers what was put in.
"""
import tempfile
from pathlib import Path

import numpy as np

from egophone import flip
from egophone import synth as S

SR = 48000


def mic(x: np.ndarray, gain_db: float, tilt_db_per_oct: float) -> np.ndarray:
    """A mic response: flat gain plus a tilt around 400 Hz, applied in the frequency domain."""
    X = np.fft.rfft(x)
    f = np.fft.rfftfreq(len(x), 1 / SR)
    octv = np.log2(np.clip(f, 50, 6400) / 400)
    return np.fft.irfft(X * 10 ** ((gain_db + tilt_db_per_oct * octv) / 20), len(x))


def make_clip(root: Path, idx: int, participant: str, orient: str, cutoff: float, k_gain: float, k_tilt: float,
              site=("upper_chest", "L"), task="ee", silent=False, seed=0, device="phone A"):
    rng = np.random.default_rng(seed)
    dur = 9.0
    v = S.voice(SR, dur, f0=118 + rng.uniform(-6, 6), vowel=task if task in S.VOWELS else "ee",
                level=0.25 * 10 ** (rng.uniform(-3, 3) / 20), on_s=dur, off_s=0.0, seed=seed)
    if silent:
        v = np.zeros_like(v)
    through_body = S.body(v, SR, cutoff=cutoff, gain_db=-10 + rng.normal(0, 0.8), noise_db=-75, seed=seed + 1)
    in_air = v + 10 ** (-75 / 20) * rng.standard_normal(len(v))
    # bottom mic carries the whole mismatch k; top mic is the reference (0 dB, no tilt)
    if orient == "N":
        bottom, top = mic(through_body, k_gain, k_tilt), in_air
    else:
        bottom, top = mic(in_air, k_gain, k_tilt), through_body
    folder = root / f"20261221_{100000 + idx:06d}_{participant}_{site[0]}_{site[1]}_{task}"
    S.write_session(folder, SR, bottom, top, {"participant": participant, "position": site[0], "side": site[1],
                                             "task": task, "chest_channel": 0, "device": device})


def build(root: Path, tilt_jitter: float, n_sessions: int = 8, k_tilt: float = 0.8, seed: int = 0):
    rng = np.random.default_rng(seed)
    i = 0
    for s in range(1, n_sessions + 1):
        kg, kt = 1.0 + rng.normal(0, 1.0), k_tilt + rng.normal(0, tilt_jitter)   # this session's mismatch
        for lab in ("N1", "F1", "N2", "F2"):
            i += 1
            make_clip(root, i, f"s{s}-{lab}", lab[0], cutoff=350 * 2 ** rng.normal(0, 0.03), k_gain=kg, k_tilt=kt, seed=1000 + i)
    for r in (1, 2, 3):
        for cond, cut in (("IN", 300), ("EX", 420), ("NL", 350), ("LD", 350)):
            i += 1
            make_clip(root, i, f"{cond}{r}", "N", cutoff=cut, k_gain=1.0, k_tilt=k_tilt, seed=2000 + i)
    # known mic change: tape adds 2 dB per octave of tilt to the bottom mic
    for lab in ("N1", "F1", "N2", "F2"):
        i += 1
        make_clip(root, i, f"t1-{lab}", lab[0], cutoff=350, k_gain=1.0, k_tilt=k_tilt + 2.0, seed=4000 + i)
    # a second phone with a very different mic mismatch, on the same body
    for s in (1, 2, 3):
        for lab in ("N1", "F1"):
            i += 1
            make_clip(root, i, f"s{s}-{lab}", lab[0], cutoff=350, k_gain=-3.0, k_tilt=-1.5, seed=5000 + i, device="phone B")
    for lab in ("BG-N", "BG-F"):
        i += 1
        make_clip(root, i, lab, lab[-1], 350, 1.0, k_tilt, task="background", silent=True, seed=3000 + i)


def main():
    with tempfile.TemporaryDirectory() as d:
        # 1) the mismatch tilt wobbles between sessions -> the flip should shrink the spread
        root = Path(d) / "jitter"; build(root, tilt_jitter=1.0)
        res = flip.run(root, Path(d) / "out1")
        sp = res["sites"]["upper_chest_L/ee"]["spread"]
        assert sp["n_sessions"] == 8, sp["n_sessions"]
        s = sp["idx_low"]
        # true k in idx_low: tilt x (centre of 400-800 minus centre of 100-400 in octaves) ~ 0.8 x 1.5
        print(f"k in idx_low: {s['k_mean']:+.2f} ± {s['k_sd']:.2f} dB (the synthetic mics differ by a tilt of 0.8 ± 1.0 dB per octave)")
        assert 0.3 < s["k_mean"] < 2.2, s["k_mean"]
        print(f"sd naive {s['sd_naive2']:.2f} dB  ->  flip-corrected {s['sd_flip2']:.2f} dB")
        assert s["sd_flip2"] < 0.5 * s["sd_naive2"]
        ind = {r["control"]: r for r in res["induced"]}
        print(f"EX - IN: {ind['IN']['idx_low']['delta_mean']:+.2f} dB,  LD - NL: {ind['NL']['idx_low']['delta_mean']:+.2f} dB")
        assert ind["IN"]["idx_low"]["delta_mean"] > 1.0 and ind["IN"]["idx_low"]["same_sign"]
        assert abs(ind["NL"]["idx_low"]["delta_mean"]) < 0.5          # nothing was changed -> no change found
        assert res["reliability"]["200-400"]["coherence"] > 0.8
        t = res["kshift"][0]["idx_low"]
        print(f"tape: naive {t['d_naive']:+.2f} dB, flip-corrected {t['d_flip']:+.2f} dB, k {t['d_k']:+.2f} dB")
        assert abs(t["d_flip"]) < 0.6 and t["d_k"] > 1.5 and t["d_naive"] > 1.5
        cd = res["cross_device"]["index"]["idx_low"]
        gap_naive = abs(cd["phone A"]["naive"] - cd["phone B"]["naive"]); gap_flip = abs(cd["phone A"]["flip"] - cd["phone B"]["flip"])
        print(f"two phones: naive differ by {gap_naive:.2f} dB, flip-corrected by {gap_flip:.2f} dB")
        assert gap_flip < 0.5 * gap_naive

        # 2) the mismatch only wobbles as a flat gain -> the index should NOT need the flip
        root = Path(d) / "flat"; build(root, tilt_jitter=0.0)
        s = flip.run(root, Path(d) / "out2")["sites"]["upper_chest_L/ee"]["spread"]["idx_low"]
        print(f"flat-gain jitter only: sd naive {s['sd_naive2']:.2f} dB, flip-corrected {s['sd_flip2']:.2f} dB")
        assert s["sd_naive2"] < 0.6
        bands = flip.run(root, Path(d) / "out2")["sites"]["upper_chest_L/ee"]["spread"]["bands"]["200-400"]
        print(f"...but one band's gain: sd normal {bands['sd_N']:.2f} dB, sd Hb {bands['sd_Hb']:.2f} dB")
    print("flip study checks passed")


if __name__ == "__main__":
    main()
