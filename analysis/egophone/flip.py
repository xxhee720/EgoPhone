"""Flip-sensing study analysis: is the mic mismatch k stable, does the flip help, and does
the egophony index move when the body is changed on purpose?

    python -m egophone.flip <sessions_root> <out_dir>

How a recording is labelled
---------------------------
The condition of each clip is read from the app's Participant field (v0.2) or, when
present, from the meta.json fields `orientation` / `condition` / `study_session` (v0.3).

    s3-N1, s3-F2   repeat session 3, Normal (bottom mic on the skin) / Flipped, repeat 1/2
    IN1 / EX1      "ee" right after a full inhale / after breathing out      (induced change)
    NL1 / LD1      no load / water bottle pressed on the chest               (induced change)
    BG-N, BG-F     silent background clip, normal / flipped
    t1-N1, t1-F1   known mic change: same as s<k> but with tape over the bottom mic hole

Recordings from different phones (meta.json "device") are analysed separately and compared.

Signal model (all in dB, per frequency band)
--------------------------------------------
    normal   G_N = Hb + k      Hb = body path (what we want), k = bottom-mic / top-mic mismatch
    flipped  G_F = Hb - k
so      Hb = (G_N + G_F) / 2   and   k = (G_N - G_F) / 2.
The egophony index is a difference of band gains, so the same two formulas apply to it.

What the script reports
-----------------------
1. Per-band gains for N and F, and k per band, for every repeat session.
2. Session-to-session spread (sd) of the naive index (normal clips only) against the
   flip-corrected index, using the SAME number of clips in both, so that the comparison
   is not won simply by averaging more recordings.
3. Induced changes (inhale/exhale, load/no load) against the smallest detectable change.
4. Checks of the flip assumption: k should not depend on the site or on the vowel.
5. Which bands can be trusted: mic-to-mic coherence and signal-to-background ratio.
6. Known mic change (tape): the naive index should move, the flip-corrected one should not,
   and the estimated k should take up the change. This is the direct test of the flip.
7. Two phones on the same body: their naive gains differ by their mic mismatch; the
   flip-corrected body path should agree better.
"""
from __future__ import annotations

import csv
import json
import re
import sys
from collections import defaultdict
from dataclasses import dataclass, field
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
from scipy import signal

from . import features as F
from .io import Session, find_sessions

BANDS = F.BANDS
BAND_KEYS = [f"{lo}-{hi}" for lo, hi in BANDS]
NPERSEG = 4096            # 48 kHz / 4096 = 11.7 Hz bins: resolves voice harmonics
Z95 = 1.96
MIN_SESSIONS = 3          # below this we do not quote a spread or an SDC

# Two versions of the index, fixed BEFORE looking at the data.
#   full: the definition used since the proposal (400-1600 Hz minus 100-400 Hz)
#   low:  the same idea restricted to bands that were coherent in the first recordings
INDEX_DEFS = {
    "idx_full": (["400-800", "800-1600"], ["100-200", "200-400"]),
    "idx_low": (["400-800"], ["100-200", "200-400"]),
}

TEAL, CORAL, MINT, INK, MUTED, GRID = "#1E6F5C", "#FC5230", "#6CD6BD", "#1f2933", "#6b7785", "#e3e7ec"

# Clips recorded before the naming scheme existed (2026-11-23, upper chest L).
LEGACY = {f"p0{i}": ("0", "N", i) for i in (1, 2, 3)} | {f"p0{i}": ("0", "F", i - 3) for i in (4, 5, 6)}


# ----------------------------------------------------------------------------- labels

@dataclass
class Clip:
    session: Session
    kind: str            # "repeat" | "kshift" | "induced" | "background" | "other"
    orient: str          # "N" or "F"
    cond: str            # "usual", "IN", "EX", "NL", "LD", "BG"
    study: str           # repeat-session id ("1", "2", ...) or "" for other kinds
    rep: int
    site: str
    task: str
    device: str = "?"
    gains: dict = field(default_factory=dict)    # band -> dB (power ratio skin / air)
    gains_h1: dict = field(default_factory=dict)  # band -> dB (cross-spectrum estimate)
    coh: dict = field(default_factory=dict)      # band -> mean coherence
    psd: dict = field(default_factory=dict)      # "skin"/"air" -> band power (linear)
    voiced_s: float = 0.0
    clip_frac: float = 0.0

    def index(self, name: str, src: str = "gains") -> float:
        return index_from(getattr(self, src), name)


def index_from(g: dict, name: str) -> float:
    hi, lo = INDEX_DEFS[name]
    return float(np.mean([g[b] for b in hi]) - np.mean([g[b] for b in lo]))


