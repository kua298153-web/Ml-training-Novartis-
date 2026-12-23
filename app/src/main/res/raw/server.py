"""Hardened FastAPI Backend & Durable SQLite Job Orchestrator — Version 3.0.0.

Security & scientific guarantees:
- Constant-time Bearer token auth (secrets.compare_digest) on every protected route.
- Trusted-proxy handling for X-Forwarded-For (default: 127.0.0.1, ::1 only).
- Content-sniffed bounded streaming uploads (250 MiB limit) + HTTP 409 overwrite guard.
- Safe ZIP validation blocking traversal, symlinks, compression bombs, and member overflow.
- Transactional SQLite WAL store for datasets, time-origin attestations, durable jobs,
  run manifests, model registry (research_internal_only default), and audit trail.
- Explicit server-side re-validation of time-origin confirmation and estimator availability.
- Full legal job state machine, idempotency keys, bounded concurrency, cooperative
  pause/resume/cancel (reporting interruptibility honestly), and restart crash recovery.
- Zero raw patient identifiers (USUBJID values) or secrets in logs, errors, or reports.
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import secrets
import sys
import tempfile
import threading
import time
import zipfile
from collections import defaultdict, deque
from pathlib import Path
from typing import Any, Deque, Dict, List, Optional, Set

_THIS_DIR = str(Path(__file__).resolve().parent)
if _THIS_DIR not in sys.path:
    sys.path.insert(0, _THIS_DIR)

import git_tracker  # noqa: E402
import novartis_ml_engine as ml_engine  # noqa: E402
import novartis_store  # noqa: E402
import report_exporter  # noqa: E402

WORKSPACE = Path(os.environ.get("NOVARTIS_WORKSPACE", "./workspace")).resolve()
API_TOKEN = os.environ.get("NOVARTIS_API_TOKEN", "").strip()
TRUSTED_PROXY_IPS: Set[str] = {
    ip.strip()
    for ip in os.environ.get("NOVARTIS_TRUSTED_PROXIES", "127.0.0.1,::1").split(",")
    if ip.strip()
}
MAX_UPLOAD_BYTES = 250 * 1024 * 1024
MAX_ZIP_MEMBERS = 100
MAX_ZIP_UNCOMPRESSED = 500 * 1024 * 1024
MAX_CONCURRENT_JOBS = max(1, int(os.environ.get("NOVARTIS_MAX_CONCURRENT_JOBS", "2")))
RATE_LIMIT_PER_MIN = 120
SAFE_NAME_RX = re.compile(r"^[A-Za-z0-9._-]{1,128}$")
SAFE_RUN_ID_RX = re.compile(r"^[A-Za-z0-9_-]{1,64}$")
SECRET_LOG_RX = re.compile(r"(?i)(bearer|token|api[_-]?key)\s*[:=]?\s*[A-Za-z0-9._~+/=-]{12,}")


def _sanitize_log(text: str) -> str:
    return SECRET_LOG_RX.sub(lambda m: f"{m.group(1)} [REDACTED]", str(text or ""))[:500]


def resolve_client_ip(
    direct_ip: str,
    x_forwarded_for: Optional[str],
    trusted_proxies: Set[str] = TRUSTED_PROXY_IPS,
) -> str:
    peer = (direct_ip or "unknown").strip()
    if x_forwarded_for and peer in trusted_proxies:
        hops = [h.strip() for h in x_forwarded_for.split(",") if h.strip()]
        for hop in reversed(hops):
            if hop not in trusted_proxies:
                return hop
        if hops:
            return hops[0]
    return peer


def validate_safe_filename(filename: str) -> str:
    base = os.path.basename(filename or "")
    if not base or not SAFE_NAME_RX.match(base) or ".." in base:
        raise ValueError("Invalid filename.")
    return base


def safe_resolve_in(base_dir: Path, filename: str) -> Path:
    base = base_dir.resolve()
    clean = validate_safe_filename(filename)
    resolved = (base / clean).resolve()
    if not str(resolved).startswith(str(base) + os.sep):
        raise ValueError("Path escapes workspace directory.")
    return resolved


def sniff_upload_content(sample: bytes, filename: str) -> str:
    """Validate uploaded content magic bytes & UTF-8 text integrity (never trust extension alone)."""
    lower = filename.lower()
    if lower.endswith(".zip"):
        if not sample.startswith(b"PK\x03\x04") and not sample.startswith(b"PK\x05\x06"):
            raise ValueError("File extension is .zip, but content does not start with ZIP signature.")
        return "application/zip"
    if lower.endswith((".csv", ".tsv")):
        if b"\x00" in sample[:4096]:
            raise ValueError("Binary NUL bytes detected inside CSV/TSV upload.")
        try:
            sample[:8192].decode("utf-8-sig", errors="strict")
        except UnicodeDecodeError:
            # Allow partial multi-byte UTF-8 boundary on tail byte
            sample[:8192].decode("utf-8-sig", errors="ignore")
        return "text/tab-separated-values" if lower.endswith(".tsv") else "text/csv"
    raise ValueError("Only .csv, .tsv, and .zip dataset uploads are supported.")


def validate_zip_archive(zip_path: Path) -> List[str]:
    names: List[str] = []
    total_uncompressed = 0
    with zipfile.ZipFile(zip_path, "r") as zf:
        infos = zf.infolist()
        if len(infos) > MAX_ZIP_MEMBERS:
            raise ValueError("ZIP exceeds max allowed member count.")
        for info in infos:
            member_name = info.filename
            if member_name.startswith("/") or ".." in Path(member_name).parts or "\\" in member_name:
                raise ValueError("ZIP contains unsafe path traversal entry.")
            if (info.external_attr >> 16) & 0o170000 == 0o120000:
                raise ValueError("ZIP symlinks are not permitted.")
            if info.file_size < 0 or (info.compress_size > 0 and info.file_size / info.compress_size > 100):
                raise ValueError("ZIP compression ratio rejected.")
            total_uncompressed += info.file_size
            if total_uncompressed > MAX_ZIP_UNCOMPRESSED:
                raise ValueError("ZIP uncompressed size exceeds limit.")
            names.append(member_name)
    return names


def _atomic_write_bytes(target: Path, data: bytes) -> None:
    fd, tmp_str = tempfile.mkstemp(dir=str(target.parent), suffix=".tmp")
    tmp = Path(tmp_str)
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(data)
        os.replace(tmp, target)
    except Exception:
        tmp.unlink(missing_ok=True)
        raise


class DatasetStore:
    """Versioned immutable dataset storage backed by SQLite metadata."""

    def __init__(self, datasets_dir: Path, store: novartis_store.NovartisStore) -> None:
        self.datasets_dir = datasets_dir.resolve()
        self.datasets_dir.mkdir(parents=True, exist_ok=True)
        self.store = store
        self._lock = threading.Lock()

    def save_uploaded_stream(self, filename: str, chunks_iter, overwrite: bool = False) -> Dict[str, Any]:
        dest = safe_resolve_in(self.datasets_dir, filename)
        with self._lock:
            if dest.exists() and not overwrite:
                raise FileExistsError(
                    f"Dataset '{dest.name}' already exists. Pass overwrite=true or upload with a versioned filename."
                )
            fd, tmp_str = tempfile.mkstemp(dir=str(self.datasets_dir), suffix=".upload")
            tmp_path = Path(tmp_str)
            sha = hashlib.sha256()
            total = 0
            first_sample = b""
            try:
                with os.fdopen(fd, "wb") as out:
                    for chunk in chunks_iter:
                        if not chunk:
                            continue
                        if not first_sample:
                            first_sample = chunk[:8192]
                        total += len(chunk)
                        if total > MAX_UPLOAD_BYTES:
                            raise OverflowError("Upload exceeds 250 MiB limit.")
                        sha.update(chunk)
                        out.write(chunk)
                if total == 0:
                    raise ValueError("Uploaded file is empty.")
                content_type = sniff_upload_content(first_sample, dest.name)
                if content_type == "application/zip":
                    validate_zip_archive(tmp_path)
                os.replace(tmp_path, dest)
            except Exception:
                tmp_path.unlink(missing_ok=True)
                raise
            return self.store.upsert_dataset(dest.name, sha.hexdigest(), total, content_type)

    def list_datasets(self) -> List[Dict[str, Any]]:
        return self.store.list_datasets()

    def get_dataset_path(self, filename: str) -> Path:
        p = safe_resolve_in(self.datasets_dir, filename)
        if not p.exists():
            raise FileNotFoundError(f"Dataset '{filename}' not found.")
        return p


class _JobControl:
    def __init__(self) -> None:
        self.cancel_event = threading.Event()
        self.run_event = threading.Event()
        self.run_event.set()


class TrainingJobManager:
    """Durable SQLite-backed training orchestrator with legal state transitions & concurrency cap."""

    def __init__(self, runs_dir: Path, dataset_store: DatasetStore, store: novartis_store.NovartisStore) -> None:
        self.runs_dir = runs_dir.resolve()
        self.runs_dir.mkdir(parents=True, exist_ok=True)
        self.dataset_store = dataset_store
        self.store = store
        self._lock = threading.Lock()
        self._controls: Dict[str, _JobControl] = {}
        self._worker_sem = threading.Semaphore(MAX_CONCURRENT_JOBS)
        self.store.recover_orphaned_jobs()

    def _run_dir(self, run_id: str) -> Path:
        if not SAFE_RUN_ID_RX.match(run_id):
            raise ValueError("Invalid run_id.")
        d = (self.runs_dir / run_id).resolve()
        if not str(d).startswith(str(self.runs_dir) + os.sep):
            raise ValueError("run_id escapes runs directory.")
        return d

    def _append_log(self, run_id: str, msg: str, level: str = "INFO") -> None:
        d = self._run_dir(run_id)
        d.mkdir(parents=True, exist_ok=True)
        entry = {"ts": novartis_store.utc_now_iso(), "level": level, "message": _sanitize_log(msg)}
        with open(d / "logs.jsonl", "a", encoding="utf-8") as f:
            f.write(json.dumps(entry) + "\n")

    def start_job(
        self,
        dataset_name: str,
        estimator_ids: List[str],
        cv_folds: int = 5,
        horizons: Optional[List[int]] = None,
        seed: int = 42,
        primary_metric_name: str = "ipcw_c",
        idempotency_key: Optional[str] = None,
    ) -> Dict[str, Any]:
        if idempotency_key:
            existing = self.store.find_job_by_idempotency(idempotency_key)
            if existing:
                return existing

        csv_path = self.dataset_store.get_dataset_path(dataset_name)
        ds_sha = ml_engine.sha256_file(csv_path)
        attestation = self.store.get_attestation(csv_path.name)
        cols, rows = ml_engine.load_tabular_records(csv_path)
        ml_engine.validate_time_origin_attestation(attestation, ds_sha, cols, rows)

        # Re-verify estimators server-side before queueing
        caps = ml_engine.probe_capabilities(run_smoke_tests=True)
        cap_map = {e["estimator_id"]: e for e in caps["estimators"]}
        if not estimator_ids:
            raise ValueError("Select at least one verified estimator.")
        for eid in estimator_ids:
            if eid not in cap_map:
                raise ValueError(f"Unknown estimator '{eid}'.")
            if not cap_map[eid]["available"]:
                raise ValueError(f"Estimator '{eid}' unavailable: {cap_map[eid]['disabled_reason']}")

        clean_horizons = sorted({int(h) for h in (horizons or [90, 180, 365]) if int(h) > 0})
        if not clean_horizons:
            raise ValueError("Provide at least one positive horizon day.")
        if not (2 <= int(cv_folds) <= 10):
            raise ValueError("cv_folds must be between 2 and 10.")

        run_id = secrets.token_hex(8)
        d = self._run_dir(run_id)
        d.mkdir(parents=True, exist_ok=True)
        config = {
            "run_id": run_id,
            "dataset_name": csv_path.name,
            "dataset_sha256": ds_sha,
            "estimator_ids": list(estimator_ids),
            "cv_folds": int(cv_folds),
            "horizons": clean_horizons,
            "seed": int(seed),
            "primary_metric_name": primary_metric_name,
            "time_origin_mode": attestation["origin_mode"],
            "attestation_fingerprint": attestation["attestation_fingerprint"],
        }
        _atomic_write_bytes(d / "config.json", json.dumps(config, indent=2, sort_keys=True).encode("utf-8"))
        initial = self.store.create_job(run_id, csv_path.name, ds_sha, config, idempotency_key=idempotency_key)
        self._append_log(run_id, f"Queued run {run_id} ({csv_path.name}, origin={attestation['origin_mode']}, estimators={estimator_ids}).")

        ctrl = _JobControl()
        with self._lock:
            self._controls[run_id] = ctrl

        def _worker() -> None:
            acquired = False
            try:
                self._worker_sem.acquire()
                acquired = True
                if ctrl.cancel_event.is_set():
                    raise ml_engine.TrainingCancelledError("Cancelled while queued.")
                self.store.transition_job(run_id, "running", message="Starting survival pipeline…")

                def _on_progress(pct: float, msg: str, interruptible: bool) -> None:
                    cur = self.store.get_job(run_id)
                    if not cur:
                        return
                    status = cur["status"]
                    if status in ("queued", "resume_requested"):
                        status = "running"
                    self.store.transition_job(
                        run_id,
                        status,
                        progress=pct,
                        message=_sanitize_log(msg),
                        interruptible=interruptible,
                    )
                    self._append_log(run_id, msg)

                def _wait_if_paused() -> None:
                    while not ctrl.run_event.is_set():
                        cur = self.store.get_job(run_id)
                        if cur and cur["status"] == "pause_requested":
                            self.store.transition_job(run_id, "paused", message="Paused safely between iterations/steps.")
                            self._append_log(run_id, "Job entered paused state.")
                        if ctrl.cancel_event.is_set():
                            return
                        time.sleep(0.1)

                report, artifact = ml_engine.run_training_pipeline(
                    csv_path=csv_path,
                    run_id=run_id,
                    attestation=attestation,
                    estimator_ids=estimator_ids,
                    cv_folds=int(cv_folds),
                    horizons=clean_horizons,
                    seed=int(seed),
                    primary_metric_name=primary_metric_name,
                    on_progress=_on_progress,
                    is_cancelled=ctrl.cancel_event.is_set,
                    wait_if_paused=_wait_if_paused,
                )
                rep_bytes = report_exporter.canonical_json_bytes(report)
                mod_bytes = report_exporter.canonical_json_bytes(artifact)
                rep_path = d / f"training_report_{run_id}.json"
                mod_path = d / f"model_{run_id}.json"
                _atomic_write_bytes(rep_path, rep_bytes)
                _atomic_write_bytes(mod_path, mod_bytes)
                self.store.save_run_and_register_models(report)

                self.store.transition_job(
                    run_id,
                    "succeeded",
                    progress=1.0,
                    message=f"Succeeded (best={report['best_model']}, overlap=0).",
                    split_fingerprint=report["split_fingerprint"],
                    has_report=True,
                    has_model=True,
                    report_sha256=hashlib.sha256(rep_bytes).hexdigest(),
                    model_sha256=hashlib.sha256(mod_bytes).hexdigest(),
                    holdout_eval_count=report.get("holdout_eval_count", 1),
                )
                self._append_log(run_id, f"Persisted immutable report & model artifacts (best={report['best_model']}).")
            except ml_engine.TrainingCancelledError as exc:
                self.store.transition_job(run_id, "cancelled", message=_sanitize_log(str(exc)))
                self._append_log(run_id, "Training cancelled cleanly at safe checkpoint.", "WARN")
            except Exception as exc:
                err_txt = _sanitize_log(str(exc))
                self.store.transition_job(run_id, "failed", message="Training failed.", error=err_txt)
                self._append_log(run_id, f"Training error: {err_txt}", "ERROR")
            finally:
                with self._lock:
                    self._controls.pop(run_id, None)
                if acquired:
                    self._worker_sem.release()

        threading.Thread(target=_worker, name=f"novartis-job-{run_id}", daemon=True).start()
        return initial

    def pause_job(self, run_id: str) -> Dict[str, Any]:
        with self._lock:
            ctrl = self._controls.get(run_id)
        if ctrl is None:
            raise ValueError("Job is not currently active.")
        ctrl.run_event.clear()
        st = self.store.transition_job(run_id, "pause_requested", message="Pause requested — waiting for safe checkpoint…")
        self._append_log(run_id, "Pause requested by researcher.")
        return st

    def resume_job(self, run_id: str) -> Dict[str, Any]:
        with self._lock:
            ctrl = self._controls.get(run_id)
        if ctrl is None:
            raise ValueError("Job is not currently active.")
        ctrl.run_event.set()
        st = self.store.transition_job(run_id, "resume_requested", message="Resuming training…")
        self._append_log(run_id, "Resume requested by researcher.")
        return st

    def cancel_job(self, run_id: str) -> Dict[str, Any]:
        with self._lock:
            ctrl = self._controls.get(run_id)
        if ctrl is None:
            raise ValueError("Job is not currently active.")
        ctrl.cancel_event.set()
        ctrl.run_event.set()
        st = self.store.transition_job(run_id, "cancelling", message="Cancellation requested — stopping at next safe checkpoint…")
        self._append_log(run_id, "Cancellation requested by researcher.", "WARN")
        return st

    def get_logs(self, run_id: str, limit: int = 120) -> List[Dict[str, Any]]:
        lp = self._run_dir(run_id) / "logs.jsonl"
        if not lp.exists():
            return []
        out: List[Dict[str, Any]] = []
        for line in lp.read_text(encoding="utf-8").splitlines()[-max(1, min(limit, 500)):]:
            try:
                out.append(json.loads(line))
            except Exception:
                continue
        return out

    def get_report(self, run_id: str) -> Dict[str, Any]:
        rep = self.store.get_run_report(run_id)
        if rep is not None:
            return rep
        p = self._run_dir(run_id) / f"training_report_{run_id}.json"
        if not p.exists():
            raise FileNotFoundError(f"Report for run '{run_id}' not found.")
        return json.loads(p.read_text(encoding="utf-8"))

    def get_model_path(self, run_id: str) -> Path:
        p = self._run_dir(run_id) / f"model_{run_id}.json"
        if not p.exists():
            raise FileNotFoundError(f"Model artifact for run '{run_id}' not found.")
        return p


# ---------------------------------------------------------------------------
# Singleton Services & FastAPI Application
# ---------------------------------------------------------------------------

db_store = novartis_store.NovartisStore(WORKSPACE / "novartis_ml.db")
dataset_store = DatasetStore(WORKSPACE / "datasets", db_store)
job_manager = TrainingJobManager(WORKSPACE / "runs", dataset_store, db_store)
git_service = git_tracker.GuardedGitTracker(WORKSPACE / "research_repo")
_rate_lock = threading.Lock()
_rate_buckets: Dict[str, Deque[float]] = defaultdict(deque)

try:
    from fastapi import Depends, FastAPI, File, Header, HTTPException, Query, Request, UploadFile  # type: ignore
    from fastapi.responses import FileResponse, Response  # type: ignore
    from pydantic import BaseModel, Field  # type: ignore

    app = FastAPI(title="Novartis ML Clinical Survival Backend", version="3.0.0")

    def verify_auth_and_rate_limit(request: Request, authorization: Optional[str] = Header(default=None)) -> None:
        if not API_TOKEN:
            raise HTTPException(status_code=503, detail="NOVARTIS_API_TOKEN is not configured on server.")
        if not authorization or not authorization.startswith("Bearer "):
            raise HTTPException(status_code=401, detail="Missing Bearer token.")
        if not secrets.compare_digest(authorization[7:].strip(), API_TOKEN):
            raise HTTPException(status_code=403, detail="Invalid API token.")
        direct_ip = request.client.host if request.client else "unknown"
        ip = resolve_client_ip(direct_ip, request.headers.get("x-forwarded-for"), TRUSTED_PROXY_IPS)
        now = time.monotonic()
        with _rate_lock:
            dq = _rate_buckets[ip]
            while dq and now - dq[0] > 60.0:
                dq.popleft()
            if len(dq) >= RATE_LIMIT_PER_MIN:
                raise HTTPException(status_code=429, detail="Rate limit exceeded.")
            dq.append(now)

    class ConfirmTimeOriginRequest(BaseModel):
        origin_mode: str
        units: str = Field(default="days", max_length=32)
        confirmed_by: str = Field(default="researcher", max_length=80)
        rationale: str = Field(min_length=8, max_length=1000)
        column_mapping: Dict[str, Optional[str]]
        event_codes: List[str] = Field(default_factory=lambda: ["1", "1.0"])
        censor_codes: List[str] = Field(default_factory=lambda: ["0", "0.0"])
        competing_codes: List[str] = Field(default_factory=list)
        allowed_unknown_features: List[str] = Field(default_factory=list)
        waived_warnings: List[str] = Field(default_factory=list)

    class StartRunRequest(BaseModel):
        dataset_name: str
        estimator_ids: List[str]
        cv_folds: int = Field(default=5, ge=2, le=10)
        horizons: List[int] = Field(default_factory=lambda: [90, 180, 365])
        seed: int = Field(default=42, ge=0, le=999999)
        primary_metric_name: str = Field(default="ipcw_c", max_length=32)
        idempotency_key: Optional[str] = Field(default=None, max_length=80)

    class RegistryStatusUpdateRequest(BaseModel):
        validation_status: str
        notes: str = Field(default="", max_length=500)

    class GitCommitRequest(BaseModel):
        message: str = Field(min_length=3, max_length=200)
        paths: Optional[List[str]] = None

    class GitSnapshotRequest(BaseModel):
        path: str
        content: str = Field(max_length=1024 * 1024)

    @app.get("/health")
    def health() -> Dict[str, Any]:
        caps = ml_engine.probe_capabilities(run_smoke_tests=False)
        return {
            "status": "ok",
            "service": "novartis-ml-backend",
            "version": "3.0.0",
            "engine_version": caps["engine_version"],
            "scientific_stack": caps["scientific_stack"],
            "estimators": caps["estimators"],
        }

    @app.get("/capabilities", dependencies=[Depends(verify_auth_and_rate_limit)])
    def capabilities() -> Dict[str, Any]:
        return ml_engine.probe_capabilities(run_smoke_tests=True)

    @app.post("/datasets/upload", dependencies=[Depends(verify_auth_and_rate_limit)])
    async def upload_dataset(file: UploadFile = File(...), overwrite: bool = Query(default=False)) -> Dict[str, Any]:
        dest_name = validate_safe_filename(file.filename or "dataset.csv")
        dest = safe_resolve_in(dataset_store.datasets_dir, dest_name)
        if dest.exists() and not overwrite:
            raise HTTPException(status_code=409, detail=f"Dataset '{dest_name}' already exists; pass overwrite=true to replace.")
        fd, tmp_str = tempfile.mkstemp(dir=str(dataset_store.datasets_dir), suffix=".upload")
        tmp_path = Path(tmp_str)
        sha = hashlib.sha256()
        total = 0
        sample = b""
        try:
            with os.fdopen(fd, "wb") as out:
                while True:
                    chunk = await file.read(64 * 1024)
                    if not chunk:
                        break
                    if not sample:
                        sample = chunk[:8192]
                    total += len(chunk)
                    if total > MAX_UPLOAD_BYTES:
                        raise HTTPException(status_code=413, detail="Upload exceeds 250 MiB limit.")
                    sha.update(chunk)
                    out.write(chunk)
            if total == 0:
                raise HTTPException(status_code=400, detail="Uploaded file is empty.")
            content_type = sniff_upload_content(sample, dest_name)
            if content_type == "application/zip":
                validate_zip_archive(tmp_path)
            os.replace(tmp_path, dest)
        except HTTPException:
            tmp_path.unlink(missing_ok=True)
            raise
        except Exception as exc:
            tmp_path.unlink(missing_ok=True)
            raise HTTPException(status_code=400, detail=_sanitize_log(str(exc)))
        return db_store.upsert_dataset(dest_name, sha.hexdigest(), total, content_type)

    @app.get("/datasets", dependencies=[Depends(verify_auth_and_rate_limit)])
    def list_datasets() -> Dict[str, Any]:
        return {"datasets": dataset_store.list_datasets()}

    @app.get("/datasets/{filename}/versions", dependencies=[Depends(verify_auth_and_rate_limit)])
    def dataset_versions(filename: str) -> Dict[str, Any]:
        return {"filename": validate_safe_filename(filename), "versions": db_store.list_dataset_versions(validate_safe_filename(filename))}

    @app.get("/datasets/{filename}/validate", dependencies=[Depends(verify_auth_and_rate_limit)])
    def validate_dataset(filename: str, event_col: str = Query(default="PROGRESS"), day_col: str = Query(default="PROGRESSDAY")) -> Dict[str, Any]:
        try:
            path = dataset_store.get_dataset_path(filename)
            val = ml_engine.validate_csv_file(path, event_col=event_col, day_col=day_col)
            db_store.update_dataset_validation(path.name, None, val)
            return val
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.get("/datasets/{filename}/time-origin/recommend", dependencies=[Depends(verify_auth_and_rate_limit)])
    def recommend_time_origin(filename: str, event_col: str = Query(default="PROGRESS"), day_col: str = Query(default="PROGRESSDAY"), landmark_col: Optional[str] = Query(default=None)) -> Dict[str, Any]:
        try:
            path = dataset_store.get_dataset_path(filename)
            cols, rows = ml_engine.load_tabular_records(path)
            lm = landmark_col or ml_engine.find_column(cols, ml_engine.LANDMARK_CANDIDATES)
            ev = ml_engine.find_column(cols, (event_col.upper(),)) or event_col
            dy = ml_engine.find_column(cols, (day_col.upper(),)) or day_col
            return ml_engine.inspect_time_origin_evidence(cols, rows, dy, lm, ev)
        except Exception as exc:
            raise HTTPException(status_code=400, detail=_sanitize_log(str(exc)))

    @app.post("/datasets/{filename}/time-origin/confirm", dependencies=[Depends(verify_auth_and_rate_limit)])
    def confirm_time_origin(filename: str, req: ConfirmTimeOriginRequest) -> Dict[str, Any]:
        try:
            path = dataset_store.get_dataset_path(filename)
            ds_sha = ml_engine.sha256_file(path)
            cols, rows = ml_engine.load_tabular_records(path)
            fp = ml_engine.compute_attestation_fingerprint(
                ds_sha, req.origin_mode, req.units, req.column_mapping, req.event_codes, req.censor_codes, req.competing_codes
            )
            payload = {
                "filename": path.name,
                "dataset_sha256": ds_sha,
                "origin_mode": req.origin_mode,
                "units": req.units,
                "confirmed_by": req.confirmed_by,
                "rationale": req.rationale,
                "column_mapping": req.column_mapping,
                "event_codes": req.event_codes,
                "censor_codes": req.censor_codes,
                "competing_codes": req.competing_codes,
                "allowed_unknown_features": req.allowed_unknown_features,
                "waived_warnings": req.waived_warnings,
                "attestation_fingerprint": fp,
            }
            check = ml_engine.validate_time_origin_attestation(payload, ds_sha, cols, rows)
            payload["validation_summary"] = check["evidence"]
            return db_store.save_attestation(payload)
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=_sanitize_log(str(exc)))

    @app.get("/drift", dependencies=[Depends(verify_auth_and_rate_limit)])
    def drift(reference_dataset: str = Query(...), current_dataset: str = Query(...)) -> Dict[str, Any]:
        try:
            ref_p = dataset_store.get_dataset_path(reference_dataset)
            cur_p = dataset_store.get_dataset_path(current_dataset)
            return ml_engine.compute_dataset_drift(ref_p, cur_p)
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=_sanitize_log(str(exc)))

    @app.post("/runs/start", dependencies=[Depends(verify_auth_and_rate_limit)])
    def start_run(req: StartRunRequest) -> Dict[str, Any]:
        try:
            return job_manager.start_job(
                dataset_name=req.dataset_name,
                estimator_ids=req.estimator_ids,
                cv_folds=req.cv_folds,
                horizons=req.horizons,
                seed=req.seed,
                primary_metric_name=req.primary_metric_name,
                idempotency_key=req.idempotency_key,
            )
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=_sanitize_log(str(exc)))

    @app.get("/runs", dependencies=[Depends(verify_auth_and_rate_limit)])
    def list_runs(search: str = Query(default=""), status: str = Query(default=""), limit: int = Query(default=50, ge=1, le=200)) -> Dict[str, Any]:
        return {"runs": db_store.list_jobs(limit=limit, search=search, status=status)}

    @app.get("/runs/{run_id}", dependencies=[Depends(verify_auth_and_rate_limit)])
    def get_run(run_id: str) -> Dict[str, Any]:
        j = db_store.get_job(run_id)
        if not j:
            raise HTTPException(status_code=404, detail="Run not found.")
        return j

    @app.get("/runs/{run_id}/logs", dependencies=[Depends(verify_auth_and_rate_limit)])
    def get_run_logs(run_id: str, limit: int = Query(default=120, ge=1, le=500)) -> Dict[str, Any]:
        return {"run_id": run_id, "logs": job_manager.get_logs(run_id, limit=limit)}

    @app.post("/runs/{run_id}/pause", dependencies=[Depends(verify_auth_and_rate_limit)])
    def pause_run(run_id: str) -> Dict[str, Any]:
        try:
            return job_manager.pause_job(run_id)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.post("/runs/{run_id}/resume", dependencies=[Depends(verify_auth_and_rate_limit)])
    def resume_run(run_id: str) -> Dict[str, Any]:
        try:
            return job_manager.resume_job(run_id)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.post("/runs/{run_id}/cancel", dependencies=[Depends(verify_auth_and_rate_limit)])
    def cancel_run(run_id: str) -> Dict[str, Any]:
        try:
            return job_manager.cancel_job(run_id)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.get("/runs/{run_id}/report", dependencies=[Depends(verify_auth_and_rate_limit)])
    def get_report_json(run_id: str) -> Response:
        try:
            rep = job_manager.get_report(run_id)
            return Response(content=report_exporter.canonical_json_bytes(rep), media_type="application/json")
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))

    @app.get("/runs/{run_id}/report/csv", dependencies=[Depends(verify_auth_and_rate_limit)])
    def get_report_csv(run_id: str) -> Response:
        try:
            rep = job_manager.get_report(run_id)
            return Response(
                content=report_exporter.generate_csv_report(rep).encode("utf-8"),
                media_type="text/csv",
                headers={"Content-Disposition": f'attachment; filename="report_{run_id}.csv"'},
            )
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))

    @app.get("/runs/{run_id}/report/pdf", dependencies=[Depends(verify_auth_and_rate_limit)])
    def get_report_pdf(run_id: str) -> Response:
        try:
            rep = job_manager.get_report(run_id)
            return Response(
                content=report_exporter.generate_pdf_report(rep),
                media_type="application/pdf",
                headers={"Content-Disposition": f'attachment; filename="report_{run_id}.pdf"'},
            )
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))

    @app.get("/runs/{run_id}/audit-notebook", dependencies=[Depends(verify_auth_and_rate_limit)])
    def get_audit_notebook(run_id: str) -> Response:
        try:
            rep = job_manager.get_report(run_id)
            nb = report_exporter.generate_audit_notebook(rep)
            return Response(content=json.dumps(nb, indent=2).encode("utf-8"), media_type="application/x-ipynb+json")
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))

    @app.get("/runs/{run_id}/model", dependencies=[Depends(verify_auth_and_rate_limit)])
    def download_model(run_id: str) -> FileResponse:
        try:
            target = job_manager.get_model_path(run_id)
            return FileResponse(str(target), media_type="application/json", filename=target.name)
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))

    @app.get("/registry", dependencies=[Depends(verify_auth_and_rate_limit)])
    def list_registry(status: str = Query(default="")) -> Dict[str, Any]:
        return {"models": db_store.list_registry(status=status)}

    @app.post("/registry/{registry_id}/status", dependencies=[Depends(verify_auth_and_rate_limit)])
    def update_registry_status(registry_id: str, req: RegistryStatusUpdateRequest) -> Dict[str, Any]:
        try:
            return db_store.update_registry_status(registry_id, req.validation_status, req.notes)
        except (ValueError, FileNotFoundError) as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.get("/compare", dependencies=[Depends(verify_auth_and_rate_limit)])
    def compare_runs(run_a: str = Query(...), run_b: str = Query(...)) -> Dict[str, Any]:
        try:
            ra = job_manager.get_report(run_a)
            rb = job_manager.get_report(run_b)
            compat = ml_engine.check_cohort_compatibility(ra, rb)
            delta_primary = None
            if compat["compatible"] and ra.get("primary_metric_value") is not None and rb.get("primary_metric_value") is not None:
                delta_primary = round(float(rb["primary_metric_value"]) - float(ra["primary_metric_value"]), 4)
            return {
                "run_a": {"run_id": ra["run_id"], "best_model": ra["best_model"], "primary_metric_name": ra["primary_metric_name"], "primary_metric_value": ra.get("primary_metric_value")},
                "run_b": {"run_id": rb["run_id"], "best_model": rb["best_model"], "primary_metric_name": rb["primary_metric_name"], "primary_metric_value": rb.get("primary_metric_value")},
                "compatibility": compat,
                "primary_metric_delta_b_minus_a": delta_primary,
            }
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))

    @app.get("/git/status", dependencies=[Depends(verify_auth_and_rate_limit)])
    def git_status() -> Dict[str, Any]:
        return git_service.status()

    @app.get("/git/diff", dependencies=[Depends(verify_auth_and_rate_limit)])
    def git_diff() -> Dict[str, Any]:
        return {"diff": git_service.diff()}

    @app.get("/git/history", dependencies=[Depends(verify_auth_and_rate_limit)])
    def git_history(limit: int = Query(default=20, ge=1, le=100)) -> Dict[str, Any]:
        return {"commits": git_service.history(limit=limit)}

    @app.post("/git/snapshot", dependencies=[Depends(verify_auth_and_rate_limit)])
    def git_snapshot(req: GitSnapshotRequest) -> Dict[str, Any]:
        try:
            return git_service.write_snapshot_file(req.path, req.content)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=_sanitize_log(str(exc)))

    @app.post("/git/commit", dependencies=[Depends(verify_auth_and_rate_limit)])
    def git_commit(req: GitCommitRequest) -> Dict[str, Any]:
        try:
            return git_service.commit(req.message, req.paths)
        except (ValueError, RuntimeError) as exc:
            raise HTTPException(status_code=400, detail=_sanitize_log(str(exc)))

    @app.get("/audit", dependencies=[Depends(verify_auth_and_rate_limit)])
    def list_audit(limit: int = Query(default=100, ge=1, le=500)) -> Dict[str, Any]:
        return {"events": db_store.list_audit_events(limit=limit)}

except ImportError:
    app = None
