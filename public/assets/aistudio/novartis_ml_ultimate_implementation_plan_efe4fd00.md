# Novartis ML — Ultimate Consolidated Implementation Plan

**Version:** 2.0 — consolidated implementation specification  
**Product:** Novartis ML Clinical Survival Research Workbench  
**Scope:** Android application, Python/FastAPI backend, clinical survival-analysis engine, optional remote Jupyter service, experiment registry, reporting, lightweight Git tracking, security, CI, and release verification.

## 0. Mission and non-negotiable outcome

Upgrade the existing Novartis ML application into a coherent, genuinely working, scientifically defensible research platform for breast-cancer progression and progression-free survival (PFS) research. This is an implementation mandate, not a request for a mock-up, a proposal, or disconnected sample files. The finished workflow must allow a researcher to import a dataset, validate its structure and clinical semantics, confirm its time origin, audit prediction-time feature availability, configure a defensible survival experiment, launch and control genuine model training, inspect correctly defined evaluation results, compare reproducible runs, register models, review dataset drift where meaningful, use a secure research workbench, and export traceable reports from the Android application.

The engineering team must correct the existing defects rather than preserve them for backward compatibility when they threaten scientific validity, security, or correctness. Preserve working features and user data; make recoverable backups or use a new branch before risky changes. Prefer incremental changes and clear interfaces over a gratuitous rewrite. The application must never fabricate training progress, metrics, model capabilities, successful test results, validation status, or deployment readiness.

**Four product decisions are locked and must not be asked again:**
1. **Time origin:** Auto-inspect and recommend, but require explicit user confirmation of baseline-relative versus landmark-relative time before training. Statistical heuristics and column names are supporting evidence, never proof of clinical meaning.
2. **Estimator availability:** Use the hybrid honest approach. Disable unavailable or incompatible estimators and explain why; keep independently verified estimators available; allow an experimental alternative only under its real, explicit name after tests. Never silently substitute one algorithm for another.
3. **Reporting and reproducibility:** Deliver PDF, CSV, and JSON reports, model registry, experiment tracking and comparison, reference-based drift analysis, and automated CI checks.
4. **Workbench:** Integrate focused notebook editing, remote Jupyter, bounded dataset preview, privacy-safe aggregate-only AI methodology assistance, and lightweight Git history/diffs/commits with strong data and secret protections. Do not turn the application into a full IDE.

## 1. Repository discovery and baseline protection

Use `https://github.com/kua298153-web/Ml-training-Novartis-` as the primary application baseline. Inspect `https://github.com/kua298153-web/Ml-training/` for original ML logic and `https://github.com/kua298153-web/Vs-codroid-/` for reusable notebook/workbench patterns. Inspect any available archives as references, not as a reason to overwrite newer repository files. Resolve the exact repository state, branch, commit, and file versions before editing. If a repository or archive is inaccessible, state that precisely and proceed only with accessible source; never imply that inaccessible code was inspected.

Before implementation:
- Map the complete Android, backend, ML engine, notebook/Jupyter, storage, configuration, and CI architecture.
- Identify all entry points, API contracts, model implementations, job state transitions, data schemas, dependency declarations, tests, and release configurations.
- Trace each user-visible Android action to the backend operation and persisted result it is supposed to represent.
- Search for synthetic/mock training, fabricated metrics, placeholder controls, stub estimators, silent exception fallbacks, unsafe file handling, hard-coded credentials, and inconsistent environment variables.
- Create a recoverable branch or backup and record the baseline commit and working-tree state. Never discard or overwrite user work.
- Maintain a concise observed error–fix record as `(original error or failed approach, verified fix)`; record only failures actually observed and fixes actually verified.

Do not claim a full-repository review if only selected files were available. Every completion statement must identify the inspected files, command, test, or runtime evidence supporting it.

## 2. Scientific protocol: define the estimand before code