def parse_label(meta: dict) -> tuple[str, str, str, str, int]:
    """Return (kind, orient, cond, study, rep) for one recording."""
    if meta.get("orientation"):  # app v0.3 writes the condition explicitly
        orient = "F" if str(meta["orientation"]).lower().startswith("f") else "N"
        cond = str(meta.get("condition") or "usual")
        kind = {"usual": "repeat", "unwell": "repeat", "BG": "background"}.get(cond, "induced")
        return kind, orient, cond, str(meta.get("study_session", "")), int(meta.get("rep", 1))
    p = str(meta.get("participant", "")).strip()
    m = re.fullmatch(r"[sS](\d+)[-_]?([NFnf])(\d*)", p)
    if m:
        return "repeat", m[2].upper(), "usual", m[1], int(m[3] or 1)
    m = re.fullmatch(r"[tT](\d+)[-_]?([NFnf])(\d*)", p)
    if m:
        return "kshift", m[2].upper(), "tape", m[1], int(m[3] or 1)
    m = re.fullmatch(r"(IN|EX|NL|LD)[-_]?(\d*)", p, flags=re.I)
    if m:
        return "induced", "N", m[1].upper(), "", int(m[2] or 1)
    m = re.fullmatch(r"BG[-_]?([NFnf])?", p, flags=re.I)
    if m:
        return "background", (m[1] or "N").upper(), "BG", "", 1
    if p in LEGACY and str(meta.get("task")) == "ee":
        s, o, r = LEGACY[p]
        return "repeat", o, "usual", s, r
    return "other", "N", "usual", "", 1


# ----------------------------------------------------------------------------- per clip

def _biquad(kind: str, fc: float, sr: int, q: float = 0.7071):
    """Second-order high-pass or low-pass section (the app's Dsp.biquad uses the same formula)."""
    w = 2 * np.pi * fc / sr
    alpha, c = np.sin(w) / (2 * q), np.cos(w)
    b = np.array([(1 + c) / 2, -(1 + c), (1 + c) / 2]) if kind == "hp" else np.array([(1 - c) / 2, 1 - c, (1 - c) / 2])
    a = np.array([1 + alpha, -2 * c, 1 - alpha])
    return b / a[0], a / a[0]


def active_mask(ref: np.ndarray, sr: int, drop_db: float = 20.0) -> np.ndarray:
    """Samples where the voice is present, found on the air channel.

    `features.voiced_mask` compares against a noise floor taken from the quiet gaps of a
    repeated "ee ... ee ...". A sustained "ee" has no gaps, so here a frame counts as
    voiced when it is within `drop_db` of the loud frames (90th percentile).
    The 80-1000 Hz filter runs forward only, so the phone app can compute the same mask.
    """
    y = signal.lfilter(*_biquad("lp", 1000, sr), signal.lfilter(*_biquad("hp", 80, sr), ref.astype(np.float64)))
    t, rms = F.frame_rms(y, sr)
    db = 20 * np.log10(rms)
    on = db > np.percentile(db, 90) - drop_db
    mask = np.zeros(len(ref), dtype=bool)
    half = int(0.005 * sr)
    for k in np.flatnonzero(on):
        c = int(t[k] * sr)
        mask[max(0, c - half): c + half] = True
    return mask


def analyse_clip(s: Session) -> Clip | None:
    """Band gains skin-mic / air-mic for one recording."""
    if s.audio.shape[1] < 2:
        return None
    kind, orient, cond, study, rep = parse_label(s.meta)
    bottom = int(s.meta.get("chest_channel", 0))        # channel of the bottom mic
    skin_ch = bottom if orient == "N" else 1 - bottom   # after a flip the TOP mic is on the skin
    tail = int(0.2 * s.sr)
    skin, air = s.audio[:-tail, skin_ch], s.audio[:-tail, 1 - skin_ch]
    c = Clip(s, kind, orient, cond, study, rep, f"{s.meta.get('position', '?')}_{s.meta.get('side', '?')}",
             str(s.meta.get("task", "?")), str(s.meta.get("device", "?")))
    c.clip_frac = float(np.mean(np.abs(s.audio) > 0.98))
    mask = np.ones(len(air), dtype=bool) if kind == "background" else active_mask(air, s.sr)
    c.voiced_s = float(mask.sum() / s.sr)
    if c.voiced_s < 1.0:
        return None
    f, p_skin = F.welch_psd(skin, s.sr, mask, NPERSEG)
    _, p_air = F.welch_psd(air, s.sr, mask, NPERSEG)
    _, h1_db, coh = F.transfer_function(skin, air, s.sr, mask, NPERSEG)
    for (lo, hi), key in zip(BANDS, BAND_KEYS):
        sel = (f >= lo) & (f < hi)
        ps, pa = p_skin[sel].sum(), p_air[sel].sum()
        c.psd[key] = (float(ps), float(pa))
        # Power ratio: total energy through the body over total energy in the air.
        c.gains[key] = float(10 * np.log10(ps / (pa + 1e-30) + 1e-30))
        # Coherence-weighted cross-spectrum estimate: less biased by noise on the skin mic.
        w = p_air[sel]
        c.gains_h1[key] = float(np.sum(h1_db[sel] * w) / (w.sum() + 1e-30))
        c.coh[key] = float(np.sum(coh[sel] * w) / (w.sum() + 1e-30))
    return c


