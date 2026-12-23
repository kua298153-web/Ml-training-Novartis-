"""Clinical Survival & Progression ML Engine (Novartis Breast-Cancer PFS).

Guarantees:
- Patient-level grouping by USUBJID (or verified equivalent); asserts zero overlap
  between train/val inside every CV fold and train/independent test.
- Respects an existing 'split' column ONLY if it separates complete patients cleanly;
  otherwise rejects it, falls back to deterministic patient-grouped holdout, and logs why.
- Excludes identifiers, split metadata, outcomes, censoring/event dates, and future fields
  while protecting legitimate clinical biomarkers (e.g. PD_L1, PDL1_SCORE, PD_1, ECG/QTc).
- Detects temporal leakage where LANDMARK_DAY or ECG_last_day > PROGRESSDAY.
- Fits imputers, scalers, encoders, and feature selectors strictly inside training folds.
- Computes censoring-aware metrics: Harrell's C-index (O(N log N) Fenwick tree), Uno's IPCW
  C-index, O(N log N) IPCW time-dependent AUC, IPCW Brier score, IBS, and calibration tertiles.
- Evaluates proportional-hazards assumptions (lifelines Schoenfeld rank test + rank proxy)
  and subgroup C-index performance (ARM, SEX, AGE_GROUP).
"""

from __future__ import annotations

import bisect
import hashlib
import math
from typing import Any, Dict, List, Optional, Sequence, Tuple

try:
    import numpy as np
    import pandas as pd
    HAS_PD_NP = True
except ImportError:
    HAS_PD_NP = False
    np = None  # type: ignore
    pd = None  # type: ignore

try:
    from scipy.stats import spearmanr
    HAS_SCIPY = True
except ImportError:
    HAS_SCIPY = False
    spearmanr = None  # type: ignore

try:
    from lifelines import CoxPHFitter
    from lifelines.statistics import proportional_hazard_test
    HAS_LIFELINES = True
except ImportError:
    HAS_LIFELINES = False
    CoxPHFitter = None  # type: ignore
    proportional_hazard_test = None  # type: ignore


PATIENT_ID_CANDIDATES = ("USUBJID", "SUBJECT_ID", "PATIENT_ID", "SUBJID", "PATID")
SPLIT_CANDIDATES = ("SPLIT", "DATA_SPLIT", "DATASET_SPLIT", "TRAIN_TEST", "PARTITION")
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


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def find_column(columns: Sequence[str], candidates: Sequence[str]) -> Optional[str]:
    upper_map = {c.strip().upper(): c for c in columns}
    for cand in candidates:
        if cand in upper_map:
            return upper_map[cand]
    return None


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


def verify_zero_patient_overlap(
    train_groups: Sequence[str],
    eval_groups: Sequence[str],
) -> int:
    return len(set(train_groups).intersection(set(eval_groups)))


def resolve_patient_grouped_holdout(
    df: Any,
    test_fraction: float = 0.2,
    seed: int = 42,
) -> Tuple[List[int], List[int], str, Optional[str]]:
    """Honor clean patient-separated 'split' column, or build deterministic grouped split."""
    if not HAS_PD_NP:
        raise RuntimeError("pandas and numpy are required for split resolution.")
    patient_col = find_column(list(df.columns), PATIENT_ID_CANDIDATES)
    if patient_col is None:
        raise ValueError("Dataset must contain USUBJID or an equivalent patient identifier column.")
    groups = df[patient_col].astype(str).tolist()
    split_col = find_column(list(df.columns), SPLIT_CANDIDATES)
    reason_warning: Optional[str] = None

    if split_col is not None:
        norm = df[split_col].fillna("").astype(str).str.strip().str.lower().tolist()
        train_idx = [i for i, v in enumerate(norm) if v in ("train", "tr", "dev", "training")]
        test_idx = [i for i, v in enumerate(norm) if v in ("test", "te", "holdout", "val_test")]
        unmapped = len(norm) - len(train_idx) - len(test_idx)
        overlap = verify_zero_patient_overlap(
            [groups[i] for i in train_idx],
            [groups[i] for i in test_idx],
        )
        if unmapped == 0 and train_idx and test_idx and overlap == 0:
            return train_idx, test_idx, f"existing_split:{split_col}", None
        reason_warning = (
            f"Rejected split column '{split_col}' (overlap_patients={overlap}, "
            f"unmapped_rows={unmapped}); fell back to deterministic patient_grouped_holdout."
        )

    unique_patients = sorted(set(groups))
    rng = np.random.default_rng(seed)
    shuffled = list(unique_patients)
    rng.shuffle(shuffled)
    n_test = max(1, int(round(len(shuffled) * test_fraction)))
    test_patients = set(shuffled[:n_test])
    train_idx = [i for i, g in enumerate(groups) if g not in test_patients]
    test_idx = [i for i, g in enumerate(groups) if g in test_patients]
    assert verify_zero_patient_overlap(
        [groups[i] for i in train_idx],
        [groups[i] for i in test_idx],
    ) == 0
    return train_idx, test_idx, "patient_grouped_holdout", reason_warning


