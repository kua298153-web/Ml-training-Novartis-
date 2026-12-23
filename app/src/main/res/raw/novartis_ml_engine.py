"""Clinical Survival & Progression-Free Survival (PFS) ML Engine — Version 3.0.0.

Key scientific & integrity guarantees:
1. EXPLICIT TIME-ORIGIN GATE: auto-inspects and recommends baseline-relative vs.
   landmark-relative, but requires explicit user-confirmed TimeOriginConfig before
   training. Never silently subtracts or assumes clinical time meaning.
2. EXACT LANDMARK RISK SETS: constructs eligible cohorts independently per landmark
   (baseline-relative requires Y > landmark_day and computes remaining_time = Y - s;
   landmark-relative preserves Y > 0 without double subtraction). Reports both unique
   patients and eligible patient-landmark episodes plus pre-landmark exclusions.
3. NO FAKE PATIENT SHORTCUTS: never collapses repeated landmarks via max(time),
   any(event), or mean(risk). Default strategy fits and evaluates landmark-specific
   models with patient-cluster bootstrap 95% CIs.
4. FEATURE-TIME PROVENANCE AUDIT: checks every predictor against LANDMARK_DAY (not
   merely PROGRESSDAY), classifying verified / post_landmark_leak / outcome / unknown.
   Unknown-provenance features are excluded by default unless explicitly attested.
5. HONEST ESTIMATOR REGISTRY: runs dependency + compatibility + functional smoke tests
   for every estimator. Disables unavailable libraries cleanly. Never silently
   substitutes Cox or a stump ensemble under the name RSF or XGBoost. The pure-Python
   L2 Cox model is explicitly tagged 'CoxPH_Ridge_PurePython_Experimental'.
6. HONEST PH DIAGNOSTICS: reports formal Schoenfeld test ONLY when lifelines executes
   it; otherwise reports ph_status='not_performed' with optional clearly labeled
   'exploratory_rank_proxy' (never claiming PH passed).
7. ZERO RAW PATIENT IDs IN REPORTS, ARTIFACTS, OR LOGS.
"""

from __future__ import annotations

import bisect
import csv
import hashlib
import json
import math
import random
import statistics
import time
from collections import defaultdict
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Sequence, Set, Tuple

ENGINE_VERSION = "3.0.0"

try:
    import numpy as np  # type: ignore
    import pandas as pd  # type: ignore
    HAS_PD_NP = True
    PD_NP_VER = f"numpy={getattr(np, '__version__', '?')},pandas={getattr(pd, '__version__', '?')}"
except ImportError:
    HAS_PD_NP = False
    PD_NP_VER = ""
    np = None  # type: ignore
    pd = None  # type: ignore

try:
    import scipy  # type: ignore
    from scipy.stats import spearmanr  # type: ignore
    HAS_SCIPY = True
    SCIPY_VER = str(getattr(scipy, "__version__", "?"))
except ImportError:
    HAS_SCIPY = False
    SCIPY_VER = ""
    spearmanr = None  # type: ignore

try:
    import lifelines  # type: ignore
    from lifelines import CoxPHFitter  # type: ignore
    from lifelines.statistics import proportional_hazard_test  # type: ignore
    HAS_LIFELINES = True
    LIFELINES_VER = str(getattr(lifelines, "__version__", "?"))
except ImportError:
    HAS_LIFELINES = False
    LIFELINES_VER = ""
    CoxPHFitter = None  # type: ignore
    proportional_hazard_test = None  # type: ignore

try:
    import xgboost as xgb  # type: ignore
    HAS_XGBOOST = True
    XGBOOST_VER = str(getattr(xgb, "__version__", "?"))
except ImportError:
    HAS_XGBOOST = False
    XGBOOST_VER = ""
    xgb = None  # type: ignore

try:
    import sksurv  # type: ignore
    from sksurv.ensemble import RandomSurvivalForest as SksurvRSF  # type: ignore
    HAS_SKSURV = True
    SKSURV_VER = str(getattr(sksurv, "__version__", "?"))
except ImportError:
    HAS_SKSURV = False
    SKSURV_VER = ""
    SksurvRSF = None  # type: ignore

PATIENT_ID_CANDIDATES = ("USUBJID", "SUBJECT_ID", "PATIENT_ID", "SUBJID", "PATID")
SPLIT_CANDIDATES = ("SPLIT", "DATA_SPLIT", "DATASET_SPLIT", "TRAIN_TEST", "PARTITION")
LANDMARK_CANDIDATES = ("LANDMARK_DAY", "LANDMARK")
SITE_CANDIDATES = ("SITEID", "SITE", "STUDYID", "TRIAL", "CENTER")
BIOMARKER_SAFE_PREFIXES = ("PD_L1", "PDL1", "PD_1", "PD1_")
OUTCOME_PREFIXES = (
    "PROGRESS",
    "PFS_",
    "OS_",
    "EVENT",
    "CENSOR",
    "CNSR",
    "DEATH",
    "PD_DATE",
    "PD_DAY",
    "PD_FLAG",
    "PD_STATUS",
    "PD_EVENT",
    "TARGET",
    "OUTCOME",
    "LABEL",
)
POST_OUTCOME_TOKENS = ("POST_", "FOLLOWUP_", "LAST_CONTACT", "DEATH_DATE", "PROG_DT")
MISSING_TOKENS = {"", "na", "n/a", "nan", "null", "none", "."}
BASELINE_VERIFIED_TOKENS = ("AGE", "SEX", "RACE", "ARM", "TRT", "BASELINE", "BL_", "STAGE", "ECOG", "HER2", "ER_", "PR_", "PD_L1", "PDL1", "PD_1", "PD1_", "QTCF", "QT_", "HR_BL")
WINDOWED_DAY_TOKENS = ("_LAST_DAY", "_FIRST_DAY", "_MAX_DAY", "_END_DAY", "_DAY", "_DT")
ESTIMATOR_IDS = (
    "lifelines_coxph",
    "xgboost_survival_cox",
    "sksurv_rsf",
    "pure_python_cox_ridge_experimental",
)


class TrainingCancelledError(RuntimeError):
    """Raised when a training job is cancelled cooperatively."""


