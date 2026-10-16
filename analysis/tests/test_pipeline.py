"""Pipeline checks on synthetic signals. Run: python -m tests.test_pipeline  (from analysis/)."""
import tempfile
from pathlib import Path

import numpy as np

from egophone import features as F
from egophone import report
from egophone import synth as S

SR = 48000


def gains_for(f0=120, level=0.3, cutoff=350, seed=0):
    air = S.voice(SR, 6, f0=f0, level=level, seed=seed)
    chest = S.body(air, SR, cutoff=cutoff, seed=seed + 10)
    mask = F.voiced_mask(air, SR)
    f, h, coh = F.transfer_function(chest, air, SR, mask)
    return F.band_gains(f, h, coh=coh), chest, air, mask


def chest_only_shape(chest, mask):
    """Thomas et al.-style feature: chest PSD normalised by its maximum (no reference)."""
    f, p = F.welch_psd(chest, SR, mask)
    p = p / p.max()
    db = 10 * np.log10(p + 1e-20)
    hi = db[(f >= 400) & (f < 1600)].mean()
    lo = db[(f >= 100) & (f < 400)].mean()
    return hi - lo


def test_voiced_mask():
    air = S.voice(SR, 6, on_s=0.8, off_s=0.4)
    mask = F.voiced_mask(air, SR)
    frac = mask.mean()
    assert 0.5 < frac < 0.8, frac  # true on-fraction is 0.67


def test_calibration_invariance():
    """Same body, different loudness and pitch -> transfer gains barely change."""
    g1, c1, _, m1 = gains_for(f0=110, level=0.4)
    g2, c2, _, m2 = gains_for(f0=190, level=0.08, seed=3)
    diffs = [abs(g1[k] - g2[k]) for k in ("100-200", "200-400", "400-800", "800-1600")]
    assert max(diffs) < 1.5, diffs
    ei_diff = abs(F.egophony_index(g1) - F.egophony_index(g2))
    shape_diff = abs(chest_only_shape(c1, m1) - chest_only_shape(c2, m2))
    print(f"  pitch/loudness change -> dual-mic egophony idx shift {ei_diff:.2f} dB, "
          f"chest-only (max-normalised) shift {shape_diff:.2f} dB")
    assert ei_diff < shape_diff


def test_asymmetry_detected():
    gl, *_ = gains_for(cutoff=350)                 # "normal" side
    gr, *_ = gains_for(cutoff=900, seed=5)         # "consolidated" side transmits more
    gl2, *_ = gains_for(cutoff=350, f0=150, seed=7)  # repeat of the normal side
    d_sick = F.egophony_index(gr) - F.egophony_index(gl)
    d_same = F.egophony_index(gl2) - F.egophony_index(gl)
    print(f"  egophony idx R-L: consolidated-vs-normal {d_sick:.2f} dB, normal-vs-normal {d_same:.2f} dB")
    assert d_sick > 3.0 and abs(d_same) < 1.0


def test_respiratory_rate():
    imu = S.breathing_imu(rate_bpm=15, dur=30)
    rr = F.respiratory_rate(imu[:, 0], imu[:, 1:4])
    assert abs(rr - 15) < 1.0, rr


def test_formants_air():
    air = S.voice(SR, 2, vowel="ee", on_s=2, off_s=0.01)
    fm = F.lpc_formants(air[SR // 2: SR], SR)
    assert abs(fm[0] - 270) < 120 and abs(fm[1] - 2300) < 300, fm


def test_report_end_to_end():
    with tempfile.TemporaryDirectory() as d:
        root = Path(d) / "sessions"
        for side, cut in (("L", 350), ("R", 900)):
            air = S.voice(SR, 6, seed=1 if side == "L" else 2)
            S.write_session(root / f"p01_lower_side_{side}_ee", SR, S.body(air, SR, cutoff=cut), air,
                            {"participant": "p01", "position": "lower_side", "side": side, "task": "ee"})
        S.write_session(root / "p01_rr", SR, np.zeros(SR), np.zeros(SR),
                        {"participant": "p01", "position": "abdomen", "side": "C", "task": "rr"},
                        imu=S.breathing_imu(18, 30))
        out = Path(d) / "out"
        report.main(str(root), str(out))
        assert (out / "features.csv").exists() and (out / "asymmetry.csv").exists()
        assert any(out.glob("fig_lr_*.png"))
        text = (out / "summary.md").read_text()
        assert "Respiratory rate" in text


if __name__ == "__main__":
    import inspect, sys
    fails = 0
    for name, fn in sorted(inspect.getmembers(sys.modules[__name__], inspect.isfunction)):
        if name.startswith("test_"):
            try:
                fn()
                print(f"PASS {name}")
            except AssertionError as e:
                fails += 1
                print(f"FAIL {name}: {e}")
    sys.exit(1 if fails else 0)