# ----------------------------------------------------------------------------- statistics

def sd(x) -> float:
    x = np.asarray(x, float)
    return float(np.std(x, ddof=1)) if len(x) >= 2 else float("nan")


def sdc(x) -> float:
    """Smallest detectable change: 95 % prediction interval for one new measurement."""
    n = len(x)
    return float(Z95 * sd(x) * np.sqrt(1 + 1 / n)) if n >= MIN_SESSIONS else float("nan")


def boot_ratio(a, b, n_boot: int = 4000, seed: int = 0) -> tuple[float, float]:
    """95 % interval of sd(b)/sd(a), resampling sessions in pairs (a[i], b[i] stay together)."""
    a, b = np.asarray(a, float), np.asarray(b, float)
    if len(a) < 4:
        return float("nan"), float("nan")
    rng = np.random.default_rng(seed)
    out = []
    for _ in range(n_boot):
        i = rng.integers(0, len(a), len(a))
        sa, sb = np.std(a[i], ddof=1), np.std(b[i], ddof=1)
        if sa > 0:
            out.append(sb / sa)
    return float(np.percentile(out, 2.5)), float(np.percentile(out, 97.5))


def session_table(clips: list[Clip], site: str, task: str, src: str = "gains", kind: str = "repeat",
                  device: str | None = None) -> list[dict]:
    """One row per session of `kind` at (site, task): N and F means, Hb, k, and the indices."""
    by = defaultdict(lambda: {"N": [], "F": []})
    for c in clips:
        if c.kind == kind and c.site == site and c.task == task and (device is None or c.device == device):
            by[c.study][c.orient].append(c)
    rows = []
    for study in sorted(by, key=lambda s: (len(s), s)):
        n = sorted(by[study]["N"], key=lambda c: c.rep)
        f = sorted(by[study]["F"], key=lambda c: c.rep)
        if not n or not f:
            continue
        g = lambda cs, b: float(np.mean([getattr(c, src)[b] for c in cs]))
        row = {"study": study, "n_N": len(n), "n_F": len(f), "start": n[0].session.path.name[:15]}
        for b in BAND_KEYS:
            row[f"N_{b}"], row[f"F_{b}"] = g(n, b), g(f, b)
            row[f"Hb_{b}"] = (row[f"N_{b}"] + row[f"F_{b}"]) / 2
            row[f"k_{b}"] = (row[f"N_{b}"] - row[f"F_{b}"]) / 2
        for name in INDEX_DEFS:
            i_n = [c.index(name, src) for c in n]
            i_f = [c.index(name, src) for c in f]
            row[f"{name}_naive1"] = i_n[0]                       # one normal clip
            row[f"{name}_flip2"] = (i_n[0] + i_f[0]) / 2          # one normal + one flipped
            row[f"{name}_naive2"] = float(np.mean(i_n[:2])) if len(i_n) >= 2 else float("nan")
            row[f"{name}_naive_all"] = float(np.mean(i_n))
            row[f"{name}_flip_all"] = (np.mean(i_n) + np.mean(i_f)) / 2
            row[f"{name}_k"] = (np.mean(i_n) - np.mean(i_f)) / 2
            # clip-to-clip noise inside the session (phone re-placed between clips)
            row[f"{name}_dN"] = i_n[1] - i_n[0] if len(i_n) >= 2 else float("nan")
            row[f"{name}_dF"] = i_f[1] - i_f[0] if len(i_f) >= 2 else float("nan")
        rows.append(row)
    return rows


