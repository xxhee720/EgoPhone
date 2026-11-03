"""Acoustic features for the EgoPhone chest exam.

Core idea (dual-mic self-calibration): when the phone's bottom edge is pressed on
the chest, one mic hears the voice *through the body* and the other hears the
*original voice in the air*. The per-band ratio chest/air (the transfer gain) cancels
how loudly or at what pitch the user speaks, so recordings at different sites, sides
and days become comparable.
"""
from __future__ import annotations

import numpy as np
from scipy import signal

# Frequency bands (Hz) used for transfer gains. Chest wall acts roughly as a
# low-pass filter, so most information is expected below ~1-2 kHz.
BANDS = [(100, 200), (200, 400), (400, 800), (800, 1600), (1600, 3200)]


def bandpass(x: np.ndarray, sr: int, lo: float, hi: float, order: int = 4) -> np.ndarray:
    sos = signal.butter(order, [lo, min(hi, sr / 2 * 0.99)], btype="band", fs=sr, output="sos")
    return signal.sosfiltfilt(sos, x)


def frame_rms(x: np.ndarray, sr: int, win_s: float = 0.03, hop_s: float = 0.01) -> tuple[np.ndarray, np.ndarray]:
    win, hop = int(win_s * sr), int(hop_s * sr)
    n = 1 + max(0, (len(x) - win) // hop)
    idx = np.arange(win)[None, :] + hop * np.arange(n)[:, None]
    rms = np.sqrt(np.mean(x[idx] ** 2, axis=1) + 1e-20)
    t = (hop * np.arange(n) + win / 2) / sr
    return t, rms


def voiced_mask(ref: np.ndarray, sr: int, thresh_db: float = 15.0, min_dur_s: float = 0.15) -> np.ndarray:
    """Sample-level mask of vocalisation, detected on the reference (air) channel.

    A frame is voiced when its 80-1000 Hz energy is `thresh_db` above the noise floor
    (10th percentile). Short blips are removed.
    """
    y = bandpass(ref, sr, 80, 1000)
    t, rms = frame_rms(y, sr)
    db = 20 * np.log10(rms)
    # noise floor, but never more than 40 dB below the loudest frame (digital silence)
    floor = max(np.percentile(db, 10), db.max() - 40 - thresh_db)
    on = db > floor + thresh_db
    # remove runs shorter than min_dur_s
    hop = 0.01
    min_frames = int(min_dur_s / hop)
    out = on.copy()
    i = 0
    while i < len(on):
        if on[i]:
            j = i
            while j < len(on) and on[j]:
                j += 1
            if j - i < min_frames:
                out[i:j] = False
            i = j
        else:
            i += 1
    mask = np.zeros(len(ref), dtype=bool)
    for k in np.flatnonzero(out):
        c = int(t[k] * sr)
        mask[max(0, c - int(0.005 * sr)): c + int(0.005 * sr)] = True
    return mask


def _segments(mask: np.ndarray) -> list[tuple[int, int]]:
    d = np.diff(np.concatenate([[0], mask.astype(int), [0]]))
    return list(zip(np.flatnonzero(d == 1), np.flatnonzero(d == -1)))


def welch_psd(x: np.ndarray, sr: int, mask: np.ndarray | None = None, nperseg: int = 2048):
    """Welch PSD averaged over masked segments (or the whole signal)."""
    if mask is None:
        return signal.welch(x, fs=sr, nperseg=nperseg)
    acc, n = None, 0
    for a, b in _segments(mask):
        if b - a < nperseg:
            continue
        f, p = signal.welch(x[a:b], fs=sr, nperseg=nperseg)
        acc = p * (b - a) if acc is None else acc + p * (b - a)
        n += b - a
    if acc is None:
        return signal.welch(x, fs=sr, nperseg=nperseg)
    return f, acc / n


def transfer_function(chest: np.ndarray, air: np.ndarray, sr: int, mask: np.ndarray | None = None,
                      nperseg: int = 2048):
    """H1 transfer estimate from air (input) to chest (output) over voiced segments.

    H1 = P_air,chest / P_air,air. Noise on the chest channel that is uncorrelated with
    the voice averages out of the cross-spectrum, so the estimate is not biased upward
    where the chest signal is weak (unlike a plain P_chest / P_air ratio).
    Returns (f, gain_dB, coherence).
    """
    segs = _segments(mask) if mask is not None else [(0, len(air))]
    pxy = pxx = pyy = None
    for a, b in segs:
        if b - a < nperseg:
            continue
        f, sxy = signal.csd(air[a:b], chest[a:b], fs=sr, nperseg=nperseg)
        _, sxx = signal.welch(air[a:b], fs=sr, nperseg=nperseg)
        _, syy = signal.welch(chest[a:b], fs=sr, nperseg=nperseg)
        w = b - a
        pxy = sxy * w if pxy is None else pxy + sxy * w
        pxx = sxx * w if pxx is None else pxx + sxx * w
        pyy = syy * w if pyy is None else pyy + syy * w
    if pxy is None:
        f, pxy = signal.csd(air, chest, fs=sr, nperseg=nperseg)
        _, pxx = signal.welch(air, fs=sr, nperseg=nperseg)
        _, pyy = signal.welch(chest, fs=sr, nperseg=nperseg)
    h = np.abs(pxy) / (pxx + 1e-20)
    coh = np.abs(pxy) ** 2 / ((pxx + 1e-20) * (pyy + 1e-20))
    return f, 20 * np.log10(h + 1e-12), coh


def band_gains(f: np.ndarray, h_db: np.ndarray, bands=BANDS, coh: np.ndarray | None = None,
               min_coh: float = 0.5) -> dict[str, float]:
    """Mean gain per band, using only bins where air and chest are coherent (if coh given)."""
    out = {}
    for lo, hi in bands:
        sel = (f >= lo) & (f < hi)
        if coh is not None:
            good = sel & (coh >= min_coh)
            sel = good if good.sum() >= 3 else np.zeros_like(sel)
        out[f"{lo}-{hi}"] = float(np.mean(h_db[sel])) if sel.any() else float("nan")
    return out


def band_snr(chest: np.ndarray, sr: int, mask: np.ndarray, bands=BANDS) -> dict[str, float]:
    """Chest-channel SNR per band: voiced energy vs. non-voiced (background) energy, dB."""
    f, pv = welch_psd(chest, sr, mask)
    _, pn = welch_psd(chest, sr, ~mask)
    out = {}
    for lo, hi in bands:
        sel = (f >= lo) & (f < hi)
        out[f"{lo}-{hi}"] = float(10 * np.log10(pv[sel].sum() / (pn[sel].sum() + 1e-20) + 1e-20))
    return out


def egophony_index(gains: dict[str, float]) -> float:
    """Relative transmission of higher vs. lower voice bands (dB).

    Consolidated lung transmits voice better and makes it clearer (bronchophony /
    egophony), so the higher bands lose less energy. Defined as mean gain of
    400-1600 Hz minus mean gain of 100-400 Hz. Compared between symmetric sites;
    the absolute value depends on the phone and the person.
    """
    hi = np.nanmean([gains["400-800"], gains["800-1600"]])
    lo = np.nanmean([gains["100-200"], gains["200-400"]])
    return float(hi - lo)


def lpc_formants(x: np.ndarray, sr: int, order: int | None = None, n: int = 3) -> list[float]:
    """Rough formant estimates (Hz) from LPC roots on a pre-emphasised, resampled signal."""
    target = 8000
    if sr != target:
        x = signal.resample_poly(x, target, sr)
    x = np.append(x[0], x[1:] - 0.97 * x[:-1]) * np.hamming(len(x))
    order = order or 10
    r = np.correlate(x, x, mode="full")[len(x) - 1: len(x) + order]
    # Levinson-Durbin via solve_toeplitz
    from scipy.linalg import solve_toeplitz
    a = solve_toeplitz(r[:order], -r[1:order + 1])
    roots = np.roots(np.concatenate([[1.0], a]))
    roots = roots[np.imag(roots) > 0]
    freqs = np.angle(roots) * target / (2 * np.pi)
    bw = -target / np.pi * np.log(np.abs(roots))
    cand = sorted(fr for fr, b in zip(freqs, bw) if 90 < fr < 3800 and b < 400)
    return cand[:n]


def respiratory_rate(t: np.ndarray, xyz: np.ndarray, lo: float = 0.1, hi: float = 0.8) -> float:
    """Breaths per minute from an IMU trace (phone resting on the abdomen/chest).

    Uses the axis with the most low-frequency variance, resampled to 20 Hz, and
    returns the dominant spectral peak in [lo, hi] Hz.
    """
    if len(t) < 10:
        return float("nan")
    fs = 20.0
    tt = np.arange(t[0], t[-1], 1 / fs)
    sig = np.column_stack([np.interp(tt, t, xyz[:, k]) for k in range(xyz.shape[1])])
    sos = signal.butter(2, [lo, hi], btype="band", fs=fs, output="sos")
    filt = signal.sosfiltfilt(sos, sig, axis=0)
    k = int(np.argmax(filt.var(axis=0)))
    f, p = signal.welch(filt[:, k], fs=fs, nperseg=min(len(tt), int(fs * 30)), nfft=4096)
    sel = (f >= lo) & (f <= hi)
    return float(f[sel][np.argmax(p[sel])] * 60)


def asymmetry(left: dict[str, float], right: dict[str, float]) -> dict[str, float]:
    """Right minus left, per band (dB). Near 0 for a healthy, symmetric chest."""
    return {k: right[k] - left[k] for k in left if k in right}


# ---------------------------------------------------------------------------
# Crackles (heuristic candidates) and voluntary cough
# ---------------------------------------------------------------------------

def crackle_candidates(chest: np.ndarray, sr: int, thresh_db: float = 10.0,
                       lo: float = 100.0, hi: float = 2000.0) -> np.ndarray:
    """Times (s) of short transients in the chest channel that could be crackles.

    Crackles are brief (< 20 ms) pops on top of the slower breath sound. We take the
    100-2000 Hz band, compute a 5 ms energy envelope, subtract a 200 ms running median
    (the breath sound), and keep peaks that stand `thresh_db` above it. This is a simple
    candidate counter for tracking change against a personal baseline, not a classifier.
    """
    from scipy.ndimage import median_filter
    y = bandpass(chest, sr, lo, hi)
    hop = 0.0025
    t, e = frame_rms(y, sr, win_s=0.005, hop_s=hop)
    db = 20 * np.log10(e)
    base = median_filter(db, size=int(0.2 / hop) | 1, mode="nearest")
    peaks, _ = signal.find_peaks(db - base, height=thresh_db, distance=int(0.02 / hop))
    return t[peaks]


def crackle_rate(chest: np.ndarray, sr: int, **kw) -> float:
    """Crackle candidates per minute of recording."""
    return float(len(crackle_candidates(chest, sr, **kw)) / (len(chest) / sr) * 60)


def cough_events(air: np.ndarray, sr: int, thresh_db: float = 20.0) -> list[tuple[int, int]]:
    """Loud bursts on the air channel (sample ranges), merged if closer than 0.3 s."""
    mask = voiced_mask(air, sr, thresh_db=thresh_db, min_dur_s=0.08)
    segs = _segments(mask)
    merged: list[list[int]] = []
    for a, b in segs:
        if merged and a - merged[-1][1] < int(0.3 * sr):
            merged[-1][1] = b
        else:
            merged.append([a, b])
    return [(a, b) for a, b in merged]


def cough_features(chest: np.ndarray, air: np.ndarray, sr: int) -> dict[str, float]:
    """Features of a voluntary-cough recording.

    - cough_n: number of cough bursts
    - cough_body_db: chest-minus-air level during coughs. The user's own cough reaches the
      chest mic through the body, so this is high for the wearer and low for a cough from
      someone else in the room (two mics tell whose cough it is).
    - cough_idx: the egophony-style index computed with the cough as a broadband test signal.
    """
    ev = cough_events(air, sr)
    out = {"cough_n": float(len(ev))}
    if not ev:
        return out
    lv = [20 * np.log10(np.sqrt(np.mean(chest[a:b] ** 2)) / (np.sqrt(np.mean(air[a:b] ** 2)) + 1e-12) + 1e-12)
          for a, b in ev]
    out["cough_body_db"] = float(np.mean(lv))
    mask = np.zeros(len(air), dtype=bool)
    for a, b in ev:
        mask[a:b] = True
    f, h, coh = transfer_function(chest, air, sr, mask, nperseg=1024)
    g = band_gains(f, h, coh=coh)
    if not any(np.isnan(v) for v in g.values()):
        out["cough_idx"] = egophony_index(g)
    return out