This is the highest-priority workstream. Do not implement survival-time arithmetic until the dataset's clinical definitions and prediction target are explicit. Create a versioned experiment protocol containing:
- The clinical endpoint: progression, death, or the exact protocol-defined PFS composite; identify which event codes count as events and which are censoring or competing events.
- The time origin and units; the definitions of baseline date, landmark date, event date, censoring date, and follow-up date.
- The prediction question and target population at each landmark; the precise eligibility rule and prediction horizon(s).
- The prediction unit: patient, patient-landmark episode, or another clearly justified unit.
- The censoring assumptions and the method used to estimate the censoring distribution for IPCW metrics.
- The intended model structure across landmarks: separate landmark-specific models, a justified pooled landmark model, or another defensible approach. State how landmark is represented and how dependence among repeated episodes is handled.
- The analysis population, exclusion rules, missing-data policy, subgroup definitions, and prespecified primary metric/model-selection rule.

If the dataset documentation does not establish a required definition, do not guess. The application must expose a blocking configuration/validation requirement and explain what evidence is missing. Never convert an ambiguous column into an event or censoring time by guessing.

### 2.1 Time-origin gate and survival-time construction

Support two explicit interpretations:

**A. Baseline-relative times.** If the observed event/censoring time is measured from baseline, a landmark at day `s` can only define a prediction cohort among patients who remain eligible and event-free at `s` under the endpoint definition. For an eligible patient with observed baseline-relative follow-up `Y = min(T, C)` and event indicator `Delta`, remaining observed follow-up is `Y - s`; this is valid only after verifying `Y > s`, the event/censoring definitions, and that the event has not already occurred before the landmark. Patients with an event before or at the landmark must not be treated as future at-risk observations. Patients censored before the landmark are not known to remain at risk at that landmark and must be handled according to the prespecified eligibility rules, not silently retained.

**B. Landmark-relative times.** If each row already stores time remaining from that row's landmark to event/censoring, do not subtract landmark day again. Verify row-level semantics and consistency with event/censor dates or other source metadata where available.

The app must preserve immutable raw values and create separate derived analysis fields with a complete transformation log. Every dataset version must record the selected origin, who/when confirmed it, source documentation or rationale, units, column mapping, validation checks, exclusions, and derived-field formulas. A dataset change, mapping change, landmark definition change, event definition change, or time-origin change invalidates prior confirmation and requires revalidation.

Auto-detection may display evidence such as date arithmetic consistency, value ranges, landmark spacing, missingness, and row-level contradictions. It must not automatically decide clinical meaning. If evidence conflicts, training is blocked until the user resolves the ambiguity with documented support.

### 2.2 Repeated landmarks and patient dependence

Repeated patient-landmark rows are not independent patients. Patient-grouped train/test splitting alone does not solve within-patient dependence or define a valid survival estimand. The engine must:
- Construct each landmark's eligible risk set independently and report exclusions and counts at every landmark.
- Prevent a patient from crossing training, validation, cross-validation, and final-test partitions.
- Never count pre-landmark events as post-landmark events.
- Keep landmark-specific outcomes and risk sets visible; do not combine rows into a fabricated patient-level survival record using maximum follow-up, any-event, or mean-risk shortcuts.
- Choose and document a valid strategy for fitting across repeated episodes. Separate landmark models are acceptable when appropriate. A pooled/stacked model is acceptable only with a defensible model specification, correct risk-set construction, landmark representation/stratification where required, and a stated method for within-patient dependence. If the selected estimator cannot account for the required dependence, disclose the limitation and use an appropriate alternative design or sensitivity analysis rather than claiming independence.
- Use patient-cluster bootstrap for uncertainty when resampling is appropriate; resample patients and retain their eligible landmark rows together. Do not resample rows independently.
- Report both the number of unique patients and the number of eligible patient-landmark episodes.
- Do not present a pooled row-level metric as a patient-level metric. Any aggregate across landmarks must be prespecified, justified, and accompanied by landmark-specific results.

### 2.3 Feature-time provenance and temporal leakage

Every predictor must have a defined source, measurement timestamp or observation window, derivation logic, and availability time. Validate that the feature was available by the prediction landmark. For windowed/aggregated features, validate the full input interval and ensure no post-landmark records contributed. Derived features inherit the latest contributing timestamp and provenance. If availability cannot be verified, mark the feature `unknown` and exclude it by default from a leakage-safe experiment unless the user supplies defensible provenance. Do not infer safety merely because a measurement predates progression or censoring; the cutoff is the prediction landmark.

The leakage audit must cover labels, identifiers, event/censor dates, future measurements, post-outcome variables, target proxies, duplicate-derived features, preprocessing, feature selection, imputation, scaling, and tuning. Store machine-readable findings and a human-readable audit report. A changed feature mapping or landmark definition triggers a new audit. Blocking leakage findings prevent training; waivable warnings require a recorded reason and must remain visible in every report.