def spread_summary(rows: list[dict]) -> dict:
    """Session-to-session sd of naive vs flip-corrected values (same number of clips)."""
    out = {"n_sessions": len(rows)}
    for name in INDEX_DEFS:
        naive2 = [r[f"{name}_naive2"] for r in rows if np.isfinite(r[f"{name}_naive2"])]
        flip2 = [r[f"{name}_flip2"] for r in rows if np.isfinite(r[f"{name}_naive2"])]
        naive1 = [r[f"{name}_naive1"] for r in rows]
        k = [r[f"{name}_k"] for r in rows]
        lo, hi = boot_ratio(naive2, flip2)
        d = [r[f"{name}_dN"] for r in rows if np.isfinite(r[f"{name}_dN"])]
        out[name] = {
            "mean_naive": float(np.mean(naive1)) if rows else float("nan"),
            "mean_flip": float(np.mean([r[f"{name}_flip_all"] for r in rows])) if rows else float("nan"),
            "sd_naive1": sd(naive1), "sdc_naive1": sdc(naive1),
            "sd_naive2": sd(naive2), "sd_flip2": sd(flip2),
            "sdc_naive2": sdc(naive2), "sdc_flip2": sdc(flip2),
            "ratio_flip_over_naive": sd(flip2) / sd(naive2) if len(naive2) >= 2 and sd(naive2) > 0 else float("nan"),
            "ratio_ci95": [lo, hi],
            "k_mean": float(np.mean(k)) if rows else float("nan"), "k_sd": sd(k),
            "within_session_sd": float(np.sqrt(np.mean(np.square(d)) / 2)) if d else float("nan"),
        }
    out["bands"] = {}
    for b in BAND_KEYS:
        gn, hb, k = ([r[f"{p}_{b}"] for r in rows] for p in ("N", "Hb", "k"))
        out["bands"][b] = {"N_mean": float(np.mean(gn)) if rows else float("nan"),
                           "Hb_mean": float(np.mean(hb)) if rows else float("nan"),
                           "k_mean": float(np.mean(k)) if rows else float("nan"),
                           "sd_N": sd(gn), "sd_Hb": sd(hb), "sd_k": sd(k)}
    return out


def induced_table(clips: list[Clip], spread: dict, src: str = "gains") -> list[dict]:
    """Paired differences control -> changed, against the SDC from the repeat sessions."""
    rows = []
    for ctrl, test, label in (("IN", "EX", "Breathe out vs full inhale"), ("NL", "LD", "Load vs no load")):
        groups = defaultdict(dict)
        for c in clips:
            if c.kind == "induced" and c.orient == "N" and c.cond in (ctrl, test):
                groups[(c.site, c.task, c.rep)][c.cond] = c
        pairs = [(g[ctrl], g[test]) for _, g in sorted(groups.items()) if ctrl in g and test in g]
        if not pairs:
            continue
        row = {"contrast": label, "control": ctrl, "changed": test, "n_pairs": len(pairs)}
        for name in INDEX_DEFS:
            a = np.array([p[0].index(name, src) for p in pairs])
            b = np.array([p[1].index(name, src) for p in pairs])
            d = b - a
            limit = spread.get(name, {}).get("sdc_naive1", float("nan"))
            row[name] = {
                "control": a.tolist(), "changed": b.tolist(), "delta_mean": float(d.mean()),
                "delta_sd": sd(d), "same_sign": bool(np.all(d > 0) or np.all(d < 0)),
                # the phone is not lifted inside the block, so this is the tighter noise level
                "control_sd": sd(a), "sdc_session": limit,
                "beyond_sdc": bool(abs(d.mean()) > limit) if np.isfinite(limit) else None,
            }
        row["bands"] = {b_: float(np.mean([p[1].gains[b_] - p[0].gains[b_] for p in pairs])) for b_ in BAND_KEYS}
        rows.append(row)
    return rows


def kshift_table(ref_rows: list[dict], tape_rows: list[dict], spread: dict) -> list[dict]:
    """Known mic change: each taped session against the mean of the usual sessions.

    If the flip works, the change shows up in k and in the naive values, not in Hb.
    """
    out = []
    if not ref_rows:
        return out
    ref = lambda key: float(np.mean([r[key] for r in ref_rows]))
    for t in tape_rows:
        row = {"study": t["study"], "bands": {}}
        for b in BAND_KEYS:
            row["bands"][b] = {"d_naive": t[f"N_{b}"] - ref(f"N_{b}"), "d_flip": t[f"Hb_{b}"] - ref(f"Hb_{b}"),
                               "d_k": t[f"k_{b}"] - ref(f"k_{b}")}
        for name in INDEX_DEFS:
            row[name] = {"d_naive": t[f"{name}_naive_all"] - ref(f"{name}_naive_all"),
                         "d_flip": t[f"{name}_flip_all"] - ref(f"{name}_flip_all"),
                         "d_k": t[f"{name}_k"] - ref(f"{name}_k"),
                         "sdc_naive": spread.get(name, {}).get("sdc_naive2", float("nan")),
                         "sdc_flip": spread.get(name, {}).get("sdc_flip2", float("nan"))}
        out.append(row)
    return out


def device_table(tables: dict[str, list[dict]]) -> dict:
    """Two (or more) phones on the same site: mean naive gain and mean body path per band."""
    out = {"devices": list(tables), "bands": {}, "index": {}}
    for b in BAND_KEYS:
        out["bands"][b] = {dev: {"naive": float(np.mean([r[f"N_{b}"] for r in rows])),
                                 "flip": float(np.mean([r[f"Hb_{b}"] for r in rows])),
                                 "k": float(np.mean([r[f"k_{b}"] for r in rows]))} for dev, rows in tables.items()}
    for name in INDEX_DEFS:
        out["index"][name] = {dev: {"naive": float(np.mean([r[f"{name}_naive_all"] for r in rows])),
                                    "flip": float(np.mean([r[f"{name}_flip_all"] for r in rows])),
                                    "n": len(rows)} for dev, rows in tables.items()}
    return out


