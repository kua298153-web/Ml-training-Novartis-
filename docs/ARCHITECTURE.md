# Novartis ML — Architecture, Methodology & Security Guide

## 1. System Architecture
- **Android Control Plane (Kotlin / Jetpack Compose / M3)** — manages encrypted backend credentials, dataset inspection/upload, experiment launch/monitoring/cancellation, genuine results review, research notebooks (`.ipynb` v4.5+), and an optional High-Thinking AI clinical audit advisor (Firebase AI Logic).
- **FastAPI Backend (`app/src/main/res/raw/server.py`)** — authoritative compute & job orchestrator. Enforces constant-time Bearer token authentication, trusted-proxy IP resolution, rate limiting, safe ZIP extraction, dataset versioning (HTTP 409 overwrite protection), and persistent threaded training jobs with crash recovery.
- **Clinical Survival ML Engine (`app/src/main/res/raw/novartis_ml_engine.py`, v2.1.0)** — executes genuine end-to-end training & evaluation with zero synthetic previews or hardcoded metrics.
  - Uses `lifelines` (`CoxPHFitter`, Schoenfeld PH rank test) and `xgboost` (`survival:cox`) when installed.
  - Also includes zero-dependency pure-Python mathematical survival estimators (`RidgeCoxModel` trained via Breslow partial log-likelihood, `SurvivalStumpEnsemble` bagged Nelson-Aalen log-rank forest, and `FoldPreprocessor`) so real training works in minimal Python 3.11+ environments (always tagging exact `backend` name in the report).
- **Secure Launcher (`app/src/main/res/raw/colab_kaggle_launcher.py`)** — provisions `cloudflared` pinned to `2026.12.2` with verified official `amd64`/`arm64` SHA-256 checksums, sets `NOVARTIS_TRUSTED_PROXIES=127.0.0.1,::1`, and suppresses raw bearer token printing unless `NOVARTIS_PRINT_TOKEN=1`.

## 2. Backend REST API Contract
All endpoints except `/health` require `Authorization: Bearer <NOVARTIS_API_TOKEN>`.

| Method | Path | Purpose |
|---|---|---|
| `GET` | `/health` | Engine version and scientific stack flags (`lifelines`, `xgboost`, `scipy`, `numpy_pandas`) |
| `GET` | `/datasets` | List uploaded datasets with SHA-256, version, size, upload timestamp |
| `POST` | `/datasets/upload?overwrite=false` | Bounded 250 MiB streaming CSV/ZIP upload (returns HTTP 409 if exists and `overwrite=false`) |
| `GET` | `/datasets/{filename}/validate` | Schema, patient-group, temporal-leakage, duplicate, and feature-exclusion audit |
| `POST` | `/runs/start` | Launch real background training run (`dataset_name`, `cv_folds`, `horizons`, `models`, `seed`) |
| `GET` | `/runs` | List persisted runs (newest first) |
| `GET` | `/runs/{run_id}` | Current run state, progress `[0..1]`, error, artifact hashes |
| `GET` | `/runs/{run_id}/logs?limit=100` | Structured `logs.jsonl` entries |
| `POST` | `/runs/{run_id}/pause` / `resume` / `cancel` | Cooperative job control checkpoints |
| `GET` | `/runs/{run_id}/report` | Download immutable `training_report_{run_id}.json` |
| `GET` | `/runs/{run_id}/model` | Download persisted `model_{run_id}.json` |

## 3. Clinical ML Methodology & Leakage Protections
- **Patient-level grouping**: All splits (train/holdout and CV folds) group by `USUBJID` (or equivalent identifier) with explicit `verify_zero_patient_overlap(...) == 0` assertions.
- **Split column audit**: Honors an existing `split` column *only* when all rows map cleanly and zero patients cross partitions; otherwise rejects it, logs the exact reason, and falls back to deterministic patient-grouped holdout.
- **Biomarker preservation vs outcome exclusion**: Protects valid clinical predictors (`PD_L1`, `PDL1_SCORE`, `PD_1`, `ECG_*`, `QTCF`) while excluding IDs, split metadata, targets, censoring/outcome fields (`PD_DATE`, `PD_STATUS`), and future/post-outcome columns.
- **Temporal leakage audit**: Flags rows where `LANDMARK_DAY`, `ECG_last_day`, or `ECG_first_day` exceed `PROGRESSDAY`.
- **In-fold preprocessing**: Median imputation, z-score scaling, and bounded one-hot encoding are fitted exclusively inside each training partition.
- **Metrics reported**:
  - Row/landmark and **patient-deduplicated** Harrell's C-index (never treating repeated landmarks as independent patients).
  - Patient-cluster bootstrap 95% confidence intervals.
  - Uno's IPCW C-index, O(N log N) IPCW time-dependent AUC, IPCW Brier score, and Integrated Brier Score (IBS).
  - Null Kaplan-Meier baseline IBS & Brier skill score (`1 - IBS / KM_IBS`).
  - Calibration tertile checks, proportional-hazards diagnostics (lifelines Schoenfeld rank test or Spearman rank proxy), subgroup C-index (`ARM`/`SEX`/`RACE`/`AGE_GROUP`), and real observed KM tertile survival curves.
