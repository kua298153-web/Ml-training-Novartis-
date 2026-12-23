"""Comprehensive unit, adversarial, and end-to-end tests for Novartis ML v3.0.0 backend modules."""

from __future__ import annotations

import csv
import io
import json
import random
import sys
import tempfile
import time
import unittest
import zipfile
from pathlib import Path

ROOT_DIR = Path(__file__).resolve().parents[1]
RAW_DIR = ROOT_DIR / "app" / "src" / "main" / "res" / "raw"
sys.path.insert(0, str(RAW_DIR if RAW_DIR.is_dir() else ROOT_DIR))

import git_tracker  # noqa: E402
import novartis_ml_engine as ml  # noqa: E402
import novartis_store  # noqa: E402
import report_exporter  # noqa: E402
import server  # noqa: E402


def _write_synthetic_cohort(path: Path, n_patients: int = 44, landmark_relative: bool = False, shift_biomarker: float = 0.0) -> None:
    rng = random.Random(101)
    header = [
        "USUBJID", "AGE", "SEX", "ARM", "PD_L1_SCORE", "QTCF",
        "LANDMARK_DAY", "PROGRESS", "PROGRESSDAY", "ECG_last_day", "PD_DATE",
    ]
    rows = []
    for i in range(n_patients):
        pid = f"SUBJ-{i:04d}"
        age = round(rng.uniform(42, 78) + shift_biomarker * 5.0, 1)
        sex = "F"
        arm = "Ribociclib+ET" if i % 2 == 0 else "Placebo+ET"
        pd_l1 = round(rng.uniform(0.0, 80.0) + shift_biomarker * 20.0, 2)
        qtcf = round(rng.gauss(422.0, 18.0) + (15.0 if i % 3 == 0 else 0.0), 1)
        base_risk = 0.04 * (age - 55.0) + (0.025 * (qtcf - 420.0))
        base_time = max(12.0, round(rng.expovariate(max(0.002, 0.005 * (2.0 ** (base_risk / 2.0)))), 1))
        base_time = min(base_time, 600.0)
        event = 1 if base_time < 420.0 else 0
        for lm in (0.0, 30.0):
            if landmark_relative:
                rem = max(5.0, round(base_time - lm, 1))
                y_val = rem
            else:
                y_val = base_time
            rows.append([
                pid, age, sex, arm, pd_l1, qtcf,
                lm, event, y_val, min(0.0, lm), "2026-06-01" if event else "",
            ])
    with open(path, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f)
        w.writerow(header)
        w.writerows(rows)


def _make_attestation(csv_path: Path, origin_mode: str = "baseline_relative", rationale: str = "Verified synthetic protocol origin") -> dict:
    ds_sha = ml.sha256_file(csv_path)
    cmap = {
        "patient_id_col": "USUBJID",
        "event_col": "PROGRESS",
        "day_col": "PROGRESSDAY",
        "landmark_col": "LANDMARK_DAY",
        "site_col": None,
    }
    fp = ml.compute_attestation_fingerprint(ds_sha, origin_mode, "days", cmap, ["1", "1.0"], ["0", "0.0"])
    return {
        "filename": csv_path.name,
        "dataset_sha256": ds_sha,
        "origin_mode": origin_mode,
        "units": "days",
        "confirmed_by": "test-biostat",
        "rationale": rationale,
        "column_mapping": cmap,
        "event_codes": ["1", "1.0"],
        "censor_codes": ["0", "0.0"],
        "competing_codes": [],
        "allowed_unknown_features": [],
        "waived_warnings": [],
        "attestation_fingerprint": fp,
    }