def reliability(clips: list[Clip], site: str) -> dict:
    """Per band: mean coherence of normal clips and voice-to-background ratio per mic."""
    voiced = [c for c in clips if c.kind == "repeat" and c.orient == "N" and c.site == site and c.task == "ee"]
    bg = [c for c in clips if c.kind == "background" and c.orient == "N"]
    out = {}
    for b in BAND_KEYS:
        row = {"coherence": float(np.mean([c.coh[b] for c in voiced])) if voiced else float("nan")}
        if voiced and bg:
            for i, mic in enumerate(("skin", "air")):
                v = np.mean([c.psd[b][i] for c in voiced])
                n = np.mean([c.psd[b][i] for c in bg])
                row[f"snr_{mic}_db"] = float(10 * np.log10(v / (n + 1e-30)))
        out[b] = row
    return out


# ----------------------------------------------------------------------------- figures

def _style(ax):
    for sp in ("top", "right"):
        ax.spines[sp].set_visible(False)
    for sp in ("left", "bottom"):
        ax.spines[sp].set_color(MUTED)
    ax.tick_params(colors=MUTED, labelsize=9)
    ax.grid(True, axis="y", color=GRID, lw=0.6)
    ax.set_axisbelow(True)


def _font():
    from matplotlib import font_manager
    if any("Inter" == f.name for f in font_manager.fontManager.ttflist):
        plt.rcParams["font.family"] = "Inter"


def fig_bands(rows, out: Path, title: str):
    x = np.arange(len(BAND_KEYS))
    fig, (a, b) = plt.subplots(1, 2, figsize=(11, 3.8), constrained_layout=True)
    for key, col, lab, off in (("N", TEAL, "Normal (bottom mic on skin)", -0.12), ("F", CORAL, "Flipped (top mic on skin)", 0.12)):
        vals = np.array([[r[f"{key}_{bk}"] for bk in BAND_KEYS] for r in rows])
        for v in vals:
            a.plot(x + off, v, "o", color=col, alpha=0.35, ms=4)
        a.plot(x + off, vals.mean(0), "o-", color=col, lw=2, ms=7, label=lab)
    a.set_xticks(x, BAND_KEYS); a.set_xlabel("Band (Hz)", color=MUTED); a.set_ylabel("Skin mic / air mic (dB)", color=MUTED)
    a.set_title(f"Band gains, {title}", loc="left", color=INK, fontsize=11); a.legend(frameon=False, fontsize=9); _style(a)
    k = np.array([[r[f"k_{bk}"] for bk in BAND_KEYS] for r in rows])
    err = k.std(0, ddof=1) if len(rows) >= 2 else None
    b.bar(x, k.mean(0), yerr=err, color=MINT, edgecolor=TEAL, capsize=4, error_kw={"ecolor": INK, "lw": 1})
    b.axhline(0, color=MUTED, lw=0.8)
    b.set_xticks(x, BAND_KEYS); b.set_xlabel("Band (Hz)", color=MUTED); b.set_ylabel("k = (normal - flipped) / 2  (dB)", color=MUTED)
    b.set_title(f"Mic mismatch k, mean and sd over {len(rows)} sessions", loc="left", color=INK, fontsize=11); _style(b)
    fig.savefig(out, dpi=200); plt.close(fig)


def fig_index(rows, spread, name, out: Path):
    x = np.arange(1, len(rows) + 1)
    fig, ax = plt.subplots(figsize=(8, 3.8), constrained_layout=True)
    for key, col, lab in ((f"{name}_naive2", CORAL, "Naive: 2 normal clips"), (f"{name}_flip2", TEAL, "Flip-corrected: 1 normal + 1 flipped")):
        v = np.array([r[key] for r in rows], float)
        ok = np.isfinite(v)
        if not ok.any():        # e.g. sessions with a single normal clip have no 2-clip naive value
            continue
        m, s = np.mean(v[ok]), sd(v[ok])
        ax.plot(x[ok], v[ok], "o-", color=col, lw=1.8, ms=6, label=f"{lab}   sd = {s:.2f} dB")
        lim = sdc(v[ok])
        if np.isfinite(lim):
            ax.axhspan(m - lim, m + lim, color=col, alpha=0.08)
    ax.set_xticks(x, [f"s{r['study']}" for r in rows]); ax.set_xlabel("Repeat session", color=MUTED)
    ax.set_ylabel("Egophony index (dB)", color=MUTED)
    ax.set_title("Session-to-session spread; shaded = mean ± SDC", loc="left", color=INK, fontsize=11)
    ax.legend(frameon=False, fontsize=9); _style(ax)
    fig.savefig(out, dpi=200); plt.close(fig)


