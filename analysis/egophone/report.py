"""Analyse a folder of EgoPhone sessions and write tables and figures.

    python -m egophone.report <sessions_root> <out_dir>

Outputs:
    features.csv          one row per session (band SNR, transfer gains, egophony index, formants, RR)
    asymmetry.csv         right-minus-left per (participant, position, task)
    fig_<session>.png     spectrograms (chest / air) + transfer function
    fig_lr_<...>.png      left vs right transfer functions for each symmetric pair
    summary.md            short human-readable summary
"""
from __future__ import annotations

import csv
import sys
from collections import defaultdict
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
from scipy import signal

from . import features as F
from .io import Session, find_sessions

INK, MUTED, GRID = "#1f2933", "#6b7785", "#e3e7ec"
COL_L, COL_R = "#1e6f5c", "#d1603d"


def analyse(s: Session) -> dict:
    row = {"session": s.path.name, **{k: s.meta.get(k, "") for k in ("participant", "position", "side", "task", "device", "audio_source", "room", "condition", "exam_id")}}
    row["duration_s"] = round(len(s.chest) / s.sr, 2)
    row["channels"] = s.audio.shape[1]
    if s.task_is_voice() and s.air is not None:
        mask = F.voiced_mask(s.air, s.sr)
        row["voiced_s"] = round(mask.sum() / s.sr, 2)
        if mask.sum() > s.sr * 0.5:
            f, h, coh = F.transfer_function(s.chest, s.air, s.sr, mask)
            g = F.band_gains(f, h, coh=coh)
            for k, v in g.items():
                row[f"gain_{k}"] = round(v, 2)
            for k, v in F.band_snr(s.chest, s.sr, mask).items():
                row[f"snr_{k}"] = round(v, 2)
            row["egophony_idx"] = round(F.egophony_index(g), 2)
            seg = s.chest[mask][: s.sr]  # first second of voiced chest audio
            fm = F.lpc_formants(seg, s.sr) if len(seg) > 1000 else []
            row["chest_F1"], row["chest_F2"] = (round(fm[0]) if len(fm) > 0 else ""), (round(fm[1]) if len(fm) > 1 else "")
            seg_a = s.air[mask][: s.sr]
            fa = F.lpc_formants(seg_a, s.sr) if len(seg_a) > 1000 else []
            row["air_F1"], row["air_F2"] = (round(fa[0]) if len(fa) > 0 else ""), (round(fa[1]) if len(fa) > 1 else "")
            row["_tf"] = (f, h, coh)
    if s.meta.get("task") in ("deep", "quiet"):
        row["crackle_rate"] = round(F.crackle_rate(s.chest, s.sr), 1)
    if s.meta.get("task") == "cough" and s.air is not None:
        for k, v in F.cough_features(s.chest, s.air, s.sr).items():
            row[k] = round(v, 2)
    imu = s.imu.get("linear") if "linear" in s.imu else s.imu.get("accel")
    if s.meta.get("task") == "rr" and imu is not None and len(imu) > 100:
        row["resp_rate_bpm"] = round(F.respiratory_rate(imu[:, 0], imu[:, 1:4]), 1)
    return row


def _style(ax):
    for sp in ("top", "right"):
        ax.spines[sp].set_visible(False)
    ax.tick_params(colors=MUTED, labelsize=8)
    for sp in ("left", "bottom"):
        ax.spines[sp].set_color(MUTED)
    ax.grid(True, color=GRID, lw=0.6)


def plot_session(s: Session, row: dict, out: Path):
    n = 3 if "_tf" in row else 2
    fig, axes = plt.subplots(n, 1, figsize=(8, 2.4 * n), constrained_layout=True)
    chans = [("Chest mic (through the body)", s.chest)]
    if s.air is not None:
        chans.append(("Air mic (original voice)", s.air))
    for ax, (title, x) in zip(axes, chans):
        f, t, sxx = signal.spectrogram(x, fs=s.sr, nperseg=1024, noverlap=768)
        sel = f <= 4000
        ax.pcolormesh(t, f[sel], 10 * np.log10(sxx[sel] + 1e-14), shading="auto", cmap="magma")
        ax.set_title(title, fontsize=9, color=INK, loc="left")
        ax.set_ylabel("Hz", fontsize=8, color=MUTED)
        ax.tick_params(labelsize=8, colors=MUTED)
    if "_tf" in row:
        f, h, coh = row["_tf"]
        ax = axes[-1]
        sel = (f >= 80) & (f <= 4000)
        ax.plot(f[sel], h[sel], color=COL_L, lw=1.4)
        ax.set_xscale("log")
        ax.set_xlabel("Frequency (Hz)", fontsize=8, color=MUTED)
        ax.set_ylabel("Chest / air (dB)", fontsize=8, color=MUTED)
        ax.set_title("Transfer gain over voiced segments", fontsize=9, color=INK, loc="left")
        _style(ax)
    fig.suptitle(s.label, fontsize=10, color=INK)
    fig.savefig(out, dpi=150)
    plt.close(fig)