## 3. Cohort construction, splitting, and preprocessing

- Make the patient identifier mapping explicit and validate uniqueness/consistency. Never use patient IDs as predictors.
- Build the final holdout split at the patient level before any data-dependent preprocessing, feature selection, or tuning. Where scientifically appropriate and sufficiently supported, balance event/censoring and trial/site distributions at the patient level. Report when this cannot be achieved because of sample size or event scarcity.
- Use grouped cross-validation with patient grouping. Use nested grouped CV for hyperparameter tuning where feasible. All learned preprocessing, imputation, encoding, scaling, feature selection, and tuning must be fitted only inside the relevant training fold.
- Keep the final holdout untouched until all model and hyperparameter choices are frozen. Access it once for the final evaluation; log the evaluation event and prevent it from becoming a tuning target.
- Prevent leakage through duplicate patient records, repeated landmarks, derived variables, cohort joins, temporal joins, and normalization across splits.
- Avoid event-stratification routines that split rows rather than patients. If event-aware grouped partitioning is infeasible, report the imbalance and use a defensible alternative rather than silently relaxing patient grouping.
- Validate folds for minimum event counts and metric estimability. Do not report undefined metrics as zero or silently omit failed folds. Provide fold-level reasons, aggregate only valid prespecified folds, and state when evidence is insufficient.
- Freeze and persist split membership fingerprints without exposing identifiers. A comparison requiring identical evaluation cohorts must verify the actual cohort/split fingerprint, not merely dataset filename or hash.

## 4. Survival estimators and capability management

Implement and enable only estimators that are genuinely present, compatible, and functionally tested in the active environment:
- Cox proportional hazards with a clearly identified implementation and documented regularization/assumptions.
- Genuine Random Survival Forest using a validated survival-tree algorithm and correct terminal-node survival estimation; a stump ensemble is not RSF.
- XGBoost survival only with a validated objective, correct event/censor encoding, tie handling, baseline hazard/survival estimation where absolute survival is reported, and checks that predicted risks/survival curves are mathematically coherent.
- Any built-in pure-Python baseline must be labelled precisely, marked experimental when appropriate, and have independently verified mathematical behavior and documented limitations.

Perform dependency/version/compatibility probes and estimator smoke tests at startup and again before job submission. The capability manifest must include exact estimator ID, display name, implementation, package and version, availability, self-test result, limitations, and reason/install guidance when disabled. Revalidate on the server; never trust the Android UI's capability state alone.

If a package is missing, incompatible, or fails a smoke test, disable that estimator and explain why; leave other verified models usable. An experimental alternative may be offered only under its actual name and only after tests. Never catch a broad exception and silently relabel a fallback as the requested algorithm. Preserve full exception context in safe internal logs and expose a sanitized actionable error to the user. A prediction-risk score is not an absolute survival probability; only report survival probabilities when the estimator's survival function and baseline estimation are properly supported and validated.

## 5. Evaluation, diagnostics, uncertainty, and scientific reporting

Implement and independently test, where estimable and appropriate:
- Harrell's concordance index and Uno's IPCW concordance index.
- Time-dependent AUC at prespecified horizons.
- IPCW Brier score and integrated Brier score over a prespecified supported time range.
- Horizon-specific calibration with censoring adjustment and calibration plots/tables.
- Kaplan–Meier or other appropriate reference baselines and clearly defined skill comparisons.
- Formal proportional-hazards diagnostics only when the required estimator/test and assumptions are available. Otherwise report `not performed`, `not applicable`, or a clearly named exploratory proxy; never call a proxy a formal Schoenfeld test or report “PH passed” without the formal test.
- Patient-cluster bootstrap confidence intervals, with deterministic seeds, convergence/failure counts, and enough resamples for the declared use. Do not report a confidence interval if its method or effective sample is inadequate.
- Subgroup performance only where definitions are defensible and sample/event counts meet prespecified disclosure and stability thresholds.

