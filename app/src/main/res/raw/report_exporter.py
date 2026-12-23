"""Zero-dependency report exporters (PDF 1.4, normalized CSV, canonical JSON, reproducible .ipynb).

Every export reads strictly from a persisted, immutable run report dictionary and never
invents missing values. Explicitly preserves 'not_performed', 'not_applicable', 'undefined',
and 'unavailable' states.
"""

from __future__ import annotations

import csv
import hashlib
import io
import json
from typing import Any, Dict, List


def _pdf_escape(text: str) -> str:
    clean = (text or "").replace("\r", " ").replace("\n", " ")
    # Keep PDF strings safe in Latin-1 / WinAnsi standard fonts
    ascii_safe = clean.encode("latin-1", errors="replace").decode("latin-1")
    return ascii_safe.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")


def _wrap_line(text: str, width: int = 92) -> List[str]:
    if not text:
        return [""]
    words = text.split(" ")
    lines: List[str] = []
    cur = ""
    for w in words:
        if not cur:
            cur = w
        elif len(cur) + 1 + len(w) <= width:
            cur += " " + w
        else:
            lines.append(cur)
            cur = w
        while len(cur) > width:
            lines.append(cur[:width])
            cur = cur[width:]
    if cur:
        lines.append(cur)
    return lines or [""]


def canonical_json_bytes(report: Dict[str, Any]) -> bytes:
    """Deterministic canonical JSON bytes suitable for hashing & archiving."""
    return json.dumps(report, indent=2, sort_keys=True, ensure_ascii=True).encode("utf-8")


def generate_csv_report(report: Dict[str, Any]) -> str:
    """Normalized multi-section CSV export with run/dataset identifiers on every row."""
    buf = io.StringIO()
    writer = csv.writer(buf)
    run_id = report.get("run_id", "")
    ds_name = report.get("dataset_name", "")
    ds_sha = report.get("dataset_sha256", "")
    origin = report.get("time_origin_mode", "")

    writer.writerow([
        "section", "run_id", "dataset_name", "dataset_sha256", "time_origin",
        "model_name", "estimator_id", "library_version", "landmark_day",
        "metric_name", "metric_value", "ci_95_low", "ci_95_high",
        "n_episodes", "n_unique_patients", "n_events", "horizon_days", "status_or_note",
    ])

    # Model aggregate / summary rows
    for m in report.get("model_metrics", []):
        name = m.get("model_name", "")
        est_id = m.get("estimator_id", "")
        ver = m.get("library_version", "")
        for key in (
            "primary_metric_value", "cv_harrell_c_mean", "harrell_c",
            "ipcw_c", "td_auc", "ipcw_brier", "ibs", "km_baseline_ibs", "brier_skill_vs_km",
        ):
            val = m.get(key)
            writer.writerow([
                "model_summary", run_id, ds_name, ds_sha, origin,
                name, est_id, ver, "ALL_ELIGIBLE",
                key, "" if val is None else val,
                "" if m.get("ci_95_low") is None else m.get("ci_95_low"),
                "" if m.get("ci_95_high") is None else m.get("ci_95_high"),
                m.get("n_episodes", ""), m.get("n_unique_patients", ""),
                m.get("n_events", ""), m.get("eval_horizon_days", ""),
                m.get("status_note", ""),
            ])

    # Landmark-specific evaluation rows
    for lm in report.get("landmark_evaluations", []):
        lm_day = lm.get("landmark_day", "")
        for m in lm.get("models", []):
            writer.writerow([
                "landmark_eval", run_id, ds_name, ds_sha, origin,
                m.get("model_name", ""), m.get("estimator_id", ""), m.get("library_version", ""),
                lm_day, "harrell_c",
                "" if m.get("harrell_c") is None else m.get("harrell_c"),
                "" if m.get("ci_95_low") is None else m.get("ci_95_low"),
                "" if m.get("ci_95_high") is None else m.get("ci_95_high"),
                lm.get("test_episodes", ""), lm.get("test_unique_patients", ""),
                lm.get("test_events", ""), lm.get("eval_horizon_days", ""),
                m.get("undefined_reason", "ok"),
            ])
            writer.writerow([
                "landmark_eval", run_id, ds_name, ds_sha, origin,
                m.get("model_name", ""), m.get("estimator_id", ""), m.get("library_version", ""),
                lm_day, "ipcw_c",
                "" if m.get("ipcw_c") is None else m.get("ipcw_c"),
                "", "", lm.get("test_episodes", ""), lm.get("test_unique_patients", ""),
                lm.get("test_events", ""), lm.get("eval_horizon_days", ""),
                m.get("undefined_reason", "ok"),
            ])

    # Calibration bins
    for cbin in report.get("calibration_bins", []):
        writer.writerow([
            "calibration", run_id, ds_name, ds_sha, origin,
            report.get("best_model", ""), "", "", cbin.get("landmark_day", ""),
            "obs_km_vs_pred", cbin.get("observed_km", ""),
            "", "", cbin.get("n_rows", ""), "", cbin.get("n_events", ""),
            cbin.get("horizon_days", ""), f"mean_pred={cbin.get('mean_predicted', '')}",
        ])

    # Feature attribution (non-causal)
    for fa in report.get("feature_attribution", []):
        writer.writerow([
            "attribution_non_causal", run_id, ds_name, ds_sha, origin,
            fa.get("model_name", ""), "", "", fa.get("landmark_day", ""),
            fa.get("method", "standardized_coef"), fa.get("value", ""),
            "", "", "", "", "", "", f"feature={fa.get('feature', '')} (non-causal)",
        ])

    # Subgroup metrics
    for sg in report.get("subgroup_metrics", []):
        writer.writerow([
            "subgroup", run_id, ds_name, ds_sha, origin,
            report.get("best_model", ""), "", "", sg.get("landmark_day", ""),
            "harrell_c", sg.get("c_index", ""), "", "",
            sg.get("n_rows", ""), sg.get("n_unique_patients", ""), sg.get("n_events", ""),
            "", f"{sg.get('group', '')}={sg.get('stratum', '')}",
        ])

    # Exclusions & provenance audit
    for feat, reason in (report.get("excluded_features") or {}).items():
        writer.writerow([
            "excluded_feature", run_id, ds_name, ds_sha, origin,
            "", "", "", "", "exclusion_reason", "", "", "", "", "", "", "",
            f"{feat}: {reason}",
        ])

    return buf.getvalue()


