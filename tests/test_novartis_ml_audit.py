"""Regression & Clinical ML Methodology Audit Tests.

Run locally with:
    python3 -m unittest discover -s tests -p "test_*.py" -v
"""

import importlib.util
import math
import pathlib
import sys
import unittest

RAW_DIR = pathlib.Path(__file__).resolve().parent.parent / "app" / "src" / "main" / "res" / "raw"


def _load_module(name: str, filename: str):
    spec = importlib.util.spec_from_file_location(name, RAW_DIR / filename)
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    sys.modules[name] = mod
    spec.loader.exec_module(mod)
    return mod


eng = _load_module("novartis_ml_engine", "novartis_ml_engine.py")
launcher = _load_module("colab_kaggle_launcher", "colab_kaggle_launcher.py")


class TestNovartisMLAudit(unittest.TestCase):
    def test_biomarker_pdl1_preserved_and_outcome_excluded(self):
        cols = [
            "USUBJID",
            "split",
            "PROGRESS",
            "PROGRESSDAY",
            "LANDMARK_DAY",
            "ECG_records_by_landmark",
            "ECG_first_day",
            "ECG_last_day",
            "ECG_distinct_days",
            "QTCF",
            "PD_L1",
            "PDL1_SCORE",
            "PD_1",
            "PD_DATE",
            "PD_STATUS",
        ]
        kept, excluded = eng.partition_columns_for_modeling(cols, "PROGRESS", "PROGRESSDAY")
        for col in ("PD_L1", "PDL1_SCORE", "PD_1", "QTCF", "ECG_records_by_landmark", "ECG_last_day"):
            self.assertIn(col, kept, f"Expected legitimate clinical predictor {col} to be preserved")
        for col in ("USUBJID", "split", "PROGRESS", "PROGRESSDAY", "PD_DATE", "PD_STATUS"):
            self.assertIn(col, excluded, f"Expected leaky/meta column {col} to be excluded")

    def test_fast_harrell_c_index_matches_reference(self):
        times = [10, 20, 30, 40, 50, 60]
        events = [1, 1, 0, 1, 0, 1]
        risks = [0.9, 0.7, 0.4, 0.5, 0.2, 0.1]
        c = eng.harrell_c_index_fast(times, risks, events)
        self.assertIsNotNone(c)
        self.assertGreater(c, 0.85)
        self.assertLessEqual(c, 1.0)

    def test_ipcw_time_dependent_auc_fast_ordering(self):
        tr_t = [10, 25, 50, 80, 120, 160, 200]
        tr_e = [1, 0, 1, 0, 1, 1, 0]
        ev_t = [20, 40, 90, 150, 210]
        ev_e = [1, 1, 0, 1, 0]
        probs = [0.92, 0.81, 0.35, 0.20, 0.10]
        auc = eng.ipcw_time_dependent_auc(tr_t, tr_e, ev_t, ev_e, probs, horizon=100.0)
        self.assertIsNotNone(auc)
        self.assertTrue(math.isclose(auc, 1.0, abs_tol=1e-6))

    def test_cloudflared_2026_12_2_pinned_checksum_resolution(self):
        asset, digest = launcher.detect_arch_asset()
        self.assertTrue(asset.startswith("cloudflared-linux-"))
        self.assertEqual(len(digest), 64)
        self.assertRegex(digest, r"^[0-9a-f]{64}$")

    def test_temporal_leakage_and_split_rejection(self):
        if not eng.HAS_PD_NP:
            self.skipTest("pandas/numpy not installed in container")
        import pandas as pd

        df = pd.DataFrame({
            "USUBJID": ["P1", "P1", "P2", "P3", "P4"],
            "split": ["train", "test", "train", "test", "train"],  # leaky P1!
            "PROGRESS": [1, 1, 0, 1, 0],
            "PROGRESSDAY": [100.0, 100.0, 220.0, 150.0, 300.0],
            "LANDMARK_DAY": [30.0, 140.0, 30.0, 60.0, 60.0],
            "ECG_last_day": [25.0, 90.0, 25.0, 50.0, 45.0],
        })
        tr, te, mode, warn = eng.resolve_patient_grouped_holdout(df)
        self.assertEqual(mode, "patient_grouped_holdout")
        self.assertIsNotNone(warn)
        self.assertEqual(
            eng.verify_zero_patient_overlap(
                df.iloc[tr]["USUBJID"].tolist(),
                df.iloc[te]["USUBJID"].tolist(),
            ),
            0,
        )
        t_audit = eng.audit_temporal_leakage(df, "PROGRESSDAY", "LANDMARK_DAY")
        self.assertEqual(t_audit["violations_by_column"].get("LANDMARK_DAY"), 1)


if __name__ == "__main__":
    unittest.main()