Every metric must state its prediction unit, eligible cohort, landmark, time origin, horizon/time range, censoring method, sample size, unique patient count, event count, effective comparable-pair or IPCW support where relevant, confidence interval method, and missing/undefined status. Estimate censoring weights without leaking final-test outcomes into training/model selection; document the data used to estimate the censoring distribution and apply appropriate positivity/truncation diagnostics. Do not extrapolate beyond supported follow-up.

Model selection must use a prespecified primary metric aligned with the clinical estimand and prediction unit, not a convenient row-level score. Include secondary metrics and uncertainty. Do not rank models on incomparable cohorts, horizons, event definitions, or time origins. A visually attractive score is not proof of clinical usefulness.

Feature importance and local explanations must be labelled as model attribution/association, not causal effects. State method, cohort, stability, and limitations. Competing-risk methods are enabled only when genuine competing-event types and dates are available and the selected method is correctly implemented; otherwise describe the limitation and do not collapse competing events into ordinary censoring without justification.

## 6. Dataset intake, validation, and immutable versioning

Implement bounded streaming upload and preview. Validate file type by content as well as extension; enforce configurable byte, row, column, decompression, and processing limits; safely handle CSV/TSV and explicitly supported formats; reject malformed encodings, unsafe archives, path traversal, symlinks, zip bombs, and unsupported content. Never load an unbounded file fully into memory merely to preview it.

Provide schema discovery and explicit mapping for patient, sample, landmark, baseline, event, censoring, follow-up, site/trial, subgroup, and feature-time columns. Validate:
- identifiers, duplicate rows, repeated patient/landmark combinations, and join cardinality;
- dates, units, impossible ordering, inconsistent landmark/event/censor times, negative or zero durations where invalid, and event codes;
- missingness, constant/near-constant fields, unseen categories, invalid numeric values, and suspicious target proxies;
- feature provenance and landmark availability;
- cohort eligibility and per-landmark patient/event counts.

Do not silently drop data. Every exclusion, coercion, imputation, mapping, and transformation must be previewable and logged. Dataset versions are immutable and content-addressed with SHA-256, schema/mapping version, validation result, provenance, and upload timestamp. Re-upload does not silently overwrite an existing dataset; require a new version or an explicit reviewed replacement action. Encrypt sensitive stored data where supported by the deployment architecture and document key management.

A quality score may summarize checks but must not conceal blocking issues or imply clinical quality. Display individual findings and severity. Use synthetic test data for CI; never place real patient data in repository fixtures, logs, screenshots, notebooks, or CI artifacts.

## 7. Backend architecture, API contracts, and durable jobs

Keep the FastAPI backend modular: authentication/authorization, dataset service, schema/time-origin validation, scientific pipeline, estimator registry, job orchestration, report generation, experiment/model registry, drift analysis, Git service, and notebook integration should have explicit interfaces. Version API contracts, validate requests/responses, generate/update OpenAPI documentation, and keep Android DTOs synchronized.

Long CPU-bound training must run in bounded workers/processes, not block the FastAPI event loop or rely solely on in-process `BackgroundTasks`. Use a durable job store/queue appropriate to the target deployment. Persist job transitions and artifacts. Enforce safe concurrency and per-user/resource limits. Define idempotent submission behavior to prevent accidental duplicate runs.

Support real states such as `queued`, `running`, `pause_requested`, `paused`, `resume_requested`, `cancelling`, `cancelled`, `succeeded`, `failed`, and `interrupted`; define and test legal state transitions. Progress must be based on completed work units, remain monotonic where applicable, and never be fabricated. Structured logs must be timestamped and secret/PHI safe. Persist checkpoints only where the underlying operation supports safe recovery.

Pause/cancel must be polled inside loops and through estimator callbacks when possible. For native or non-interruptible operations, report that accurately and complete cancellation at the next safe boundary. Do not imply arbitrary model-fit pause/resume if the estimator cannot serialize a resumable state. After process/server restart, recover jobs deterministically: resume from a valid checkpoint or mark `interrupted` with a reason; never mark unfinished work successful.

Use database migrations, transactional updates, safe artifact writes, cleanup of temporary files, bounded logs, retention controls, and crash-safe finalization. Test multiple workers and concurrent jobs. Do not store large clinical datasets or binary model artifacts in Git.

## 8. Android application: complete end-to-end control plane