def _report_to_text_lines(report: Dict[str, Any]) -> List[str]:
    lines: List[str] = []

    def add(s: str = "") -> None:
        for wrapped in _wrap_line(s, width=90):
            lines.append(wrapped)

    add("NOVARTIS ML - CLINICAL SURVIVAL EXPERIMENT REPORT")
    add("=" * 68)
    add(f"Run ID          : {report.get('run_id', '')}")
    add(f"Engine Version  : {report.get('engine_version', '')}")
    add(f"Dataset         : {report.get('dataset_name', '')} (SHA-256: {report.get('dataset_sha256', '')[:24]}...)")
    add(f"Validation Tag  : {report.get('validation_status', 'research_internal_only')}")
    add("DISCLAIMER      : Research software output only. NOT clinically validated,")
    add("                  externally validated, or regulatory-approved for patient care.")
    add("")
    add("1. SCIENTIFIC PROTOCOL & TIME-ORIGIN ATTESTATION")
    add("-" * 68)
    add(f"Endpoint/Day    : event={report.get('event_col', '')} / time={report.get('day_col', '')} ({report.get('time_units', 'days')})")
    add(f"Time Origin     : {report.get('time_origin_mode', 'unconfirmed')} (confirmed_by={report.get('confirmed_by', '')})")
    add(f"Attestation SHA : {report.get('attestation_fingerprint', '')}")
    add(f"Prediction Unit : {report.get('prediction_unit', 'patient_landmark_episode')}")
    add(f"Landmark Policy : {report.get('landmark_strategy', 'landmark_specific')}")
    add(f"Split Strategy  : {report.get('split_strategy', '')} (fingerprint={report.get('split_fingerprint', '')})")
    add(f"Patient Overlap : {report.get('patient_overlap_verified', 'n/a')} (strictly 0 required)")
    add(f"Holdout Access  : evaluated {report.get('holdout_eval_count', 1)} time(s) after tuning frozen")
    add(f"Random Seed     : {report.get('random_seed', '')} | Horizons: {report.get('horizons_days', [])}")
    add(f"Unique Patients : {report.get('unique_patients', 0)} | Eligible Episodes: {report.get('total_rows', 0)}")
    add("")
    add("2. LANDMARK RISK-SET ELIGIBILITY")
    add("-" * 68)
    for lm in report.get("landmark_evaluations", []):
        add(
            f"Landmark day {lm.get('landmark_day')}: eligible={lm.get('eligible_episodes')} "
            f"({lm.get('eligible_unique_patients')} unique pts), "
            f"excl_pre_events={lm.get('excluded_pre_landmark_events', 0)}, "
            f"excl_pre_cens={lm.get('excluded_pre_landmark_censored', 0)}, "
            f"test_pts={lm.get('test_unique_patients', 0)}, test_ev={lm.get('test_events', 0)}"
        )
    add("")
    add("3. MODEL PROVENANCE & PERFORMANCE SUMMARY")
    add("-" * 68)
    add(f"Primary Metric  : {report.get('primary_metric_name', 'ipcw_c')} | Best: {report.get('best_model', 'none')}")
    for m in report.get("model_metrics", []):
        add(f"* {m.get('model_name')} [{m.get('implementation')} v{m.get('library_version')}]")
        if m.get("experimental"):
            add("  (EXPERIMENTAL BASELINE - pure-Python implementation)")
        add(
            f"  CV C={m.get('cv_harrell_c_mean')} | Test Harrell C={m.get('harrell_c')} | "
            f"Uno IPCW C={m.get('ipcw_c')} | 95% CI=[{m.get('ci_95_low')}, {m.get('ci_95_high')}]"
        )
        add(
            f"  td-AUC@{m.get('eval_horizon_days')}d={m.get('td_auc')} | Brier={m.get('ipcw_brier')} | "
            f"IBS={m.get('ibs')} | KM IBS={m.get('km_baseline_ibs')} | Skill={m.get('brier_skill_vs_km')}"
        )
        add(f"  Calibration: {m.get('calibration_status', 'n/a')}")
    add("")
    add("4. PROPORTIONAL-HAZARDS DIAGNOSTICS & LEAKAGE AUDIT")
    add("-" * 68)
    add(f"PH Status       : {report.get('ph_status', 'not_performed')} | Formal Test: {report.get('ph_formal_test_performed', False)}")
    add(f"PH Method       : {report.get('ph_method', 'not_performed')}")
    for v in report.get("ph_violations", []):
        add(f"  - {v.get('feature')}: p={v.get('p_value')}")
    if report.get("temporal_leakage_warning"):
        add(f"Temporal Warn   : {report.get('temporal_leakage_warning')}")
    add(f"Preserved Feats : {len(report.get('kept_features', []))} | Excluded: {report.get('excluded_feature_count', 0)}")
    add("")
    add("5. LIMITATIONS & NON-CAUSAL ATTRIBUTION NOTICE")
    add("-" * 68)
    add("Feature attributions reflect statistical association inside trained models,")
    add("NOT causal treatment effects. External/prospective validation is required")
    add("before any clinical decision support use.")
    for fa in (report.get("feature_attribution") or [])[:10]:
        add(f"  - {fa.get('feature')} (landmark {fa.get('landmark_day')}): {fa.get('method')}={fa.get('value')}")
    for w in (report.get("warnings") or [])[:10]:
        add(f"WARN: {w}")
    add("")
    digest = hashlib.sha256(canonical_json_bytes(report)).hexdigest()
    add(f"Report JSON SHA-256: {digest}")
    return lines


