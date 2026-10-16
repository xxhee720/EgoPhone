"""Synthetic recordings for testing the pipeline (NOT real physiology).

The "body" is modelled as a gain plus a low-pass filter between the air mic and the
chest mic. A consolidated lung is modelled as a higher cut-off (better transmission of
higher voice frequencies). Values are illustrative, chosen only to exercise the code.
"""
from __future__ import annotations

import json
from pathlib import Path

import numpy as np
from scipy import signal
from scipy.io import wavfile

VOWELS = {"ee": [(270, 60), (2300, 100), (3000, 150)], "ah": [(730, 90), (1090, 110), (2440, 160)]}


def voice(sr: int, dur: float, f0: float = 120.0, vowel: str = "ee", level: float = 0.3,
          on_s: float = 0.8, off_s: float = 0.4, seed: int = 0) -> np.ndarray:
    """Glottal pulse train through formant resonators, gated on/off like repeated 'ee'."""
    rng = np.random.default_rng(seed)
    n = int(sr * dur)
    t = np.arange(n) / sr
    jitter = 1 + 0.01 * np.sin(2 * np.pi * 3 * t)
    phase = np.cumsum(f0 * jitter / sr)
    src = signal.sawtooth(2 * np.pi * phase) + 0.02 * rng.standard_normal(n)
    y = src
    for fc, bw in VOWELS[vowel]:
        r = np.exp(-np.pi * bw / sr)
        th = 2 * np.pi * fc / sr
        y = signal.lfilter([1 - r], [1, -2 * r * np.cos(th), r * r], y)
    gate = ((t % (on_s + off_s)) < on_s).astype(float)
    gate = signal.lfilter(np.ones(int(0.02 * sr)) / int(0.02 * sr), 1, gate)
    y = y * gate
    return level * y / (np.max(np.abs(y)) + 1e-9)


def body(x: np.ndarray, sr: int, cutoff: float = 350.0, gain_db: float = -18.0,
         noise_db: float = -65.0, seed: int = 1) -> np.ndarray:
    rng = np.random.default_rng(seed)
    sos = signal.butter(2, cutoff, btype="low", fs=sr, output="sos")
    y = signal.sosfilt(sos, x) * 10 ** (gain_db / 20)
    return y + 10 ** (noise_db / 20) * rng.standard_normal(len(x))


def write_session(folder: Path, sr: int, chest: np.ndarray, air: np.ndarray, meta: dict,
                  imu: np.ndarray | None = None):
    folder.mkdir(parents=True, exist_ok=True)
    st = np.stack([chest, air], axis=1)
    wavfile.write(folder / "audio.wav", sr, (np.clip(st, -1, 1) * 32767).astype(np.int16))
    meta = {"sample_rate": sr, "channels": 2, "chest_channel": 0, **meta}
    (folder / "meta.json").write_text(json.dumps(meta, indent=2))
    if imu is not None:
        with open(folder / "linear.csv", "w") as fh:
            for row in imu:
                fh.write("%d,%d,%.9e,%.9e,%.9e\n" % (0, int(row[0] * 1e6), row[1], row[2], row[3]))


def breathing_imu(rate_bpm: float = 15.0, dur: float = 30.0, fs: float = 100.0, seed: int = 2) -> np.ndarray:
    rng = np.random.default_rng(seed)
    t = np.arange(0, dur, 1 / fs)
    z = 0.05 * np.sin(2 * np.pi * rate_bpm / 60 * t) + 0.01 * rng.standard_normal(len(t))
    x = 0.01 * rng.standard_normal(len(t))
    y = 0.01 * rng.standard_normal(len(t))
    return np.column_stack([t, x, y, z])