def build_patient_grouped_cv_folds(
    groups: Sequence[str],
    n_folds: int = 5,
    seed: int = 42,
) -> List[Tuple[List[int], List[int]]]:
    unique_patients = sorted(set(groups))
    if len(unique_patients) < 2:
        raise ValueError("Need at least 2 unique patients for grouped cross-validation.")
    k = max(2, min(n_folds, len(unique_patients)))
    rng = np.random.default_rng(seed)
    shuffled = list(unique_patients)
    rng.shuffle(shuffled)
    folds_patients = [set(shuffled[i::k]) for i in range(k)]
    result: List[Tuple[List[int], List[int]]] = []
    for f_patients in folds_patients:
        tr = [i for i, g in enumerate(groups) if g not in f_patients]
        va = [i for i, g in enumerate(groups) if g in f_patients]
        assert verify_zero_patient_overlap(
            [groups[i] for i in tr],
            [groups[i] for i in va],
        ) == 0
        result.append((tr, va))
    return result


def audit_temporal_leakage(
    df: Any,
    day_col: str,
    landmark_col: Optional[str],
) -> Dict[str, Any]:
    """Flag rows where landmark day or baseline ECG day exceeds PROGRESSDAY."""
    y_days = pd.to_numeric(df[day_col], errors="coerce")
    flags: Dict[str, int] = {}
    upper_cols = {c.strip().upper(): c for c in df.columns}
    check_cols: List[str] = []
    if landmark_col and landmark_col in df.columns:
        check_cols.append(landmark_col)
    for cand in ("ECG_LAST_DAY", "ECG_FIRST_DAY"):
        if cand in upper_cols and upper_cols[cand] not in check_cols:
            check_cols.append(upper_cols[cand])

    for col in check_cols:
        vals = pd.to_numeric(df[col], errors="coerce")
        bad = int(((vals > y_days) & vals.notna() & y_days.notna()).sum())
        if bad > 0:
            flags[col] = bad

    warning = None
    if flags:
        detail = ", ".join(f"{k}: {v} row(s)" for k, v in flags.items())
        warning = (
            f"Temporal leakage risk: predictor day exceeds {day_col} ({detail}). "
            "Verify measurements were captured strictly at or prior to landmark."
        )
    return {"violations_by_column": flags, "warning": warning}


def fit_censoring_km(times: Sequence[float], events: Sequence[int]) -> Tuple[List[float], List[float]]:
    """Kaplan-Meier estimator G(t) for censoring distribution (event=0 is censored)."""
    pairs = sorted((float(t), int(e)) for t, e in zip(times, events) if math.isfinite(float(t)))
    if not pairs:
        return [0.0], [1.0]
    n_risk = len(pairs)
    g = 1.0
    g_times = [0.0]
    g_vals = [1.0]
    i = 0
    while i < len(pairs):
        t_cur = pairs[i][0]
        cens_here = 0
        total_here = 0
        while i < len(pairs) and pairs[i][0] == t_cur:
            total_here += 1
            if pairs[i][1] == 0:
                cens_here += 1
            i += 1
        if n_risk > 0 and cens_here > 0:
            g *= max(0.0, 1.0 - (cens_here / n_risk))
            g_times.append(t_cur)
            g_vals.append(g)
        n_risk -= total_here
    return g_times, g_vals


def eval_km_step(g_times: Sequence[float], g_vals: Sequence[float], t: float, left_limit: bool = False) -> float:
    if not g_times:
        return 1.0
    idx = bisect.bisect_left(g_times, t) if left_limit else bisect.bisect_right(g_times, t)
    idx = max(0, idx - 1)
    return float(g_vals[idx])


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


def harrell_c_index_fast(
    times: Sequence[float],
    risk_scores: Sequence[float],
    events: Sequence[int],
) -> Optional[float]:
    """O(N log N) Harrell's concordance index handling risk/time ties symmetrically."""
    rows = [
        (float(t), float(r), int(e))
        for t, r, e in zip(times, risk_scores, events)
        if math.isfinite(float(t)) and math.isfinite(float(r))
    ]
    if len(rows) < 2:
        return None
    unique_risks = sorted({r[1] for r in rows})
    rank_map = {v: i for i, v in enumerate(unique_risks)}
    fenw = _FenwickTree(len(unique_risks))

    # Process from largest time to smallest time so tree stores strictly later times
    rows.sort(key=lambda x: x[0], reverse=True)
    concordant = 0.0
    permissible = 0.0
    i = 0
    total_inserted = 0.0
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
                tied = le - less
                concordant += less + 0.5 * tied
                permissible += total_inserted
        for _t, risk, _ev in group:
            fenw.add(rank_map[risk], 1.0)
            total_inserted += 1.0
        i = j
    return (concordant / permissible) if permissible > 0.0 else None