def fig_induced(ind, name, out: Path):
    fig, axes = plt.subplots(1, len(ind), figsize=(4.6 * len(ind), 3.8), constrained_layout=True, squeeze=False)
    for ax, row in zip(axes[0], ind):
        r = row[name]
        for a, b in zip(r["control"], r["changed"]):
            ax.plot([0, 1], [a, b], "-", color=MUTED, lw=1)
        ax.plot([0] * len(r["control"]), r["control"], "o", color=TEAL, ms=8)
        ax.plot([1] * len(r["changed"]), r["changed"], "o", color=CORAL, ms=8)
        m = float(np.mean(r["control"]))
        if np.isfinite(r["sdc_session"]):
            ax.axhspan(m - r["sdc_session"], m + r["sdc_session"], color=TEAL, alpha=0.08)
        ax.set_xlim(-0.5, 1.5); ax.set_xticks([0, 1], [row["control"], row["changed"]])
        ax.set_ylabel("Egophony index (dB)", color=MUTED)
        ax.set_title(f"{row['contrast']}: change = {r['delta_mean']:+.2f} dB", loc="left", color=INK, fontsize=11)
        _style(ax)
    fig.savefig(out, dpi=200); plt.close(fig)


def fig_kshift(rows, name, out: Path):
    """Bars per taped session: change of the naive index, of the flip-corrected index, and of k."""
    fig, ax = plt.subplots(figsize=(7, 3.8), constrained_layout=True)
    x = np.arange(len(rows))
    for off, key, col, lab in ((-0.26, "d_naive", CORAL, "Naive index"), (0.0, "d_flip", TEAL, "Flip-corrected index"),
                               (0.26, "d_k", MINT, "Estimated mic mismatch k")):
        ax.bar(x + off, [r[name][key] for r in rows], 0.24, color=col, label=lab)
    lim = rows[0][name]["sdc_flip"]
    if np.isfinite(lim):
        ax.axhspan(-lim, lim, color=TEAL, alpha=0.08)
    ax.axhline(0, color=MUTED, lw=0.8)
    ax.set_xticks(x, [f"tape {r['study']}" for r in rows]); ax.set_ylabel("Change from usual sessions (dB)", color=MUTED)
    ax.set_title("Known mic change (tape over the bottom mic)", loc="left", color=INK, fontsize=11)
    ax.legend(frameon=False, fontsize=9); _style(ax)
    fig.savefig(out, dpi=200); plt.close(fig)


def fig_devices(dev, out: Path):
    """Per band: naive gain and flip-corrected body path for each phone."""
    x = np.arange(len(BAND_KEYS))
    fig, (a, b) = plt.subplots(1, 2, figsize=(10, 3.8), constrained_layout=True, sharey=True)
    for ax, key, title in ((a, "naive", "Naive: normal recording only"), (b, "flip", "Flip-corrected body path")):
        for d_, col in zip(dev["devices"], (TEAL, CORAL, MINT)):
            ax.plot(x, [dev["bands"][bk][d_][key] for bk in BAND_KEYS], "o-", color=col, lw=2, ms=6, label=d_)
        ax.set_xticks(x, BAND_KEYS); ax.set_xlabel("Band (Hz)", color=MUTED)
        ax.set_title(title, loc="left", color=INK, fontsize=11); _style(ax)
    a.set_ylabel("Skin mic / air mic (dB)", color=MUTED); a.legend(frameon=False, fontsize=9)
    fig.savefig(out, dpi=200); plt.close(fig)


def fig_reliability(rel, out: Path):
    x = np.arange(len(BAND_KEYS))
    fig, (a, b) = plt.subplots(1, 2, figsize=(10, 3.4), constrained_layout=True)
    a.bar(x, [rel[k]["coherence"] for k in BAND_KEYS], color=MINT, edgecolor=TEAL)
    a.axhline(0.5, color=CORAL, lw=1, ls="--"); a.set_ylim(0, 1)
    a.set_xticks(x, BAND_KEYS); a.set_xlabel("Band (Hz)", color=MUTED)
    a.set_title("Coherence between the two mics", loc="left", color=INK, fontsize=11); _style(a)
    if "snr_skin_db" in rel[BAND_KEYS[0]]:
        b.bar(x - 0.18, [rel[k]["snr_skin_db"] for k in BAND_KEYS], 0.36, color=TEAL, label="Skin mic")
        b.bar(x + 0.18, [rel[k]["snr_air_db"] for k in BAND_KEYS], 0.36, color=CORAL, label="Air mic")
        b.legend(frameon=False, fontsize=9)
    b.set_xticks(x, BAND_KEYS); b.set_xlabel("Band (Hz)", color=MUTED)
    b.set_title("Voice above background (dB)", loc="left", color=INK, fontsize=11); _style(b)
    fig.savefig(out, dpi=200); plt.close(fig)


