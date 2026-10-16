"""Load recording sessions written by the EgoPhone Recorder app.

Session folder layout (one folder per recording):

    <session>/
        audio.wav     16-bit PCM, 1 or 2 channels
        meta.json     recording metadata (see README)
        linear.csv    class,timestamp_us,x,y,z   (optional)
        gravity.csv   same format                (optional)
        gyro.csv      same format                (optional)

meta.json keys used here:
    sample_rate        int
    channels           int
    chest_channel      int, index of the channel whose mic touches the skin
    position           e.g. "upper_chest", "lower_side", "lower_back"
    side               "L" or "R"
    task               "quiet", "deep", "ee", "hum", ...
    participant        str
"""
from __future__ import annotations

import json
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np
from scipy.io import wavfile


@dataclass
class Session:
    path: Path
    meta: dict
    sr: int
    audio: np.ndarray  # shape (n_samples, n_channels), float32 in [-1, 1]
    imu: dict = field(default_factory=dict)  # name -> array (n, 4): t_sec, x, y, z

    @property
    def chest(self) -> np.ndarray:
        return self.audio[:, int(self.meta.get("chest_channel", 0))]

    @property
    def air(self) -> np.ndarray | None:
        if self.audio.shape[1] < 2:
            return None
        return self.audio[:, 1 - int(self.meta.get("chest_channel", 0))]

    def task_is_voice(self) -> bool:
        return self.meta.get("task") in ("ee", "ah", "hum", "ninety_nine", "voice")

    @property
    def label(self) -> str:
        m = self.meta
        return f"{m.get('participant', '?')}/{m.get('position', '?')}_{m.get('side', '?')}/{m.get('task', '?')}"


def _to_float(x: np.ndarray) -> np.ndarray:
    if x.dtype == np.int16:
        return x.astype(np.float32) / 32768.0
    if x.dtype == np.int32:
        return x.astype(np.float32) / 2147483648.0
    return x.astype(np.float32)


def load_imu_csv(path: Path) -> np.ndarray:
    """Read class,timestamp_us,x,y,z rows; return (n, 4) with time in seconds from start."""
    data = np.loadtxt(path, delimiter=",", ndmin=2)
    if data.size == 0:
        return np.zeros((0, 4))
    t = (data[:, 1] - data[0, 1]) / 1e6
    return np.column_stack([t, data[:, 2:5]])


def load_session(path: str | Path) -> Session:
    path = Path(path)
    meta = json.loads((path / "meta.json").read_text(encoding="utf-8"))
    sr, raw = wavfile.read(path / "audio.wav")
    audio = _to_float(raw)
    if audio.ndim == 1:
        audio = audio[:, None]
    # skip the sync beep at the start of each recording
    trim = int(float(meta.get("trim_start_s", 0)) * sr)
    if 0 < trim < len(audio) // 2:
        audio = audio[trim:]
    imu = {}
    for name in ("linear", "gravity", "gyro", "accel"):
        f = path / f"{name}.csv"
        if f.exists():
            imu[name] = load_imu_csv(f)
    return Session(path=path, meta=meta, sr=int(sr), audio=audio, imu=imu)


def find_sessions(root: str | Path) -> list[Session]:
    root = Path(root)
    return [load_session(p.parent) for p in sorted(root.rglob("meta.json"))]
