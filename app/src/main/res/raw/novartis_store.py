"""Durable SQLite WAL repository for Novartis ML (datasets, attestations, jobs, runs, registry, audit log).

Uses Python standard-library sqlite3 only so transactional durability works identically in
minimal and full scientific environments. Stores zero raw patient identifiers (USUBJID values).
"""

from __future__ import annotations

import json
import sqlite3
import threading
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Dict, List, Optional, Set, Tuple

SCHEMA_VERSION = 1

LEGAL_JOB_TRANSITIONS: Dict[str, Set[str]] = {
    "queued": {"running", "cancelling", "cancelled", "failed", "interrupted"},
    "running": {"pause_requested", "paused", "cancelling", "cancelled", "succeeded", "failed", "interrupted"},
    "pause_requested": {"paused", "resume_requested", "running", "cancelling", "cancelled", "succeeded", "failed", "interrupted"},
    "paused": {"resume_requested", "running", "cancelling", "cancelled", "interrupted"},
    "resume_requested": {"running", "cancelling", "cancelled", "failed", "interrupted"},
    "cancelling": {"cancelled", "succeeded", "failed", "interrupted"},
    "cancelled": set(),
    "succeeded": set(),
    "failed": set(),
    "interrupted": set(),
}

ACTIVE_JOB_STATES = {"queued", "running", "pause_requested", "paused", "resume_requested", "cancelling"}
TERMINAL_JOB_STATES = {"cancelled", "succeeded", "failed", "interrupted"}
VALID_REGISTRY_STATUSES = {"experimental", "research_internal_only", "externally_validated", "approved"}


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