Inspect and preserve the existing app architecture; implement real backend integration for every functional control. Required areas:
1. Backend connection, authentication, health, capability manifest, exact dependency versions, and safe configuration.
2. Dataset import through Android Storage Access Framework, bounded preview/upload, version history, schema mapping, validation results, data-quality findings, and provenance.
3. Explicit time-origin review/confirmation and per-landmark cohort eligibility, with confirmation invalidated by relevant changes.
4. Feature selection with provenance and leakage status; clear blockers and documented warning acknowledgment.
5. Experiment configuration with supported estimators only, landmark/horizon choices, grouped split/CV settings, seeds, and reproducibility settings.
6. Genuine asynchronous job submission, persisted run history, live status/log polling or streaming, pause/resume/cancel, restart recovery, and actionable errors.
7. Results with landmark-specific metric tables, cohort/event counts, uncertainty, calibration, diagnostics, subgroup caveats, and non-causal attribution.
8. Model registry, experiment comparison with strict cohort compatibility checks, dataset drift, and artifact/report downloads.
9. Focused notebook/Jupyter/Git workbench and privacy-safe AI advisor.
10. Settings, privacy/security information, help, and diagnostics.

Use lifecycle-aware state management, background dispatch for network/file operations, cancellation-safe coroutines, robust process-death restoration, accessible touch targets, responsive phone/tablet layouts, and clear loading/empty/error/success states. No main-thread blocking, fake controls, hard-coded successful backend responses, or UI-only state that is lost without explanation. Validate API responses and render only real backend data. Add clear labels when a feature is unavailable or unverified.

Design direction: retain the clinical slate/teal light and obsidian dark themes where compatible with the existing brand; use a consistent Material 3 design system, accessible contrast, readable typography, compact clinical data visualization, semantic status tokens, and restrained motion. Visual refinement must support, not obscure, scientific caveats and data limitations. Avoid unnecessary redesigns that destabilize working flows.

## 9. VSCodroid-inspired workbench, Jupyter, AI advisor, and Git

Keep these capabilities separate from the core training service and connect them through explicit run manifests:
- Preserve `.ipynb` JSON losslessly during normal open/save; validate notebook structure and enforce file/size limits.
- Remote Jupyter must use HTTPS/WSS, secure credential storage, request correlation, and correct completion logic: an execution is not complete until the matching execution reply and kernel idle/completion conditions are satisfied. Handle timeout, kernel restart, reconnect, and interrupted execution honestly.
- Notebook execution does not automatically equal a tracked ML training job. Generate reproducible audit notebooks from immutable run manifests and clearly identify data access, environment, and execution status.
- Dataset preview is bounded, paginated, and privacy-conscious; never inject the full dataset into notebook output by default.
- Disconnect and cleanup run off the Android main thread.

**AI advisor:** It provides methodology guidance, not clinical decisions. Default to no raw row-level data, no patient identifiers, no free-text clinical notes, no bearer tokens, and no small-cell aggregates. Use an allowlist of approved aggregate statistics and generic schema metadata, server-side as well as client-side checks, minimum-cell thresholds, explicit user opt-in, and redaction. If safe de-identification cannot be established, block sending. Explain that external AI output is not a validated clinical analysis.

**Lightweight Git:** Support status, diff, commit, and history for approved source code, sanitized notebooks, and experiment configurations. Use an allowlist of eligible paths plus `.gitignore`, staged-file inspection, secret scanning, file-type/size controls, and content inspection where feasible. Block clinical datasets and exports, patient-level notebook outputs, credentials, `.env`, keystores, local databases containing sensitive data, model binaries unless explicitly approved in a secure artifact store, and unknown files by default. Scan both tracked and staged content; do not rely only on filename blocklists. Require a clear review before commit and explain rejected files. Never push to a remote or alter branch history without an explicit configured workflow and authorization.

## 10. Experiment tracking, model registry, comparison, reports, and drift

Persist immutable run manifests containing dataset hash/version, schema/time-origin attestation, event and censoring definitions, inclusion/exclusion rules, landmark cohort, feature provenance/audit, split fingerprint, preprocessing, estimator implementation and version, hyperparameters, seed, environment/dependency snapshot, code revision, metric definitions, evaluation cohort, artifacts, and validation status.

The model registry must distinguish experimental, internally evaluated, externally validated, and approved statuses. Default every new model to `research_internal_only`. Never upgrade status automatically because tests pass or a model scores well.

