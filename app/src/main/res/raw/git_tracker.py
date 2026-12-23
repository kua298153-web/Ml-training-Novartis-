"""Guarded lightweight Git tracking for approved code, configs, and sanitized notebooks.

Security guarantees:
- Operates strictly inside an isolated research directory (never arbitrary paths).
- Uses an explicit extension allowlist AND a strict blocklist (.csv, .tsv, .zip, .db, .sqlite,
  .env, .jks, .keystore, .pkl, .joblib, .pt, .bin, etc.).
- Scans staged file content for bearer tokens, API keys, private keys, and patient ID patterns
  before permitting any commit.
- Never pushes to remote repositories or rewrites branch history.
"""

from __future__ import annotations

import os
import re
import subprocess
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

ALLOWED_EXTENSIONS = {".py", ".json", ".md", ".txt", ".yaml", ".yml", ".toml", ".ipynb"}
BLOCKED_EXTENSIONS = {
    ".csv", ".tsv", ".parquet", ".feather", ".xlsx", ".xls", ".zip", ".tar", ".gz",
    ".db", ".sqlite", ".sqlite3", ".env", ".jks", ".keystore", ".p12", ".pem", ".key",
    ".pkl", ".pickle", ".joblib", ".pt", ".pth", ".onnx", ".h5", ".bin",
}
BLOCKED_NAMES = {".env", "debug.keystore", "google-services.json", "novartis_secure_creds.xml"}
MAX_COMMIT_FILE_BYTES = 2 * 1024 * 1024  # 2 MiB per tracked file

SECRET_PATTERNS: List[Tuple[str, re.Pattern[str]]] = [
    ("private_key", re.compile(r"-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----")),
    ("bearer_token", re.compile(r"(?i)bearer\s+[A-Za-z0-9._~+/=-]{16,}")),
    ("api_key_assignment", re.compile(r"(?i)(api[_-]?key|secret|password|novartis_api_token)\s*[:=]\s*['\"]?[A-Za-z0-9._~+/=-]{16,}")),
    ("google_api_key", re.compile(r"AIza[0-9A-Za-z\-_]{35}")),
    ("aws_access_key", re.compile(r"AKIA[0-9A-Z]{16}")),
]

DEFAULT_GITIGNORE = """# Novartis ML guarded research repository exclusions
*.csv
*.tsv
*.parquet
*.zip
*.tar
*.gz
*.db
*.sqlite
*.sqlite3
.env
.env.*
*.jks
*.keystore
*.pem
*.key
*.pkl
*.joblib
*.pt
*.h5
workspace/
datasets/
"""


