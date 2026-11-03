"""Personal baseline: compare each day's measurements with the user's own usual days.

    python -m egophone.baseline <sessions_root> <out_dir> [--day YYYY-MM-DD]

Idea
----
People with chronic lung disease can sound abnormal even when they are well, so EgoPhone
does not ask "is this value normal for people in general?" but "is today's value outside
the range *I* usually have?".

1. Every recording is analysed with `report.analyse` (egophony index, crackle rate, ...).
2. Recordings from the same day, site and task are averaged -> one value per day.
3. For each (site, task, metric), the days marked "usual" form the baseline:
       mean m, day-to-day standard deviation sd, number of days n.
4. A new day's value x is "changed" when |x - m| > 1.96 * sd * sqrt(1 + 1/n).
   That limit is a 95% prediction interval for one new day: how far a usual day can
   wander by chance. We report it as the "smallest detectable change" (SDC).
   The day being tested is never part of its own baseline.
5. With fewer than MIN_DAYS usual days we say "not enough baseline" instead of guessing.

Outputs: daily_values.csv, baseline_stats.csv, compare_<day>.csv, trend_<site>_<metric>.png,
baseline_summary.md
"""
from __future__ import annotations

import csv
import sys
from collections import defaultdict
from datetime import datetime, timedelta, timezone
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np

from .io import Session, find_sessions
from .report import analyse, _style, INK, MUTED

KST = timezone(timedelta(hours=9))
MIN_DAYS = 3
Z95 = 1.96

# Which numbers to track for each task. Higher egophony / cough index = more "ee"->"ah".
METRICS = {
    "ee": ["egophony_idx"],
    "deep": ["crackle_rate"],
    "quiet": ["crackle_rate"],
    "cough": ["cough_idx"],
    "rr": ["resp_rate_bpm"],
}
USUAL = ("usual", "well", "")  # older sessions without a condition field count as usual


def session_day(s: Session) -> str:
    ms = s.meta.get("start_wall_ms")
    if ms:
        return datetime.fromtimestamp(int(ms) / 1000, tz=KST).date().isoformat()
    name = s.path.name  # yyyyMMdd_HHmmss_...
    return f"{name[0:4]}-{name[4:6]}-{name[6:8]}"


def daily_values(sessions: list[Session]) -> list[dict]:
    """One row per (participant, position, side, task, metric, day): mean over that day's repeats."""
    acc = defaultdict(list)
    cond = {}
    for s in sessions:
        task = s.meta.get("task", "")
        if task not in METRICS:
            continue
        row = analyse(s)
        day = session_day(s)
        for m in METRICS[task]:
            v = row.get(m)
            if v is None or v == "" or (isinstance(v, float) and np.isnan(v)):
                continue
            key = (s.meta.get("participant", ""), s.meta.get("position", ""), s.meta.get("side", ""), task, m, day)
            acc[key].append(float(v))
            # a day is "unwell" if any recording that day was marked unwell
            c = s.meta.get("condition", "")
            cond[key] = "unwell" if (c == "unwell" or cond.get(key) == "unwell") else "usual"
    out = []
    for key, vals in sorted(acc.items()):
        p, pos, side, task, m, day = key
        out.append({"participant": p, "position": pos, "side": side, "task": task, "metric": m,
                    "day": day, "condition": cond[key], "value": float(np.mean(vals)), "n_rec": len(vals)})
    return out


def baseline_stats(values: list[float]) -> dict:
    n = len(values)
    if n < 2:
        return {"n_days": n, "mean": float(np.mean(values)) if n else float("nan"), "sd": float("nan"), "sdc": float("nan")}
    sd = float(np.std(values, ddof=1))
    return {"n_days": n, "mean": float(np.mean(values)), "sd": sd, "sdc": Z95 * sd * np.sqrt(1 + 1 / n)}


def compare_day(daily: list[dict], day: str) -> list[dict]:
    """Compare every series measured on `day` with that series' usual days (excluding `day`)."""
    series = defaultdict(list)
    for r in daily:
        series[(r["participant"], r["position"], r["side"], r["task"], r["metric"])].append(r)
    out = []
    for key, rows in sorted(series.items()):
        today = [r for r in rows if r["day"] == day]
        if not today:
            continue
        base = [r["value"] for r in rows if r["day"] != day and r["condition"] == "usual"]
        st = baseline_stats(base)
        x = today[0]["value"]
        if st["n_days"] < MIN_DAYS or np.isnan(st["sdc"]):
            status = "not enough baseline"
        else:
            status = "changed" if abs(x - st["mean"]) > st["sdc"] else "usual"
        out.append({"participant": key[0], "position": key[1], "side": key[2], "task": key[3], "metric": key[4],
                    "day": day, "condition": today[0]["condition"], "value": round(x, 2),
                    "baseline_days": st["n_days"], "baseline_mean": round(st["mean"], 2),
                    "day_to_day_sd": round(st["sd"], 2), "sdc": round(st["sdc"], 2),
                    "change": round(x - st["mean"], 2) if st["n_days"] else "", "status": status})
    return out