# ----------------------------------------------------------------------------- report

def _f(x, nd=2):
    return "n/a" if x is None or not np.isfinite(x) else f"{x:+.{nd}f}" if nd else f"{x:.0f}"


def run(root: str | Path, out: str | Path, main_site: str = "upper_chest_L") -> dict:
    out = Path(out); out.mkdir(parents=True, exist_ok=True)
    _font()
    clips = [c for c in (analyse_clip(s) for s in find_sessions(root)) if c is not None]
    used = [c for c in clips if c.kind != "other"]

    with open(out / "clips.csv", "w", newline="") as fh:
        w = csv.writer(fh)
        w.writerow(["folder", "kind", "study", "orient", "cond", "rep", "site", "task", "voiced_s", "clipped",
                    "flip_axis_error_deg", "moved_deg", "tilt_deg"]
                   + [f"gain_{b}" for b in BAND_KEYS] + [f"coh_{b}" for b in BAND_KEYS] + list(INDEX_DEFS))
        for c in clips:
            w.writerow([c.session.path.name, c.kind, c.study, c.orient, c.cond, c.rep, c.site, c.task,
                        f"{c.voiced_s:.1f}", f"{c.clip_frac:.4f}"]
                       + [c.session.meta.get(k_, "") for k_ in ("flip_axis_error_deg", "moved_deg", "tilt_deg")]
                       + [f"{c.gains[b]:.2f}" for b in BAND_KEYS] + [f"{c.coh[b]:.2f}" for b in BAND_KEYS]
                       + [f"{c.index(n):.2f}" for n in INDEX_DEFS])

    res = {"n_clips": len(clips), "n_used": len(used), "main_site": main_site, "sites": {}}
    # The phone with the most recordings is the main one; other phones get "@device" in their keys.
    counts = defaultdict(int)
    for c in used:
        counts[c.device] += 1
    devices = sorted(counts, key=lambda d_: -counts[d_])
    main_dev = devices[0] if devices else "?"
    res["devices"] = devices
    slug = lambda t: re.sub(r"[^A-Za-z0-9]+", "-", t).strip("-")
    combos = sorted({(c.site, c.task, c.device) for c in used if c.kind == "repeat"})
    for site, task, dev in combos:
        rows = session_table(used, site, task, device=dev)
        if not rows:
            continue
        key = f"{site}/{task}" + ("" if dev == main_dev else f"@{dev}")
        tag = f"{site}_{task}" + ("" if dev == main_dev else f"_{slug(dev)}")
        res["sites"][key] = {"rows": rows, "spread": spread_summary(rows)}
        fig_bands(rows, out / f"fig_bands_{tag}.png", f"{site.replace('_', ' ')}, \"{task}\"")
        for name in INDEX_DEFS:
            fig_index(rows, res["sites"][key]["spread"], name, out / f"fig_{name}_{tag}.png")
    main = res["sites"].get(f"{main_site}/ee", {"spread": {}, "rows": []})
    only_main = [c for c in used if c.device == main_dev]
    res["kshift"] = kshift_table(main["rows"], session_table(only_main, main_site, "ee", kind="kshift"), main["spread"])
    if res["kshift"]:
        for name in INDEX_DEFS:
            fig_kshift(res["kshift"], name, out / f"fig_kshift_{name}.png")
    per_dev = {d_: session_table(used, main_site, "ee", device=d_) for d_ in devices}
    per_dev = {d_: r for d_, r in per_dev.items() if r}
    res["cross_device"] = device_table(per_dev) if len(per_dev) >= 2 else None
    if res["cross_device"]:
        fig_devices(res["cross_device"], out / "fig_devices.png")
    used = only_main          # induced changes and band reliability are reported for the main phone
    res["induced"] = induced_table(used, main["spread"])
    if res["induced"]:
        for name in INDEX_DEFS:
            fig_induced(res["induced"], name, out / f"fig_induced_{name}.png")
    res["reliability"] = reliability(used, main_site)
    if any(np.isfinite(v["coherence"]) for v in res["reliability"].values()):
        fig_reliability(res["reliability"], out / "fig_reliability.png")

    # ---- summary in plain words
    L = ["# Flip-sensing study summary", "",
         f"{len(clips)} clips analysed, {len(used)} with a study label "
         f"({sum(c.kind == 'repeat' for c in used)} repeat, {sum(c.kind == 'induced' for c in used)} induced, "
         f"{sum(c.kind == 'background' for c in used)} background).", ""]
    for key, v in res["sites"].items():
        sp = v["spread"]
        L += [f"## {key}  ({sp['n_sessions']} sessions)", "",
              "| Band (Hz) | Normal (dB) | Hb (dB) | k (dB) | sd Normal | sd Hb | sd k |", "|---|---|---|---|---|---|---|"]
        for b in BAND_KEYS:
            t = sp["bands"][b]
            L.append(f"| {b} | {_f(t['N_mean'])} | {_f(t['Hb_mean'])} | {_f(t['k_mean'])} | {_f(t['sd_N'])} | {_f(t['sd_Hb'])} | {_f(t['sd_k'])} |")
        L.append("")
        for name in INDEX_DEFS:
            s = sp[name]
            L += [f"**{name}**: naive mean {_f(s['mean_naive'])} dB, flip-corrected mean {_f(s['mean_flip'])} dB, "
                  f"k in the index {_f(s['k_mean'])} ± {_f(s['k_sd'])} dB.",
                  f"Session-to-session sd with 2 clips each: naive {_f(s['sd_naive2'])} dB, flip-corrected {_f(s['sd_flip2'])} dB "
                  f"(ratio {_f(s['ratio_flip_over_naive'])}, 95 % interval {_f(s['ratio_ci95'][0])} to {_f(s['ratio_ci95'][1])}). "
                  f"SDC: naive {_f(s['sdc_naive2'])} dB, flip-corrected {_f(s['sdc_flip2'])} dB. "
                  f"Clip-to-clip sd inside a session: {_f(s['within_session_sd'])} dB.", ""]
        if sp["n_sessions"] < MIN_SESSIONS:
            L += [f"Fewer than {MIN_SESSIONS} sessions: spreads and SDC are not quoted yet.", ""]
    if res["induced"]:
        L += ["## Induced changes", ""]
        for row in res["induced"]:
            for name in INDEX_DEFS:
                r = row[name]
                verdict = {True: "beyond the SDC", False: "inside the SDC", None: "SDC not available yet"}[r["beyond_sdc"]]
                L.append(f"- {row['contrast']} ({row['n_pairs']} pairs), {name}: change {_f(r['delta_mean'])} dB "
                         f"(sd {_f(r['delta_sd'])}), same direction in every pair: {r['same_sign']}; "
                         f"session SDC {_f(r['sdc_session'])} dB -> {verdict}.")
        L.append("")
    if res["kshift"]:
        L += ["## Known mic change (tape over the bottom mic)", "",
              "If the flip works, the change is in k and in the naive index, not in the flip-corrected index.", ""]
        for row in res["kshift"]:
            for name in INDEX_DEFS:
                r = row[name]
                L.append(f"- tape {row['study']}, {name}: naive {_f(r['d_naive'])} dB, flip-corrected {_f(r['d_flip'])} dB, "
                         f"k {_f(r['d_k'])} dB (SDC of the flip-corrected index {_f(r['sdc_flip'])} dB).")
        L.append("")
    if res["cross_device"]:
        cd = res["cross_device"]
        L += ["## Two phones, same site", ""]
        for name in INDEX_DEFS:
            v = cd["index"][name]
            L.append(f"- {name}: " + "; ".join(f"{d_}: naive {_f(x['naive'])} dB, flip-corrected {_f(x['flip'])} dB ({x['n']} sessions)"
                                             for d_, x in v.items()))
        L += ["", "| Band (Hz) | " + " | ".join(f"{d_} naive | {d_} Hb" for d_ in cd["devices"]) + " |",
              "|---|" + "---|---|" * len(cd["devices"])]
        for b in BAND_KEYS:
            L.append(f"| {b} | " + " | ".join(f"{_f(cd['bands'][b][d_]['naive'])} | {_f(cd['bands'][b][d_]['flip'])}" for d_ in cd["devices"]) + " |")
        L.append("")
    L += ["## Band reliability (normal clips, main site)", "", "| Band (Hz) | Coherence | Skin-mic SNR (dB) | Air-mic SNR (dB) |", "|---|---|---|---|"]
    for b in BAND_KEYS:
        r = res["reliability"][b]
        L.append(f"| {b} | {_f(r['coherence'])} | {_f(r.get('snr_skin_db', float('nan')), 1)} | {_f(r.get('snr_air_db', float('nan')), 1)} |")
    (out / "summary.md").write_text("\n".join(L) + "\n", encoding="utf-8")
    (out / "results.json").write_text(json.dumps(res, indent=1, default=lambda o: None), encoding="utf-8")
    return res


if __name__ == "__main__":
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    r = run(sys.argv[1], sys.argv[2], *(sys.argv[3:4]))
    print((Path(sys.argv[2]) / "summary.md").read_text(encoding="utf-8"))
