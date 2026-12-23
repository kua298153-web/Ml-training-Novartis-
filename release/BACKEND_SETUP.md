# Novartis ML Backend Setup Guide (v3.0.0)

The **Novartis ML** Android app requires this FastAPI backend to perform genuine survival analysis, dataset ingestion, time-origin validation, capability probing, durable SQLite job tracking, model registry management, drift monitoring, and report/notebook exports. **No training is simulated on-device.**

## Bundle Contents

- `server.py` — FastAPI REST orchestrator (v3.0.0)
- `novartis_ml_engine.py` — Clinical survival ML engine (time-origin gate, landmark risk-set builder, leakage audit, honest capability probing, bootstrap CIs, calibration, drift, subgroup analysis)
- `novartis_store.py` — SQLite WAL persistence (datasets, dataset versions, time-origin attestations, durable job state machine, runs, model registry, audit log)
- `report_exporter.py` — Pure-Python PDF 1.4, CSV, canonical JSON, and `.ipynb` v4.5 audit notebook exporters
- `git_tracker.py` — Guarded local Git tracker (allowlists code/config/notebooks; blocks datasets, DBs, secrets, model binaries, and patient IDs in notebook outputs)
- `colab_kaggle_launcher.py` — Launcher script for Google Colab / Kaggle with pinned `cloudflared` tunnel support
- `requirements.txt` — Pinned Python 3.11+ dependencies
- `docs/ARCHITECTURE.md` — System architecture documentation
- `tests/test_novartis_ml_audit.py` — Automated backend & scientific integrity tests
- `.github/workflows/ci.yml` — Reference CI workflow

## Prerequisites

- **Python 3.11+**
- **Git** (optional; required only if using the guarded Git tracking endpoints)
- HTTPS reverse proxy (recommended for production: Caddy, Nginx, Traefik, or Cloud Run) or `cloudflared` tunnel for remote Colab/Kaggle sessions

## Local / Server Setup

```bash
# 1. Extract the backend bundle
unzip novartis-ml-backend-v3.0.0.zip -d novartis-ml-backend
cd novartis-ml-backend

# 2. Create and activate a virtual environment
python3.11 -m venv .venv
source .venv/bin/activate   # Windows: .venv\Scripts\activate

# 3. Install pinned dependencies
pip install --upgrade pip
pip install -r requirements.txt

# 4. Configure environment variables (do NOT commit secrets)
export NOVARTIS_API_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
export NOVARTIS_WORKSPACE="./workspace"
export NOVARTIS_TRUSTED_PROXIES="127.0.0.1,::1"
export NOVARTIS_MAX_CONCURRENT_JOBS="2"

# 5. Run the automated scientific & integrity test suite
python3 -m unittest discover -s tests -p "test_*.py" -v

# 6. Start the FastAPI server (bind to loopback behind your HTTPS reverse proxy)
uvicorn server:app --host 127.0.0.1 --port 8000
```

> **Note on optional survival libraries**: `lifelines` and `xgboost` are included in `requirements.txt` (permissive licenses). `scikit-survival` is commented out due to GPL-3.0 licensing—review obligations before enabling it. The backend honestly disables unavailable estimators via `probe_capabilities(run_smoke_tests=True)` and never silently substitutes estimators.

## Environment Variables

| Variable | Required | Default | Purpose |
| --- | --- | --- | --- |
| `NOVARTIS_API_TOKEN` | Yes (fails closed with HTTP 503 if unset) | *(empty)* | Bearer token required by the Android client |
| `NOVARTIS_WORKSPACE` | No | `./workspace` | Directory for SQLite DB, datasets, runs, artifacts, and exports |
| `NOVARTIS_TRUSTED_PROXIES` | No | `127.0.0.1,::1` | Comma-separated proxy IPs trusted for forwarded headers |
| `NOVARTIS_MAX_CONCURRENT_JOBS` | No | `2` | Maximum concurrent background training jobs |
| `NOVARTIS_PRINT_TOKEN` | No (Colab/Kaggle launcher only) | *(unset)* | Set to `1` temporarily when pairing a device, then clear output |

## Connecting the Android App

1. Expose `uvicorn` over **HTTPS** (e.g., behind Nginx/Caddy/Cloudflare Tunnel). The Android app enforces HTTPS globally via `network_security_config.xml` and only allows cleartext HTTP for explicit local development hosts (`localhost`, `127.0.0.1`, `10.0.2.2`).
2. Open **Novartis ML** on your Android device -> **Backend** screen.
3. Enter your HTTPS base URL (e.g., `https://ml.yourdomain.org`) and the `NOVARTIS_API_TOKEN` value.
4. Tap **Test Connection / Probe Capabilities** to verify server connectivity and actual installed estimator status.

## Colab / Kaggle Quick Launch

Upload the 6 Python files from this bundle to your Colab/Kaggle session, install `requirements.txt`, set `NOVARTIS_API_TOKEN` in Secrets (or temporarily set `NOVARTIS_PRINT_TOKEN=1`), and run:

```bash
python3 colab_kaggle_launcher.py
```

Copy the printed `https://*.trycloudflare.com` URL and token into the Android **Backend** screen.

## Research-Use-Only Notice

This backend and Android client are intended for **research and internal evaluation only** (`research_internal_only` default registry state). Do not use outputs for clinical diagnosis or patient treatment decisions without independent validation and regulatory clearance.
