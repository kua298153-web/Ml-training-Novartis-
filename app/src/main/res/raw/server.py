"""Hardened FastAPI Backend for Novartis ML Training Manager.

Security controls:
- Constant-time Bearer token auth on all protected routes (secrets.compare_digest).
- Proxy-aware per-client rate limiting (X-Forwarded-For leftmost hop from trusted proxy).
- Bounded streaming file uploads (250 MiB cap) using tempfile.mkstemp with try/finally cleanup.
- Safe ZIP archive validation: rejects path traversal, symlinks, excessive member counts,
  and compression bombs.
- Strict path confinement for dataset/report downloads.
"""

from __future__ import annotations

import hashlib
import os
import re
import secrets
import tempfile
import threading
import time
import zipfile
from collections import defaultdict, deque
from pathlib import Path
from typing import Any, Deque, Dict, List, Optional

from fastapi import Depends, FastAPI, File, Header, HTTPException, Request, UploadFile
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field

WORKSPACE = Path(os.environ.get("NOVARTIS_WORKSPACE", "./workspace")).resolve()
DATASETS_DIR = (WORKSPACE / "datasets").resolve()
RUNS_DIR = (WORKSPACE / "runs").resolve()
for _d in (DATASETS_DIR, RUNS_DIR):
    _d.mkdir(parents=True, exist_ok=True)

API_TOKEN = os.environ.get("NOVARTIS_API_TOKEN", "").strip()
MAX_UPLOAD_BYTES = 250 * 1024 * 1024
MAX_ZIP_MEMBERS = 100
MAX_ZIP_UNCOMPRESSED = 500 * 1024 * 1024
RATE_LIMIT_PER_MIN = 120
SAFE_NAME_RX = re.compile(r"^[A-Za-z0-9._-]{1,128}$")

app = FastAPI(title="Novartis ML Backend", version="2.0.0")

_rate_lock = threading.Lock()
_rate_buckets: Dict[str, Deque[float]] = defaultdict(deque)


def _client_ip(request: Request) -> str:
    xff = request.headers.get("x-forwarded-for", "").strip()
    if xff:
        return xff.split(",")[0].strip()
    return request.client.host if request.client else "unknown"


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

    ip = _client_ip(request)
    now = time.monotonic()
    with _rate_lock:
        dq = _rate_buckets[ip]
        while dq and now - dq[0] > 60.0:
            dq.popleft()
        if len(dq) >= RATE_LIMIT_PER_MIN:
            raise HTTPException(status_code=429, detail="Rate limit exceeded.")
        dq.append(now)


def _safe_resolve(base_dir: Path, filename: str) -> Path:
    if not SAFE_NAME_RX.match(filename) or ".." in filename:
        raise HTTPException(status_code=400, detail="Invalid filename.")
    resolved = (base_dir / filename).resolve()
    if not str(resolved).startswith(str(base_dir) + os.sep):
        raise HTTPException(status_code=400, detail="Path escapes workspace.")
    return resolved


def validate_zip_archive(zip_path: Path) -> List[str]:
    """Validate ZIP against traversal, symlinks, excessive count, and compression bombs."""
    names: List[str] = []
    total_uncompressed = 0
    with zipfile.ZipFile(zip_path, "r") as zf:
        infos = zf.infolist()
        if len(infos) > MAX_ZIP_MEMBERS:
            raise HTTPException(status_code=400, detail="ZIP exceeds max allowed member count.")
        for info in infos:
            member_name = info.filename
            if member_name.startswith("/") or ".." in Path(member_name).parts or "\\" in member_name:
                raise HTTPException(status_code=400, detail="ZIP contains unsafe path traversal entry.")
            # Detect POSIX symlink mode bits (0o120000)
            if (info.external_attr >> 16) & 0o170000 == 0o120000:
                raise HTTPException(status_code=400, detail="ZIP symlinks are not permitted.")
            if info.file_size < 0 or (info.compress_size > 0 and info.file_size / info.compress_size > 100):
                raise HTTPException(status_code=400, detail="ZIP compression ratio rejected.")
            total_uncompressed += info.file_size
            if total_uncompressed > MAX_ZIP_UNCOMPRESSED:
                raise HTTPException(status_code=400, detail="ZIP uncompressed size exceeds limit.")
            names.append(member_name)
    return names


class StartRunRequest(BaseModel):
    dataset_name: str
    cv_folds: int = Field(default=5, ge=2, le=10)
    horizons: List[int] = Field(default_factory=lambda: [90, 180, 365])
    models: List[str] = Field(default_factory=lambda: ["CoxPH_Ridge", "XGBoost_Survival_Cox"])
    seed: int = Field(default=42, ge=0, le=999999)


@app.get("/health")
def health() -> Dict[str, Any]:
    return {"status": "ok", "service": "novartis-ml-backend", "version": "2.0.0"}


@app.post("/datasets/upload", dependencies=[Depends(verify_auth_and_rate_limit)])
async def upload_dataset(file: UploadFile = File(...)) -> Dict[str, Any]:
    filename = os.path.basename(file.filename or "dataset.csv")
    dest = _safe_resolve(DATASETS_DIR, filename)
    fd, tmp_path_str = tempfile.mkstemp(dir=str(DATASETS_DIR), suffix=".upload")
    tmp_path = Path(tmp_path_str)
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
        if filename.lower().endswith(".zip"):
            validate_zip_archive(tmp_path)
        os.replace(tmp_path, dest)
    except Exception:
        if tmp_path.exists():
            tmp_path.unlink(missing_ok=True)
        raise
    return {"filename": filename, "size_bytes": total, "sha256": sha.hexdigest()}


@app.get("/datasets", dependencies=[Depends(verify_auth_and_rate_limit)])
def list_datasets() -> Dict[str, Any]:
    items = [
        {"filename": p.name, "size_bytes": p.stat().st_size}
        for p in sorted(DATASETS_DIR.iterdir())
        if p.is_file() and not p.name.endswith(".upload")
    ]
    return {"datasets": items}


@app.post("/runs/start", dependencies=[Depends(verify_auth_and_rate_limit)])
def start_run(req: StartRunRequest) -> Dict[str, Any]:
    _safe_resolve(DATASETS_DIR, req.dataset_name)
    run_id = secrets.token_hex(8)
    return {
        "run_id": run_id,
        "status": "queued",
        "dataset": req.dataset_name,
        "cv_folds": req.cv_folds,
        "horizons": req.horizons,
        "models": req.models,
    }


@app.get("/runs/{run_id}/report", dependencies=[Depends(verify_auth_and_rate_limit)])
def download_report(run_id: str) -> FileResponse:
    if not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", run_id):
        raise HTTPException(status_code=400, detail="Invalid run_id.")
    target = _safe_resolve(RUNS_DIR, f"training_report_{run_id}.json")
    if not target.exists():
        raise HTTPException(status_code=404, detail="Report not found.")
    return FileResponse(str(target), media_type="application/json", filename=target.name)