Comparison is enabled only when evaluation cohorts and protocols are actually compatible: dataset/version or explicitly justified aligned cohort, unique patient membership, landmark definition, endpoint/event coding, time origin, horizon, split fingerprint, preprocessing protocol, and metric definition. Otherwise show side-by-side descriptive results only with a prominent incompatibility warning; do not calculate misleading performance deltas or declare a winner.

Reports:
- **PDF:** readable, print-ready scientific report with executive summary, dataset/cohort and validation, time-origin attestation, leakage audit, analysis design, split/tuning procedure, exact estimator/provenance, metrics and confidence intervals, calibration, diagnostics, subgroup results, limitations, and reproducibility manifest.
- **CSV:** normalized machine-readable tables for metrics, cohorts, calibration, diagnostics, feature attribution, and exclusions; include run/dataset identifiers and metric metadata.
- **JSON:** canonical, versioned, schema-validated machine-readable manifest and full results; deterministic serialization where practical.

All exports must be generated from persisted run results, include artifact hashes and generation metadata, and never invent missing values. Clearly mark not performed, not applicable, undefined, and unavailable separately.

Dataset drift compares a selected new dataset/version with an explicitly selected reference and compatible feature mappings. Report PSI/KS or other validated indicators, sample sizes, missingness changes, support limitations, multiple-testing caveats where relevant, and which features were compared. Drift is a distribution-shift signal, not proof of performance degradation, causality, or clinical harm. Performance monitoring requires outcome labels and an appropriate later evaluation cohort; do not infer it from feature drift alone.

## 11. Security, privacy, reliability, and operational safety

Perform a threat-oriented review of authentication, authorization, token handling, local storage, network transport, upload processing, archive extraction, notebook execution, Git operations, report download, temporary files, logs, and forwarded headers. Implement:
- TLS for remote services; permit cleartext HTTP only for explicitly configured loopback/development cases.
- Least-privilege bearer authentication, constant-time token comparison where applicable, authorization checks on every dataset/run/artifact, token rotation, rate limits, and secure error responses.
- Explicit trusted-proxy configuration; never trust arbitrary `X-Forwarded-For` values.
- Strict streaming limits, safe filenames/path resolution, archive traversal and zip-bomb protection, cleanup on failure, and no arbitrary command execution.
- Android Keystore-backed secret storage; environment/secret-manager injection on server; no embedded production secrets.
- PHI/secret-free logs, exception redaction, report/notebook sanitation, and access-controlled artifact storage.
- Dependency vulnerability and license review; lock/pin reproducible dependencies and generate an SBOM where practical.
- Retention/deletion policies and documented backup/recovery. Avoid claiming regulatory compliance without a formal assessment.

## 12. Verification strategy and acceptance tests

Create synthetic clinical fixtures with documented ground truth and no real patient data. Add unit, property-based where practical, integration, API, Android, end-to-end, regression, and security tests. At minimum, test:
- Baseline-relative and landmark-relative time semantics; no double subtraction; events/censoring before, at, and after landmark; inconsistent dates; unit errors; event-code mapping; unknown/ambiguous origin blocks training.
- Repeated landmarks; patient grouping across every split; patient-level bootstrap; invalid pooling; correct unique-patient and episode counts; event-aware fold failures.
- Post-landmark measurement, derivation windows, unknown provenance, future joins, target proxies, and leakage invalidation after mapping changes.
- Preprocessing/tuning isolation and final-test non-use during model selection.
- Ties, heavy censoring, zero events, rare events, low-event folds, unsupported horizons, positivity problems, small subgroups, missing values, unseen categories, and metric undefined states.
- Each estimator's actual algorithm identity, dependency probe, smoke test, fallback/error path, risk/survival output consistency, and report label.
- Job transitions, concurrent submissions, pause/cancel at safe points, non-interruptible steps, worker crash/restart, checkpoint recovery, duplicate submission, and artifact integrity.
- Upload boundaries, malformed files, unsafe archives, path traversal, zip bombs, secrets/PHI in logs, trusted-proxy spoofing, authorization failures, and Git staged-file blocks.
- Jupyter execution correlation, idle completion, timeout/reconnect, token redaction, large notebook handling, and non-blocking cleanup.
- PDF/CSV/JSON schema, integrity, reproducibility, and truthful missing/unavailable states.
- Drift calculations on known synthetic distributions and warnings against overinterpretation.
- Android end-to-end mapping from each user action to real API results, state restoration, accessibility, and error handling.