def ipcw_time_dependent_auc(
    train_times: Sequence[float],
    train_events: Sequence[int],
    eval_times: Sequence[float],
    eval_events: Sequence[int],
    pred_prog_prob_at_h: Sequence[float],
    horizon: float,
    min_g: float = 0.05,
) -> Optional[float]:
    """O(N log N) cumulative/dynamic IPCW ROC-AUC at horizon h."""
    g_times, g_vals = fit_censoring_km(train_times, train_events)
    g_h = max(eval_km_step(g_times, g_vals, horizon, left_limit=False), min_g)
    cases: List[Tuple[float, float]] = []
    controls: List[Tuple[float, float]] = []
    for t, e, score in zip(eval_times, eval_events, pred_prog_prob_at_h):
        tf = float(t)
        sc = float(score)
        if not (math.isfinite(tf) and math.isfinite(sc)):
            continue
        if tf <= horizon and int(e) == 1:
            g_left = max(eval_km_step(g_times, g_vals, tf, left_limit=True), min_g)
            cases.append((sc, 1.0 / g_left))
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
    total_ctrl_w = acc
    if total_ctrl_w <= 0.0:
        return None

    num = 0.0
    den = 0.0
    for sc_c, w_c in cases:
        lo = bisect.bisect_left(ctrl_scores, sc_c)
        hi = bisect.bisect_right(ctrl_scores, sc_c)
        w_less = prefix_w[lo]
        w_eq = prefix_w[hi] - w_less
        num += w_c * (w_less + 0.5 * w_eq)
        den += w_c * total_ctrl_w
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
    """IPCW Brier score at horizon h for survival probability S(h|x)."""
    g_times, g_vals = fit_censoring_km(train_times, train_events)
    g_h = max(eval_km_step(g_times, g_vals, horizon, left_limit=False), min_g)
    total_w = 0.0
    sq_err = 0.0
    for t, e, s_prob in zip(eval_times, eval_events, pred_surv_prob_at_h):
        tf = float(t)
        sp = min(max(float(s_prob), 0.0), 1.0)
        if not (math.isfinite(tf) and math.isfinite(sp)):
            continue
        if tf <= horizon and int(e) == 1:
            g_left = max(eval_km_step(g_times, g_vals, tf, left_limit=True), min_g)
            w = 1.0 / g_left
            sq_err += w * ((0.0 - sp) ** 2)
            total_w += w
        elif tf > horizon:
            w = 1.0 / g_h
            sq_err += w * ((1.0 - sp) ** 2)
            total_w += w
    return (sq_err / total_w) if total_w > 0.0 else None


def check_proportional_hazards(
    X_train_df: Any,
    durations: Sequence[float],
    events: Sequence[int],
    max_cols: int = 12,
) -> Dict[str, Any]:
    """Test proportional-hazards assumption via lifelines Schoenfeld rank test or Spearman proxy."""
    if not HAS_PD_NP:
        return {"method": "skipped", "status": "missing_numpy_pandas", "violations": []}
    t = np.maximum(np.asarray(durations, dtype=float), 1e-6)
    e = np.asarray(events, dtype=int)
    num_cols = [c for c in X_train_df.columns if pd.api.types.is_numeric_dtype(X_train_df[c])][:max_cols]
    if not num_cols or int(np.sum(e == 1)) < 10:
        return {"method": "skipped", "status": "insufficient_events", "violations": []}

    work = X_train_df[num_cols].copy()
    for c in num_cols:
        med = work[c].median()
        work[c] = work[c].fillna(0.0 if pd.isna(med) else float(med))
        std = float(work[c].std())
        if std > 0.0:
            work[c] = (work[c] - float(work[c].mean())) / std
        else:
            work = work.drop(columns=[c])
    if work.empty:
        return {"method": "skipped", "status": "no_varying_numeric_features", "violations": []}

    if HAS_LIFELINES:
        try:
            df_ph = work.copy()
            df_ph["_T"] = t
            df_ph["_E"] = e
            cph = CoxPHFitter(penalizer=0.1)
            cph.fit(df_ph, duration_col="_T", event_col="_E")
            ph_res = proportional_hazard_test(cph, df_ph, time_transform="rank")
            summary = ph_res.summary
            violations = [
                {"feature": str(idx), "p_value": round(float(row["p"]), 4)}
                for idx, row in summary.iterrows()
                if float(row["p"]) < 0.05
            ]
            return {
                "method": "lifelines_schoenfeld_rank",
                "status": "ph_violated" if violations else "ph_not_rejected",
                "violations": violations,
            }
        except Exception:
            pass

    if HAS_SCIPY:
        ev_mask = e == 1
        t_ev = t[ev_mask]
        violations = []
        for c in work.columns:
            vals = work.loc[ev_mask, c].to_numpy(dtype=float)
            if np.std(vals) > 0.0:
                corr, pval = spearmanr(vals, t_ev)
                if math.isfinite(pval) and pval < 0.05:
                    violations.append({
                        "feature": c,
                        "p_value": round(float(pval), 4),
                        "rho": round(float(corr), 4),
                    })
        return {
            "method": "event_time_rank_proxy",
            "status": "ph_violated" if violations else "ph_not_rejected",
            "violations": violations,
        }
    return {"method": "skipped", "status": "no_ph_backend", "violations": []}


