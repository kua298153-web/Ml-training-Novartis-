# Novartis ML — Architecture, Clinical Methodology & Security Guide (v3.0.0)

> **Research-Use-Only Disclaimer**: This software is a research ML platform. It is **not** a cleared medical device, SaMD, or clinical decision-support system, and must **not** be used for patient diagnosis, prognosis, or treatment decisions.

## 1. System Architecture
- **Android Control Plane (`Kotlin` / Jetpack Compose / Material 3)** — manages encrypted backend credentials (`AndroidKeyStore` AES-256-GCM), bounded local CSV inspection, content-sniffed uploads, **explicit time-origin confirmation**, capability-gated training submission, durable run polling/search, landmark-specific evaluation inspection, calibration plots, versioned model registry, identical-cohort side-by-side comparison, PDF/CSV/JSON/Model/Audit-Notebook exports, lossless `.ipynb` v4.5+ editing, optional HTTPS/WSS Jupyter Server execution, guarded local Git commits, and a de-identified High-Thinking AI audit advisor (`gemini-4-carbon`, `ThinkingLevel.HIGH`, no `maxOutputTokens`).
- **FastAPI Backend (`app/src/main/res/raw/server.py`, v3.0.0)** — authoritative orchestrator enforcing constant-time Bearer auth (`secrets.compare_digest`), trusted-proxy IP resolution, rate limiting, content-sniffed bounded uploads (`250 MiB`), safe ZIP checks, HTTP 409 overwrite guards, concurrency limits (`NOVARTIS_MAX_CONCURRENT_JOBS`), idempotency keys, secret-redacted logs, and restart crash recovery.
- **SQLite WAL Store (`app/src/main/res/raw/novartis_store.py`)** — transactional durability via stdlib `sqlite3` across `schema_meta`, `datasets`, `dataset_versions`, `time_origin_attestations`, `jobs` (strict legal state machine), `runs`, `model_registry` (`research_internal_only` default), and `audit_events`.
- **Survival ML Engine (`app/src/main/res/raw/novartis_ml_engine.py`, v3.0.0)** — enforces:
  1. **Explicit time-origin gate** (`baseline_relative` vs `landmark_relative`) with statistical evidence inspection and user-attested rationale (never silently assumes or double-subtracts).
  2. **Exact landmark risk-set construction** without mutating raw records or collapsing repeated landmarks via `max(time)`/`any(event)`.
  3. **Feature-time provenance audit** comparing windowed timestamp features against `LANDMARK_DAY` (excludes `unknown` by default unless attested).
  4. **Honest estimator capability probing** (`probe_capabilities`) with startup/submission smoke tests and zero silent substitutions (`pure_python_cox_ridge_experimental`, `lifelines_coxph`, `xgboost_survival_cox`, `sksurv_rsf`).
  5. **Honest proportional-hazards status** (`not_performed` unless `lifelines` executes formal Schoenfeld residuals).
  6. **Censoring-aware evaluation**: Harrell C, Uno IPCW C, IPCW td-AUC, IPCW Brier, IBS, KM baseline skill, tertile calibration bins, patient-cluster bootstrap 95% CIs (valid/total counts), subgroup C-index (min patients/events), and non-causal coefficient attributions (`causal: false`).
  7. **Reference-based covariate drift** (PSI, two-sample KS, missingness delta) with non-causal caveat, and **6-field protocol compatibility checks** before displaying comparison deltas.
- **Pure-Python Exporters (`app/src/main/res/raw/report_exporter.py`)** — zero-dependency PDF 1.4 multi-page report generator, normalized CSV export, canonical deterministic JSON serializer, and reproducible `.ipynb` v4.5 audit notebook builder.
- **Guarded Local Git Tracker (`app/src/main/res/raw/git_tracker.py`)** — isolates version control to `WORKSPACE/research_repo`, allowlists clean code/configs/notebooks, blocks datasets/DBs/`.env`/keystores/model binaries, scans content for secrets and embedded patient-ID outputs, and never pushes remotely or rewrites history.

## 2. Backend REST API Contract (v3.0.0)
All endpoints except `/health` require `Authorization: Bearer <NOVARTIS_API_TOKEN>`.