Run the project's real configured commands, not invented equivalents: Python syntax, unit/integration tests, lint, type checks, dependency/security checks, Android unit/instrumentation tests, Gradle build/package, and CI workflows. Add a CI matrix for supported Python/JDK/Android toolchains and both (a) minimal environment without optional scientific libraries and (b) full supported scientific environment with the intended versions. In the full environment, exercise actual CoxPH, RSF, and XGBoost paths when enabled. The minimal environment must verify honest disabled states and independently verified baseline behavior. Do not weaken or delete tests to get a green build. Record command, environment, exit code, and test counts. A test file existing is not evidence it passes.

## 13. Release, documentation, and completion criteria

Provide reproducible setup for development and deployment, environment-variable reference, dependency installation profiles, Android backend configuration, database/storage setup, Jupyter setup, CI instructions, backup/restore, troubleshooting, and safe synthetic demo data. Validate a clean setup path. Repair missing/inconsistent Gradle wrapper, build signing, package configuration, and environment examples only after inspecting the actual baseline; never add signing secrets or personal keystores to source control.

The release is complete only when the application performs the end-to-end workflow with genuine persisted backend jobs and real results; all enabled estimators match their implementations; time-origin, landmark eligibility, and leakage gates work; patients cannot cross partitions; evaluation and model comparison obey the declared estimand; reports match stored results; security checks pass; Android communicates with the backend correctly; and the documented CI/build/test commands pass in the supported environment.

The final completion report must separate:
- implemented and code-reviewed;
- unit-tested;
- integration-tested;
- end-to-end tested;
- built/packaged;
- externally or environment-blocked;
- not scientifically established.

For each claim, provide evidence: files/components changed, commands executed, exit codes, test counts, build outputs, and any remaining limitations. If external repositories, credentials, servers, Android SDKs, scientific wheels, or deployment infrastructure are unavailable, state exactly what could not be verified and provide reproducible steps. Do not substitute a claim of success for missing evidence.

Never describe the software as clinically validated, clinically effective, regulatory-approved, or ready for clinical decision-making merely because engineering tests pass. Those claims require separate, appropriately designed statistical validation, external validation, governance, and regulatory processes.

## 14. Execution order — complete all feasible work in this run

1. **Baseline and safety:** inspect repository and environment, preserve working tree, map architecture, inventory gaps, confirm accessible references.
2. **Scientific foundation:** formalize endpoint/time semantics, landmark cohorts/risk sets, feature provenance, leakage gates, and synthetic ground-truth tests before model refactoring.
3. **Data and validation:** build bounded ingestion, schema mapping, immutable dataset versions, data quality and temporal audits.
4. **Survival engine:** implement valid cohort construction, patient-level split/CV, in-fold preprocessing, genuine estimators, capability manifest, censoring-aware metrics, diagnostics, and uncertainty.
5. **Backend and jobs:** persist jobs/results, worker isolation, lifecycle and recovery, API contracts, authentication, safe storage and concurrency.
6. **Registry/reporting/drift:** immutable manifests, model registry, cohort-safe comparison, PDF/CSV/JSON exports, reference-based drift.
7. **Android integration:** connect every workflow to real APIs; implement time-origin gate, dataset tools, experiment controls, results, registry, reports, and robust state handling.
8. **Workbench:** notebooks, remote Jupyter, audit notebooks, aggregate-only AI advisor, guarded Git tracking.
9. **Security and CI:** threat review, dependency/license review, synthetic adversarial suite, full CI matrix, clean setup and documentation.
10. **Independent final review:** re-read the entire specification, run all relevant tests/builds, inspect regressions and scientific claims, fix failures, rerun affected checks, and produce the evidence-based completion report.

Do not stop after writing this plan or after the first successful build. Proceed with actual implementation and verification in the available environment. Do not ask the user to repeat the four locked decisions. Ask no additional questions unless a genuinely indispensable clinical definition is absent; in that case, implement the validation/configuration gate and clearly identify the missing dataset-specific input rather than guessing. Prioritize correctness, privacy, reproducibility, scientific validity, reliability, maintainability, and a usable Android experience over speed or feature count.