def plot_trend(key, rows: list[dict], out: Path):
    rows = sorted(rows, key=lambda r: r["day"])
    days = [r["day"] for r in rows]
    x = np.arange(len(days))
    v = np.array([r["value"] for r in rows])
    usual = np.array([r["condition"] == "usual" for r in rows])
    fig, ax = plt.subplots(figsize=(6.5, 3.0), constrained_layout=True)
    if usual.sum() >= 2:
        st = baseline_stats(list(v[usual]))
        ax.axhspan(st["mean"] - st["sdc"], st["mean"] + st["sdc"], color="#1e6f5c", alpha=0.12, lw=0,
                   label="usual range (baseline ± SDC)")
        ax.axhline(st["mean"], color="#1e6f5c", lw=1)
    ax.plot(x, v, color=MUTED, lw=1, zorder=1)
    ax.scatter(x[usual], v[usual], color="#1e6f5c", s=28, zorder=2, label="usual day")
    if (~usual).any():
        ax.scatter(x[~usual], v[~usual], color="#d1603d", s=36, zorder=3, label="unwell day")
    ax.set_xticks(x, [d[5:] for d in days], fontsize=8, rotation=0)
    ax.set_ylabel(key[4], fontsize=9, color=MUTED)
    ax.set_title(f"{key[1]} {key[2]} / {key[3]}", fontsize=10, color=INK, loc="left")
    ax.legend(frameon=False, fontsize=8, loc="best")
    _style(ax)
    fig.savefig(out, dpi=150)
    plt.close(fig)


def _write_csv(path: Path, rows: list[dict]):
    if not rows:
        return
    with open(path, "w", newline="", encoding="utf-8") as fh:
        w = csv.DictWriter(fh, fieldnames=list(rows[0]))
        w.writeheader()
        w.writerows(rows)


def main(root: str, out_dir: str, day: str | None = None):
    out = Path(out_dir)
    out.mkdir(parents=True, exist_ok=True)
    sessions = find_sessions(root)
    daily = daily_values(sessions)
    if not daily:
        print("No ee / deep / cough / rr sessions found.")
        return []
    _write_csv(out / "daily_values.csv", daily)

    series = defaultdict(list)
    for r in daily:
        series[(r["participant"], r["position"], r["side"], r["task"], r["metric"])].append(r)
    stats_rows = []
    for key, rows in sorted(series.items()):
        st = baseline_stats([r["value"] for r in rows if r["condition"] == "usual"])
        stats_rows.append({"participant": key[0], "position": key[1], "side": key[2], "task": key[3], "metric": key[4],
                           **{k: round(v, 3) if isinstance(v, float) else v for k, v in st.items()}})
        if len(rows) >= 2:
            plot_trend(key, rows, out / f"trend_{key[1]}_{key[2]}_{key[3]}_{key[4]}.png")
    _write_csv(out / "baseline_stats.csv", stats_rows)

    day = day or max(r["day"] for r in daily)
    cmp_rows = compare_day(daily, day)
    _write_csv(out / f"compare_{day}.csv", cmp_rows)

    n_days = len({r["day"] for r in daily})
    lines = [f"# Personal baseline report ({n_days} days, compared day: {day})\n",
             "SDC = smallest detectable change (95%): a change smaller than this is within usual day-to-day variation.\n",
             "| site | task | metric | today | baseline (n days) | SDC | status |", "|---|---|---|---|---|---|---|"]
    for r in cmp_rows:
        lines.append(f"| {r['position']} {r['side']} | {r['task']} | {r['metric']} | {r['value']} | "
                     f"{r['baseline_mean']} ({r['baseline_days']}) | {r['sdc']} | **{r['status']}** |")
    (out / "baseline_summary.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))
    return cmp_rows


if __name__ == "__main__":
    args = sys.argv[1:]
    d = None
    if "--day" in args:
        i = args.index("--day")
        d = args[i + 1]
        args = args[:i] + args[i + 2:]
    if len(args) != 2:
        print(__doc__)
        sys.exit(1)
    main(args[0], args[1], d)
