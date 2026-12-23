"""Google Colab / Kaggle Hardened Backend Launcher.

Upload novartis_ml_engine.py, novartis_store.py, report_exporter.py, git_tracker.py,
server.py, and requirements.txt into the same folder, then run:
    !pip -q install -r requirements.txt

SECURITY NOTES:
- Uses PINNED cloudflared release 2026.12.2 and verifies official SHA-256 checksums
  for the detected CPU architecture (x86_64 or aarch64) before executing.
- Never trusts a preinstalled cloudflared binary blindly unless its SHA-256 matches
  the pinned official checksum.
- Binds uvicorn strictly to 127.0.0.1:8000 and sets NOVARTIS_TRUSTED_PROXIES=127.0.0.1,::1.
- Avoids writing raw API tokens into saved notebook cell outputs by default.
  Set NOVARTIS_PRINT_TOKEN=1 temporarily when first pairing a device, then clear cell output.
- Do NOT upload identifiable patient PHI/PII to public quick tunnels or shared notebooks.
"""

import hashlib
import os
import platform
import re
import secrets
import shutil
import stat
import subprocess
import time
import urllib.request
from typing import Dict, Optional, Tuple

CLOUDFLARED_VERSION = os.environ.get("CLOUDFLARED_VERSION", "2026.12.2").strip()

OFFICIAL_CHECKSUMS_2026_12_2: Dict[str, Tuple[str, str]] = {
    "amd64": (
        "cloudflared-linux-amd64",
        "758796d8fdea3c095a6899865e50a7a80b99d12d63a6e0e881ac14dcb1da51c2",
    ),
    "arm64": (
        "cloudflared-linux-arm64",
        "4dcab96c353485a9b7f3919c2762f2875560553469460c821a696b6f16e2d947",
    ),
}


def detect_arch_asset() -> Tuple[str, str]:
    machine = platform.machine().strip().lower()
    if machine in ("x86_64", "amd64"):
        arch = "amd64"
    elif machine in ("aarch64", "arm64"):
        arch = "arm64"
    else:
        raise RuntimeError(f"Unsupported CPU architecture for cloudflared: {machine}")

    asset_name, default_sha = OFFICIAL_CHECKSUMS_2026_12_2[arch]
    override_sha = os.environ.get("CLOUDFLARED_SHA256", "").strip().lower()
    if CLOUDFLARED_VERSION != "2026.12.2":
        return asset_name, override_sha
    return asset_name, (override_sha or default_sha)


def verify_file_sha256(path: str, expected_hex: str) -> bool:
    if not expected_hex or len(expected_hex) != 64 or not re.fullmatch(r"[0-9a-f]{64}", expected_hex):
        raise ValueError(
            "Refusing to execute unverified cloudflared binary. "
            "Set CLOUDFLARED_SHA256 to the official 64-char SHA-256 digest from "
            f"https://github.com/cloudflare/cloudflared/releases/tag/{CLOUDFLARED_VERSION}"
        )
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    actual = h.hexdigest().lower()
    if not secrets.compare_digest(actual, expected_hex):
        raise RuntimeError(
            f"cloudflared SHA-256 mismatch! expected={expected_hex} actual={actual}"
        )
    return True


def resolve_verified_cloudflared(dest_path: str = "./cloudflared") -> str:
    asset_name, expected_sha = detect_arch_asset()
    preinstalled: Optional[str] = shutil.which("cloudflared")
    if preinstalled:
        try:
            verify_file_sha256(preinstalled, expected_sha)
            return preinstalled
        except RuntimeError:
            print(
                f"WARNING: Preinstalled cloudflared at {preinstalled} failed SHA-256 check "
                f"against pinned {CLOUDFLARED_VERSION}; downloading verified release."
            )

    download_url = (
        f"https://github.com/cloudflare/cloudflared/releases/download/"
        f"{CLOUDFLARED_VERSION}/{asset_name}"
    )
    tmp_path = f"{dest_path}.download"
    try:
        urllib.request.urlretrieve(download_url, tmp_path)
        verify_file_sha256(tmp_path, expected_sha)
        os.replace(tmp_path, dest_path)
        mode = os.stat(dest_path).st_mode
        os.chmod(dest_path, mode | stat.S_IXUSR)
        return dest_path
    except Exception:
        if os.path.exists(tmp_path):
            os.remove(tmp_path)
        raise


def main() -> None:
    if os.path.exists("/content"):
        from google.colab import drive  # type: ignore

        drive.mount("/content/drive")
        workspace = "/content/drive/MyDrive/novartis_ml_workspace"
    else:
        workspace = "/kaggle/working/novartis_ml_workspace"

    os.makedirs(workspace, exist_ok=True)
    token = os.environ.get("NOVARTIS_API_TOKEN") or secrets.token_urlsafe(32)
    env = os.environ.copy()
    env["NOVARTIS_WORKSPACE"] = workspace
    env["NOVARTIS_API_TOKEN"] = token
    env["NOVARTIS_TRUSTED_PROXIES"] = "127.0.0.1,::1"

    cf_bin = resolve_verified_cloudflared("./cloudflared")

    uvicorn_proc = subprocess.Popen(
        ["uvicorn", "server:app", "--host", "127.0.0.1", "--port", "8000"],
        env=env,
    )
    cf_proc = subprocess.Popen(
        [cf_bin, "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:8000"],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
    )

    public_url = None
    try:
        for _ in range(40):
            line = cf_proc.stdout.readline() if cf_proc.stdout else ""
            m = re.search(r"https://[a-zA-Z0-9-]+\.trycloudflare\.com", line)
            if m:
                public_url = m.group(0)
                break
            time.sleep(0.5)

        print("================================================")
        print("NOVARTIS ML TRAINING MANAGER BACKEND READY")
        print(f"cloudflared: {CLOUDFLARED_VERSION} (SHA-256 verified)")
        print("Server URL :", public_url or "(check tunnel logs)")
        if os.environ.get("NOVARTIS_PRINT_TOKEN") == "1":
            print("API Token  :", token, "  [CLEAR OUTPUT AFTER COPYING]")
        else:
            print("API Token  : [HIDDEN — set NOVARTIS_API_TOKEN in Secrets or NOVARTIS_PRINT_TOKEN=1 once]")
        print("Reminder   : Do NOT send identifiable clinical PHI over public quick tunnels.")
        print("================================================")

        uvicorn_proc.wait()
    finally:
        for proc in (cf_proc, uvicorn_proc):
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    proc.kill()


if __name__ == "__main__":
    main()