class NovartisMlV3AuditTests(unittest.TestCase):
    def test_capabilities_honest_no_silent_substitution(self) -> None:
        caps = ml.probe_capabilities(run_smoke_tests=True)
        by_id = {e["estimator_id"]: e for e in caps["estimators"]}
        self.assertIn("pure_python_cox_ridge_experimental", by_id)
        self.assertTrue(by_id["pure_python_cox_ridge_experimental"]["available"])
        self.assertTrue(by_id["pure_python_cox_ridge_experimental"]["experimental"])
        self.assertEqual(by_id["pure_python_cox_ridge_experimental"]["self_test_status"], "passed")
        for opt_id in ("lifelines_coxph", "xgboost_survival_cox", "sksurv_rsf"):
            self.assertIn(opt_id, by_id)
            if not by_id[opt_id]["available"]:
                self.assertTrue(by_id[opt_id]["disabled_reason"])
                self.assertTrue(by_id[opt_id]["install_hint"])

    def test_time_origin_recommendation_and_contradiction_gate(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            p_base = Path(td) / "base.csv"
            p_lm = Path(td) / "lm.csv"
            _write_synthetic_cohort(p_base, n_patients=24, landmark_relative=False)
            _write_synthetic_cohort(p_lm, n_patients=24, landmark_relative=True)

            cols_b, rows_b = ml.load_tabular_records(p_base)
            rec_b = ml.inspect_time_origin_evidence(cols_b, rows_b, "PROGRESSDAY", "LANDMARK_DAY", "PROGRESS")
            self.assertEqual(rec_b["recommended_origin"], "baseline_relative")
            self.assertTrue(rec_b["requires_confirmation"])

            # Missing confirmation rejected
            with self.assertRaises(ValueError):
                ml.validate_time_origin_attestation(None, ml.sha256_file(p_base), cols_b, rows_b)

            # Contradictory confirmation rejected
            bad_att = _make_attestation(p_base, origin_mode="landmark_relative")
            with self.assertRaises(ValueError):
                ml.validate_time_origin_attestation(bad_att, ml.sha256_file(p_base), cols_b, rows_b)

            # Short rationale rejected
            short_att = _make_attestation(p_base, origin_mode="baseline_relative", rationale="ok")
            with self.assertRaises(ValueError):
                ml.validate_time_origin_attestation(short_att, ml.sha256_file(p_base), cols_b, rows_b)

            # Stale SHA rejected
            stale_att = _make_attestation(p_base, origin_mode="baseline_relative")
            with self.assertRaises(ValueError):
                ml.validate_time_origin_attestation(stale_att, "0" * 64, cols_b, rows_b)

            cols_l, rows_l = ml.load_tabular_records(p_lm)
            rec_l = ml.inspect_time_origin_evidence(cols_l, rows_l, "PROGRESSDAY", "LANDMARK_DAY", "PROGRESS")
            self.assertEqual(rec_l["recommended_origin"], "landmark_relative")

    def test_landmark_risk_set_construction_no_double_subtraction(self) -> None:
        recs = [
            {"USUBJID": "P1", "LANDMARK_DAY": "30", "PROGRESS": "1", "PROGRESSDAY": "25"},
            {"USUBJID": "P2", "LANDMARK_DAY": "30", "PROGRESS": "1", "PROGRESSDAY": "120"},
            {"USUBJID": "P3", "LANDMARK_DAY": "30", "PROGRESS": "0", "PROGRESSDAY": "10"},
        ]
        c_base = ml.construct_landmark_cohort(recs, "USUBJID", "PROGRESS", "PROGRESSDAY", "LANDMARK_DAY", 30.0, "baseline_relative")
        self.assertEqual(c_base["eligible_episodes"], 1)
        self.assertEqual(c_base["remaining_times"], [90.0])
        self.assertEqual(c_base["excluded_pre_landmark_events"], 1)
        self.assertEqual(c_base["excluded_pre_landmark_censored"], 1)
        self.assertEqual(recs[1]["PROGRESSDAY"], "120")  # raw record unmutated

        c_lm = ml.construct_landmark_cohort(recs, "USUBJID", "PROGRESS", "PROGRESSDAY", "LANDMARK_DAY", 30.0, "landmark_relative")
        self.assertEqual(c_lm["eligible_episodes"], 3)
        self.assertEqual(c_lm["remaining_times"], [25.0, 120.0, 10.0])  # never double-subtracted

    def test_feature_provenance_flags_post_landmark_and_excludes_unknown(self) -> None:
        cols = ["USUBJID", "AGE", "PROGRESS", "PROGRESSDAY", "LANDMARK_DAY", "ECG_last_day", "MYSTERY_SCORE", "PD_L1_SCORE", "PD_DATE"]
        rows = [
            {"USUBJID": "P1", "AGE": "55", "PROGRESS": "1", "PROGRESSDAY": "200", "LANDMARK_DAY": "30", "ECG_last_day": "45", "MYSTERY_SCORE": "1.2", "PD_L1_SCORE": "10", "PD_DATE": "2026-05-01"},
        ]
        prov = ml.build_feature_provenance_audit(cols, rows, "PROGRESS", "PROGRESSDAY", "USUBJID", None, "LANDMARK_DAY")
        by_col = {e["feature"]: e for e in prov["entries"]}
        self.assertEqual(by_col["ECG_last_day"]["status"], "post_landmark_leak")
        self.assertFalse(by_col["ECG_last_day"]["used"])
        self.assertEqual(by_col["MYSTERY_SCORE"]["status"], "unknown")
        self.assertFalse(by_col["MYSTERY_SCORE"]["used"])
        self.assertIn("PD_L1_SCORE", prov["kept_features"])
        self.assertNotIn("PD_DATE", prov["kept_features"])

    def test_end_to_end_pipeline_and_exports_zero_patient_ids(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            csv_path = Path(td) / "cohort.csv"
            _write_synthetic_cohort(csv_path, n_patients=48, landmark_relative=False)
            att = _make_attestation(csv_path, origin_mode="baseline_relative")
            report, artifact = ml.run_training_pipeline(
                csv_path=csv_path,
                run_id="run_test_01",
                attestation=att,
                estimator_ids=["pure_python_cox_ridge_experimental"],
                cv_folds=3,
                horizons=[60, 120, 240],
                seed=7,
            )
            self.assertEqual(report["patient_overlap_verified"], 0)
            self.assertTrue(report["landmark_evaluations"])
            self.assertFalse(report["ph_formal_test_performed"])
            self.assertEqual(report["ph_status"], "not_performed")
            self.assertTrue(report["feature_attribution"])
            self.assertTrue(all(a["causal"] is False for a in report["feature_attribution"]))
            rep_str = json.dumps(report)
            art_str = json.dumps(artifact)
            self.assertNotIn("SUBJ-0001", rep_str)
            self.assertNotIn("SUBJ-0001", art_str)

            # Exporters: PDF, CSV, canonical JSON, .ipynb v4.5
            pdf_bytes = report_exporter.generate_pdf_report(report)
            self.assertTrue(pdf_bytes.startswith(b"%PDF-1.4"))
            self.assertIn(b"%%EOF", pdf_bytes)
            csv_text = report_exporter.generate_csv_report(report)
            self.assertIn("model_summary", csv_text)
            self.assertIn("landmark_eval", csv_text)
            self.assertEqual(
                report_exporter.canonical_json_bytes(report),
                report_exporter.canonical_json_bytes(dict(reversed(list(report.items())))),
            )
            nb = report_exporter.generate_audit_notebook(report)
            self.assertEqual(nb["nbformat"], 4)
            self.assertEqual(nb["nbformat_minor"], 5)

    def test_store_state_machine_invalidation_and_recovery(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            store = novartis_store.NovartisStore(Path(td) / "test.db")
            try:
                ds1 = store.upsert_dataset("c.csv", "a" * 64, 100)
                self.assertEqual(ds1["version"], 1)
                store.save_attestation({
                    "filename": "c.csv", "dataset_sha256": "a" * 64, "origin_mode": "baseline_relative",
                    "units": "days", "confirmed_by": "u", "rationale": "valid protocol rationale",
                    "column_mapping": {"patient_id_col": "USUBJID", "event_col": "PROGRESS", "day_col": "PROGRESSDAY"},
                    "event_codes": ["1"], "censor_codes": ["0"], "attestation_fingerprint": "fp1",
                })
                self.assertTrue(store.get_dataset("c.csv")["time_origin_confirmed"])
                # Overwriting dataset invalidates prior confirmation
                store.upsert_dataset("c.csv", "b" * 64, 120)
                self.assertFalse(store.get_dataset("c.csv")["time_origin_confirmed"])

                job = store.create_job("r1", "c.csv", "b" * 64, {}, idempotency_key="idem-1")
                self.assertEqual(store.find_job_by_idempotency("idem-1")["run_id"], "r1")
                self.assertEqual(job["status"], "queued")
                with self.assertRaises(ValueError):
                    store.transition_job("r1", "succeeded")  # cannot jump queued -> succeeded
                store.transition_job("r1", "running", progress=0.5)
                store.transition_job("r1", "running", progress=0.2)  # monotonic progress clamp
                self.assertEqual(store.get_job("r1")["progress"], 0.5)
                self.assertEqual(store.recover_orphaned_jobs(), 1)
                self.assertEqual(store.get_job("r1")["status"], "interrupted")
            finally:
                store.close()

    def test_guarded_git_blocks_secrets_datasets_and_patient_ids(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            gt = git_tracker.GuardedGitTracker(Path(td) / "repo")
            gt.write_snapshot_file("notes/audit.py", "def summary():\n    return 'clean'\n")
            with self.assertRaises(ValueError):
                gt.write_snapshot_file("raw.csv", "USUBJID,PROGRESS\nSUBJ-0001,1\n")
            with self.assertRaises(ValueError):
                gt.write_snapshot_file("leak.py", "TOKEN = 'Bearer supersecrettoken123456'\n")
            with self.assertRaises(ValueError):
                gt.write_snapshot_file(
                    "bad.ipynb",
                    json.dumps({"cells": [{"outputs": [{"output_type": "stream", "text": "SUBJ-0099 progressed"}]}]}),
                )
            res = gt.commit("Initial clean audit script")
            self.assertIn("notes/audit.py", res["committed"])
            self.assertEqual(len(gt.history()), 1)

    def test_drift_and_protocol_compatibility(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            ref_p = Path(td) / "ref.csv"
            cur_p = Path(td) / "cur.csv"
            _write_synthetic_cohort(ref_p, n_patients=40, shift_biomarker=0.0)
            _write_synthetic_cohort(cur_p, n_patients=40, shift_biomarker=2.5)
            d_same = ml.compute_dataset_drift(ref_p, ref_p)
            d_shift = ml.compute_dataset_drift(ref_p, cur_p)
            age_same = next(f for f in d_same["features"] if f["feature"] == "AGE")
            age_shift = next(f for f in d_shift["features"] if f["feature"] == "AGE")
            self.assertEqual(age_same["ks_stat"], 0.0)
            self.assertGreater(age_shift["ks_stat"], 0.3)
            self.assertIn("does NOT prove", d_shift["caveat"])

            rep_a = {"dataset_sha256": "x", "split_fingerprint": "s1", "time_origin_mode": "baseline_relative", "landmark_strategy": "landmark_specific", "horizons_days": [90, 180], "primary_metric_name": "ipcw_c"}
            rep_b = dict(rep_a, split_fingerprint="s2")
            self.assertTrue(ml.check_cohort_compatibility(rep_a, rep_a)["compatible"])
            self.assertFalse(ml.check_cohort_compatibility(rep_a, rep_b)["compatible"])

    def test_server_security_and_durable_job_lifecycle(self) -> None:
        self.assertEqual(server.resolve_client_ip("127.0.0.1", "203.0.113.9, 127.0.0.1"), "203.0.113.9")
        self.assertEqual(server.resolve_client_ip("198.51.100.5", "203.0.113.9"), "198.51.100.5")
        with self.assertRaises(ValueError):
            server.sniff_upload_content(b"not a zip file", "archive.zip")
        with self.assertRaises(ValueError):
            server.sniff_upload_content(b"col1\x00col2\n1,2\n", "data.csv")

        with tempfile.TemporaryDirectory() as td:
            bad_zip = Path(td) / "bad.zip"
            with zipfile.ZipFile(bad_zip, "w") as zf:
                zf.writestr("../escape.csv", "a,b\n1,2\n")
            with self.assertRaises(ValueError):
                server.validate_zip_archive(bad_zip)

            st = novartis_store.NovartisStore(Path(td) / "srv.db")
            try:
                ds_store = server.DatasetStore(Path(td) / "datasets", st)
                jm = server.TrainingJobManager(Path(td) / "runs", ds_store, st)
                tmp_csv = Path(td) / "cohort.csv"
                _write_synthetic_cohort(tmp_csv, n_patients=36)
                ds_store.save_uploaded_stream("cohort.csv", [tmp_csv.read_bytes()], overwrite=False)
                with self.assertRaises(FileExistsError):
                    ds_store.save_uploaded_stream("cohort.csv", [tmp_csv.read_bytes()], overwrite=False)
                att = _make_attestation(ds_store.get_dataset_path("cohort.csv"))
                st.save_attestation(att)
                job = jm.start_job("cohort.csv", ["pure_python_cox_ridge_experimental"], cv_folds=3, horizons=[60, 120], seed=42)
                for _ in range(100):
                    cur = st.get_job(job["run_id"])
                    if cur and cur["status"] in ("succeeded", "failed", "cancelled"):
                        break
                    time.sleep(0.05)
                final = st.get_job(job["run_id"])
                self.assertEqual(final["status"], "succeeded", msg=str(final))
                self.assertTrue(final["has_report"])
                self.assertTrue(st.list_registry())
            finally:
                st.close()


if __name__ == "__main__":
    unittest.main()
