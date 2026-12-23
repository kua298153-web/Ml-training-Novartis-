"""Hardened FastAPI Backend & Persistent Job Orchestrator for Novartis ML.

Security controls:
- Constant-time Bearer token auth on all protected routes (secrets.compare_digest).
- Trusted-proxy handling for X-Forwarded-For: honors forwarded client IPs ONLY
  when the direct peer IP is in NOVARTIS_TRUSTED_PROXIES (default: 127.0.0.1, ::1).
- Dataset overwrite protection (HTTP 409 unless overwrite=true) + SHA-256 versioning
  in datasets_manifest.json.
- Bounded streaming file uploads (250 MiB limit) via tempfile.mkstemp + try/finally cleanup.
- Safe ZIP validation rejecting path traversal, symlinks, compression bombs, and member overflow.
- Real background survival ML training worker executing novartis_ml_engine.run_training_pipeline
  with persistent state.json, logs.jsonl, training_report_{run_id}.json, and model_{run_id}.json.
- Startup crash recovery marking orphaned active runs as 'interrupted'.
- Zero patient identifiers (USUBJID) or tokens logged in structured server logs.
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
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Deque, Dict, List, Optional, Set

# Ensure sibling novartis_ml_engine.py is importable whether launched via uvicorn or unittest
_THIS_DIR = str(Path(__file__).resolve().parent)
if _THIS_DIR not in sys.path:
    sys.path.insert(0, _THIS_DIR)

import novartis_ml_engine as ml_engine  # noqa: E402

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
RATE_LIMIT_PER_MIN = 120
SAFE_NAME_RX = re.compile(r"^[A-Za-z0-9._-]{1,128}$")
SAFE_RUN_ID_RX = re.compile(r"^[A-Za-z0-9_-]{1,64}$")
ALLOWED_MODELS = {"CoxPH_Ridge", "XGBoost_Survival_Cox", "RandomSurvivalForest"}


def _utc_now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def resolve_client_ip(
    direct_ip: str,
    x_forwarded_for: Optional[str],
    trusted_proxies: Set[str] = TRUSTED_PROXY_IPS,
) -> str:
    """Only honor X-Forwarded-For when direct TCP peer is an explicitly trusted proxy."""
    peer = (direct_ip or "unknown").strip()
    if x_forwarded_for and peer in trusted_proxies:
        hops = [h.strip() for h in x_forwarded_for.split(",") if h.strip()]
        # Walk right-to-left skipping trusted proxies to find the first untrusted client IP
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


def _atomic_write_json(target: Path, payload: Dict[str, Any]) -> None:
    fd, tmp_str = tempfile.mkstemp(dir=str(target.parent), suffix=".tmp")
    tmp = Path(tmp_str)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(payload, f, indent=2, sort_keys=True)
        os.replace(tmp, target)
    except Exception:
        tmp.unlink(missing_ok=True)
        raise


class DatasetStore:
    """Versioned dataset storage preventing silent overwrites."""

    def __init__(self, datasets_dir: Path) -> None:
        self.datasets_dir = datasets_dir.resolve()
        self.datasets_dir.mkdir(parents=True, exist_ok=True)
        self.manifest_path = self.datasets_dir / "datasets_manifest.json"
        self._lock = threading.Lock()

    def _load_manifest(self) -> Dict[str, Any]:
        if not self.manifest_path.exists():
            return {}
        try:
            with open(self.manifest_path, "r", encoding="utf-8") as f:
                return json.load(f)
        except Exception:
            return {}

    def _save_manifest(self, data: Dict[str, Any]) -> None:
        _atomic_write_json(self.manifest_path, data)

    def save_uploaded_stream(
        self,
        filename: str,
        chunks_iter,
        overwrite: bool = False,
    ) -> Dict[str, Any]:
        dest = safe_resolve_in(self.datasets_dir, filename)
        with self._lock:
            if dest.exists() and not overwrite:
                raise FileExistsError(
                    f"Dataset '{dest.name}' already exists. Pass overwrite=true or upload with a new versioned filename."
                )
            fd, tmp_str = tempfile.mkstemp(dir=str(self.datasets_dir), suffix=".upload")
            tmp_path = Path(tmp_str)
            sha = hashlib.sha256()
            total = 0
            try:
                with os.fdopen(fd, "wb") as out:
                    for chunk in chunks_iter:
                        if not chunk:
                            continue
                        total += len(chunk)
                        if total > MAX_UPLOAD_BYTES:
                            raise OverflowError("Upload exceeds 250 MiB limit.")
                        sha.update(chunk)
                        out.write(chunk)
                if dest.name.lower().endswith(".zip"):
                    validate_zip_archive(tmp_path)
                os.replace(tmp_path, dest)
            except Exception:
                tmp_path.unlink(missing_ok=True)
                raise

            manifest = self._load_manifest()
            prev_ver = int(manifest.get(dest.name, {}).get("version", 0))
            meta = {
                "filename": dest.name,
                "size_bytes": total,
                "sha256": sha.hexdigest(),
                "version": prev_ver + 1,
                "uploaded_at": _utc_now_iso(),
            }
            manifest[dest.name] = meta
            self._save_manifest(manifest)
            return meta

    def list_datasets(self) -> List[Dict[str, Any]]:
        manifest = self._load_manifest()
        items: List[Dict[str, Any]] = []
        for p in sorted(self.datasets_dir.iterdir()):
            if not p.is_file() or p.name.endswith((".upload", ".tmp")) or p.name == self.manifest_path.name:
                continue
            meta = manifest.get(p.name, {})
            items.append({
                "filename": p.name,
                "size_bytes": p.stat().st_size,
                "sha256": meta.get("sha256", ""),
                "version": int(meta.get("version", 1)),
                "uploaded_at": meta.get("uploaded_at", ""),
            })
        return items

    def get_dataset_path(self, filename: str) -> Path:
        p = safe_resolve_in(self.datasets_dir, filename)
        if not p.exists():
            raise FileNotFoundError(f"Dataset '{filename}' not found.")
        return p


class _JobControl:
    def __init__(self) -> None:
        self.cancel_event = threading.Event()
        self.run_event = threading.Event()
        self.run_event.set()  # set = running, cleared = paused


class TrainingJobManager:
    """Real persistent survival ML training orchestrator with Pause/Resume/Cancel & crash recovery."""

    def __init__(self, runs_dir: Path, dataset_store: DatasetStore) -> None:
        self.runs_dir = runs_dir.resolve()
        self.runs_dir.mkdir(parents=True, exist_ok=True)
        self.dataset_store = dataset_store
        self._lock = threading.Lock()
        self._controls: Dict[str, _JobControl] = {}
        self._threads: Dict[str, threading.Thread] = {}
        self.recover_orphaned_jobs()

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
        entry = {"ts": _utc_now_iso(), "level": level, "message": msg}
        with open(d / "logs.jsonl", "a", encoding="utf-8") as f:
            f.write(json.dumps(entry) + "\n")

    def _write_state(self, run_id: str, state: Dict[str, Any]) -> None:
        d = self._run_dir(run_id)
        d.mkdir(parents=True, exist_ok=True)
        state["updated_at"] = _utc_now_iso()
        _atomic_write_json(d / "state.json", state)

    def recover_orphaned_jobs(self) -> int:
        recovered = 0
        for child in self.runs_dir.iterdir():
            if not child.is_dir():
                continue
            sp = child / "state.json"
            if not sp.exists():
                continue
            try:
                state = json.loads(sp.read_text(encoding="utf-8"))
                if state.get("status") in ("queued", "running", "paused"):
                    state["status"] = "interrupted"
                    state["message"] = "Server restarted before job completed."
                    state["error"] = "Job interrupted by backend restart."
                    _atomic_write_json(sp, state)
                    self._append_log(child.name, "Job marked interrupted after server restart.", "WARN")
                    recovered += 1
            except Exception:
                continue
        return recovered

    def start_job(
        self,
        dataset_name: str,
        cv_folds: int = 5,
        horizons: Optional[List[int]] = None,
        models: Optional[List[str]] = None,
        seed: int = 42,
        event_col: str = "PROGRESS",
        day_col: str = "PROGRESSDAY",
    ) -> Dict[str, Any]:
        csv_path = self.dataset_store.get_dataset_path(dataset_name)
        chosen_models = [m for m in (models or ["CoxPH_Ridge", "XGBoost_Survival_Cox", "RandomSurvivalForest"]) if m in ALLOWED_MODELS]
        if not chosen_models:
            raise ValueError(f"Select at least one valid model from: {sorted(ALLOWED_MODELS)}")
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
            "cv_folds": int(cv_folds),
            "horizons": clean_horizons,
            "models": chosen_models,
            "seed": int(seed),
            "event_col": event_col,
            "day_col": day_col,
            "created_at": _utc_now_iso(),
        }
        _atomic_write_json(d / "config.json", config)
        initial_state = {
            "run_id": run_id,
            "dataset_name": csv_path.name,
            "status": "queued",
            "progress": 0.0,
            "message": "Queued for real patient-grouped survival training…",
            "error": None,
            "has_report": False,
            "has_model": False,
            "report_sha256": None,
            "model_sha256": None,
            "created_at": config["created_at"],
            "updated_at": config["created_at"],
        }
        self._write_state(run_id, initial_state)
        self._append_log(run_id, f"Queued run {run_id} for {csv_path.name} (folds={cv_folds}, seed={seed}).")

        ctrl = _JobControl()
        with self._lock:
            self._controls[run_id] = ctrl

        def _worker() -> None:
            cur = dict(initial_state)
            try:
                cur["status"] = "running"
                self._write_state(run_id, cur)

                def _on_progress(pct: float, msg: str) -> None:
                    cur["progress"] = round(min(max(pct, 0.0), 1.0), 4)
                    cur["message"] = msg
                    if ctrl.run_event.is_set() and not ctrl.cancel_event.is_set():
                        cur["status"] = "running"
                    self._write_state(run_id, cur)
                    self._append_log(run_id, msg)

                def _wait_if_paused() -> None:
                    while not ctrl.run_event.is_set():
                        if ctrl.cancel_event.is_set():
                            return
                        time.sleep(0.15)

                report, artifact = ml_engine.run_training_pipeline(
                    csv_path=csv_path,
                    run_id=run_id,
                    cv_folds=int(cv_folds),
                    horizons=clean_horizons,
                    models=chosen_models,
                    seed=int(seed),
                    event_col=event_col,
                    day_col=day_col,
                    on_progress=_on_progress,
                    is_cancelled=ctrl.cancel_event.is_set,
                    wait_if_paused=_wait_if_paused,
                )

                report_path = d / f"training_report_{run_id}.json"
                model_path = d / f"model_{run_id}.json"
                _atomic_write_json(report_path, report)
                _atomic_write_json(model_path, artifact)

                cur["status"] = "completed"
                cur["progress"] = 1.0
                cur["message"] = f"Completed (best model: {report['best_model']})."
                cur["has_report"] = True
                cur["has_model"] = True
                cur["report_sha256"] = ml_engine.sha256_file(report_path)
                cur["model_sha256"] = ml_engine.sha256_file(model_path)
                self._write_state(run_id, cur)
                self._append_log(run_id, f"Saved report & model artifacts (best={report['best_model']}).")
            except ml_engine.TrainingCancelledError as exc:
                cur["status"] = "cancelled"
                cur["message"] = str(exc)
                cur["error"] = None
                self._write_state(run_id, cur)
                self._append_log(run_id, "Training cancelled cleanly.", "WARN")
            except Exception as exc:
                cur["status"] = "failed"
                cur["message"] = "Training failed."
                cur["error"] = str(exc)[:400]
                self._write_state(run_id, cur)
                self._append_log(run_id, f"Training error: {cur['error']}", "ERROR")
            finally:
                with self._lock:
                    self._controls.pop(run_id, None)
                    self._threads.pop(run_id, None)

        thread = threading.Thread(target=_worker, name=f"novartis-train-{run_id}", daemon=True)
        with self._lock:
            self._threads[run_id] = thread
        thread.start()
        return initial_state

    def get_state(self, run_id: str) -> Dict[str, Any]:
        sp = self._run_dir(run_id) / "state.json"
        if not sp.exists():
            raise FileNotFoundError(f"Run '{run_id}' not found.")
        return json.loads(sp.read_text(encoding="utf-8"))

    def list_runs(self) -> List[Dict[str, Any]]:
        out: List[Dict[str, Any]] = []
        for child in sorted(self.runs_dir.iterdir(), reverse=True):
            sp = child / "state.json"
            if child.is_dir() and sp.exists():
                try:
                    out.append(json.loads(sp.read_text(encoding="utf-8")))
                except Exception:
                    continue
        out.sort(key=lambda r: r.get("updated_at", ""), reverse=True)
        return out[:50]

    def get_logs(self, run_id: str, limit: int = 100) -> List[Dict[str, Any]]:
        lp = self._run_dir(run_id) / "logs.jsonl"
        if not lp.exists():
            raise FileNotFoundError(f"Logs for run '{run_id}' not found.")
        lines = lp.read_text(encoding="utf-8").splitlines()
        out: List[Dict[str, Any]] = []
        for line in lines[-max(1, min(limit, 500)) :]:
            try:
                out.append(json.loads(line))
            except Exception:
                continue
        return out

    def pause_job(self, run_id: str) -> Dict[str, Any]:
        with self._lock:
            ctrl = self._controls.get(run_id)
        if ctrl is None:
            raise ValueError("Job is not currently active.")
        ctrl.run_event.clear()
        st = self.get_state(run_id)
        st["status"] = "paused"
        st["message"] = "Paused by researcher."
        self._write_state(run_id, st)
        self._append_log(run_id, "Job paused by researcher.")
        return st

    def resume_job(self, run_id: str) -> Dict[str, Any]:
        with self._lock:
            ctrl = self._controls.get(run_id)
        if ctrl is None:
            raise ValueError("Job is not currently active.")
        ctrl.run_event.set()
        st = self.get_state(run_id)
        st["status"] = "running"
        st["message"] = "Resumed."
        self._write_state(run_id, st)
        self._append_log(run_id, "Job resumed by researcher.")
        return st

    def cancel_job(self, run_id: str) -> Dict[str, Any]:
        with self._lock:
            ctrl = self._controls.get(run_id)
        if ctrl is None:
            raise ValueError("Job is not currently active.")
        ctrl.cancel_event.set()
        ctrl.run_event.set()
        st = self.get_state(run_id)
        st["status"] = "cancelling"
        st["message"] = "Cancellation requested…"
        self._write_state(run_id, st)
        self._append_log(run_id, "Cancellation requested by researcher.", "WARN")
        return st

    def get_report_path(self, run_id: str) -> Path:
        p = self._run_dir(run_id) / f"training_report_{run_id}.json"
        if not p.exists():
            raise FileNotFoundError(f"Report for run '{run_id}' not found.")
        return p

    def get_model_path(self, run_id: str) -> Path:
        p = self._run_dir(run_id) / f"model_{run_id}.json"
        if not p.exists():
            raise FileNotFoundError(f"Model artifact for run '{run_id}' not found.")
        return p


# ---------------------------------------------------------------------------
# FastAPI Application Wiring (loaded when fastapi is installed)
# ---------------------------------------------------------------------------

dataset_store = DatasetStore(WORKSPACE / "datasets")
job_manager = TrainingJobManager(WORKSPACE / "runs", dataset_store)
_rate_lock = threading.Lock()
_rate_buckets: Dict[str, Deque[float]] = defaultdict(deque)

try:
    from fastapi import Depends, FastAPI, File, Header, HTTPException, Query, Request, UploadFile  # type: ignore
    from fastapi.responses import FileResponse  # type: ignore
    from pydantic import BaseModel, Field  # type: ignore

    app = FastAPI(title="Novartis ML Backend", version="2.1.0")

    def verify_auth_and_rate_limit(
        request: Request,
        authorization: Optional[str] = Header(default=None),
    ) -> None:
        if not API_TOKEN:
            raise HTTPException(status_code=503, detail="NOVARTIS_API_TOKEN is not configured on server.")
        if not authorization or not authorization.startswith("Bearer "):
            raise HTTPException(status_code=401, detail="Missing Bearer token.")
        provided = authorization[7:].strip()
        if not secrets.compare_digest(provided, API_TOKEN):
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

    class StartRunRequest(BaseModel):
        dataset_name: str
        cv_folds: int = Field(default=5, ge=2, le=10)
        horizons: List[int] = Field(default_factory=lambda: [90, 180, 365])
        models: List[str] = Field(default_factory=lambda: ["CoxPH_Ridge", "XGBoost_Survival_Cox", "RandomSurvivalForest"])
        seed: int = Field(default=42, ge=0, le=999999)
        event_col: str = Field(default="PROGRESS", max_length=64)
        day_col: str = Field(default="PROGRESSDAY", max_length=64)

    @app.get("/health")
    def health() -> Dict[str, Any]:
        return {
            "status": "ok",
            "service": "novartis-ml-backend",
            "version": "2.1.0",
            "engine_version": ml_engine.ENGINE_VERSION,
            "scientific_stack": {
                "numpy_pandas": ml_engine.HAS_PD_NP,
                "scipy": ml_engine.HAS_SCIPY,
                "lifelines": ml_engine.HAS_LIFELINES,
                "xgboost": ml_engine.HAS_XGBOOST,
            },
        }

    @app.post("/datasets/upload", dependencies=[Depends(verify_auth_and_rate_limit)])
    async def upload_dataset(
        file: UploadFile = File(...),
        overwrite: bool = Query(default=False),
    ) -> Dict[str, Any]:
        # Stream asynchronously into bounded temp file with SHA-256 verification
        dest_name = validate_safe_filename(file.filename or "dataset.csv")
        dest = safe_resolve_in(dataset_store.datasets_dir, dest_name)
        if dest.exists() and not overwrite:
            raise HTTPException(status_code=409, detail=f"Dataset '{dest_name}' already exists; pass overwrite=true to replace.")
        fd, tmp_str = tempfile.mkstemp(dir=str(dataset_store.datasets_dir), suffix=".upload")
        tmp_path = Path(tmp_str)
        sha = hashlib.sha256()
        total = 0
        try:
            with os.fdopen(fd, "wb") as out:
                while True:
                    chunk = await file.read(64 * 1024)
                    if not chunk:
                        break
                    total += len(chunk)
                    if total > MAX_UPLOAD_BYTES:
                        raise HTTPException(status_code=413, detail="Upload exceeds 250 MiB limit.")
                    sha.update(chunk)
                    out.write(chunk)
            if dest_name.lower().endswith(".zip"):
                validate_zip_archive(tmp_path)
            os.replace(tmp_path, dest)
        except HTTPException:
            tmp_path.unlink(missing_ok=True)
            raise
        except Exception as exc:
            tmp_path.unlink(missing_ok=True)
            raise HTTPException(status_code=400, detail=str(exc))
        manifest = dataset_store._load_manifest()
        prev_ver = int(manifest.get(dest_name, {}).get("version", 0))
        meta = {
            "filename": dest_name,
            "size_bytes": total,
            "sha256": sha.hexdigest(),
            "version": prev_ver + 1,
            "uploaded_at": _utc_now_iso(),
        }
        manifest[dest_name] = meta
        dataset_store._save_manifest(manifest)
        return meta

    @app.get("/datasets", dependencies=[Depends(verify_auth_and_rate_limit)])
    def list_datasets() -> Dict[str, Any]:
        return {"datasets": dataset_store.list_datasets()}

    @app.get("/datasets/{filename}/validate", dependencies=[Depends(verify_auth_and_rate_limit)])
    def validate_dataset(
        filename: str,
        event_col: str = Query(default="PROGRESS"),
        day_col: str = Query(default="PROGRESSDAY"),
    ) -> Dict[str, Any]:
        try:
            path = dataset_store.get_dataset_path(filename)
            return ml_engine.validate_csv_file(path, event_col=event_col, day_col=day_col)
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.post("/runs/start", dependencies=[Depends(verify_auth_and_rate_limit)])
    def start_run(req: StartRunRequest) -> Dict[str, Any]:
        try:
            return job_manager.start_job(
                dataset_name=req.dataset_name,
                cv_folds=req.cv_folds,
                horizons=req.horizons,
                models=req.models,
                seed=req.seed,
                event_col=req.event_col,
                day_col=req.day_col,
            )
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.get("/runs", dependencies=[Depends(verify_auth_and_rate_limit)])
    def list_runs() -> Dict[str, Any]:
        return {"runs": job_manager.list_runs()}

    @app.get("/runs/{run_id}", dependencies=[Depends(verify_auth_and_rate_limit)])
    def get_run_status(run_id: str) -> Dict[str, Any]:
        try:
            return job_manager.get_state(run_id)
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.get("/runs/{run_id}/logs", dependencies=[Depends(verify_auth_and_rate_limit)])
    def get_run_logs(run_id: str, limit: int = Query(default=100, ge=1, le=500)) -> Dict[str, Any]:
        try:
            return {"run_id": run_id, "logs": job_manager.get_logs(run_id, limit=limit)}
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.post("/runs/{run_id}/pause", dependencies=[Depends(verify_auth_and_rate_limit)])
    def pause_run(run_id: str) -> Dict[str, Any]:
        try:
            return job_manager.pause_job(run_id)
        except (FileNotFoundError, ValueError) as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.post("/runs/{run_id}/resume", dependencies=[Depends(verify_auth_and_rate_limit)])
    def resume_run(run_id: str) -> Dict[str, Any]:
        try:
            return job_manager.resume_job(run_id)
        except (FileNotFoundError, ValueError) as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.post("/runs/{run_id}/cancel", dependencies=[Depends(verify_auth_and_rate_limit)])
    def cancel_run(run_id: str) -> Dict[str, Any]:
        try:
            return job_manager.cancel_job(run_id)
        except (FileNotFoundError, ValueError) as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.get("/runs/{run_id}/report", dependencies=[Depends(verify_auth_and_rate_limit)])
    def download_report(run_id: str) -> FileResponse:
        try:
            target = job_manager.get_report_path(run_id)
            return FileResponse(str(target), media_type="application/json", filename=target.name)
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.get("/runs/{run_id}/model", dependencies=[Depends(verify_auth_and_rate_limit)])
    def download_model(run_id: str) -> FileResponse:
        try:
            target = job_manager.get_model_path(run_id)
            return FileResponse(str(target), media_type="application/json", filename=target.name)
        except FileNotFoundError as exc:
            raise HTTPException(status_code=404, detail=str(exc))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))

except ImportError:
    app = None  # Pure-Python DatasetStore/TrainingJobManager still usable for tests