class NovartisStore:
    """Thread-safe SQLite WAL persistence layer with transactional migrations."""

    def __init__(self, db_path: Path) -> None:
        self.db_path = Path(db_path).resolve()
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._lock = threading.RLock()
        self._conn = sqlite3.connect(str(self.db_path), check_same_thread=False, timeout=15.0)
        self._conn.row_factory = sqlite3.Row
        with self._lock:
            self._conn.execute("PRAGMA journal_mode=WAL;")
            self._conn.execute("PRAGMA foreign_keys=ON;")
            self._conn.execute("PRAGMA synchronous=NORMAL;")
            self._migrate()

    def close(self) -> None:
        with self._lock:
            self._conn.close()

    def _migrate(self) -> None:
        self._conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS schema_meta (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS datasets (
                filename TEXT PRIMARY KEY,
                version INTEGER NOT NULL,
                sha256 TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                content_type TEXT NOT NULL,
                uploaded_at TEXT NOT NULL,
                schema_mapping_json TEXT,
                validation_json TEXT
            );

            CREATE TABLE IF NOT EXISTS dataset_versions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                filename TEXT NOT NULL,
                version INTEGER NOT NULL,
                sha256 TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                uploaded_at TEXT NOT NULL,
                UNIQUE(filename, version)
            );

            CREATE TABLE IF NOT EXISTS time_origin_attestations (
                filename TEXT PRIMARY KEY,
                dataset_sha256 TEXT NOT NULL,
                origin_mode TEXT NOT NULL,
                units TEXT NOT NULL,
                confirmed_by TEXT NOT NULL,
                confirmed_at TEXT NOT NULL,
                rationale TEXT NOT NULL,
                column_mapping_json TEXT NOT NULL,
                event_codes_json TEXT NOT NULL,
                censor_codes_json TEXT NOT NULL,
                competing_codes_json TEXT NOT NULL,
                allowed_unknown_features_json TEXT NOT NULL,
                waived_warnings_json TEXT NOT NULL,
                attestation_fingerprint TEXT NOT NULL,
                validation_summary_json TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS jobs (
                run_id TEXT PRIMARY KEY,
                idempotency_key TEXT UNIQUE,
                dataset_name TEXT NOT NULL,
                dataset_sha256 TEXT NOT NULL,
                status TEXT NOT NULL,
                progress REAL NOT NULL DEFAULT 0.0,
                message TEXT NOT NULL,
                error TEXT,
                interruptible INTEGER NOT NULL DEFAULT 1,
                config_json TEXT NOT NULL,
                split_fingerprint TEXT,
                has_report INTEGER NOT NULL DEFAULT 0,
                has_model INTEGER NOT NULL DEFAULT 0,
                report_sha256 TEXT,
                model_sha256 TEXT,
                holdout_eval_count INTEGER NOT NULL DEFAULT 0,
                attempt_count INTEGER NOT NULL DEFAULT 1,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS runs (
                run_id TEXT PRIMARY KEY,
                dataset_name TEXT NOT NULL,
                dataset_sha256 TEXT NOT NULL,
                time_origin TEXT NOT NULL,
                landmark_strategy TEXT NOT NULL,
                split_fingerprint TEXT NOT NULL,
                best_model TEXT NOT NULL,
                primary_metric_name TEXT NOT NULL,
                primary_metric_value REAL,
                report_json TEXT NOT NULL,
                created_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS model_registry (
                registry_id TEXT PRIMARY KEY,
                run_id TEXT NOT NULL,
                model_name TEXT NOT NULL,
                estimator_id TEXT NOT NULL,
                implementation TEXT NOT NULL,
                library_version TEXT NOT NULL,
                dataset_name TEXT NOT NULL,
                dataset_sha256 TEXT NOT NULL,
                split_fingerprint TEXT NOT NULL,
                time_origin TEXT NOT NULL,
                validation_status TEXT NOT NULL DEFAULT 'research_internal_only',
                primary_metric_name TEXT NOT NULL,
                primary_metric_value REAL,
                notes TEXT NOT NULL DEFAULT '',
                registered_at TEXT NOT NULL,
                updated_at TEXT NOT NULL,
                FOREIGN KEY(run_id) REFERENCES runs(run_id) ON DELETE CASCADE
            );

            CREATE TABLE IF NOT EXISTS audit_events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                ts TEXT NOT NULL,
                category TEXT NOT NULL,
                entity_id TEXT NOT NULL,
                action TEXT NOT NULL,
                detail_json TEXT NOT NULL
            );
            """
        )
        self._conn.execute(
            "INSERT OR REPLACE INTO schema_meta(key, value) VALUES('schema_version', ?)",
            (str(SCHEMA_VERSION),),
        )
        self._conn.commit()

    def record_audit(self, category: str, entity_id: str, action: str, detail: Optional[Dict[str, Any]] = None) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO audit_events(ts, category, entity_id, action, detail_json) VALUES(?,?,?,?,?)",
                (utc_now_iso(), category, entity_id, action, json.dumps(detail or {}, sort_keys=True)),
            )
            self._conn.commit()

    def list_audit_events(self, limit: int = 100) -> List[Dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT ts, category, entity_id, action, detail_json FROM audit_events ORDER BY id DESC LIMIT ?",
                (max(1, min(int(limit), 500)),),
            ).fetchall()
        return [
            {
                "ts": r["ts"],
                "category": r["category"],
                "entity_id": r["entity_id"],
                "action": r["action"],
                "detail": json.loads(r["detail_json"]),
            }
            for r in rows
        ]

    # ---- Datasets ----

    def upsert_dataset(
        self,
        filename: str,
        sha256: str,
        size_bytes: int,
        content_type: str = "text/csv",
    ) -> Dict[str, Any]:
        now = utc_now_iso()
        with self._lock:
            row = self._conn.execute(
                "SELECT version FROM datasets WHERE filename = ?",
                (filename,),
            ).fetchone()
            new_ver = (int(row["version"]) + 1) if row else 1
            self._conn.execute(
                """
                INSERT INTO datasets(filename, version, sha256, size_bytes, content_type, uploaded_at, schema_mapping_json, validation_json)
                VALUES(?,?,?,?,?,?,NULL,NULL)
                ON CONFLICT(filename) DO UPDATE SET
                    version=excluded.version,
                    sha256=excluded.sha256,
                    size_bytes=excluded.size_bytes,
                    content_type=excluded.content_type,
                    uploaded_at=excluded.uploaded_at,
                    schema_mapping_json=NULL,
                    validation_json=NULL
                """,
                (filename, new_ver, sha256, int(size_bytes), content_type, now),
            )
            self._conn.execute(
                "INSERT INTO dataset_versions(filename, version, sha256, size_bytes, uploaded_at) VALUES(?,?,?,?,?)",
                (filename, new_ver, sha256, int(size_bytes), now),
            )
            # Dataset change ALWAYS invalidates prior time-origin confirmation!
            self._conn.execute("DELETE FROM time_origin_attestations WHERE filename = ?", (filename,))
            self._conn.commit()
        self.record_audit("dataset", filename, "uploaded", {"version": new_ver, "sha256": sha256, "size_bytes": size_bytes})
        return {
            "filename": filename,
            "version": new_ver,
            "sha256": sha256,
            "size_bytes": int(size_bytes),
            "content_type": content_type,
            "uploaded_at": now,
            "time_origin_confirmed": False,
        }

    def get_dataset(self, filename: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            r = self._conn.execute("SELECT * FROM datasets WHERE filename = ?", (filename,)).fetchone()
            if not r:
                return None
            att = self._conn.execute(
                "SELECT origin_mode, units, confirmed_at, attestation_fingerprint, dataset_sha256 FROM time_origin_attestations WHERE filename = ?",
                (filename,),
            ).fetchone()
        confirmed = bool(att and att["dataset_sha256"] == r["sha256"])
        return {
            "filename": r["filename"],
            "version": int(r["version"]),
            "sha256": r["sha256"],
            "size_bytes": int(r["size_bytes"]),
            "content_type": r["content_type"],
            "uploaded_at": r["uploaded_at"],
            "schema_mapping": json.loads(r["schema_mapping_json"]) if r["schema_mapping_json"] else None,
            "validation": json.loads(r["validation_json"]) if r["validation_json"] else None,
            "time_origin_confirmed": confirmed,
            "confirmed_origin_mode": att["origin_mode"] if confirmed else None,
            "attestation_fingerprint": att["attestation_fingerprint"] if confirmed else None,
        }

    def list_datasets(self) -> List[Dict[str, Any]]:
        with self._lock:
            names = [r["filename"] for r in self._conn.execute("SELECT filename FROM datasets ORDER BY uploaded_at DESC").fetchall()]
        out: List[Dict[str, Any]] = []
        for n in names:
            rec = self.get_dataset(n)
            if rec:
                out.append(rec)
        return out

    def list_dataset_versions(self, filename: str) -> List[Dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT version, sha256, size_bytes, uploaded_at FROM dataset_versions WHERE filename = ? ORDER BY version DESC",
                (filename,),
            ).fetchall()
        return [dict(r) for r in rows]

    def update_dataset_validation(self, filename: str, schema_mapping: Optional[Dict[str, Any]], validation: Dict[str, Any]) -> None:
        with self._lock:
            self._conn.execute(
                "UPDATE datasets SET schema_mapping_json = ?, validation_json = ? WHERE filename = ?",
                (json.dumps(schema_mapping) if schema_mapping else None, json.dumps(validation), filename),
            )
            self._conn.commit()

    # ---- Time-Origin Attestations ----

    def save_attestation(self, att: Dict[str, Any]) -> Dict[str, Any]:
        now = utc_now_iso()
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO time_origin_attestations(
                    filename, dataset_sha256, origin_mode, units, confirmed_by, confirmed_at,
                    rationale, column_mapping_json, event_codes_json, censor_codes_json,
                    competing_codes_json, allowed_unknown_features_json, waived_warnings_json,
                    attestation_fingerprint, validation_summary_json
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT(filename) DO UPDATE SET
                    dataset_sha256=excluded.dataset_sha256,
                    origin_mode=excluded.origin_mode,
                    units=excluded.units,
                    confirmed_by=excluded.confirmed_by,
                    confirmed_at=excluded.confirmed_at,
                    rationale=excluded.rationale,
                    column_mapping_json=excluded.column_mapping_json,
                    event_codes_json=excluded.event_codes_json,
                    censor_codes_json=excluded.censor_codes_json,
                    competing_codes_json=excluded.competing_codes_json,
                    allowed_unknown_features_json=excluded.allowed_unknown_features_json,
                    waived_warnings_json=excluded.waived_warnings_json,
                    attestation_fingerprint=excluded.attestation_fingerprint,
                    validation_summary_json=excluded.validation_summary_json
                """,
                (
                    att["filename"],
                    att["dataset_sha256"],
                    att["origin_mode"],
                    att["units"],
                    att["confirmed_by"],
                    now,
                    att["rationale"],
                    json.dumps(att["column_mapping"], sort_keys=True),
                    json.dumps(att["event_codes"]),
                    json.dumps(att["censor_codes"]),
                    json.dumps(att.get("competing_codes", [])),
                    json.dumps(att.get("allowed_unknown_features", [])),
                    json.dumps(att.get("waived_warnings", [])),
                    att["attestation_fingerprint"],
                    json.dumps(att.get("validation_summary", {})),
                ),
            )
            self._conn.commit()
        self.record_audit(
            "time_origin",
            att["filename"],
            "confirmed",
            {"origin_mode": att["origin_mode"], "fingerprint": att["attestation_fingerprint"]},
        )
        return self.get_attestation(att["filename"]) or {}

    def get_attestation(self, filename: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            r = self._conn.execute("SELECT * FROM time_origin_attestations WHERE filename = ?", (filename,)).fetchone()
        if not r:
            return None
        return {
            "filename": r["filename"],
            "dataset_sha256": r["dataset_sha256"],
            "origin_mode": r["origin_mode"],
            "units": r["units"],
            "confirmed_by": r["confirmed_by"],
            "confirmed_at": r["confirmed_at"],
            "rationale": r["rationale"],
            "column_mapping": json.loads(r["column_mapping_json"]),
            "event_codes": json.loads(r["event_codes_json"]),
            "censor_codes": json.loads(r["censor_codes_json"]),
            "competing_codes": json.loads(r["competing_codes_json"]),
            "allowed_unknown_features": json.loads(r["allowed_unknown_features_json"]),
            "waived_warnings": json.loads(r["waived_warnings_json"]),
            "attestation_fingerprint": r["attestation_fingerprint"],
            "validation_summary": json.loads(r["validation_summary_json"]),
        }

    # ---- Durable Jobs ----

    def find_job_by_idempotency(self, key: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            r = self._conn.execute("SELECT * FROM jobs WHERE idempotency_key = ?", (key,)).fetchone()
        return self._job_row_to_dict(r) if r else None

    def create_job(
        self,
        run_id: str,
        dataset_name: str,
        dataset_sha256: str,
        config: Dict[str, Any],
        idempotency_key: Optional[str] = None,
    ) -> Dict[str, Any]:
        now = utc_now_iso()
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO jobs(
                    run_id, idempotency_key, dataset_name, dataset_sha256, status, progress,
                    message, error, interruptible, config_json, created_at, updated_at
                ) VALUES(?,?,?,?, 'queued', 0.0, 'Queued for survival training…', NULL, 1, ?, ?, ?)
                """,
                (run_id, idempotency_key, dataset_name, dataset_sha256, json.dumps(config, sort_keys=True), now, now),
            )
            self._conn.commit()
        self.record_audit("job", run_id, "created", {"dataset": dataset_name, "idempotency_key": idempotency_key})
        return self.get_job(run_id) or {}

    def transition_job(
        self,
        run_id: str,
        new_status: str,
        progress: Optional[float] = None,
        message: Optional[str] = None,
        error: Optional[str] = None,
        interruptible: Optional[bool] = None,
        split_fingerprint: Optional[str] = None,
        has_report: Optional[bool] = None,
        has_model: Optional[bool] = None,
        report_sha256: Optional[str] = None,
        model_sha256: Optional[str] = None,
        holdout_eval_count: Optional[int] = None,
    ) -> Dict[str, Any]:
        with self._lock:
            row = self._conn.execute("SELECT * FROM jobs WHERE run_id = ?", (run_id,)).fetchone()
            if not row:
                raise FileNotFoundError(f"Job '{run_id}' not found.")
            cur_status = str(row["status"])
            if new_status != cur_status:
                allowed = LEGAL_JOB_TRANSITIONS.get(cur_status, set())
                if new_status not in allowed:
                    raise ValueError(f"Illegal job transition: {cur_status} -> {new_status}")
            next_progress = float(row["progress"]) if progress is None else max(float(row["progress"]), min(max(float(progress), 0.0), 1.0))
            now = utc_now_iso()
            self._conn.execute(
                """
                UPDATE jobs SET
                    status=?,
                    progress=?,
                    message=?,
                    error=?,
                    interruptible=?,
                    split_fingerprint=?,
                    has_report=?,
                    has_model=?,
                    report_sha256=?,
                    model_sha256=?,
                    holdout_eval_count=?,
                    updated_at=?
                WHERE run_id=?
                """,
                (
                    new_status,
                    next_progress,
                    message if message is not None else row["message"],
                    error if error is not None else row["error"],
                    int(interruptible) if interruptible is not None else row["interruptible"],
                    split_fingerprint if split_fingerprint is not None else row["split_fingerprint"],
                    int(has_report) if has_report is not None else row["has_report"],
                    int(has_model) if has_model is not None else row["has_model"],
                    report_sha256 if report_sha256 is not None else row["report_sha256"],
                    model_sha256 if model_sha256 is not None else row["model_sha256"],
                    int(holdout_eval_count) if holdout_eval_count is not None else row["holdout_eval_count"],
                    now,
                    run_id,
                ),
            )
            self._conn.commit()
        return self.get_job(run_id) or {}

    def recover_orphaned_jobs(self) -> int:
        now = utc_now_iso()
        with self._lock:
            placeholders = ",".join("?" for _ in ACTIVE_JOB_STATES)
            cur = self._conn.execute(
                f"""
                UPDATE jobs
                SET status='interrupted',
                    message='Server restarted before job completed.',
                    error='Job interrupted by backend restart.',
                    updated_at=?
                WHERE status IN ({placeholders})
                """,
                (now, *ACTIVE_JOB_STATES),
            )
            self._conn.commit()
            count = int(cur.rowcount or 0)
        if count:
            self.record_audit("system", "startup", "recovered_orphaned_jobs", {"count": count})
        return count

    def get_job(self, run_id: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            r = self._conn.execute("SELECT * FROM jobs WHERE run_id = ?", (run_id,)).fetchone()
        return self._job_row_to_dict(r) if r else None

    def list_jobs(self, limit: int = 50, search: str = "", status: str = "") -> List[Dict[str, Any]]:
        clauses: List[str] = []
        params: List[Any] = []
        if status.strip():
            clauses.append("status = ?")
            params.append(status.strip())
        if search.strip():
            q = f"%{search.strip()}%"
            clauses.append("(run_id LIKE ? OR dataset_name LIKE ? OR message LIKE ?)")
            params.extend([q, q, q])
        where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM jobs {where} ORDER BY updated_at DESC LIMIT ?",
                (*params, max(1, min(int(limit), 200))),
            ).fetchall()
        return [self._job_row_to_dict(r) for r in rows]

    @staticmethod
    def _job_row_to_dict(r: sqlite3.Row) -> Dict[str, Any]:
        return {
            "run_id": r["run_id"],
            "idempotency_key": r["idempotency_key"],
            "dataset_name": r["dataset_name"],
            "dataset_sha256": r["dataset_sha256"],
            "status": r["status"],
            "progress": round(float(r["progress"]), 4),
            "message": r["message"],
            "error": r["error"],
            "interruptible": bool(r["interruptible"]),
            "config": json.loads(r["config_json"]),
            "split_fingerprint": r["split_fingerprint"],
            "has_report": bool(r["has_report"]),
            "has_model": bool(r["has_model"]),
            "report_sha256": r["report_sha256"],
            "model_sha256": r["model_sha256"],
            "holdout_eval_count": int(r["holdout_eval_count"]),
            "created_at": r["created_at"],
            "updated_at": r["updated_at"],
        }

    # ---- Runs & Model Registry ----

    def save_run_and_register_models(self, report: Dict[str, Any]) -> None:
        now = utc_now_iso()
        run_id = report["run_id"]
        primary_name = report.get("primary_metric_name", "ipcw_c")
        primary_val = report.get("primary_metric_value")
        with self._lock:
            self._conn.execute(
                """
                INSERT OR REPLACE INTO runs(
                    run_id, dataset_name, dataset_sha256, time_origin, landmark_strategy,
                    split_fingerprint, best_model, primary_metric_name, primary_metric_value,
                    report_json, created_at
                ) VALUES(?,?,?,?,?,?,?,?,?,?,?)
                """,
                (
                    run_id,
                    report["dataset_name"],
                    report["dataset_sha256"],
                    report["time_origin_mode"],
                    report["landmark_strategy"],
                    report["split_fingerprint"],
                    report.get("best_model", ""),
                    primary_name,
                    primary_val,
                    json.dumps(report, sort_keys=True),
                    now,
                ),
            )
            for m in report.get("model_metrics", []):
                est_id = m.get("estimator_id", m.get("model_name", "unknown"))
                reg_id = f"{run_id}:{est_id}"
                default_status = "experimental" if m.get("experimental") else "research_internal_only"
                self._conn.execute(
                    """
                    INSERT OR REPLACE INTO model_registry(
                        registry_id, run_id, model_name, estimator_id, implementation, library_version,
                        dataset_name, dataset_sha256, split_fingerprint, time_origin,
                        validation_status, primary_metric_name, primary_metric_value,
                        notes, registered_at, updated_at
                    ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """,
                    (
                        reg_id,
                        run_id,
                        m.get("model_name", est_id),
                        est_id,
                        m.get("implementation", "unknown"),
                        m.get("library_version", "unknown"),
                        report["dataset_name"],
                        report["dataset_sha256"],
                        report["split_fingerprint"],
                        report["time_origin_mode"],
                        default_status,
                        primary_name,
                        m.get("primary_metric_value"),
                        m.get("notes", ""),
                        now,
                        now,
                    ),
                )
            self._conn.commit()
        self.record_audit("run", run_id, "persisted", {"models": len(report.get("model_metrics", []))})

    def get_run_report(self, run_id: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            r = self._conn.execute("SELECT report_json FROM runs WHERE run_id = ?", (run_id,)).fetchone()
        return json.loads(r["report_json"]) if r else None

    def list_registry(self, status: str = "") -> List[Dict[str, Any]]:
        params: Tuple[Any, ...] = ()
        where = ""
        if status.strip():
            where = "WHERE validation_status = ?"
            params = (status.strip(),)
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM model_registry {where} ORDER BY registered_at DESC LIMIT 200",
                params,
            ).fetchall()
        return [dict(r) for r in rows]

    def update_registry_status(self, registry_id: str, new_status: str, notes: str = "") -> Dict[str, Any]:
        if new_status not in VALID_REGISTRY_STATUSES:
            raise ValueError(f"Invalid status '{new_status}'. Allowed: {sorted(VALID_REGISTRY_STATUSES)}")
        now = utc_now_iso()
        with self._lock:
            cur = self._conn.execute(
                "UPDATE model_registry SET validation_status=?, notes=?, updated_at=? WHERE registry_id=?",
                (new_status, notes[:500], now, registry_id),
            )
            self._conn.commit()
            if cur.rowcount == 0:
                raise FileNotFoundError(f"Registry entry '{registry_id}' not found.")
            r = self._conn.execute("SELECT * FROM model_registry WHERE registry_id = ?", (registry_id,)).fetchone()
        self.record_audit("registry", registry_id, "status_updated", {"status": new_status})
        return dict(r)