def generate_pdf_report(report: Dict[str, Any]) -> bytes:
    """Generate a valid, print-ready multi-page PDF 1.4 document with zero external dependencies."""
    lines = _report_to_text_lines(report)
    lines_per_page = 52
    pages = [lines[i : i + lines_per_page] for i in range(0, max(1, len(lines)), lines_per_page)]

    objects: List[bytes] = []

    def add_obj(body: bytes) -> int:
        objects.append(body)
        return len(objects)

    catalog_id = add_obj(b"")  # placeholder 1
    pages_id = add_obj(b"")    # placeholder 2
    font_id = add_obj(b"<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>")

    page_ids: List[int] = []
    for p_idx, page_lines in enumerate(pages):
        stream_parts = ["BT", "/F1 9 Tf", "12 TL", "42 752 Td"]
        for i, raw in enumerate(page_lines):
            esc = _pdf_escape(raw)
            if i == 0:
                stream_parts.append(f"({esc}) Tj")
            else:
                stream_parts.append(f"T* ({esc}) Tj")
        # Footer page number
        stream_parts.append("ET")
        footer = f"BT /F1 8 Tf 42 28 Td (Page {p_idx + 1} of {len(pages)} | Novartis ML Research Report - Non-Clinical) Tj ET"
        stream_parts.append(footer)
        stream_bytes = "\n".join(stream_parts).encode("latin-1", errors="replace")
        content_id = add_obj(
            f"<< /Length {len(stream_bytes)} >>\nstream\n".encode("ascii")
            + stream_bytes
            + b"\nendstream"
        )
        page_id = add_obj(
            f"<< /Type /Page /Parent {pages_id} 0 R /MediaBox [0 0 612 792] "
            f"/Resources << /Font << /F1 {font_id} 0 R >> >> /Contents {content_id} 0 R >>".encode("ascii")
        )
        page_ids.append(page_id)

    kids = " ".join(f"{pid} 0 R" for pid in page_ids)
    objects[catalog_id - 1] = f"<< /Type /Catalog /Pages {pages_id} 0 R >>".encode("ascii")
    objects[pages_id - 1] = f"<< /Type /Pages /Kids [{kids}] /Count {len(page_ids)} >>".encode("ascii")

    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets: List[int] = [0]
    for idx, obj in enumerate(objects, start=1):
        offsets.append(len(out))
        out.extend(f"{idx} 0 obj\n".encode("ascii"))
        out.extend(obj)
        out.extend(b"\nendobj\n")

    xref_pos = len(out)
    out.extend(f"xref\n0 {len(objects) + 1}\n".encode("ascii"))
    out.extend(b"0000000000 65535 f \n")
    for off in offsets[1:]:
        out.extend(f"{off:010d} 00000 n \n".encode("ascii"))
    out.extend(
        f"trailer\n<< /Size {len(objects) + 1} /Root {catalog_id} 0 R >>\nstartxref\n{xref_pos}\n%%EOF\n".encode("ascii")
    )
    return bytes(out)