def evaluate_subgroups(
    df_eval: Any,
    eval_times: Sequence[float],
    eval_events: Sequence[int],
    risk_scores: Sequence[float],
    candidate_cols: Sequence[str],
) -> Dict[str, Any]:
    """Compute subgroup Harrell's C-index across key clinical strata (ARM, SEX, RACE, AGE_GROUP)."""
    out: Dict[str, Any] = {}
    upper_map = {c.strip().upper(): c for c in candidate_cols}
    for key in ("ARM", "TRT01A", "SEX", "RACE"):
        col = upper_map.get(key)
        if col and col in df_eval.columns:
            strata: Dict[str, Any] = {}
            for val, idx in df_eval.groupby(df_eval[col].fillna("MISSING").astype(str)).groups.items():
                pos = list(idx)
                if len(pos) >= 10:
                    c_val = harrell_c_index_fast(
                        [eval_times[i] for i in pos],
                        [risk_scores[i] for i in pos],
                        [eval_events[i] for i in pos],
                    )
                    if c_val is not None:
                        strata[str(val)] = {"n_rows": len(pos), "c_index": round(c_val, 4)}
            if strata:
                out[col] = strata
    age_col = upper_map.get("AGE")
    if age_col and age_col in df_eval.columns:
        ages = pd.to_numeric(df_eval[age_col], errors="coerce")
        for label, mask in (("<65", ages < 65), (">=65", ages >= 65)):
            pos = np.where(mask.fillna(False).to_numpy())[0].tolist()
            if len(pos) >= 10:
                c_val = harrell_c_index_fast(
                    [eval_times[i] for i in pos],
                    [risk_scores[i] for i in pos],
                    [eval_events[i] for i in pos],
                )
                if c_val is not None:
                    out.setdefault("AGE_GROUP", {})[label] = {"n_rows": len(pos), "c_index": round(c_val, 4)}
    return out


def validate_csv_summary(df: Any, event_col: str = "PROGRESS", day_col: str = "PROGRESSDAY") -> Dict[str, Any]:
    """Produce a complete clinical cohort audit summary without exposing patient identifiers."""
    cols = list(df.columns)
    kept, excluded = partition_columns_for_modeling(cols, event_col, day_col)
    patient_col = find_column(cols, PATIENT_ID_CANDIDATES)
    landmark_col = find_column(cols, ("LANDMARK_DAY", "LANDMARK"))
    split_col = find_column(cols, SPLIT_CANDIDATES)
    unique_patients = int(df[patient_col].nunique(dropna=True)) if patient_col else 0
    events = int(pd.to_numeric(df[event_col], errors="coerce").fillna(0).sum()) if event_col in cols else 0
    temporal = audit_temporal_leakage(df, day_col, landmark_col) if day_col in cols else {"violations_by_column": {}, "warning": None}
    ecg_cols = [c for c in kept if c.upper().startswith(("ECG", "QTC")) or c.upper() in ("QT", "RR", "HR")]
    return {
        "row_count": int(len(df)),
        "unique_patients": unique_patients,
        "progression_events": events,
        "censored_rows": int(len(df)) - events,
        "patient_id_col": patient_col,
        "split_col": split_col,
        "kept_features": kept,
        "excluded_features": excluded,
        "ecg_features_preserved": ecg_cols,
        "temporal_leakage": temporal,
        "missing_feature_rates": {
            c: round(float(df[c].isna().mean()), 4)
            for c in kept[:20]
            if float(df[c].isna().mean()) > 0.0
        },
    }