- **Reproducibility**: Explicit random seed, dataset SHA-256, split fingerprint, engine version, and model artifacts persisted per run under `workspace/runs/{run_id}/`.

## 4. Security & Privacy Controls
- **Credentials**: Stored encrypted via `AndroidKeyStore` AES-256-GCM (`KeystoreCredentialStore.kt`) with automatic legacy plaintext purge.
- **Backups**: `android:allowBackup="false"` plus explicit exclusions in `backup_rules.xml` and `data_extraction_rules.xml` for `novartis_secure_creds.xml`, App Check debug store, and `research_notebooks`.
- **Transport**: Global cleartext block in `network_security_config.xml`; HTTPS/WSS enforced on both FastAPI and Jupyter remote clients (HTTP/WS allowed only for `localhost`, `127.0.0.1`, `::1`, `10.0.2.2`).
- **Trusted Proxy Rate Limiting**: `resolve_client_ip()` honors `X-Forwarded-For` *only* when the direct peer IP is in `NOVARTIS_TRUSTED_PROXIES`.
- **Safe Archives & Bounded I/O**: ZIP uploads reject path traversal, symlinks, compression ratio > 100, > 100 members, and > 500 MiB uncompressed. Notebook imports cap reads at 10 MiB (`readBoundedBytes`).
- **Notebook Safety**: Lossless `nbformat` v4.5+ parsing with no unrestricted local shell execution; HTML/SVG outputs are flagged/isolated rather than executed. Remote Jupyter execution correlates both `execute_reply` and `iopub status: idle` by `parent_header.msg_id` and redacts bearer/token strings from logs/outputs.
- **PHI / Privacy Rule**: Raw patient IDs (`USUBJID`), CSV rows, and tokens are never written to reports, server logs, model artifacts, or AI prompts. Do **not** upload identifiable clinical PHI over public quick tunnels (`trycloudflare.com`) or unapproved Colab/Kaggle environments.

## 5. Backend Deployment & Environment Variables
1. Create a Python 3.11+ virtualenv and install dependencies from `requirements.txt` (note: `scikit-survival` is intentionally commented out due to GPL-3.0 licensing).
2. Configure environment variables (never commit real secrets):
   - `NOVARTIS_API_TOKEN` — strong random bearer token (required; server returns HTTP 503 if unset).
   - `NOVARTIS_WORKSPACE` — persistent storage directory (default `./workspace`).
   - `NOVARTIS_TRUSTED_PROXIES` — comma-separated trusted reverse-proxy IPs (default `127.0.0.1,::1`).
   - `NOVARTIS_PRINT_TOKEN` — set to `1` only when intentionally displaying the launcher token on a private console.
3. Run: `uvicorn server:app --host 127.0.0.1 --port 8000` behind TLS (reverse proxy or pinned `cloudflared` tunnel).

## 6. Firebase AI Logic & Known Environment Limitations
- **AI Advisor**: Configured via Firebase AI Logic (`gemini-4-carbon`, `ThinkingLevel.HIGH`, no `maxOutputTokens`) with Firebase App Check (`RecaptchaAppCheckProviderFactory` for release, debug provider for debug builds). Requires Firebase App Check enforcement verification and billing monitoring before broad production release.
- **Container Limitations**: Verification in this build environment runs on Python 3.11.2 stdlib only (`fastapi`, `uvicorn`, `pandas`, `numpy`, `scipy`, `lifelines`, and `xgboost` are not preinstalled). Live FastAPI HTTP route tests, `lifelines.CoxPHFitter` / Schoenfeld tests, `xgboost` `survival:cox` runs, and live streaming-emulator/Firebase App Check round-trips should be executed in the target deployment environment.