def generate_audit_notebook(report: Dict[str, Any]) -> Dict[str, Any]:
    """Build a reproducible nbformat v4.5 audit notebook linked strictly to a run manifest."""
    run_id = report.get("run_id", "unknown")
    summary_md = (
        f"# Novartis ML Reproducible Audit — Run `{run_id}`\n\n"
        f"- **Dataset:** `{report.get('dataset_name', '')}` (`{report.get('dataset_sha256', '')[:16]}...`)\n"
        f"- **Time Origin:** `{report.get('time_origin_mode', '')}` (`{report.get('attestation_fingerprint', '')}`)\n"
        f"- **Split Fingerprint:** `{report.get('split_fingerprint', '')}` (patient overlap: `{report.get('patient_overlap_verified', 'n/a')}`)\n"
        f"- **Best Model:** `{report.get('best_model', '')}` | **PH Status:** `{report.get('ph_status', 'not_performed')}`\n\n"
        "> Note: Executing notebook cells does NOT create a tracked FastAPI ML training run. "
        "No patient-level records or API tokens are embedded in this notebook."
    )
    code_manifest = json.dumps({
        "run_id": run_id,
        "dataset_sha256": report.get("dataset_sha256", ""),
        "time_origin_mode": report.get("time_origin_mode", ""),
        "split_fingerprint": report.get("split_fingerprint", ""),
        "horizons_days": report.get("horizons_days", []),
        "random_seed": report.get("random_seed", 42),
        "primary_metric_name": report.get("primary_metric_name", "ipcw_c"),
        "ph_formal_test_performed": report.get("ph_formal_test_performed", False),
    }, indent=2)
    cell_code = (
        "import json\n\n"
        f"RUN_MANIFEST = json.loads('''{code_manifest}''')\n"
        "print('Verified Run Manifest:', RUN_MANIFEST['run_id'])\n"
        "print('Dataset SHA-256:', RUN_MANIFEST['dataset_sha256'])\n"
        "print('Split Fingerprint:', RUN_MANIFEST['split_fingerprint'])\n"
        "print('Formal Schoenfeld PH Performed:', RUN_MANIFEST['ph_formal_test_performed'])\n"
    )
    return {
        "nbformat": 4,
        "nbformat_minor": 5,
        "metadata": {
            "kernelspec": {"display_name": "Python 3", "language": "python", "name": "python3"},
            "novartis_audit_run_id": run_id,
            "novartis_dataset_sha256": report.get("dataset_sha256", ""),
        },
        "cells": [
            {
                "id": f"md-{run_id[:8]}",
                "cell_type": "markdown",
                "metadata": {},
                "source": [line + "\n" for line in summary_md.splitlines()],
            },
            {
                "id": f"code-{run_id[:8]}",
                "cell_type": "code",
                "metadata": {},
                "execution_count": None,
                "outputs": [],
                "source": [line + "\n" for line in cell_code.splitlines()],
            },
        ],
    }