def sha256_file(path: str | Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def sha256_text(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def find_column(columns: Sequence[str], candidates: Sequence[str]) -> Optional[str]:
    upper_map = {c.strip().upper(): c for c in columns}
    for cand in candidates:
        if cand in upper_map:
            return upper_map[cand]
    return None


def _parse_float(raw: Any) -> Optional[float]:
    if raw is None:
        return None
    s = str(raw).strip()
    if s.lower() in MISSING_TOKENS:
        return None
    try:
        v = float(s)
        return v if math.isfinite(v) else None
    except ValueError:
        return None


def _parse_event(raw: Any, event_codes: Optional[Set[str]] = None, censor_codes: Optional[Set[str]] = None) -> Optional[int]:
    if raw is None:
        return None
    s = str(raw).strip()
    if s.lower() in MISSING_TOKENS:
        return None
    if event_codes is not None and s in event_codes:
        return 1
    if censor_codes is not None and s in censor_codes:
        return 0
    v = _parse_float(s)
    if v is None:
        return None
    if v == 1.0:
        return 1
    if v == 0.0:
        return 0
    return None


def load_tabular_records(
    csv_path: str | Path,
    max_rows: int = 250_000,
    max_cols: int = 512,
) -> Tuple[List[str], List[Dict[str, str]]]:
    """Stream CSV/TSV rows with bounded row and column limits."""
    path = Path(csv_path)
    delimiter = "\t" if path.suffix.lower() == ".tsv" else ","
    records: List[Dict[str, str]] = []
    with open(path, "r", encoding="utf-8-sig", newline="") as f:
        reader = csv.DictReader(f, delimiter=delimiter)
        if not reader.fieldnames:
            raise ValueError("CSV/TSV file has no header row.")
        columns = [h.strip() for h in reader.fieldnames if h is not None]
        if len(columns) > max_cols:
            raise ValueError(f"Dataset exceeds max supported columns ({max_cols}).")
        for idx, row in enumerate(reader):
            if idx >= max_rows:
                raise ValueError(f"Dataset exceeds max supported rows ({max_rows}).")
            records.append({c: (row.get(orig) or "").strip() for c, orig in zip(columns, reader.fieldnames)})
    if not records:
        raise ValueError("Dataset contains header only and zero data rows.")
    return columns, records


# ---------------------------------------------------------------------------
# Column Classification & Feature-Time Provenance Audit
# ---------------------------------------------------------------------------

def classify_column_leakage(
    col: str,
    event_col: str,
    day_col: str,
    patient_col: Optional[str],
    split_col: Optional[str],
) -> Optional[str]:
    upper = col.strip().upper()
    if col == event_col or col == day_col:
        return "target_or_duration"
    if patient_col and col == patient_col:
        return "patient_identifier"
    if split_col and col == split_col:
        return "split_metadata"
    if upper in ("ROW_ID", "RECORD_ID", "INDEX", "UNNAMED: 0"):
        return "row_identifier"
    if upper.startswith(BIOMARKER_SAFE_PREFIXES):
        return None
    if upper.startswith(OUTCOME_PREFIXES):
        return "outcome_or_censoring_metadata"
    if any(tok in upper for tok in POST_OUTCOME_TOKENS):
        return "post_outcome_or_future"
    return None


def partition_columns_for_modeling(
    columns: Sequence[str],
    event_col: str = "PROGRESS",
    day_col: str = "PROGRESSDAY",
) -> Tuple[List[str], Dict[str, str]]:
    patient_col = find_column(columns, PATIENT_ID_CANDIDATES)
    split_col = find_column(columns, SPLIT_CANDIDATES)
    kept: List[str] = []
    excluded: Dict[str, str] = {}
    for col in columns:
        reason = classify_column_leakage(col, event_col, day_col, patient_col, split_col)
        if reason is not None:
            excluded[col] = reason
        else:
            kept.append(col)
    return kept, excluded


def verify_zero_patient_overlap(train_groups: Sequence[str], eval_groups: Sequence[str]) -> int:
    return len(set(train_groups).intersection(set(eval_groups)))


def build_feature_provenance_audit(
    columns: Sequence[str],
    records: Sequence[Dict[str, str]],
    event_col: str,
    day_col: str,
    patient_col: Optional[str],
    split_col: Optional[str],
    landmark_col: Optional[str],
    feature_timestamp_map: Optional[Dict[str, str]] = None,
    allowed_unknown_features: Optional[Set[str]] = None,
) -> Dict[str, Any]:
    """Audit every predictor strictly against LANDMARK_DAY (catching post-landmark info even before PROGRESSDAY)."""
    ts_map = feature_timestamp_map or {}
    allowed_unknown = allowed_unknown_features or set()
    entries: List[Dict[str, Any]] = []
    kept: List[str] = []
    excluded: Dict[str, str] = {}
    blocking_leaks: List[str] = []

    for col in columns:
        if landmark_col and col == landmark_col:
            entries.append({"feature": col, "status": "landmark_index", "used": False, "detail": "Defines prediction landmark cutoff."})
            excluded[col] = "landmark_index"
            continue

        reason = classify_column_leakage(col, event_col, day_col, patient_col, split_col)
        if reason is not None:
            entries.append({"feature": col, "status": "outcome_or_identifier", "used": False, "detail": reason})
            excluded[col] = reason
            continue

        upper = col.strip().upper()
        # Check explicit or column-inferred measurement day against LANDMARK_DAY
        linked_day_col = ts_map.get(col)
        if linked_day_col is None and any(upper.endswith(tok) for tok in WINDOWED_DAY_TOKENS):
            linked_day_col = col

        if linked_day_col and linked_day_col in columns and landmark_col and landmark_col in columns:
            violations = 0
            checked = 0
            for r in records:
                lm = _parse_float(r.get(landmark_col))
                fd = _parse_float(r.get(linked_day_col))
                if lm is not None and fd is not None:
                    checked += 1
                    if fd > lm + 1e-9:
                        violations += 1
            if violations > 0:
                detail = f"Post-landmark violation: '{linked_day_col}' > '{landmark_col}' in {violations}/{checked} row(s)."
                entries.append({"feature": col, "status": "post_landmark_leak", "used": False, "detail": detail})
                excluded[col] = f"post_landmark_leak ({violations} rows > {landmark_col})"
                blocking_leaks.append(detail)
                continue
            entries.append({
                "feature": col,
                "status": "verified_at_or_before_landmark",
                "used": True,
                "detail": f"Verified {linked_day_col} <= {landmark_col} across {checked} row(s).",
            })
            kept.append(col)
            continue

        # Known baseline/landmark-safe clinical predictors or biomarkers
        if any(upper.startswith(tok) or upper == tok for tok in BASELINE_VERIFIED_TOKENS) or upper.startswith("ECG_"):
            entries.append({
                "feature": col,
                "status": "verified_at_or_before_landmark",
                "used": True,
                "detail": "Baseline/landmark clinical predictor or biomarker.",
            })
            kept.append(col)
            continue

        # Unverified timing -> mark unknown & exclude by default unless explicitly attested
        if col in allowed_unknown:
            entries.append({
                "feature": col,
                "status": "unknown_attested",
                "used": True,
                "detail": "Timing unverified programmatically; explicitly attested by researcher.",
            })
            kept.append(col)
        else:
            entries.append({
                "feature": col,
                "status": "unknown",
                "used": False,
                "detail": "Measurement timing relative to landmark unverified; excluded by default.",
            })
            excluded[col] = "unknown_provenance_excluded_by_default"

    return {
        "entries": entries,
        "kept_features": kept,
        "excluded_features": excluded,
        "blocking_leaks": blocking_leaks,
        "unknown_excluded_count": sum(1 for e in entries if e["status"] == "unknown"),
        "post_landmark_leak_count": sum(1 for e in entries if e["status"] == "post_landmark_leak"),
    }


def audit_temporal_leakage_records(
    columns: Sequence[str],
    records: Sequence[Dict[str, str]],
    day_col: str,
    landmark_col: Optional[str],
) -> Dict[str, Any]:
    """Checks both landmark/ECG vs day_col AND ECG_last_day/ECG_first_day vs LANDMARK_DAY."""
    upper_cols = {c.strip().upper(): c for c in columns}
    check_cols: List[str] = []
    if landmark_col and landmark_col in columns:
        check_cols.append(landmark_col)
    for cand in ("ECG_LAST_DAY", "ECG_FIRST_DAY"):
        if cand in upper_cols and upper_cols[cand] not in check_cols:
            check_cols.append(upper_cols[cand])

    flags: Dict[str, int] = {}
    post_lm_flags: Dict[str, int] = {}
    for col in check_cols:
        bad_vs_day = 0
        bad_vs_lm = 0
        for r in records:
            y = _parse_float(r.get(day_col))
            v = _parse_float(r.get(col))
            lm = _parse_float(r.get(landmark_col)) if landmark_col and landmark_col in columns else None
            if y is not None and v is not None and v > y:
                bad_vs_day += 1
            if landmark_col and col != landmark_col and lm is not None and v is not None and v > lm + 1e-9:
                bad_vs_lm += 1
        if bad_vs_day > 0:
            flags[col] = bad_vs_day
        if bad_vs_lm > 0:
            post_lm_flags[col] = bad_vs_lm

    parts: List[str] = []
    if flags:
        parts.append("exceeds outcome day (" + ", ".join(f"{k}: {v}" for k, v in flags.items()) + ")")
    if post_lm_flags:
        parts.append("exceeds LANDMARK_DAY (" + ", ".join(f"{k}: {v}" for k, v in post_lm_flags.items()) + ")")
    warning = ("Temporal leakage risk: " + "; ".join(parts) + ".") if parts else None
    return {
        "violations_by_column": flags,
        "post_landmark_violations": post_lm_flags,
        "warning": warning,
    }


# ---------------------------------------------------------------------------
# Explicit Time-Origin Recommendation & Confirmation Gate
# ---------------------------------------------------------------------------

def inspect_time_origin_evidence(
    columns: Sequence[str],
    records: Sequence[Dict[str, str]],
    day_col: str,
    landmark_col: Optional[str],
    event_col: Optional[str] = None,
) -> Dict[str, Any]:
    """Recommend baseline_relative vs landmark_relative with supporting numeric evidence.

    NEVER auto-confirms clinical meaning. Always requires explicit user confirmation.
    """
    if not landmark_col or landmark_col not in columns:
        return {
            "recommended_origin": "baseline_relative",
            "confidence": "low",
            "requires_confirmation": True,
            "evidence": ["No LANDMARK_DAY column detected; single baseline origin assumed pending user confirmation."],
            "n_rows_with_landmark": 0,
            "n_y_le_landmark": 0,
            "n_y_non_positive": 0,
            "distinct_landmarks": [0.0],
        }

    distinct_lms: Set[float] = set()
    n_pair = 0
    n_y_le_lm = 0
    n_y_non_pos = 0
    by_pat: Dict[str, List[Tuple[float, float]]] = defaultdict(list)
    patient_col = find_column(columns, PATIENT_ID_CANDIDATES)
    diffs_same_y = 0
    diffs_dec_y = 0

    for r in records:
        lm = _parse_float(r.get(landmark_col))
        y = _parse_float(r.get(day_col))
        if y is not None and y <= 0.0:
            n_y_non_pos += 1
        if lm is not None and y is not None:
            n_pair += 1
            distinct_lms.add(lm)
            if y <= lm:
                n_y_le_lm += 1
            if patient_col:
                pid = r.get(patient_col, "").strip()
                if pid:
                    by_pat[pid].append((lm, y))

    # Check repeated-patient longitudinal signature:
    # - Baseline-relative: Y stays constant across landmarks for the same patient
    # - Landmark-relative: Y decreases by ~delta(landmark) across landmarks
    for _pid, pts in by_pat.items():
        if len(pts) < 2:
            continue
        pts.sort(key=lambda x: x[0])
        for (l1, y1), (l2, y2) in zip(pts, pts[1:]):
            dl = l2 - l1
            if dl <= 0:
                continue
            dy = y1 - y2
            if abs(dy) <= 1e-6:
                diffs_same_y += 1
            elif abs(dy - dl) <= max(2.0, 0.05 * dl):
                diffs_dec_y += 1

    evidence = [
        f"Paired ({landmark_col}, {day_col}) rows inspected: {n_pair}",
        f"Distinct landmarks: {sorted(distinct_lms)[:12]}",
        f"Rows where {day_col} <= {landmark_col}: {n_y_le_lm}",
        f"Rows where {day_col} <= 0: {n_y_non_pos}",
        f"Within-patient pairs with constant {day_col}: {diffs_same_y}; decreasing by landmark step: {diffs_dec_y}",
    ]

    if n_y_non_pos > 0:
        rec = "ambiguous"
        conf = "low"
        evidence.append("Contains non-positive follow-up values; verify data quality and time origin carefully.")
    elif diffs_same_y > diffs_dec_y and diffs_same_y > 0:
        rec = "baseline_relative"
        conf = "high" if n_y_le_lm == 0 else "moderate"
        evidence.append(f"Pattern suggests baseline-relative follow-up (constant {day_col} across landmarks).")
    elif diffs_dec_y > diffs_same_y and diffs_dec_y > 0:
        rec = "landmark_relative"
        conf = "high"
        evidence.append(f"Pattern suggests landmark-relative remaining time ({day_col} decreases by landmark step).")
    elif len(distinct_lms) <= 1 and 0.0 in distinct_lms:
        rec = "baseline_relative"
        conf = "moderate"
        evidence.append("Only landmark 0.0 observed.")
    else:
        rec = "ambiguous"
        conf = "low"
        evidence.append("Statistical pattern is inconclusive; consult trial protocol documentation before confirming.")

    return {
        "recommended_origin": rec,
        "confidence": conf,
        "requires_confirmation": True,
        "evidence": evidence,
        "n_rows_with_landmark": n_pair,
        "n_y_le_landmark": n_y_le_lm,
        "n_y_non_positive": n_y_non_pos,
        "distinct_landmarks": sorted(distinct_lms),
        "constant_y_pairs": diffs_same_y,
        "decreasing_y_pairs": diffs_dec_y,
    }


def compute_attestation_fingerprint(
    dataset_sha256: str,
    origin_mode: str,
    units: str,
    column_mapping: Dict[str, Any],
    event_codes: Sequence[str],
    censor_codes: Sequence[str],
    competing_codes: Sequence[str] = (),
) -> str:
    payload = json.dumps({
        "dataset_sha256": dataset_sha256,
        "origin_mode": origin_mode,
        "units": units,
        "column_mapping": column_mapping,
        "event_codes": sorted(event_codes),
        "censor_codes": sorted(censor_codes),
        "competing_codes": sorted(competing_codes),
    }, sort_keys=True)
    return sha256_text(payload)[:24]


def validate_time_origin_attestation(
    attestation: Optional[Dict[str, Any]],
    dataset_sha256: str,
    columns: Sequence[str],
    records: Sequence[Dict[str, str]],
) -> Dict[str, Any]:
    """Validate explicit user-confirmed time origin before any training starts."""
    if not attestation:
        raise ValueError("Time origin is NOT confirmed. Review auto-inspection evidence and explicitly confirm baseline_relative or landmark_relative before training.")
    if attestation.get("dataset_sha256") != dataset_sha256:
        raise ValueError("Time-origin confirmation is stale (dataset SHA-256 changed). Please re-confirm.")
    mode = str(attestation.get("origin_mode", "")).strip()
    if mode not in ("baseline_relative", "landmark_relative"):
        raise ValueError(f"Unsupported or ambiguous time origin '{mode}'. Choose 'baseline_relative' or 'landmark_relative'.")
    rationale = str(attestation.get("rationale", "")).strip()
    if len(rationale) < 8:
        raise ValueError("Time-origin confirmation requires a documented protocol rationale (at least 8 characters).")

    mapping = attestation.get("column_mapping") or {}
    day_col = mapping.get("day_col", "PROGRESSDAY")
    ev_col = mapping.get("event_col", "PROGRESS")
    pat_col = mapping.get("patient_id_col", "USUBJID")
    lm_col = mapping.get("landmark_col")
    for req_name, col in (("patient_id_col", pat_col), ("event_col", ev_col), ("day_col", day_col)):
        if not col or col not in columns:
            raise ValueError(f"Mapped column {req_name}='{col}' not found in dataset header.")
    if lm_col and lm_col not in columns:
        raise ValueError(f"Mapped landmark column '{lm_col}' not found in dataset header.")

    evidence = inspect_time_origin_evidence(columns, records, day_col, lm_col, ev_col)
    if mode == "landmark_relative" and evidence.get("constant_y_pairs", 0) > 0 and evidence.get("decreasing_y_pairs", 0) == 0:
        raise ValueError(
            "Selected 'landmark_relative', but within-patient follow-up times stay constant across landmarks — "
            "contradicts landmark-relative semantics. Re-check protocol or select 'baseline_relative'."
        )
    if mode == "baseline_relative" and evidence.get("decreasing_y_pairs", 0) > 0 and evidence.get("constant_y_pairs", 0) == 0:
        raise ValueError(
            "Selected 'baseline_relative', but within-patient follow-up times decrease by the landmark step — "
            "would double-subtract landmark day! Re-check protocol or select 'landmark_relative'."
        )
    return {"valid": True, "origin_mode": mode, "evidence": evidence}


# ---------------------------------------------------------------------------
# Landmark-Specific Eligible Risk-Set Construction
# ---------------------------------------------------------------------------

def construct_landmark_cohort(
    records: Sequence[Dict[str, str]],
    patient_col: str,
    event_col: str,
    day_col: str,
    landmark_col: Optional[str],
    landmark_day: float,
    origin_mode: str,
    event_codes: Optional[Set[str]] = None,
    censor_codes: Optional[Set[str]] = None,
) -> Dict[str, Any]:
    """Construct exact eligible risk set at landmark_day WITHOUT mutating raw records."""
    eligible_records: List[Dict[str, str]] = []
    remaining_times: List[float] = []
    events: List[int] = []
    groups: List[str] = []
    excl_pre_events = 0
    excl_pre_censored = 0
    excl_invalid = 0
    seen_pat_at_lm: Set[str] = set()
    dup_pat_rows = 0

    for r in records:
        if landmark_col:
            lm_val = _parse_float(r.get(landmark_col))
            if lm_val is None or abs(lm_val - landmark_day) > 1e-6:
                continue
        pid = r.get(patient_col, "").strip()
        e = _parse_event(r.get(event_col), event_codes, censor_codes)
        y = _parse_float(r.get(day_col))
        if not pid or e is None or y is None:
            excl_invalid += 1
            continue

        if origin_mode == "baseline_relative":
            if y <= landmark_day:
                if e == 1:
                    excl_pre_events += 1
                else:
                    excl_pre_censored += 1
                continue
            rem_t = y - landmark_day
        elif origin_mode == "landmark_relative":
            if y <= 0.0:
                excl_invalid += 1
                continue
            rem_t = y  # NEVER subtract landmark_day again!
        else:
            raise ValueError(f"Invalid origin_mode: {origin_mode}")

        if pid in seen_pat_at_lm:
            dup_pat_rows += 1
        seen_pat_at_lm.add(pid)
        eligible_records.append(r)
        remaining_times.append(rem_t)
        events.append(e)
        groups.append(pid)

    return {
        "landmark_day": float(landmark_day),
        "origin_mode": origin_mode,
        "records": eligible_records,
        "remaining_times": remaining_times,
        "events": events,
        "groups": groups,
        "eligible_episodes": len(eligible_records),
        "eligible_unique_patients": len(seen_pat_at_lm),
        "events_count": sum(events),
        "censored_count": len(events) - sum(events),
        "excluded_pre_landmark_events": excl_pre_events,
        "excluded_pre_landmark_censored": excl_pre_censored,
        "excluded_invalid_rows": excl_invalid,
        "duplicate_patient_rows_at_landmark": dup_pat_rows,
    }


# ---------------------------------------------------------------------------
# Full Dataset Validation & Data-Quality Findings
# ---------------------------------------------------------------------------

def validate_csv_file(
    csv_path: str | Path,
    event_col: str = "PROGRESS",
    day_col: str = "PROGRESSDAY",
    column_mapping: Optional[Dict[str, str]] = None,
    allowed_unknown_features: Optional[Set[str]] = None,
) -> Dict[str, Any]:
    columns, records = load_tabular_records(csv_path)
    return validate_records(
        columns,
        records,
        event_col=event_col,
        day_col=day_col,
        column_mapping=column_mapping,
        allowed_unknown_features=allowed_unknown_features,
    )


def validate_records(
    columns: Sequence[str],
    records: Sequence[Dict[str, str]],
    event_col: str = "PROGRESS",
    day_col: str = "PROGRESSDAY",
    column_mapping: Optional[Dict[str, str]] = None,
    allowed_unknown_features: Optional[Set[str]] = None,
) -> Dict[str, Any]:
    cmap = column_mapping or {}
    ev_col = cmap.get("event_col") or find_column(columns, (event_col.upper(),)) or event_col
    dy_col = cmap.get("day_col") or find_column(columns, (day_col.upper(),)) or day_col
    patient_col = cmap.get("patient_id_col") or find_column(columns, PATIENT_ID_CANDIDATES)
    split_col = cmap.get("split_col") or find_column(columns, SPLIT_CANDIDATES)
    landmark_col = cmap.get("landmark_col") or find_column(columns, LANDMARK_CANDIDATES)
    site_col = cmap.get("site_col") or find_column(columns, SITE_CANDIDATES)

    errors: List[str] = []
    warnings: List[str] = []
    findings: List[Dict[str, str]] = []

    if not patient_col or patient_col not in columns:
        errors.append("Missing required patient identifier column (USUBJID or equivalent).")
        findings.append({"severity": "blocking", "code": "missing_patient_id", "message": errors[-1]})
    if ev_col not in columns:
        errors.append(f"Missing required event column '{ev_col}'.")
        findings.append({"severity": "blocking", "code": "missing_event", "message": errors[-1]})
    if dy_col not in columns:
        errors.append(f"Missing required follow-up time column '{dy_col}'.")
        findings.append({"severity": "blocking", "code": "missing_time", "message": errors[-1]})

    patient_ids: Set[str] = set()
    distinct_landmarks: Set[str] = set()
    events = 0
    censored = 0
    competing_raw_vals: Set[str] = set()
    invalid_targets = 0
    duplicate_rows = 0
    seen_rows: Set[str] = set()

    for r in records:
        sig = sha256_text("\x1f".join(r.get(c, "") for c in columns))
        if sig in seen_rows:
            duplicate_rows += 1
        else:
            seen_rows.add(sig)
        if patient_col and patient_col in columns:
            pid = r.get(patient_col, "").strip()
            if pid:
                patient_ids.add(pid)
        if landmark_col and landmark_col in columns:
            lm = r.get(landmark_col, "").strip()
            if lm:
                distinct_landmarks.add(lm)
        if ev_col in columns and dy_col in columns:
            raw_ev = r.get(ev_col, "").strip()
            e = _parse_event(raw_ev)
            t = _parse_float(r.get(dy_col))
            if raw_ev not in ("", "0", "1", "0.0", "1.0") and raw_ev.lower() not in MISSING_TOKENS:
                competing_raw_vals.add(raw_ev)
            if e is None or t is None or t <= 0.0:
                invalid_targets += 1
            elif e == 1:
                events += 1
            else:
                censored += 1

    if duplicate_rows > 0:
        warnings.append(f"Detected {duplicate_rows} exact duplicate row(s).")
        findings.append({"severity": "warning", "code": "duplicate_rows", "message": warnings[-1]})
    if invalid_targets > 0:
        warnings.append(f"{invalid_targets} row(s) have missing/non-positive duration or non-binary event code.")
        findings.append({"severity": "warning", "code": "invalid_targets", "message": warnings[-1]})
    if competing_raw_vals:
        warnings.append(f"Non-binary event values detected ({sorted(competing_raw_vals)[:6]}); competing-risk modeling is disabled unless explicitly mapped.")
        findings.append({"severity": "warning", "code": "non_binary_events", "message": warnings[-1]})
    if events < 5:
        warnings.append(f"Very low progression event count ({events}); survival metrics will be unstable.")
        findings.append({"severity": "warning", "code": "low_events", "message": warnings[-1]})

    split_status = "none"
    if not errors and patient_col:
        try:
            _tr, _te, mode, warn, _sig = resolve_patient_grouped_holdout_records(columns, records)
            split_status = mode
            if warn:
                warnings.append(warn)
                findings.append({"severity": "warning", "code": "split_rejected", "message": warn})
        except ValueError as exc:
            errors.append(str(exc))
            findings.append({"severity": "blocking", "code": "split_error", "message": str(exc)})

    temporal = (
        audit_temporal_leakage_records(columns, records, dy_col, landmark_col)
        if dy_col in columns
        else {"violations_by_column": {}, "post_landmark_violations": {}, "warning": None}
    )
    if temporal["warning"]:
        warnings.append(temporal["warning"])
        findings.append({"severity": "warning", "code": "temporal_leak", "message": temporal["warning"]})

    prov = build_feature_provenance_audit(
        columns=columns,
        records=records,
        event_col=ev_col,
        day_col=dy_col,
        patient_col=patient_col,
        split_col=split_col,
        landmark_col=landmark_col,
        allowed_unknown_features=allowed_unknown_features,
    )
    for b in prov["blocking_leaks"]:
        findings.append({"severity": "blocking", "code": "post_landmark_feature", "message": b})
        warnings.append(b)

    origin_rec = inspect_time_origin_evidence(columns, records, dy_col, landmark_col, ev_col) if dy_col in columns else {}
    ecg_cols = [c for c in prov["kept_features"] if c.upper().startswith(("ECG", "QTC")) or c.upper() in ("QT", "RR", "HR")]
    missing_rates: Dict[str, float] = {}
    for c in columns:
        miss = sum(1 for r in records if r.get(c, "").strip().lower() in MISSING_TOKENS)
        if miss > 0:
            missing_rates[c] = round(miss / len(records), 4)

    # Quality score summarizes technical checks ONLY (never implies clinical quality!)
    quality = 100
    quality -= min(40, len(errors) * 20)
    quality -= min(25, prov["post_landmark_leak_count"] * 10)
    quality -= min(15, 10 if duplicate_rows > 0 else 0)
    quality -= min(15, 10 if invalid_targets > 0 else 0)
    quality -= min(10, 5 if prov["unknown_excluded_count"] > 0 else 0)
    quality = max(0, quality)

    return {
        "valid": len(errors) == 0,
        "errors": errors,
        "warnings": warnings,
        "findings": findings,
        "data_quality_score": quality,
        "data_quality_note": "Technical completeness score only; does NOT imply clinical data quality or validity.",
        "row_count": len(records),
        "columns": list(columns),
        "unique_patients": len(patient_ids),
        "distinct_landmarks": len(distinct_landmarks) if landmark_col else 1,
        "landmark_values": origin_rec.get("distinct_landmarks", [0.0]),
        "duplicate_rows": duplicate_rows,
        "progression_events": events,
        "censored_rows": censored,
        "invalid_target_rows": invalid_targets,
        "competing_risk_available": False,
        "competing_risk_note": "Distinct competing-event codes and dates are not configured; standard PFS censoring only.",
        "patient_id_col": patient_col,
        "event_col": ev_col if ev_col in columns else None,
        "day_col": dy_col if dy_col in columns else None,
        "landmark_col": landmark_col,
        "site_col": site_col,
        "split_col": split_col,
        "split_resolution": split_status,
        "kept_features": prov["kept_features"],
        "excluded_features": prov["excluded_features"],
        "feature_provenance": prov["entries"],
        "ecg_features_preserved": ecg_cols,
        "temporal_leakage": temporal,
        "time_origin_recommendation": origin_rec,
        "missing_feature_rates": dict(sorted(missing_rates.items(), key=lambda x: x[1], reverse=True)[:25]),
    }


# ---------------------------------------------------------------------------
# Patient-Grouped Event-Aware Splitting & CV
# ---------------------------------------------------------------------------

def resolve_patient_grouped_holdout_records(
    columns: Sequence[str],
    records: Sequence[Dict[str, str]],
    test_fraction: float = 0.2,
    seed: int = 42,
    event_col: Optional[str] = None,
    site_col: Optional[str] = None,
) -> Tuple[List[int], List[int], str, Optional[str], str]:
    patient_col = find_column(columns, PATIENT_ID_CANDIDATES)
    if patient_col is None:
        raise ValueError("Dataset must include USUBJID or an equivalent patient ID column.")
    groups = [r.get(patient_col, "").strip() for r in records]
    if any(not g for g in groups):
        raise ValueError(f"Patient identifier column '{patient_col}' contains blank values.")

    split_col = find_column(columns, SPLIT_CANDIDATES)
    reason_warning: Optional[str] = None
    if split_col is not None:
        train_idx: List[int] = []
        test_idx: List[int] = []
        unmapped = 0
        for i, r in enumerate(records):
            v = r.get(split_col, "").strip().lower()
            if v in ("train", "tr", "dev", "training"):
                train_idx.append(i)
            elif v in ("test", "te", "holdout", "val_test"):
                test_idx.append(i)
            else:
                unmapped += 1
        overlap = verify_zero_patient_overlap([groups[i] for i in train_idx], [groups[i] for i in test_idx])
        if unmapped == 0 and train_idx and test_idx and overlap == 0:
            test_pats = sorted({groups[i] for i in test_idx})
            sig = sha256_text(f"{split_col}|" + ",".join(test_pats))[:16]
            return train_idx, test_idx, f"existing_split:{split_col}", None, sig
        reason_warning = (
            f"Rejected split column '{split_col}' (overlap_patients={overlap}, "
            f"unmapped_rows={unmapped}); fell back to patient_grouped_event_aware_holdout."
        )

    unique_patients = sorted(set(groups))
    if len(unique_patients) < 4:
        raise ValueError("Need at least 4 unique patients for train/test holdout.")

    # Patient-level event/site stratification (NEVER splits rows of the same patient!)
    ev_c = event_col if (event_col and event_col in columns) else find_column(columns, ("PROGRESS", "EVENT"))
    st_c = site_col if (site_col and site_col in columns) else find_column(columns, SITE_CANDIDATES)
    strata: Dict[Tuple[str, int], List[str]] = defaultdict(list)
    pat_ev: Dict[str, int] = defaultdict(int)
    pat_site: Dict[str, str] = {}
    for i, g in enumerate(groups):
        if ev_c and _parse_event(records[i].get(ev_c)) == 1:
            pat_ev[g] = 1
        if st_c and g not in pat_site:
            pat_site[g] = records[i].get(st_c, "").strip() or "UNKNOWN"
    for p in unique_patients:
        key = (pat_site.get(p, "ALL"), pat_ev[p])
        strata[key].append(p)

    rng = random.Random(seed)
    test_patients: Set[str] = set()
    for _k, plist in sorted(strata.items()):
        shuffled = list(plist)
        rng.shuffle(shuffled)
        if len(shuffled) >= 4:
            k_te = max(1, int(round(len(shuffled) * test_fraction)))
            test_patients.update(shuffled[:k_te])
    if not test_patients:
        shuffled = list(unique_patients)
        rng.shuffle(shuffled)
        n_test = max(1, min(len(shuffled) - 2, int(round(len(shuffled) * test_fraction))))
        test_patients = set(shuffled[:n_test])

    train_idx = [i for i, g in enumerate(groups) if g not in test_patients]
    test_idx = [i for i, g in enumerate(groups) if g in test_patients]
    assert verify_zero_patient_overlap([groups[i] for i in train_idx], [groups[i] for i in test_idx]) == 0
    sig = sha256_text("patient_grouped_holdout|" + ",".join(sorted(test_patients)) + f"|seed={seed}")[:16]
    return train_idx, test_idx, "patient_grouped_event_aware_holdout", reason_warning, sig


def build_patient_grouped_cv_folds(
    groups: Sequence[str],
    events: Optional[Sequence[int]] = None,
    n_folds: int = 5,
    seed: int = 42,
) -> List[Tuple[List[int], List[int]]]:
    """Build patient-grouped CV folds, balancing patients with events across folds when supplied."""
    unique_patients = sorted(set(groups))
    if len(unique_patients) < 2:
        raise ValueError("Need at least 2 unique patients for grouped cross-validation.")
    k = max(2, min(n_folds, len(unique_patients)))
    rng = random.Random(seed)
    if events is not None and len(events) == len(groups):
        pat_ev: Dict[str, int] = defaultdict(int)
        for g, e in zip(groups, events):
            if int(e) == 1:
                pat_ev[g] = 1
        pos = [p for p in unique_patients if pat_ev[p] == 1]
        neg = [p for p in unique_patients if pat_ev[p] == 0]
        rng.shuffle(pos)
        rng.shuffle(neg)
        ordered = pos + neg
    else:
        ordered = list(unique_patients)
        rng.shuffle(ordered)
    fold_patients = [set(ordered[i::k]) for i in range(k)]
    out: List[Tuple[List[int], List[int]]] = []
    for fp in fold_patients:
        tr = [i for i, g in enumerate(groups) if g not in fp]
        va = [i for i, g in enumerate(groups) if g in fp]
        if tr and va:
            assert verify_zero_patient_overlap([groups[i] for i in tr], [groups[i] for i in va]) == 0
            out.append((tr, va))
    return out


# ---------------------------------------------------------------------------
# Survival Metrics (Censoring-Aware, Zero Data Leakage)
# ---------------------------------------------------------------------------

def fit_km_curve(times: Sequence[float], events: Sequence[int], event_indicator: int = 1) -> Tuple[List[float], List[float]]:
    pairs = sorted((float(t), int(e)) for t, e in zip(times, events) if math.isfinite(float(t)))
    if not pairs:
        return [0.0], [1.0]
    n_risk = len(pairs)
    surv = 1.0
    xs, ys = [0.0], [1.0]
    i = 0
    while i < len(pairs):
        t_cur = pairs[i][0]
        hits = 0
        total_here = 0
        while i < len(pairs) and pairs[i][0] == t_cur:
            total_here += 1
            if pairs[i][1] == event_indicator:
                hits += 1
            i += 1
        if n_risk > 0 and hits > 0:
            surv *= max(0.0, 1.0 - (hits / n_risk))
            xs.append(t_cur)
            ys.append(surv)
        n_risk -= total_here
    return xs, ys


def fit_censoring_km(times: Sequence[float], events: Sequence[int]) -> Tuple[List[float], List[float]]:
    return fit_km_curve(times, events, event_indicator=0)


def eval_km_step(g_times: Sequence[float], g_vals: Sequence[float], t: float, left_limit: bool = False) -> float:
    if not g_times:
        return 1.0
    idx = bisect.bisect_left(g_times, t) if left_limit else bisect.bisect_right(g_times, t)
    return float(g_vals[max(0, idx - 1)])


class _FenwickTree:
    def __init__(self, n: int) -> None:
        self.tree = [0.0] * (n + 1)

    def add(self, idx: int, delta: float) -> None:
        i = idx + 1
        while i < len(self.tree):
            self.tree[i] += delta
            i += i & -i

    def prefix_sum(self, idx: int) -> float:
        s = 0.0
        i = idx + 1
        while i > 0:
            s += self.tree[i]
            i -= i & -i
        return s


def harrell_c_index_fast(times: Sequence[float], risk_scores: Sequence[float], events: Sequence[int]) -> Optional[float]:
    rows = [(float(t), float(r), int(e)) for t, r, e in zip(times, risk_scores, events) if math.isfinite(float(t)) and math.isfinite(float(r))]
    if len(rows) < 2:
        return None
    unique_risks = sorted({r[1] for r in rows})
    rank_map = {v: i for i, v in enumerate(unique_risks)}
    fenw = _FenwickTree(len(unique_risks))
    rows.sort(key=lambda x: x[0], reverse=True)
    concordant = permissible = total_inserted = 0.0
    i = 0
    while i < len(rows):
        j = i
        while j < len(rows) and rows[j][0] == rows[i][0]:
            j += 1
        group = rows[i:j]
        for _t, risk, ev in group:
            if ev == 1 and total_inserted > 0.0:
                rk = rank_map[risk]
                less = fenw.prefix_sum(rk - 1) if rk > 0 else 0.0
                le = fenw.prefix_sum(rk)
                concordant += less + 0.5 * (le - less)
                permissible += total_inserted
        for _t, risk, _ev in group:
            fenw.add(rank_map[risk], 1.0)
            total_inserted += 1.0
        i = j
    return (concordant / permissible) if permissible > 0.0 else None


def uno_ipcw_c_index(
    train_times: Sequence[float],
    train_events: Sequence[int],
    eval_times: Sequence[float],
    eval_events: Sequence[int],
    risk_scores: Sequence[float],
    tau: Optional[float] = None,
    min_g: float = 0.05,
) -> Optional[float]:
    g_times, g_vals = fit_censoring_km(train_times, train_events)
    if tau is None:
        ev_t = [float(t) for t, e in zip(eval_times, eval_events) if int(e) == 1]
        tau = max(ev_t) if ev_t else None
    num = den = 0.0
    n = len(eval_times)
    for i in range(n):
        ti = float(eval_times[i])
        if int(eval_events[i]) != 1 or (tau is not None and ti >= tau):
            continue
        g_left = max(eval_km_step(g_times, g_vals, ti, left_limit=True), min_g)
        w = 1.0 / (g_left * g_left)
        ri = float(risk_scores[i])
        for j in range(n):
            if float(eval_times[j]) <= ti:
                continue
            rj = float(risk_scores[j])
            if ri > rj:
                num += w
            elif ri == rj:
                num += 0.5 * w
            den += w
    return (num / den) if den > 0.0 else None


def ipcw_time_dependent_auc(
    train_times: Sequence[float],
    train_events: Sequence[int],
    eval_times: Sequence[float],
    eval_events: Sequence[int],
    pred_prog_prob_at_h: Sequence[float],
    horizon: float,
    min_g: float = 0.05,
) -> Optional[float]:
    g_times, g_vals = fit_censoring_km(train_times, train_events)
    g_h = max(eval_km_step(g_times, g_vals, horizon, left_limit=False), min_g)
    cases: List[Tuple[float, float]] = []
    controls: List[Tuple[float, float]] = []
    for t, e, score in zip(eval_times, eval_events, pred_prog_prob_at_h):
        tf, sc = float(t), float(score)
        if not (math.isfinite(tf) and math.isfinite(sc)):
            continue
        if tf <= horizon and int(e) == 1:
            cases.append((sc, 1.0 / max(eval_km_step(g_times, g_vals, tf, left_limit=True), min_g)))
        elif tf > horizon:
            controls.append((sc, 1.0 / g_h))
    if not cases or not controls:
        return None
    controls.sort(key=lambda x: x[0])
    ctrl_scores = [c[0] for c in controls]
    prefix_w = [0.0]
    acc = 0.0
    for _sc, wk in controls:
        acc += wk
        prefix_w.append(acc)
    if acc <= 0.0:
        return None
    num = den = 0.0
    for sc_c, w_c in cases:
        lo = bisect.bisect_left(ctrl_scores, sc_c)
        hi = bisect.bisect_right(ctrl_scores, sc_c)
        num += w_c * (prefix_w[lo] + 0.5 * (prefix_w[hi] - prefix_w[lo]))
        den += w_c * acc
    return (num / den) if den > 0.0 else None


def ipcw_brier_score(
    train_times: Sequence[float],
    train_events: Sequence[int],
    eval_times: Sequence[float],
    eval_events: Sequence[int],
    pred_surv_prob_at_h: Sequence[float],
    horizon: float,
    min_g: float = 0.05,
) -> Optional[float]:
    g_times, g_vals = fit_censoring_km(train_times, train_events)
    g_h = max(eval_km_step(g_times, g_vals, horizon, left_limit=False), min_g)
    total_w = sq_err = 0.0
    for t, e, s_prob in zip(eval_times, eval_events, pred_surv_prob_at_h):
        tf = float(t)
        sp = min(max(float(s_prob), 0.0), 1.0)
        if not (math.isfinite(tf) and math.isfinite(sp)):
            continue
        if tf <= horizon and int(e) == 1:
            w = 1.0 / max(eval_km_step(g_times, g_vals, tf, left_limit=True), min_g)
            sq_err += w * ((0.0 - sp) ** 2)
            total_w += w
        elif tf > horizon:
            w = 1.0 / g_h
            sq_err += w * ((1.0 - sp) ** 2)
            total_w += w
    return (sq_err / total_w) if total_w > 0.0 else None


def integrated_brier_score(horizons: Sequence[float], briers: Sequence[Optional[float]]) -> Optional[float]:
    pts = sorted((float(h), float(b)) for h, b in zip(horizons, briers) if b is not None and math.isfinite(float(b)))
    if not pts:
        return None
    if len(pts) == 1:
        return pts[0][1]
    span = pts[-1][0] - pts[0][0]
    if span <= 0.0:
        return pts[0][1]
    return sum(0.5 * (pts[i][1] + pts[i - 1][1]) * (pts[i][0] - pts[i - 1][0]) for i in range(1, len(pts))) / span


def patient_cluster_bootstrap_c_ci(
    patient_ids: Sequence[str],
    times: Sequence[float],
    risk_scores: Sequence[float],
    events: Sequence[int],
    n_boot: int = 100,
    seed: int = 42,
) -> Dict[str, Any]:
    """Deterministic patient-cluster bootstrap 95% CI reporting valid/failed resamples."""
    by_pat: Dict[str, List[int]] = defaultdict(list)
    for i, pid in enumerate(patient_ids):
        by_pat[pid].append(i)
    unique_pids = sorted(by_pat.keys())
    if len(unique_pids) < 6 or sum(events) < 3:
        return {"low": None, "high": None, "valid_resamples": 0, "total_resamples": 0, "status": "insufficient_sample_or_events"}
    rng = random.Random(seed)
    samples: List[float] = []
    for _ in range(n_boot):
        picked = [rng.choice(unique_pids) for _ in range(len(unique_pids))]
        idx = [ri for pid in picked for ri in by_pat[pid]]
        c = harrell_c_index_fast([times[i] for i in idx], [risk_scores[i] for i in idx], [events[i] for i in idx])
        if c is not None:
            samples.append(c)
    if len(samples) < 20:
        return {"low": None, "high": None, "valid_resamples": len(samples), "total_resamples": n_boot, "status": "insufficient_valid_resamples"}
    samples.sort()
    lo = samples[max(0, int(0.025 * len(samples)))]
    hi = samples[min(len(samples) - 1, int(0.975 * len(samples)))]
    return {"low": round(lo, 4), "high": round(hi, 4), "valid_resamples": len(samples), "total_resamples": n_boot, "status": "ok"}


# ---------------------------------------------------------------------------
# In-Fold Preprocessor & Genuine Estimators (ZERO Silent Substitutions!)
# ---------------------------------------------------------------------------

class FoldPreprocessor:
    def __init__(self, max_categories: int = 12) -> None:
        self.max_categories = max_categories
        self.numeric_cols: List[str] = []
        self.cat_cols: List[str] = []
        self.medians: Dict[str, float] = {}
        self.means: Dict[str, float] = {}
        self.stds: Dict[str, float] = {}
        self.categories: Dict[str, List[str]] = {}
        self.feature_names: List[str] = []

    def fit(self, records: Sequence[Dict[str, str]], candidate_cols: Sequence[str]) -> "FoldPreprocessor":
        for c in candidate_cols:
            raw_vals = [r.get(c, "").strip() for r in records]
            non_empty = [v for v in raw_vals if v.lower() not in MISSING_TOKENS]
            if not non_empty:
                continue
            parsed_nums = [_parse_float(v) for v in non_empty]
            if all(v is not None for v in parsed_nums):
                vals = [float(v) for v in parsed_nums if v is not None]
                if len(set(vals)) < 2:
                    continue
                med = statistics.median(vals)
                mean = sum(vals) / len(vals)
                std = math.sqrt(sum((x - mean) ** 2 for x in vals) / max(1, len(vals) - 1))
                if std > 1e-12:
                    self.numeric_cols.append(c)
                    self.medians[c], self.means[c], self.stds[c] = med, mean, std
                    self.feature_names.append(c)
            else:
                counts: Dict[str, int] = defaultdict(int)
                for v in non_empty:
                    counts[v] += 1
                if len(counts) < 2:
                    continue
                top_cats = [k for k, _ in sorted(counts.items(), key=lambda x: x[1], reverse=True)[: self.max_categories]]
                if len(top_cats) > 1:
                    kept = top_cats[:-1]
                    self.cat_cols.append(c)
                    self.categories[c] = kept
                    self.feature_names.extend(f"{c}={cat}" for cat in kept)
        return self

    def transform(self, records: Sequence[Dict[str, str]]) -> List[List[float]]:
        out: List[List[float]] = []
        for r in records:
            vec: List[float] = []
            for c in self.numeric_cols:
                v = _parse_float(r.get(c))
                if v is None:
                    v = self.medians[c]
                vec.append(max(-8.0, min(8.0, (v - self.means[c]) / self.stds[c])))
            for c in self.cat_cols:
                raw = r.get(c, "").strip()
                for cat in self.categories[c]:
                    vec.append(1.0 if raw == cat else 0.0)
            out.append(vec)
        return out


class RidgeCoxModel:
    """Pure-Python L2-regularized Cox PH trained via Breslow partial log-likelihood (EXPERIMENTAL)."""

    def __init__(self, l2_penalty: float = 2.0, lr: float = 0.08, max_iter: int = 120) -> None:
        self.l2_penalty = l2_penalty
        self.lr = lr
        self.max_iter = max_iter
        self.beta: List[float] = []
        self.base_times: List[float] = []
        self.base_cum_haz: List[float] = []

    def fit(
        self,
        X: Sequence[Sequence[float]],
        times: Sequence[float],
        events: Sequence[int],
        is_cancelled: Optional[Callable[[], bool]] = None,
        wait_if_paused: Optional[Callable[[], None]] = None,
    ) -> "RidgeCoxModel":
        n = len(X)
        p = len(X[0]) if n > 0 else 0
        self.beta = [0.0] * p
        if n == 0 or p == 0:
            self._fit_baseline_hazard(X, times, events)
            return self
        order = sorted(range(n), key=lambda i: times[i], reverse=True)
        n_events = max(1.0, float(sum(events)))
        for _step in range(self.max_iter):
            if wait_if_paused:
                wait_if_paused()
            if is_cancelled and is_cancelled():
                raise TrainingCancelledError("Training cancelled inside RidgeCox iteration loop.")
            exp_eta = [math.exp(max(-12.0, min(12.0, sum(X[i][j] * self.beta[j] for j in range(p))))) for i in range(n)]
            grad = [-self.l2_penalty * self.beta[j] for j in range(p)]
            risk_sum = 0.0
            risk_x = [0.0] * p
            idx = 0
            while idx < n:
                t_cur = times[order[idx]]
                batch: List[int] = []
                while idx < n and times[order[idx]] == t_cur:
                    i = order[idx]
                    wi = exp_eta[i]
                    risk_sum += wi
                    xi = X[i]
                    for j in range(p):
                        risk_x[j] += wi * xi[j]
                    batch.append(i)
                    idx += 1
                events_here = [i for i in batch if events[i] == 1]
                d = len(events_here)
                if d > 0 and risk_sum > 0.0:
                    for i in events_here:
                        xi = X[i]
                        for j in range(p):
                            grad[j] += xi[j]
                    inv_r = d / risk_sum
                    for j in range(p):
                        grad[j] -= risk_x[j] * inv_r
            scale = self.lr / n_events
            max_delta = 0.0
            for j in range(p):
                delta = max(-0.5, min(0.5, scale * grad[j]))
                self.beta[j] += delta
                max_delta = max(max_delta, abs(delta))
            if max_delta < 1e-4:
                break
        self._fit_baseline_hazard(X, times, events)
        return self

    def _fit_baseline_hazard(self, X: Sequence[Sequence[float]], times: Sequence[float], events: Sequence[int]) -> None:
        if not times:
            self.base_times, self.base_cum_haz = [0.0], [0.0]
            return
        risks = [math.exp(e) for e in self.predict_log_risk(X)]
        order = sorted(range(len(times)), key=lambda i: times[i])
        rem_sum = sum(risks)
        cum_h = 0.0
        ts, hs = [0.0], [0.0]
        i = 0
        while i < len(order):
            tc = times[order[i]]
            d = 0
            lv = 0.0
            while i < len(order) and times[order[i]] == tc:
                idx = order[i]
                if events[idx] == 1:
                    d += 1
                lv += risks[idx]
                i += 1
            if d > 0 and rem_sum > 1e-12:
                cum_h += d / rem_sum
                ts.append(float(tc))
                hs.append(cum_h)
            rem_sum = max(0.0, rem_sum - lv)
        self.base_times, self.base_cum_haz = ts, hs

    def predict_log_risk(self, X: Sequence[Sequence[float]]) -> List[float]:
        p = len(self.beta)
        return [max(-12.0, min(12.0, sum(row[j] * self.beta[j] for j in range(p)))) for row in X]

    def predict_survival_at(self, X: Sequence[Sequence[float]], horizon: float) -> List[float]:
        h0 = eval_km_step(self.base_times, self.base_cum_haz, horizon, left_limit=False)
        return [math.exp(-h0 * math.exp(r)) for r in self.predict_log_risk(X)]


def probe_capabilities(run_smoke_tests: bool = True) -> Dict[str, Any]:
    """Probe dependencies, versions, compatibility, and run genuine smoke tests per estimator."""
    smoke_X = [[0.0, 1.0], [1.0, 0.5], [2.0, -0.5], [-1.0, 1.5], [0.5, -1.0], [-0.5, 0.0], [1.5, -1.0], [-1.5, 1.0]]
    smoke_t = [20.0, 35.0, 50.0, 65.0, 80.0, 95.0, 110.0, 125.0]
    smoke_e = [1, 1, 0, 1, 1, 0, 1, 0]

    def _entry(
        est_id: str,
        display_name: str,
        impl: str,
        pkg: str,
        ver: str,
        available: bool,
        experimental: bool,
        interruptible: bool,
        limitations: str,
        disabled_reason: Optional[str],
        install_hint: str,
        self_test_fn: Optional[Callable[[], None]] = None,
    ) -> Dict[str, Any]:
        st_ok = False
        st_err = None
        if available and run_smoke_tests and self_test_fn is not None:
            try:
                self_test_fn()
                st_ok = True
            except Exception as exc:
                available = False
                disabled_reason = f"Smoke test failed: {exc}"
                st_err = str(exc)
        elif available and not run_smoke_tests:
            st_ok = True
        return {
            "estimator_id": est_id,
            "display_name": display_name,
            "implementation": impl,
            "package": pkg,
            "version": ver or "not_installed",
            "available": available,
            "experimental": experimental,
            "self_test_passed": st_ok,
            "self_test_status": "passed" if st_ok else ("failed" if st_err else "unavailable"),
            "self_test_error": st_err,
            "supports_absolute_survival": True,
            "interruptible": interruptible,
            "limitations": limitations,
            "disabled_reason": disabled_reason,
            "install_hint": install_hint,
        }

    def _smoke_pure() -> None:
        m = RidgeCoxModel(l2_penalty=1.0, max_iter=10).fit(smoke_X, smoke_t, smoke_e)
        s = m.predict_survival_at(smoke_X[:2], 50.0)
        assert all(0.0 <= v <= 1.0 for v in s)

    def _smoke_lifelines() -> None:
        df = pd.DataFrame(smoke_X, columns=["f0", "f1"])
        df["_T"] = smoke_t
        df["_E"] = smoke_e
        CoxPHFitter(penalizer=0.5).fit(df, duration_col="_T", event_col="_E")

    def _smoke_xgb() -> None:
        y = np.array([t if e == 1 else -t for t, e in zip(smoke_t, smoke_e)], dtype=float)
        d = xgb.DMatrix(np.array(smoke_X, dtype=float), label=y)
        xgb.train({"objective": "survival:cox", "max_depth": 2}, d, num_boost_round=3)

    def _smoke_rsf() -> None:
        y = np.array([(bool(e), t) for t, e in zip(smoke_t, smoke_e)], dtype=[("e", bool), ("t", float)])
        SksurvRSF(n_estimators=5, min_samples_leaf=2, random_state=0).fit(np.array(smoke_X, dtype=float), y)

    estimators = [
        _entry(
            "pure_python_cox_ridge_experimental",
            "CoxPH Ridge (Pure-Python Experimental)",
            "novartis_ml_engine.RidgeCoxModel",
            "stdlib",
            ENGINE_VERSION,
            available=True,
            experimental=True,
            interruptible=True,
            limitations="Experimental pure-Python Breslow CoxPH baseline; no formal Schoenfeld test.",
            disabled_reason=None,
            install_hint="Built-in (no extra package required).",
            self_test_fn=_smoke_pure,
        ),
        _entry(
            "lifelines_coxph",
            "CoxPH (lifelines)",
            "lifelines.CoxPHFitter",
            "lifelines",
            LIFELINES_VER,
            available=HAS_LIFELINES and HAS_PD_NP,
            experimental=False,
            interruptible=False,
            limitations="Assumes proportional hazards; native fit is non-interruptible until fold completes.",
            disabled_reason=None if (HAS_LIFELINES and HAS_PD_NP) else "Requires pandas, numpy, and lifelines.",
            install_hint="pip install numpy==2.1.3 pandas==2.2.3 lifelines==0.30.0",
            self_test_fn=_smoke_lifelines if (HAS_LIFELINES and HAS_PD_NP) else None,
        ),
        _entry(
            "xgboost_survival_cox",
            "XGBoost Survival (survival:cox)",
            "xgboost.train(survival:cox)",
            "xgboost",
            XGBOOST_VER,
            available=HAS_XGBOOST and HAS_PD_NP,
            experimental=False,
            interruptible=False,
            limitations="Uses Breslow baseline hazard on train set for S(t); native tree rounds non-interruptible.",
            disabled_reason=None if (HAS_XGBOOST and HAS_PD_NP) else "Requires pandas, numpy, and xgboost.",
            install_hint="pip install numpy==2.1.3 pandas==2.2.3 xgboost==2.1.3",
            self_test_fn=_smoke_xgb if (HAS_XGBOOST and HAS_PD_NP) else None,
        ),
        _entry(
            "sksurv_rsf",
            "Random Survival Forest (scikit-survival)",
            "sksurv.ensemble.RandomSurvivalForest",
            "scikit-survival",
            SKSURV_VER,
            available=HAS_SKSURV and HAS_PD_NP,
            experimental=False,
            interruptible=False,
            limitations="GPL-3.0 licensed package; review obligations before redistribution.",
            disabled_reason=None if (HAS_SKSURV and HAS_PD_NP) else "Optional GPL-3.0 library 'scikit-survival' not installed.",
            install_hint="pip install scikit-survival==0.24.0 (verify GPL-3.0 license compliance)",
            self_test_fn=_smoke_rsf if (HAS_SKSURV and HAS_PD_NP) else None,
        ),
    ]
    return {
        "engine_version": ENGINE_VERSION,
        "scientific_stack": {
            "numpy_pandas": HAS_PD_NP,
            "numpy_pandas_version": PD_NP_VER,
            "scipy": HAS_SCIPY,
            "scipy_version": SCIPY_VER,
            "lifelines": HAS_LIFELINES,
            "lifelines_version": LIFELINES_VER,
            "xgboost": HAS_XGBOOST,
            "xgboost_version": XGBOOST_VER,
            "scikit_survival": HAS_SKSURV,
            "scikit_survival_version": SKSURV_VER,
        },
        "estimators": estimators,
    }


def _fit_and_predict_verified(
    estimator_id: str,
    X_train: List[List[float]],
    y_t_train: List[float],
    y_e_train: List[int],
    X_eval: List[List[float]],
    horizons: Sequence[int],
    seed: int,
    feature_names: Sequence[str],
    l2_penalty: float = 2.0,
    is_cancelled: Optional[Callable[[], bool]] = None,
    wait_if_paused: Optional[Callable[[], None]] = None,
) -> Tuple[List[float], Dict[int, List[float]], Dict[str, Any]]:
    """Train ONLY the exact requested estimator — NEVER silently substitute another algorithm."""
    if estimator_id == "pure_python_cox_ridge_experimental":
        mdl = RidgeCoxModel(l2_penalty=l2_penalty, lr=0.1, max_iter=150).fit(
            X_train, y_t_train, y_e_train, is_cancelled=is_cancelled, wait_if_paused=wait_if_paused
        )
        risk = mdl.predict_log_risk(X_eval)
        surv = {int(h): mdl.predict_survival_at(X_eval, float(h)) for h in horizons}
        return risk, surv, {
            "estimator_id": estimator_id,
            "implementation": "novartis_ml_engine.RidgeCoxModel",
            "library_version": ENGINE_VERSION,
            "experimental": True,
            "l2_penalty": l2_penalty,
            "coef": {feature_names[j]: round(mdl.beta[j], 6) for j in range(len(mdl.beta))},
        }

    if estimator_id == "lifelines_coxph":
        if not (HAS_LIFELINES and HAS_PD_NP):
            raise RuntimeError("Estimator 'lifelines_coxph' is unavailable: install numpy, pandas, lifelines.")
        df_tr = pd.DataFrame(X_train, columns=list(feature_names))
        df_tr["_T"] = [max(float(t), 1e-6) for t in y_t_train]
        df_tr["_E"] = [int(e) for e in y_e_train]
        df_ev = pd.DataFrame(X_eval, columns=list(feature_names))
        cph = CoxPHFitter(penalizer=max(0.05, l2_penalty * 0.1))
        cph.fit(df_tr, duration_col="_T", event_col="_E")
        risk = cph.predict_log_partial_hazard(df_ev).to_numpy(dtype=float).tolist()
        sf = cph.predict_survival_function(df_ev, times=list(horizons))
        surv = {int(h): [min(max(float(v), 0.0), 1.0) for v in sf.loc[h].to_numpy()] for h in horizons}
        return risk, surv, {
            "estimator_id": estimator_id,
            "implementation": "lifelines.CoxPHFitter",
            "library_version": LIFELINES_VER,
            "experimental": False,
            "coef": {str(k): round(float(v), 6) for k, v in cph.params_.items()},
        }

    if estimator_id == "xgboost_survival_cox":
        if not (HAS_XGBOOST and HAS_PD_NP):
            raise RuntimeError("Estimator 'xgboost_survival_cox' is unavailable: install numpy, pandas, xgboost.")
        y_signed = np.array([t if e == 1 else -t for t, e in zip(y_t_train, y_e_train)], dtype=float)
        dtr = xgb.DMatrix(np.array(X_train, dtype=float), label=y_signed)
        dev = xgb.DMatrix(np.array(X_eval, dtype=float))
        bst = xgb.train(
            {
                "objective": "survival:cox",
                "eval_metric": "cox-nloglik",
                "max_depth": 3,
                "eta": 0.08,
                "subsample": 0.8,
                "colsample_bytree": 0.8,
                "seed": seed,
            },
            dtr,
            num_boost_round=60,
        )
        pred_hr = [max(float(v), 1e-6) for v in bst.predict(dev)]
        tr_hr = [max(float(v), 1e-6) for v in bst.predict(dtr)]
        # Train-only Breslow baseline hazard
        order = sorted(range(len(y_t_train)), key=lambda i: y_t_train[i])
        rem = sum(tr_hr)
        cum_h = 0.0
        ts, hs = [0.0], [0.0]
        i = 0
        while i < len(order):
            tc = y_t_train[order[i]]
            d = 0
            lv = 0.0
            while i < len(order) and y_t_train[order[i]] == tc:
                ii = order[i]
                if y_e_train[ii] == 1:
                    d += 1
                lv += tr_hr[ii]
                i += 1
            if d > 0 and rem > 1e-12:
                cum_h += d / rem
                ts.append(float(tc))
                hs.append(cum_h)
            rem = max(0.0, rem - lv)
        surv = {int(h): [math.exp(-eval_km_step(ts, hs, float(h)) * r) for r in pred_hr] for h in horizons}
        return [math.log(r) for r in pred_hr], surv, {
            "estimator_id": estimator_id,
            "implementation": "xgboost.train(survival:cox)",
            "library_version": XGBOOST_VER,
            "experimental": False,
        }

    if estimator_id == "sksurv_rsf":
        if not (HAS_SKSURV and HAS_PD_NP):
            raise RuntimeError("Estimator 'sksurv_rsf' is unavailable: install scikit-survival (GPL-3.0).")
        y_struct = np.array([(bool(e), max(float(t), 1e-6)) for t, e in zip(y_t_train, y_e_train)], dtype=[("event", bool), ("time", float)])
        rsf = SksurvRSF(n_estimators=100, min_samples_leaf=5, random_state=seed)
        rsf.fit(np.array(X_train, dtype=float), y_struct)
        risk = [float(v) for v in rsf.predict(np.array(X_eval, dtype=float))]
        sfs = rsf.predict_survival_function(np.array(X_eval, dtype=float))
        max_tr_t = max(y_t_train)
        surv = {
            int(h): [min(max(float(fn(min(float(h), max_tr_t))), 0.0), 1.0) for fn in sfs]
            for h in horizons
        }
        return risk, surv, {
            "estimator_id": estimator_id,
            "implementation": "sksurv.ensemble.RandomSurvivalForest",
            "library_version": SKSURV_VER,
            "experimental": False,
            "n_estimators": 100,
        }

    raise ValueError(f"Unknown estimator_id '{estimator_id}'. Valid IDs: {list(ESTIMATOR_IDS)}")


# ---------------------------------------------------------------------------
# Diagnostics, Calibration, Subgroups & Curves
# ---------------------------------------------------------------------------

def check_proportional_hazards_matrix(
    feature_names: Sequence[str],
    X: Sequence[Sequence[float]],
    durations: Sequence[float],
    events: Sequence[int],
    max_cols: int = 12,
) -> Dict[str, Any]:
    """Run formal Schoenfeld PH test ONLY when lifelines is available; NEVER fake 'PH passed'."""
    ev_idx = [i for i, e in enumerate(events) if int(e) == 1]
    if not feature_names or len(ev_idx) < 10:
        return {
            "formal_test_performed": False,
            "method": "not_performed",
            "status": "not_performed_insufficient_events",
            "violations": [],
            "note": "Fewer than 10 events; proportional-hazards testing skipped.",
        }

    cols_to_check = min(max_cols, len(feature_names))
    if HAS_LIFELINES and HAS_PD_NP:
        try:
            df_ph = pd.DataFrame([[X[i][j] for j in range(cols_to_check)] for i in range(len(X))], columns=list(feature_names[:cols_to_check]))
            df_ph["_T"] = [max(float(t), 1e-6) for t in durations]
            df_ph["_E"] = [int(e) for e in events]
            cph = CoxPHFitter(penalizer=0.1)
            cph.fit(df_ph, duration_col="_T", event_col="_E")
            ph_res = proportional_hazard_test(cph, df_ph, time_transform="rank")
            violations = [
                {"feature": str(idx), "p_value": round(float(row["p"]), 4)}
                for idx, row in ph_res.summary.iterrows()
                if float(row["p"]) < 0.05
            ]
            return {
                "formal_test_performed": True,
                "method": "lifelines_schoenfeld_rank",
                "status": "ph_violated" if violations else "ph_not_rejected",
                "violations": violations,
                "note": "Formal Schoenfeld residuals rank test executed via lifelines.",
            }
        except Exception as exc:
            return {
                "formal_test_performed": False,
                "method": "not_performed",
                "status": "not_performed_error",
                "violations": [],
                "note": f"Formal Schoenfeld test failed: {exc}",
            }

    return {
        "formal_test_performed": False,
        "method": "not_performed_lifelines_unavailable",
        "status": "not_performed",
        "violations": [],
        "note": "Formal Schoenfeld PH test requires lifelines; PH assumption NOT tested in this environment.",
    }


def compute_calibration_bins(
    eval_times: Sequence[float],
    eval_events: Sequence[int],
    pred_surv_at_h: Sequence[float],
    horizon: float,
    landmark_day: float = 0.0,
) -> Tuple[List[Dict[str, Any]], str]:
    n = len(eval_times)
    if n < 9:
        return [], "Insufficient n (<9)"
    order = sorted(range(n), key=lambda i: pred_surv_at_h[i])
    tertiles = [
        ("low_surv", order[: n // 3]),
        ("mid_surv", order[n // 3 : (2 * n) // 3]),
        ("high_surv", order[(2 * n) // 3 :]),
    ]
    bins: List[Dict[str, Any]] = []
    gaps: List[float] = []
    for label, idxs in tertiles:
        xs, ys = fit_km_curve([eval_times[i] for i in idxs], [eval_events[i] for i in idxs], 1)
        obs = eval_km_step(xs, ys, horizon)
        pred = sum(pred_surv_at_h[i] for i in idxs) / len(idxs)
        gap = abs(obs - pred)
        gaps.append(gap)
        bins.append({
            "bin": label,
            "landmark_day": landmark_day,
            "horizon_days": int(horizon),
            "n_rows": len(idxs),
            "n_events": sum(eval_events[i] for i in idxs),
            "mean_predicted": round(pred, 4),
            "observed_km": round(obs, 4),
            "abs_error": round(gap, 4),
        })
    max_gap = max(gaps)
    if max_gap < 0.08:
        status = f"Well calibrated (max |err|={max_gap:.3f})"
    elif max_gap < 0.16:
        status = f"Moderate drift (max |err|={max_gap:.3f})"
    else:
        status = f"Miscalibrated (max |err|={max_gap:.3f})"
    return bins, status


def evaluate_subgroups_records(
    records_eval: Sequence[Dict[str, str]],
    columns: Sequence[str],
    eval_groups: Sequence[str],
    eval_times: Sequence[float],
    eval_events: Sequence[int],
    risk_scores: Sequence[float],
    landmark_day: float = 0.0,
    min_patients: int = 6,
    min_events: int = 3,
) -> List[Dict[str, Any]]:
    results: List[Dict[str, Any]] = []
    upper_map = {c.strip().upper(): c for c in columns}
    for key in ("ARM", "TRT01A", "SEX", "RACE"):
        col = upper_map.get(key)
        if not col:
            continue
        strata: Dict[str, List[int]] = defaultdict(list)
        for i, r in enumerate(records_eval):
            strata[r.get(col, "").strip() or "MISSING"].append(i)
        for stratum, idxs in sorted(strata.items()):
            uniq_p = len({eval_groups[i] for i in idxs})
            ev_n = sum(eval_events[i] for i in idxs)
            if uniq_p >= min_patients and ev_n >= min_events:
                c_val = harrell_c_index_fast([eval_times[i] for i in idxs], [risk_scores[i] for i in idxs], [eval_events[i] for i in idxs])
                if c_val is not None:
                    results.append({
                        "group": col,
                        "stratum": stratum,
                        "landmark_day": landmark_day,
                        "n_rows": len(idxs),
                        "n_unique_patients": uniq_p,
                        "n_events": ev_n,
                        "c_index": round(c_val, 4),
                    })
    age_col = upper_map.get("AGE")
    if age_col:
        buckets: Dict[str, List[int]] = {"<65": [], ">=65": []}
        for i, r in enumerate(records_eval):
            v = _parse_float(r.get(age_col))
            if v is not None:
                buckets["<65" if v < 65.0 else ">=65"].append(i)
        for label, idxs in buckets.items():
            uniq_p = len({eval_groups[i] for i in idxs})
            ev_n = sum(eval_events[i] for i in idxs)
            if uniq_p >= min_patients and ev_n >= min_events:
                c_val = harrell_c_index_fast([eval_times[i] for i in idxs], [risk_scores[i] for i in idxs], [eval_events[i] for i in idxs])
                if c_val is not None:
                    results.append({
                        "group": "AGE_GROUP",
                        "stratum": label,
                        "landmark_day": landmark_day,
                        "n_rows": len(idxs),
                        "n_unique_patients": uniq_p,
                        "n_events": ev_n,
                        "c_index": round(c_val, 4),
                    })
    return results


def build_tertile_km_curves(
    eval_times: Sequence[float],
    eval_events: Sequence[int],
    risk_scores: Sequence[float],
    max_points: int = 32,
) -> Dict[str, List[List[float]]]:
    n = len(eval_times)
    if n < 9:
        return {}
    order = sorted(range(n), key=lambda i: risk_scores[i])
    groups = {"low": order[: n // 3], "mid": order[n // 3 : (2 * n) // 3], "high": order[(2 * n) // 3 :]}
    max_t = max(max(eval_times), 1.0)
    curves: Dict[str, List[List[float]]] = {}
    for label, idxs in groups.items():
        xs, ys = fit_km_curve([eval_times[i] for i in idxs], [eval_events[i] for i in idxs], 1)
        pts = [[round(x / max_t, 4), round(y, 4)] for x, y in zip(xs, ys)]
        if pts[-1][0] < 1.0:
            pts.append([1.0, pts[-1][1]])
        if len(pts) > max_points:
            step = max(1, len(pts) // max_points)
            pts = pts[::step] + [pts[-1]]
        curves[label] = pts
    return curves


# ---------------------------------------------------------------------------
# Dataset Drift Detection & Cohort Compatibility Verification
# ---------------------------------------------------------------------------

def _psi_numeric(ref: Sequence[float], cur: Sequence[float], bins: int = 5) -> Optional[float]:
    if len(ref) < 10 or len(cur) < 10:
        return None
    s_ref = sorted(ref)
    edges = [s_ref[int(len(s_ref) * q / bins)] for q in range(1, bins)]
    edges = sorted(set(edges))
    if not edges:
        return 0.0

    def _hist(vals: Sequence[float]) -> List[float]:
        counts = [0] * (len(edges) + 1)
        for v in vals:
            counts[bisect.bisect_right(edges, v)] += 1
        total = max(1, len(vals))
        return [max(c / total, 1e-4) for c in counts]

    p = _hist(ref)
    q = _hist(cur)
    return round(sum((qi - pi) * math.log(qi / pi) for pi, qi in zip(p, q)), 4)


def _ks_stat(ref: Sequence[float], cur: Sequence[float]) -> Optional[float]:
    if len(ref) < 5 or len(cur) < 5:
        return None
    sr, sc = sorted(ref), sorted(cur)
    nr, nc = len(sr), len(sc)
    i = j = 0
    best = 0.0
    while i < nr or j < nc:
        if i < nr and (j >= nc or sr[i] < sc[j]):
            val = sr[i]
        elif j < nc and (i >= nr or sc[j] < sr[i]):
            val = sc[j]
        else:
            val = sr[i]
        while i < nr and sr[i] == val:
            i += 1
        while j < nc and sc[j] == val:
            j += 1
        best = max(best, abs((i / nr) - (j / nc)))
    return round(best, 4)


def compute_dataset_drift(
    ref_path: str | Path,
    cur_path: str | Path,
    max_features: int = 20,
) -> Dict[str, Any]:
    """Compare feature distributions between an explicitly chosen reference and new dataset version."""
    ref_cols, ref_rows = load_tabular_records(ref_path)
    cur_cols, cur_rows = load_tabular_records(cur_path)
    ref_kept, _ = partition_columns_for_modeling(ref_cols)
    cur_set = set(cur_cols)
    shared = [c for c in ref_kept if c in cur_set][:max_features]

    features_report: List[Dict[str, Any]] = []
    for col in shared:
        r_raw = [r.get(col, "").strip() for r in ref_rows]
        c_raw = [r.get(col, "").strip() for r in cur_rows]
        r_miss = sum(1 for v in r_raw if v.lower() in MISSING_TOKENS) / len(r_raw)
        c_miss = sum(1 for v in c_raw if v.lower() in MISSING_TOKENS) / len(c_raw)
        r_nums = [v for v in (_parse_float(x) for x in r_raw) if v is not None]
        c_nums = [v for v in (_parse_float(x) for x in c_raw) if v is not None]

        if len(r_nums) >= 5 and len(c_nums) >= 5:
            psi = _psi_numeric(r_nums, c_nums)
            ks = _ks_stat(r_nums, c_nums)
            level = "insufficient_n" if psi is None else ("high" if psi >= 0.25 else ("moderate" if psi >= 0.1 else "low"))
            features_report.append({
                "feature": col,
                "type": "numeric",
                "psi": psi,
                "ks_stat": ks,
                "ref_missing_rate": round(r_miss, 4),
                "cur_missing_rate": round(c_miss, 4),
                "missing_delta": round(c_miss - r_miss, 4),
                "shift_level": level,
            })
        else:
            features_report.append({
                "feature": col,
                "type": "categorical_or_sparse",
                "psi": None,
                "ks_stat": None,
                "ref_missing_rate": round(r_miss, 4),
                "cur_missing_rate": round(c_miss, 4),
                "missing_delta": round(c_miss - r_miss, 4),
                "shift_level": "missingness_only",
            })

    return {
        "reference_rows": len(ref_rows),
        "current_rows": len(cur_rows),
        "compared_features_count": len(features_report),
        "features": features_report,
        "caveat": (
            "Distribution drift signals covariate shift only; it does NOT prove model performance "
            "degradation, causality, or clinical harm. Performance monitoring requires outcome labels."
        ),
    }


def check_cohort_compatibility(rep_a: Dict[str, Any], rep_b: Dict[str, Any]) -> Dict[str, Any]:
    """Verify two runs evaluated identical cohorts before allowing performance deltas."""
    checks = {
        "dataset_sha256": rep_a.get("dataset_sha256") == rep_b.get("dataset_sha256"),
        "split_fingerprint": rep_a.get("split_fingerprint") == rep_b.get("split_fingerprint"),
        "time_origin_mode": rep_a.get("time_origin_mode") == rep_b.get("time_origin_mode"),
        "landmark_strategy": rep_a.get("landmark_strategy") == rep_b.get("landmark_strategy"),
        "horizons_days": rep_a.get("horizons_days") == rep_b.get("horizons_days"),
        "primary_metric_name": rep_a.get("primary_metric_name") == rep_b.get("primary_metric_name"),
    }
    mismatches = [k for k, ok in checks.items() if not ok]
    return {
        "compatible": len(mismatches) == 0,
        "checks": checks,
        "mismatches": mismatches,
        "message": (
            "Evaluation cohorts & protocols match identically; metric deltas are valid."
            if not mismatches
            else f"Incompatible evaluation protocol ({', '.join(mismatches)}); descriptive view only — deltas suppressed."
        ),
    }


# ---------------------------------------------------------------------------
# End-to-End Real Landmark-Specific Training Orchestrator
# ---------------------------------------------------------------------------

def run_training_pipeline(
    csv_path: str | Path,
    run_id: str,
    attestation: Dict[str, Any],
    estimator_ids: Sequence[str],
    cv_folds: int = 5,
    horizons: Optional[Sequence[int]] = None,
    seed: int = 42,
    primary_metric_name: str = "ipcw_c",
    on_progress: Optional[Callable[[float, str, bool], None]] = None,
    is_cancelled: Optional[Callable[[], bool]] = None,
    wait_if_paused: Optional[Callable[[], None]] = None,
) -> Tuple[Dict[str, Any], Dict[str, Any]]:
    """Execute strict landmark-specific survival training with untouched holdout & honest provenance."""
    t0 = time.monotonic()

    def checkpoint(pct: float, msg: str, interruptible: bool = True) -> None:
        if wait_if_paused:
            wait_if_paused()
        if is_cancelled and is_cancelled():
            raise TrainingCancelledError("Training cancelled by researcher.")
        if on_progress:
            on_progress(pct, msg, interruptible)

    checkpoint(0.04, "Fingerprinting dataset and validating time-origin attestation…")
    dataset_sha = sha256_file(csv_path)
    columns, raw_records = load_tabular_records(csv_path)
    att_check = validate_time_origin_attestation(attestation, dataset_sha, columns, raw_records)
    origin_mode = att_check["origin_mode"]
    cmap = attestation["column_mapping"]
    pat_col = cmap["patient_id_col"]
    ev_col = cmap["event_col"]
    dy_col = cmap["day_col"]
    lm_col = cmap.get("landmark_col")
    site_col = cmap.get("site_col")
    event_codes = set(str(x) for x in attestation.get("event_codes") or ["1", "1.0"])
    censor_codes = set(str(x) for x in attestation.get("censor_codes") or ["0", "0.0"])
    allowed_unknown = set(attestation.get("allowed_unknown_features") or [])

    # Re-verify requested estimators server-side (never trust client capability state)
    cap_manifest = probe_capabilities(run_smoke_tests=True)
    cap_map = {e["estimator_id"]: e for e in cap_manifest["estimators"]}
    requested = list(estimator_ids)
    if not requested:
        raise ValueError("Select at least one verified survival estimator.")
    for eid in requested:
        if eid not in cap_map:
            raise ValueError(f"Unknown estimator '{eid}'.")
        if not cap_map[eid]["available"]:
            raise ValueError(
                f"Estimator '{eid}' is unavailable: {cap_map[eid]['disabled_reason']} "
                f"({cap_map[eid]['install_hint']})"
            )

    checkpoint(0.10, "Running feature-time provenance & temporal leakage audit…")
    prov = build_feature_provenance_audit(
        columns=columns,
        records=raw_records,
        event_col=ev_col,
        day_col=dy_col,
        patient_col=pat_col,
        split_col=find_column(columns, SPLIT_CANDIDATES),
        landmark_col=lm_col,
        allowed_unknown_features=allowed_unknown,
    )
    if prov["blocking_leaks"]:
        raise ValueError("Blocking post-landmark temporal leakage detected: " + "; ".join(prov["blocking_leaks"][:3]))
    kept_features = prov["kept_features"]
    if not kept_features:
        raise ValueError("No eligible predictors remained after provenance & leakage filtering.")

    # Establish untouched patient-grouped final holdout across ALL patients BEFORE any preprocessing/tuning
    checkpoint(0.15, "Freezing untouched patient-grouped final holdout partition…")
    all_tr_idx, all_te_idx, split_strategy, split_warning, split_sig = resolve_patient_grouped_holdout_records(
        columns, raw_records, test_fraction=0.2, seed=seed, event_col=ev_col, site_col=site_col
    )
    train_patients = {raw_records[i][pat_col].strip() for i in all_tr_idx}
    test_patients = {raw_records[i][pat_col].strip() for i in all_te_idx}
    overlap = len(train_patients.intersection(test_patients))
    assert overlap == 0, "FATAL: patient overlap detected across holdout split!"

    distinct_lms = sorted(att_check["evidence"].get("distinct_landmarks") or [0.0])
    if not distinct_lms:
        distinct_lms = [0.0]
    requested_h = sorted({int(h) for h in (horizons or [90, 180, 365]) if int(h) > 0})

    # Construct eligible risk sets per landmark & keep only viable landmarks
    landmark_cohorts: List[Dict[str, Any]] = []
    skipped_landmarks: List[Dict[str, Any]] = []
    for lm_day in distinct_lms:
        cohort = construct_landmark_cohort(
            records=raw_records,
            patient_col=pat_col,
            event_col=ev_col,
            day_col=dy_col,
            landmark_col=lm_col,
            landmark_day=lm_day,
            origin_mode=origin_mode,
            event_codes=event_codes,
            censor_codes=censor_codes,
        )
        tr_mask = [i for i, g in enumerate(cohort["groups"]) if g in train_patients]
        te_mask = [i for i, g in enumerate(cohort["groups"]) if g in test_patients]
        tr_ev = sum(cohort["events"][i] for i in tr_mask)
        te_ev = sum(cohort["events"][i] for i in te_mask)
        if len(tr_mask) < 8 or len(te_mask) < 3 or tr_ev < 3:
            skipped_landmarks.append({
                "landmark_day": lm_day,
                "reason": f"Insufficient risk set (train_n={len(tr_mask)}, train_ev={tr_ev}, test_n={len(te_mask)}, test_ev={te_ev}).",
            })
            continue
        cohort["tr_idx"] = tr_mask
        cohort["te_idx"] = te_mask
        landmark_cohorts.append(cohort)

    if not landmark_cohorts:
        raise ValueError("No eligible landmark cohort had enough patients/events for training and holdout evaluation.")

    # Track per-estimator results across landmarks
    est_landmark_scores: Dict[str, List[Dict[str, Any]]] = {eid: [] for eid in requested}
    est_cv_scores: Dict[str, List[float]] = {eid: [] for eid in requested}
    est_meta: Dict[str, Dict[str, Any]] = {}
    landmark_evals_out: List[Dict[str, Any]] = []
    calibration_bins_all: List[Dict[str, Any]] = []
    attribution_all: List[Dict[str, Any]] = []
    subgroup_all: List[Dict[str, Any]] = []
    model_artifacts: Dict[str, Any] = {}
    best_curves: Dict[str, List[List[float]]] = {}
    best_ph: Dict[str, Any] = {"formal_test_performed": False, "method": "not_performed", "status": "not_performed", "violations": [], "note": "PH testing not performed."}
    holdout_eval_count = 0

    total_work = len(landmark_cohorts) * len(requested)
    work_done = 0

    for lm_cohort in landmark_cohorts:
        lm_day = lm_cohort["landmark_day"]
        recs = lm_cohort["records"]
        rem_t = lm_cohort["remaining_times"]
        evs = lm_cohort["events"]
        grps = lm_cohort["groups"]
        tr_idx = lm_cohort["tr_idx"]
        te_idx = lm_cohort["te_idx"]

        pool_recs = [recs[i] for i in tr_idx]
        pool_t = [rem_t[i] for i in tr_idx]
        pool_e = [evs[i] for i in tr_idx]
        pool_g = [grps[i] for i in tr_idx]
        test_recs = [recs[i] for i in te_idx]
        test_t = [rem_t[i] for i in te_idx]
        test_e = [evs[i] for i in te_idx]
        test_g = [grps[i] for i in te_idx]

        max_pool_t = max(pool_t)
        valid_h = [h for h in requested_h if h < max_pool_t * 0.95]
        if not valid_h:
            valid_h = sorted({max(1, int(max_pool_t * q)) for q in (0.25, 0.5, 0.75)})
        eval_h = valid_h[len(valid_h) // 2]

        # Null KM baseline strictly from this landmark's training partition
        km_t, km_s = fit_km_curve(pool_t, pool_e, 1)
        km_briers = [
            ipcw_brier_score(pool_t, pool_e, test_t, test_e, [eval_km_step(km_t, km_s, float(h))] * len(te_idx), float(h))
            for h in valid_h
        ]
        km_ibs = integrated_brier_score(valid_h, km_briers)

        folds = build_patient_grouped_cv_folds(pool_g, events=pool_e, n_folds=cv_folds, seed=seed)
        lm_models_out: List[Dict[str, Any]] = []
        holdout_eval_count = 1  # single frozen holdout evaluation pass

        for eid in requested:
            work_done += 1
            meta = cap_map[eid]
            is_int = bool(meta["interruptible"])
            pct = 0.20 + 0.68 * (work_done / max(1, total_work))
            checkpoint(pct, f"[Landmark {lm_day:g}d | {meta['display_name']}] Patient-grouped CV + frozen holdout…", interruptible=is_int)

            # Inner patient-grouped CV for model selection & optional L2 regularization choice
            best_l2 = 2.0
            if eid == "pure_python_cox_ridge_experimental" and len(pool_t) >= 20:
                best_l2_c = -1.0
                for cand_l2 in (0.5, 2.0, 6.0):
                    cs: List[float] = []
                    for f_idx, (ftr, fva) in enumerate(folds):
                        f_ev = sum(pool_e[i] for i in fva)
                        if f_ev < 1:
                            continue
                        prep_f = FoldPreprocessor().fit([pool_recs[i] for i in ftr], kept_features)
                        if not prep_f.feature_names:
                            continue
                        va_r, _va_s, _ = _fit_and_predict_verified(
                            eid, prep_f.transform([pool_recs[i] for i in ftr]),
                            [pool_t[i] for i in ftr], [pool_e[i] for i in ftr],
                            prep_f.transform([pool_recs[i] for i in fva]),
                            valid_h, seed + f_idx, prep_f.feature_names,
                            l2_penalty=cand_l2, is_cancelled=is_cancelled, wait_if_paused=wait_if_paused,
                        )
                        c_f = harrell_c_index_fast([pool_t[i] for i in fva], va_r, [pool_e[i] for i in fva])
                        if c_f is not None:
                            cs.append(c_f)
                    if cs and (sum(cs) / len(cs)) > best_l2_c:
                        best_l2_c = sum(cs) / len(cs)
                        best_l2 = cand_l2

            cv_fold_details: List[Dict[str, Any]] = []
            cv_valid: List[float] = []
            for f_idx, (ftr, fva) in enumerate(folds):
                f_ev = sum(pool_e[i] for i in fva)
                if f_ev < 1:
                    cv_fold_details.append({"fold": f_idx + 1, "c_index": None, "reason": "zero_events_in_val_fold"})
                    continue
                prep_f = FoldPreprocessor().fit([pool_recs[i] for i in ftr], kept_features)
                if not prep_f.feature_names:
                    cv_fold_details.append({"fold": f_idx + 1, "c_index": None, "reason": "no_variance_features"})
                    continue
                va_r, _va_s, _ = _fit_and_predict_verified(
                    eid, prep_f.transform([pool_recs[i] for i in ftr]),
                    [pool_t[i] for i in ftr], [pool_e[i] for i in ftr],
                    prep_f.transform([pool_recs[i] for i in fva]),
                    valid_h, seed + f_idx, prep_f.feature_names,
                    l2_penalty=best_l2, is_cancelled=is_cancelled, wait_if_paused=wait_if_paused,
                )
                c_f = harrell_c_index_fast([pool_t[i] for i in fva], va_r, [pool_e[i] for i in fva])
                if c_f is not None:
                    cv_valid.append(c_f)
                    cv_fold_details.append({"fold": f_idx + 1, "c_index": round(c_f, 4), "events": f_ev})
                else:
                    cv_fold_details.append({"fold": f_idx + 1, "c_index": None, "reason": "no_comparable_pairs"})

            if cv_valid:
                est_cv_scores[eid].extend(cv_valid)

            # Fit final frozen landmark estimator strictly on training pool & evaluate ONCE on holdout
            full_prep = FoldPreprocessor().fit(pool_recs, kept_features)
            if not full_prep.feature_names:
                raise ValueError(f"No informative predictors remained at landmark {lm_day:g}d.")
            X_pool = full_prep.transform(pool_recs)
            X_test = full_prep.transform(test_recs)
            te_risk, te_surv, params = _fit_and_predict_verified(
                eid, X_pool, pool_t, pool_e, X_test, valid_h, seed, full_prep.feature_names,
                l2_penalty=best_l2, is_cancelled=is_cancelled, wait_if_paused=wait_if_paused,
            )
            est_meta[eid] = params

            hc = harrell_c_index_fast(test_t, te_risk, test_e)
            uc = uno_ipcw_c_index(pool_t, pool_e, test_t, test_e, te_risk)
            auc_h = ipcw_time_dependent_auc(pool_t, pool_e, test_t, test_e, [1.0 - s for s in te_surv[eval_h]], float(eval_h))
            briers = [ipcw_brier_score(pool_t, pool_e, test_t, test_e, te_surv[h], float(h)) for h in valid_h]
            brier_h = briers[valid_h.index(eval_h)]
            ibs = integrated_brier_score(valid_h, briers)
            skill = round(1.0 - (ibs / km_ibs), 4) if (ibs is not None and km_ibs is not None and km_ibs > 1e-9) else None
            ci_info = patient_cluster_bootstrap_c_ci(test_g, test_t, te_risk, test_e, n_boot=100, seed=seed)
            cbins, cal_status = compute_calibration_bins(test_t, test_e, te_surv[eval_h], float(eval_h), landmark_day=lm_day)

            undef_reason = "ok"
            if hc is None:
                undef_reason = "insufficient_comparable_pairs_or_events"

            lm_entry = {
                "estimator_id": eid,
                "model_name": meta["display_name"],
                "implementation": params["implementation"],
                "library_version": params["library_version"],
                "experimental": bool(meta["experimental"]),
                "landmark_day": lm_day,
                "prediction_unit": "patient_landmark_episode",
                "censoring_method": "train_only_kaplan_meier_ipcw",
                "cv_harrell_c_mean": round(sum(cv_valid) / len(cv_valid), 4) if cv_valid else None,
                "cv_fold_details": cv_fold_details,
                "harrell_c": round(hc, 4) if hc is not None else None,
                "ipcw_c": round(uc, 4) if uc is not None else None,
                "ci_95_low": ci_info["low"],
                "ci_95_high": ci_info["high"],
                "ci_valid_resamples": ci_info["valid_resamples"],
                "ci_total_resamples": ci_info["total_resamples"],
                "eval_horizon_days": eval_h,
                "td_auc": round(auc_h, 4) if auc_h is not None else None,
                "ipcw_brier": round(brier_h, 4) if brier_h is not None else None,
                "ibs": round(ibs, 4) if ibs is not None else None,
                "km_baseline_ibs": round(km_ibs, 4) if km_ibs is not None else None,
                "brier_skill_vs_km": skill,
                "calibration_status": cal_status,
                "tuned_l2_penalty": best_l2 if eid == "pure_python_cox_ridge_experimental" else None,
                "undefined_reason": undef_reason,
            }
            lm_models_out.append(lm_entry)
            est_landmark_scores[eid].append(lm_entry)

            # Record non-causal standardized coefficient attribution when available
            coefs = params.get("coef") or {}
            if coefs:
                top = sorted(coefs.items(), key=lambda x: abs(x[1]), reverse=True)[:10]
                for fname, fval in top:
                    attribution_all.append({
                        "model_name": meta["display_name"],
                        "landmark_day": lm_day,
                        "feature": fname,
                        "method": "standardized_log_hr_coef",
                        "value": round(float(fval), 4),
                        "causal": False,
                    })

            # Save calibration, curves, PH, subgroups for first viable landmark / best model
            if not calibration_bins_all and cbins:
                calibration_bins_all = cbins
            if not best_curves:
                best_curves = build_tertile_km_curves(test_t, test_e, te_risk)
                best_ph = check_proportional_hazards_matrix(full_prep.feature_names, X_pool, pool_t, pool_e)
                subgroup_all.extend(evaluate_subgroups_records(test_recs, columns, test_g, test_t, test_e, te_risk, landmark_day=lm_day))

            model_artifacts[f"{eid}@lm{lm_day:g}"] = {
                "estimator_id": eid,
                "landmark_day": lm_day,
                "feature_names": full_prep.feature_names,
                "numeric_medians": full_prep.medians,
                "numeric_means": full_prep.means,
                "numeric_stds": full_prep.stds,
                "params": params,
            }

        landmark_evals_out.append({
            "landmark_day": lm_day,
            "time_origin": origin_mode,
            "eligible_episodes": lm_cohort["eligible_episodes"],
            "eligible_unique_patients": lm_cohort["eligible_unique_patients"],
            "excluded_pre_landmark_events": lm_cohort["excluded_pre_landmark_events"],
            "excluded_pre_landmark_censored": lm_cohort["excluded_pre_landmark_censored"],
            "excluded_invalid_rows": lm_cohort["excluded_invalid_rows"],
            "train_episodes": len(tr_idx),
            "test_episodes": len(te_idx),
            "test_unique_patients": len(set(test_g)),
            "test_events": sum(test_e),
            "horizons_days": valid_h,
            "eval_horizon_days": eval_h,
            "models": lm_models_out,
        })

    # Prespecified descriptive summary across eligible landmarks (ALWAYS accompanied by landmark_evaluations!)
    def _mean_opt(vals: Sequence[Optional[float]]) -> Optional[float]:
        clean = [v for v in vals if v is not None and math.isfinite(v)]
        return round(sum(clean) / len(clean), 4) if clean else None

    model_summaries: List[Dict[str, Any]] = []
    best_model_name = ""
    best_cv = -1.0
    best_primary: Optional[float] = None
    total_episodes = sum(c["eligible_episodes"] for c in landmark_cohorts)
    total_events = sum(c["events_count"] for c in landmark_cohorts)
    total_censored = sum(c["censored_count"] for c in landmark_cohorts)

    for eid in requested:
        rows = est_landmark_scores[eid]
        meta = cap_map[eid]
        pm = est_meta.get(eid, {})
        cv_m = _mean_opt(est_cv_scores[eid])
        prim = _mean_opt([r.get(primary_metric_name) for r in rows])
        if cv_m is not None and cv_m > best_cv:
            best_cv = cv_m
            best_model_name = meta["display_name"]
            best_primary = prim
        elif not best_model_name:
            best_model_name = meta["display_name"]
            best_primary = prim
        model_summaries.append({
            "estimator_id": eid,
            "model_name": meta["display_name"],
            "implementation": pm.get("implementation", meta["implementation"]),
            "library_version": pm.get("library_version", meta["version"]),
            "experimental": bool(meta["experimental"]),
            "cv_harrell_c_mean": cv_m,
            "harrell_c": _mean_opt([r.get("harrell_c") for r in rows]),
            "ipcw_c": _mean_opt([r.get("ipcw_c") for r in rows]),
            "primary_metric_name": primary_metric_name,
            "primary_metric_value": prim,
            "ci_95_low": rows[0]["ci_95_low"] if rows else None,
            "ci_95_high": rows[0]["ci_95_high"] if rows else None,
            "ci_method": "patient_cluster_bootstrap (first viable landmark; see landmark_evaluations for all)",
            "eval_horizon_days": rows[0]["eval_horizon_days"] if rows else (requested_h[0] if requested_h else 180),
            "td_auc": _mean_opt([r.get("td_auc") for r in rows]),
            "ipcw_brier": _mean_opt([r.get("ipcw_brier") for r in rows]),
            "ibs": _mean_opt([r.get("ibs") for r in rows]),
            "km_baseline_ibs": _mean_opt([r.get("km_baseline_ibs") for r in rows]),
            "brier_skill_vs_km": _mean_opt([r.get("brier_skill_vs_km") for r in rows]),
            "calibration_status": rows[0]["calibration_status"] if rows else "n/a",
            "n_episodes": total_episodes,
            "n_unique_patients": len(train_patients | test_patients),
            "n_events": total_events,
            "status_note": f"Mean across {len(rows)} eligible landmark(s); inspect landmark_evaluations for per-landmark values.",
        })

    checkpoint(0.95, "Persisting immutable manifest, provenance & diagnostics…")
    duration = round(time.monotonic() - t0, 3)
    all_warnings = []
    if split_warning:
        all_warnings.append(split_warning)
    for sk in skipped_landmarks:
        all_warnings.append(f"Skipped landmark {sk['landmark_day']:g}d: {sk['reason']}")
    if not best_ph["formal_test_performed"]:
        all_warnings.append("Formal Schoenfeld PH test was NOT performed (install lifelines).")
    if any(m["experimental"] for m in model_summaries):
        all_warnings.append("Includes experimental pure-Python CoxPH baseline; validate with lifelines/xgboost/sksurv in full scientific environment.")

    report = {
        "run_id": run_id,
        "engine_version": ENGINE_VERSION,
        "dataset_name": Path(csv_path).name,
        "dataset_sha256": dataset_sha,
        "event_col": ev_col,
        "day_col": dy_col,
        "time_units": attestation.get("units", "days"),
        "time_origin_mode": origin_mode,
        "confirmed_by": attestation.get("confirmed_by", "researcher"),
        "confirmed_rationale": attestation.get("rationale", ""),
        "attestation_fingerprint": attestation.get("attestation_fingerprint", ""),
        "prediction_unit": "patient_landmark_episode",
        "landmark_strategy": "landmark_specific",
        "primary_metric_name": primary_metric_name,
        "primary_metric_value": best_primary,
        "split_strategy": split_strategy,
        "split_fingerprint": split_sig,
        "split_warning": split_warning,
        "patient_overlap_verified": overlap,
        "holdout_eval_count": holdout_eval_count,
        "unique_patients": len(train_patients | test_patients),
        "train_patients": len(train_patients),
        "test_patients": len(test_patients),
        "total_rows": total_episodes,
        "landmark_count": len(landmark_cohorts),
        "skipped_landmarks": skipped_landmarks,
        "progression_events": total_events,
        "censored_rows": total_censored,
        "horizons_days": requested_h,
        "eval_horizon_days": landmark_evals_out[0]["eval_horizon_days"],
        "cv_folds": cv_folds,
        "random_seed": seed,
        "best_model": best_model_name,
        "ph_formal_test_performed": best_ph["formal_test_performed"],
        "ph_method": best_ph["method"],
        "ph_status": best_ph["status"],
        "ph_violations": best_ph["violations"],
        "ph_note": best_ph["note"],
        "kept_features": kept_features,
        "excluded_feature_count": len(prov["excluded_features"]),
        "excluded_features": prov["excluded_features"],
        "feature_provenance": prov["entries"],
        "model_metrics": model_summaries,
        "landmark_evaluations": landmark_evals_out,
        "calibration_bins": calibration_bins_all,
        "feature_attribution": attribution_all,
        "attribution_caveat": "Model attribution reflects statistical association only, NOT causal effects.",
        "subgroup_metrics": subgroup_all,
        "survival_curves": best_curves,
        "duration_seconds": duration,
        "validation_status": "research_internal_only",
        "warnings": all_warnings,
        "is_synthetic_preview": False,
        "generated_by_real_pipeline": True,
    }
    artifact = {
        "run_id": run_id,
        "engine_version": ENGINE_VERSION,
        "dataset_sha256": dataset_sha,
        "attestation_fingerprint": attestation.get("attestation_fingerprint", ""),
        "split_fingerprint": split_sig,
        "seed": seed,
        "time_origin_mode": origin_mode,
        "best_model": best_model_name,
        "models": model_artifacts,
    }
    checkpoint(1.0, f"Succeeded in {duration}s (best={best_model_name}, overlap=0).")
    return report, artifact