def plot_pair(key, left: dict, right: dict, out: Path):
    fig, ax = plt.subplots(figsize=(6.5, 3.2), constrained_layout=True)
    for row, col, name in ((left, COL_L, "Left"), (right, COL_R, "Right")):
        f, h, _ = row["_tf"]
        sel = (f >= 80) & (f <= 4000)
        ax.plot(f[sel], h[sel], color=col, lw=1.5, label=name)
    ax.set_xscale("log")
    ax.set_xlabel("Frequency (Hz)", fontsize=9, color=MUTED)
    ax.set_ylabel("Chest / air gain (dB)", fontsize=9, color=MUTED)
    ax.set_title(" / ".join(key), fontsize=10, color=INK, loc="left")
    ax.legend(frameon=False, fontsize=9)
    _style(ax)
    fig.savefig(out, dpi=150)
    plt.close(fig)


def main(root: str, out_dir: str):
    out = Path(out_dir)
    out.mkdir(parents=True, exist_ok=True)
    sessions = find_sessions(root)
    if not sessions:
        print(f"No sessions (meta.json) found under {root}")
        return
    rows = []
    for s in sessions:
        r = analyse(s)
        rows.append(r)
        plot_session(s, r, out / f"fig_{s.path.name}.png")
    keys = sorted({k for r in rows for k in r if not k.startswith("_")}, key=lambda k: (k.startswith(("gain", "snr", "chest", "air", "ego", "resp", "crackle", "cough")), k))
    with open(out / "features.csv", "w", newline="", encoding="utf-8") as fh:
        w = csv.DictWriter(fh, fieldnames=keys)
        w.writeheader()
        for r in rows:
            w.writerow({k: r.get(k, "") for k in keys})

    pairs = defaultdict(dict)
    for r in rows:
        if "_tf" in r:
            pairs[(r["participant"], r["position"], r["task"])][r["side"]] = r
    asym_rows = []
    for key, d in sorted(pairs.items()):
        if "L" in d and "R" in d:
            gl = {k[5:]: v for k, v in d["L"].items() if k.startswith("gain_")}
            gr = {k[5:]: v for k, v in d["R"].items() if k.startswith("gain_")}
            a = F.asymmetry(gl, gr)
            asym_rows.append({"participant": key[0], "position": key[1], "task": key[2],
                              **{f"R-L_{k}": round(v, 2) for k, v in a.items()},
                              "R-L_egophony_idx": round(d["R"]["egophony_idx"] - d["L"]["egophony_idx"], 2)})
            plot_pair(key, d["L"], d["R"], out / f"fig_lr_{'_'.join(key)}.png")
    if asym_rows:
        with open(out / "asymmetry.csv", "w", newline="", encoding="utf-8") as fh:
            w = csv.DictWriter(fh, fieldnames=list(asym_rows[0]))
            w.writeheader()
            w.writerows(asym_rows)

    lines = [f"# EgoPhone analysis: {len(rows)} sessions\n"]
    voice = [r for r in rows if "egophony_idx" in r]
    if voice:
        lines.append("| session | position | side | task | SNR 100-400 Hz (dB) | gain 200-400 | gain 800-1600 | egophony idx |")
        lines.append("|---|---|---|---|---|---|---|---|")
        for r in voice:
            snr = np.mean([r.get("snr_100-200", np.nan), r.get("snr_200-400", np.nan)])
            lines.append(f"| {r['session']} | {r['position']} | {r['side']} | {r['task']} | {snr:.1f} | {r['gain_200-400']} | {r['gain_800-1600']} | {r['egophony_idx']} |")
    rr = [r for r in rows if "resp_rate_bpm" in r]
    if rr:
        lines.append("\nRespiratory rate: " + ", ".join(f"{r['session']}: {r['resp_rate_bpm']} /min" for r in rr))
    if asym_rows:
        lines.append(f"\n{len(asym_rows)} left/right pairs analysed; see asymmetry.csv.")
    (out / "summary.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))


if __name__ == "__main__":
    if len(sys.argv) != 3:
        print(__doc__)
        sys.exit(1)
    main(sys.argv[1], sys.argv[2])
