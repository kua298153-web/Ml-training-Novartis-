"""Regression, End-to-End Survival ML, and Security Audit Tests.

Run locally with:
    python3 -m unittest discover -s tests -p "test_*.py" -v
"""

import csv
import importlib.util
import io
import json
import math
import pathlib
import random
import sys
import tempfile
import time
import unittest
import zipfile

RAW_DIR = pathlib.Path(__file__).resolve().parent.parent / "app" / "src" / "main" / "res" / "raw"
if str(RAW_DIR) not in sys.path:
    sys.path.insert(0, str(RAW_DIR))


def _load_module(name: str, filename: str):
    spec = importlib.util.spec_from_file_location(name, RAW_DIR / filename)
    assert spec and spec.loader
    mod = importlib.util.module_from_spec(spec)
    sys.modules[name] = mod
    spec.loader.exec_module(mod)
    return mod


eng = _load_module("novartis_ml_engine", "novartis_ml_engine.py")
srv = _load_module("server", "server.py")
launcher = _load_module("colab_kaggle_launcher", "colab_kaggle_launcher.py")


def _write_synthetic_cohort_csv(target: pathlib.Path, n_patients: int = 48, seed: int = 7) -> list[str]:
    """Generate a realistic multi-landmark breast-cancer survival CSV with known risk signal."""
    rng = random.Random(seed)
    patient_ids: list[str] = []
    fieldnames = [
        "USUBJID",
        "LANDMARK_DAY",
        "PROGRESS",
        "PROGRESSDAY",
        "AGE",
        "ARM",
        "QTCF",
        "ECG_last_day",
        "PD_L1",
        "PD_STATUS",
    ]
    with open(target, "w", encoding="utf-8", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=fieldnames)
        writer.writeheader()
        for idx in range(n_patients):
            pid = f"SYN-SUBJ-{idx:04d}"
            patient_ids.append(pid)
            age = round(rng.uniform(38.0, 78.0), 1)
            arm = "Ribociclib+ET" if idx % 2 == 0 else "Placebo+ET"
            pdl1 = round(rng.uniform(0.0, 100.0), 2)
            qtcf = round(rng.gauss(430.0, 22.0), 1)
            # True survival hazard increases with age and QTcF, decreases on active arm
            lin_risk = 0.04 * (age - 55.0) + 0.025 * (qtcf - 430.0) - (0.9 if arm == "Ribociclib+ET" else 0.0)
            rate = max(0.0006, 0.004 * math.exp(lin_risk))
            ev_time = -math.log(max(1e-6, rng.random())) / rate
            cens_time = rng.uniform(180.0, 520.0)
            observed_t = round(max(15.0, min(ev_time, cens_time)), 1)
            prog = 1 if ev_time <= cens_time else 0
            # Emit 2 landmark observations per patient when observed_t allows
            landmarks = [0.0, 30.0] if observed_t > 60.0 else [0.0]
            for lm in landmarks:
                ecg_last = round(max(0.0, min(lm, observed_t - 1.0)), 1)
                writer.writerow({
                    "USUBJID": pid,
                    "LANDMARK_DAY": lm,
                    "PROGRESS": prog,
                    "PROGRESSDAY": observed_t,
                    "AGE": age,
                    "ARM": arm,
                    "QTCF": round(qtcf + (rng.gauss(0.0, 3.0) if lm > 0 else 0.0), 1),
                    "ECG_last_day": ecg_last,
                    "PD_L1": pdl1,
                    "PD_STATUS": "PD" if prog == 1 else "SD",  # leaky outcome col; must be excluded!
                })
    return patient_ids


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

    def test_pure_python_split_rejection_and_temporal_leakage_audit(self):
        cols = ["USUBJID", "split", "PROGRESS", "PROGRESSDAY", "LANDMARK_DAY", "ECG_last_day"]
        leaky_records = [
            {"USUBJID": "P1", "split": "train", "PROGRESS": "1", "PROGRESSDAY": "100", "LANDMARK_DAY": "30", "ECG_last_day": "25"},
            {"USUBJID": "P1", "split": "test", "PROGRESS": "1", "PROGRESSDAY": "100", "LANDMARK_DAY": "140", "ECG_last_day": "120"},
            {"USUBJID": "P2", "split": "train", "PROGRESS": "0", "PROGRESSDAY": "220", "LANDMARK_DAY": "30", "ECG_last_day": "25"},
            {"USUBJID": "P3", "split": "test", "PROGRESS": "1", "PROGRESSDAY": "150", "LANDMARK_DAY": "60", "ECG_last_day": "50"},
            {"USUBJID": "P4", "split": "train", "PROGRESS": "0", "PROGRESSDAY": "300", "LANDMARK_DAY": "60", "ECG_last_day": "45"},
        ]
        tr, te, mode, warn, sig = eng.resolve_patient_grouped_holdout_records(cols, leaky_records, seed=11)
        self.assertEqual(mode, "patient_grouped_holdout")
        self.assertIsNotNone(warn)
        self.assertEqual(len(sig), 16)
        self.assertEqual(
            eng.verify_zero_patient_overlap(
                [leaky_records[i]["USUBJID"] for i in tr],
                [leaky_records[i]["USUBJID"] for i in te],
            ),
            0,
        )

        # Clean split should be honored verbatim
        clean_records = [dict(r) for r in leaky_records]
        clean_records[1]["split"] = "train"
        tr_c, te_c, mode_c, warn_c, _sig_c = eng.resolve_patient_grouped_holdout_records(cols, clean_records, seed=11)
        self.assertEqual(mode_c, "existing_split:split")
        self.assertIsNone(warn_c)
        self.assertEqual(
            eng.verify_zero_patient_overlap(
                [clean_records[i]["USUBJID"] for i in tr_c],
                [clean_records[i]["USUBJID"] for i in te_c],
            ),
            0,
        )

        audit = eng.audit_temporal_leakage_records(cols, leaky_records, "PROGRESSDAY", "LANDMARK_DAY")
        self.assertEqual(audit["violations_by_column"].get("LANDMARK_DAY"), 1)
        self.assertEqual(audit["violations_by_column"].get("ECG_last_day"), 1)
        self.assertIsNotNone(audit["warning"])

    def test_survival_metrics_harrell_uno_auc_brier_ibs(self):
        times = [10, 20, 30, 40, 50, 60]
        events = [1, 1, 0, 1, 0, 1]
        risks = [0.9, 0.7, 0.4, 0.5, 0.2, 0.1]
        c = eng.harrell_c_index_fast(times, risks, events)
        self.assertIsNotNone(c)
        self.assertGreater(c, 0.85)
        self.assertLessEqual(c, 1.0)

        uno_c = eng.uno_ipcw_c_index(times, events, times, events, risks)
        self.assertIsNotNone(uno_c)
        self.assertGreater(uno_c, 0.8)

        tr_t = [10, 25, 50, 80, 120, 160, 200]
        tr_e = [1, 0, 1, 0, 1, 1, 0]
        ev_t = [20, 40, 90, 150, 210]
        ev_e = [1, 1, 0, 1, 0]
        probs = [0.92, 0.81, 0.35, 0.20, 0.10]
        auc = eng.ipcw_time_dependent_auc(tr_t, tr_e, ev_t, ev_e, probs, horizon=100.0)
        self.assertIsNotNone(auc)
        self.assertTrue(math.isclose(auc, 1.0, abs_tol=1e-6))

        bs1 = eng.ipcw_brier_score(tr_t, tr_e, ev_t, ev_e, [1.0 - p for p in probs], horizon=100.0)
        bs2 = eng.ipcw_brier_score(tr_t, tr_e, ev_t, ev_e, [1.0 - p for p in probs], horizon=160.0)
        self.assertIsNotNone(bs1)
        self.assertIsNotNone(bs2)
        assert bs1 is not None and bs2 is not None
        self.assertGreaterEqual(bs1, 0.0)
        self.assertLess(bs1, 0.25)
        ibs = eng.integrated_brier_score([100.0, 160.0], [bs1, bs2])
        self.assertIsNotNone(ibs)

    def test_end_to_end_real_training_pipeline_and_no_phi_leak(self):
        with tempfile.TemporaryDirectory() as tmp:
            csv_path = pathlib.Path(tmp) / "cohort.csv"
            pids = _write_synthetic_cohort_csv(csv_path, n_patients=48, seed=19)
            progress_events: list[float] = []
            report, artifact = eng.run_training_pipeline(
                csv_path=csv_path,
                run_id="test_e2e_01",
                cv_folds=3,
                horizons=[90, 180, 300],
                models=["CoxPH_Ridge", "XGBoost_Survival_Cox", "RandomSurvivalForest"],
                seed=42,
                on_progress=lambda pct, _msg: progress_events.append(pct),
            )
            self.assertFalse(report["is_synthetic_preview"])
            self.assertTrue(report["generated_by_real_pipeline"])
            self.assertEqual(report["patient_overlap_verified"], 0)
            self.assertEqual(report["unique_patients"], 48)
            self.assertEqual(report["landmark_count"], 2)
            self.assertIn("PD_STATUS", report["excluded_features"])
            self.assertNotIn("PD_L1", report["excluded_features"])
            self.assertEqual(len(report["model_metrics"]), 3)
            self.assertIn(report["best_model"], {"CoxPH_Ridge", "XGBoost_Survival_Cox", "RandomSurvivalForest"})
            self.assertGreaterEqual(len(progress_events), 5)
            self.assertEqual(progress_events[-1], 1.0)
            self.assertTrue(report["survival_curves"])
            for key in ("low", "mid", "high"):
                self.assertGreaterEqual(len(report["survival_curves"][key]), 2)

            # Verify patient-level C-index, bootstrap CI, and KM baseline skill computed
            cox_row = next(m for m in report["model_metrics"] if m["model_name"] == "CoxPH_Ridge")
            self.assertIsNotNone(cox_row["harrell_c"])
            self.assertIsNotNone(cox_row["patient_level_c"])
            self.assertIsNotNone(cox_row["km_baseline_ibs"])
            if cox_row["ci_95_low"] is not None:
                self.assertLessEqual(cox_row["ci_95_low"], cox_row["ci_95_high"])

            # Verify zero raw patient IDs leaked into report or model artifact JSON
            report_blob = json.dumps(report)
            artifact_blob = json.dumps(artifact)
            for pid in pids:
                self.assertNotIn(pid, report_blob)
                self.assertNotIn(pid, artifact_blob)

    def test_server_trusted_proxy_and_dataset_overwrite_protection(self):
        # Untrusted peer spoofing X-Forwarded-For must be ignored
        self.assertEqual(
            srv.resolve_client_ip("203.0.113.50", "198.51.100.1", {"127.0.0.1", "::1"}),
            "203.0.113.50",
        )
        # Trusted local proxy walks right-to-left skipping trusted hops
        self.assertEqual(
            srv.resolve_client_ip("127.0.0.1", "198.51.100.9, 10.0.0.2", {"127.0.0.1", "10.0.0.2"}),
            "198.51.100.9",
        )

        with tempfile.TemporaryDirectory() as tmp:
            store = srv.DatasetStore(pathlib.Path(tmp) / "datasets")
            meta1 = store.save_uploaded_stream("cohort.csv", [b"USUBJID,PROGRESS,PROGRESSDAY\nP1,1,10\n"], overwrite=False)
            self.assertEqual(meta1["version"], 1)
            with self.assertRaises(FileExistsError):
                store.save_uploaded_stream("cohort.csv", [b"overwrite attempt"], overwrite=False)
            meta2 = store.save_uploaded_stream("cohort.csv", [b"USUBJID,PROGRESS,PROGRESSDAY\nP1,0,20\n"], overwrite=True)
            self.assertEqual(meta2["version"], 2)
            self.assertNotEqual(meta1["sha256"], meta2["sha256"])

    def test_server_job_manager_lifecycle_and_crash_recovery(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = pathlib.Path(tmp)
            store = srv.DatasetStore(base / "datasets")
            csv_src = base / "src.csv"
            _write_synthetic_cohort_csv(csv_src, n_patients=36, seed=3)
            store.save_uploaded_stream("cohort.csv", [csv_src.read_bytes()], overwrite=False)

            mgr = srv.TrainingJobManager(base / "runs", store)
            st = mgr.start_job("cohort.csv", cv_folds=3, horizons=[90, 180], models=["CoxPH_Ridge"], seed=5)
            run_id = st["run_id"]
            deadline = time.monotonic() + 20.0
            final_state = st
            while time.monotonic() < deadline:
                final_state = mgr.get_state(run_id)
                if final_state["status"] in ("completed", "failed", "cancelled"):
                    break
                time.sleep(0.05)
            self.assertEqual(final_state["status"], "completed", msg=str(final_state))
            self.assertTrue(final_state["has_report"])
            self.assertTrue(final_state["has_model"])
            self.assertTrue(mgr.get_report_path(run_id).exists())
            self.assertTrue(mgr.get_model_path(run_id).exists())
            logs = mgr.get_logs(run_id)
            self.assertGreaterEqual(len(logs), 3)

            # Simulate orphaned running job after restart
            orphan_dir = base / "runs" / "orphan_job_01"
            orphan_dir.mkdir(parents=True)
            (orphan_dir / "state.json").write_text(json.dumps({"run_id": "orphan_job_01", "status": "running"}), encoding="utf-8")
            recovered = mgr.recover_orphaned_jobs()
            self.assertEqual(recovered, 1)
            self.assertEqual(mgr.get_state("orphan_job_01")["status"], "interrupted")

    def test_server_zip_validation_rejects_traversal_and_symlinks(self):
        with tempfile.TemporaryDirectory() as tmp:
            bad_trav = pathlib.Path(tmp) / "trav.zip"
            with zipfile.ZipFile(bad_trav, "w") as zf:
                zf.writestr("../escape.csv", "a,b\n1,2\n")
            with self.assertRaises(ValueError):
                srv.validate_zip_archive(bad_trav)

            bad_sym = pathlib.Path(tmp) / "sym.zip"
            with zipfile.ZipFile(bad_sym, "w") as zf:
                zi = zipfile.ZipInfo("link.csv")
                zi.create_system = 3
                zi.external_attr = 0o120777 << 16
                zf.writestr(zi, "/etc/passwd")
            with self.assertRaises(ValueError):
                srv.validate_zip_archive(bad_sym)

            good = pathlib.Path(tmp) / "good.zip"
            buf = io.BytesIO()
            with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_DEFLATED) as zf:
                zf.writestr("cohort.csv", "USUBJID,PROGRESS,PROGRESSDAY\nP1,1,100\n")
            good.write_bytes(buf.getvalue())
            self.assertEqual(srv.validate_zip_archive(good), ["cohort.csv"])

    def test_cloudflared_2026_12_2_pinned_checksum_resolution(self):
        asset, digest = launcher.detect_arch_asset()
        self.assertTrue(asset.startswith("cloudflared-linux-"))
        self.assertEqual(len(digest), 64)
        self.assertRegex(digest, r"^[0-9a-f]{64}$")


if __name__ == "__main__":
    unittest.main()