| Method | Path | Purpose |
|---|---|---|
| `GET` | `/health` | Service & engine version + capability manifest |
| `GET` | `/capabilities` | Full smoke-tested estimator availability, versions, reasons, install hints |
| `GET` | `/datasets` / `/datasets/{name}/versions` | Versioned datasets + time-origin confirmation status |
| `POST` | `/datasets/upload?overwrite=false` | Content-sniffed 250 MiB upload (HTTP 409 overwrite guard; resets attestation) |
| `GET` | `/datasets/{name}/validate` | Technical quality score, findings, provenance, and origin recommendation |
| `GET` | `/datasets/{name}/time-origin/recommend` | Evidence-based `baseline_relative` vs `landmark_relative` recommendation |
| `POST` | `/datasets/{name}/time-origin/confirm` | Record user-attested time origin, schema mapping, and rationale |
| `GET` | `/drift?reference_dataset=&current_dataset=` | PSI, two-sample KS, missingness delta + non-causal caveat |
| `POST` | `/runs/start` | Launch idempotent durable survival job (re-checks attestation & estimators) |
| `GET` | `/runs` / `/runs/{id}` / `/runs/{id}/logs` | Searchable run history, state machine status, interruptibility flag, logs |
| `POST` | `/runs/{id}/pause` / `resume` / `cancel` | Cooperative checkpoint control |
| `GET` | `/runs/{id}/report` / `/report/csv` / `/report/pdf` / `/audit-notebook` / `/model` | Immutable exports & model artifact |
| `GET` | `/registry` / `POST /registry/{id}/status` | Model registry (`research_internal_only` default) |
| `GET` | `/compare?run_a=&run_b=` | Identical-cohort protocol verification & metric deltas |
| `GET` | `/git/status` / `/git/diff` / `/git/history` | Guarded local Git inspection |
| `POST` | `/git/snapshot` / `/git/commit` | Secret-scanned file snapshot & commit |
| `GET` | `/audit` | Structured audit event log |

## 3. Automated CI Matrix (`.github/workflows/ci.yml`)
1. **`python-minimal`**: Python 3.11 stdlib-only compile + `unittest` verifying honest disabled estimator states, pure-Python experimental baseline, SQLite store, PDF/CSV/JSON/notebook exports, drift, compatibility, and guarded Git.
2. **`python-full-scientific`**: Python 3.11 + pinned `requirements.txt` (`fastapi`, `numpy`, `pandas`, `scipy`, `lifelines`, `xgboost`, `scikit-learn`) testing genuine optional survival libraries.
3. **`android-build-test`**: JDK 17 running `./gradlew :app:assembleDebug :app:testDebugUnitTest`.

## 4. Security & Privacy Controls
- Encrypted credentials in `AndroidKeyStore` AES-256-GCM; `allowBackup="false"`; backup/extraction exclusions.
- Global cleartext block (`network_security_config.xml`); HTTPS/WSS required for remote FastAPI and Jupyter hosts.
- Client-side `ClinicalAiAdvisor.sanitizePromptForAi()` redacts bearer/API tokens, raw subject IDs (`SUBJ-001`, `PAT_1234`), and pasted multi-column CSV row dumps before invoking Firebase AI Logic.
- Zero raw patient identifiers (`USUBJID` values), CSV rows, or secrets in logs, reports, artifacts, Git commits, or AI prompts.

## 5. Setup & Known Environment Limits
- **Environment variables**: `NOVARTIS_API_TOKEN` (required; HTTP 503 if unset), `NOVARTIS_WORKSPACE` (default `./workspace`), `NOVARTIS_TRUSTED_PROXIES` (default `127.0.0.1,::1`), `NOVARTIS_MAX_CONCURRENT_JOBS` (default `2`), `NOVARTIS_PRINT_TOKEN` (`0` default).
- **Local container limits**: This cloud build environment provides Python 3.11.2 stdlib + `/usr/bin/git` + Gradle/JDK without `fastapi`, `uvicorn`, `pandas`, `numpy`, `scipy`, `lifelines`, `xgboost`, or `scikit-survival`, and cannot clone external GitHub URLs or run live ADB/emulator instrumentation. Run the full scientific and live backend/App Check checks in your target environment via the CI matrix above.