class GuardedGitTracker:
    """Safe local Git wrapper exposing status, diff, history, and content-scanned commits."""

    def __init__(self, repo_dir: Path) -> None:
        self.repo_dir = Path(repo_dir).resolve()
        self.repo_dir.mkdir(parents=True, exist_ok=True)
        self._ensure_initialized()

    def _run(self, args: List[str]) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["git", *args],
            cwd=str(self.repo_dir),
            capture_output=True,
            text=True,
            timeout=15,
            check=False,
        )

    def _ensure_initialized(self) -> None:
        if not (self.repo_dir / ".git").exists():
            self._run(["init", "-b", "main"])
            self._run(["config", "user.name", "Novartis ML Researcher"])
            self._run(["config", "user.email", "research@local.invalid"])
        gi = self.repo_dir / ".gitignore"
        if not gi.exists():
            gi.write_text(DEFAULT_GITIGNORE, encoding="utf-8")

    def _resolve_safe_rel(self, rel_path: str) -> Tuple[str, Path]:
        clean = rel_path.replace("\\", "/").lstrip("/")
        if not clean or ".." in Path(clean).parts:
            raise ValueError(f"Unsafe path rejected: {rel_path}")
        full = (self.repo_dir / clean).resolve()
        if not str(full).startswith(str(self.repo_dir) + os.sep):
            raise ValueError(f"Path escapes research repo: {rel_path}")
        return clean, full

    def inspect_candidate(self, rel_path: str) -> Optional[str]:
        """Return rejection reason if file is disallowed or contains secrets; None if safe."""
        try:
            clean, full = self._resolve_safe_rel(rel_path)
        except ValueError as exc:
            return str(exc)

        name_lower = full.name.lower()
        ext = full.suffix.lower()
        if name_lower in BLOCKED_NAMES or name_lower.startswith(".env"):
            return f"Blocked sensitive filename: {clean}"
        if ext in BLOCKED_EXTENSIONS:
            return f"Blocked data/binary/credential extension ({ext}): {clean}"
        if ext not in ALLOWED_EXTENSIONS and name_lower != ".gitignore":
            return f"Extension not in research allowlist ({ext or 'none'}): {clean}"
        if not full.exists() or not full.is_file():
            return f"File missing or not regular file: {clean}"
        if full.stat().st_size > MAX_COMMIT_FILE_BYTES:
            return f"File exceeds 2 MiB Git limit: {clean}"

        text = full.read_text(encoding="utf-8", errors="replace")
        for label, rx in SECRET_PATTERNS:
            if rx.search(text):
                return f"Secret scan blocked '{clean}' (matched {label})"
        # Extra check for raw patient identifiers inside notebook outputs
        if ext == ".ipynb" and '"outputs"' in text:
            if re.search(r'"output_type"\s*:\s*"(stream|execute_result|display_data)".{0,500}\b(SUBJ|PAT|PATIENT)[-_]?[0-9]{2,}', text, re.DOTALL | re.IGNORECASE):
                return f"Notebook output may contain patient identifier values: {clean}"
        return None

    def write_snapshot_file(self, rel_path: str, content: str) -> Dict[str, Any]:
        clean, full = self._resolve_safe_rel(rel_path)
        full.parent.mkdir(parents=True, exist_ok=True)
        full.write_text(content, encoding="utf-8")
        reason = self.inspect_candidate(clean)
        if reason is not None:
            full.unlink(missing_ok=True)
            raise ValueError(reason)
        return {"path": clean, "size_bytes": full.stat().st_size}

    def status(self) -> Dict[str, Any]:
        res = self._run(["status", "--porcelain=v1", "-uall"])
        entries: List[Dict[str, Any]] = []
        rejected: List[Dict[str, str]] = []
        for line in res.stdout.splitlines():
            if len(line) < 4:
                continue
            code = line[:2].strip()
            path = line[3:].strip()
            if path.startswith('"') and path.endswith('"'):
                path = path[1:-1]
            reason = self.inspect_candidate(path)
            if reason:
                rejected.append({"path": path, "reason": reason})
            else:
                entries.append({"path": path, "status": code or "modified"})
        branch = self._run(["rev-parse", "--abbrev-ref", "HEAD"]).stdout.strip() or "main"
        return {"branch": branch, "eligible": entries, "rejected": rejected}

    def diff(self) -> str:
        unstaged = self._run(["diff", "--no-color"]).stdout
        staged = self._run(["diff", "--cached", "--no-color"]).stdout
        combined = (staged + "\n" + unstaged).strip()
        return combined[:16000] if combined else "(No pending diffs)"

    def history(self, limit: int = 20) -> List[Dict[str, str]]:
        res = self._run(["log", f"-n{max(1, min(limit, 100))}", "--pretty=format:%H%x1f%h%x1f%aI%x1f%s"])
        if res.returncode != 0:
            return []
        items: List[Dict[str, str]] = []
        for line in res.stdout.splitlines():
            parts = line.split("\x1f")
            if len(parts) == 4:
                items.append({"sha": parts[0], "short_sha": parts[1], "date": parts[2], "message": parts[3]})
        return items

    def commit(self, message: str, paths: Optional[List[str]] = None) -> Dict[str, Any]:
        msg = (message or "").strip()
        if not msg:
            raise ValueError("Commit message is required.")
        st = self.status()
        candidates = paths if paths is not None else [e["path"] for e in st["eligible"]]
        if not candidates:
            raise ValueError("No eligible clean files to commit.")

        accepted: List[str] = []
        rejected: List[Dict[str, str]] = []
        for p in candidates:
            reason = self.inspect_candidate(p)
            if reason:
                rejected.append({"path": p, "reason": reason})
            else:
                accepted.append(p)
        if not accepted:
            raise ValueError("All candidate files rejected by security guard: " + "; ".join(r["reason"] for r in rejected))

        add_res = self._run(["add", "--", *accepted])
        if add_res.returncode != 0:
            raise RuntimeError(f"git add failed: {add_res.stderr.strip()}")
        commit_res = self._run(["commit", "-m", msg])
        if commit_res.returncode != 0:
            raise RuntimeError(f"git commit failed: {commit_res.stderr.strip() or commit_res.stdout.strip()}")
        head_sha = self._run(["rev-parse", "HEAD"]).stdout.strip()
        return {"commit_sha": head_sha, "message": msg, "committed": accepted, "rejected": rejected}
