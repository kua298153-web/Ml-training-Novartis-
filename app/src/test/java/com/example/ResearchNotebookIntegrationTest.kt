package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.ClinicalAiAdvisor
import com.example.data.DatasetLocalInspector
import com.example.data.JupyterConnectionStatus
import com.example.data.JupyterRemoteClient
import com.example.data.NotebookCellType
import com.example.data.NotebookEngine
import com.example.data.NovartisApiClient
import com.example.ui.TrainingViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResearchNotebookIntegrationTest {

    @Test
    fun `app name matches Novartis ML`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Novartis ML", context.getString(R.string.app_name))
    }

    @Test
    fun `ai advisor scrubber redacts patient ids secrets and csv rows`() {
        val raw = """
            Analyze patient SUBJ-0042 with PAT_1234.
            Authorization: Bearer supersecrettoken987654321
            USUBJID,AGE,SEX,ARM,PROGRESS,PROGRESSDAY
            SUBJ-0001,54,F,TRT,1,120
            SUBJ-0002,61,F,PBO,0,240
        """.trimIndent()
        val scrubbed = ClinicalAiAdvisor.sanitizePromptForAi(raw)
        assertFalse(scrubbed.contains("SUBJ-0042"))
        assertFalse(scrubbed.contains("PAT_1234"))
        assertFalse(scrubbed.contains("supersecrettoken987654321"))
        assertFalse(scrubbed.contains("SUBJ-0002"))
        assertTrue(scrubbed.contains("[REDACTED_SUBJECT_ID]"))
        assertTrue(scrubbed.contains("[REDACTED_SECRET]"))
        assertTrue(scrubbed.contains("[REDACTED_CSV_ROWS"))
    }

    @Test
    fun `api client parses honest capability manifest and cohort comparison`() {
        val caps = NovartisApiClient.parseCapabilitiesList(
            JSONArray(
                """
                [
                  {"estimator_id":"pure_python_cox_ridge_experimental","display_name":"CoxPH Ridge (Pure Python, Experimental)","implementation":"novartis_ml_engine.RidgeCoxModel","package":"stdlib","version":"3.0.0","available":true,"experimental":true,"interruptible":true,"self_test_status":"passed","disabled_reason":null,"install_hint":"Built-in","limitations":"Experimental"},
                  {"estimator_id":"sksurv_rsf","display_name":"Random Survival Forest","implementation":"sksurv.ensemble.RandomSurvivalForest","package":"scikit-survival","version":"","available":false,"experimental":false,"interruptible":false,"self_test_status":"unavailable","disabled_reason":"Not installed","install_hint":"pip install scikit-survival","limitations":"GPL-3.0"}
                ]
                """.trimIndent(),
            ),
        )
        assertEquals(2, caps.size)
        assertTrue(caps[0].available)
        assertTrue(caps[0].experimental)
        assertFalse(caps[1].available)
        assertEquals("Not installed", caps[1].disabledReason)

        val mismatchCmp = NovartisApiClient.parseComparisonJson(
            JSONObject(
                """
                {
                  "run_a":{"run_id":"r1","best_model":"Cox","primary_metric_name":"ipcw_c","primary_metric_value":0.71},
                  "run_b":{"run_id":"r2","best_model":"Cox","primary_metric_name":"ipcw_c","primary_metric_value":0.75},
                  "compatibility":{"compatible":false,"mismatches":["split_fingerprint"],"message":"Incompatible"},
                  "primary_metric_delta_b_minus_a":null
                }
                """.trimIndent(),
            ),
        )
        assertFalse(mismatchCmp.compatible)
        assertNull(mismatchCmp.deltaBMinusA)
        assertEquals(listOf("split_fingerprint"), mismatchCmp.mismatches)
    }

    @Test
    fun `notebook engine preserves custom metadata and outputs across round trip`() {
        val raw = """
            {
              "nbformat": 4,
              "nbformat_minor": 5,
              "custom_ext": {"trial": "novartis"},
              "metadata": {"kernelspec": {"display_name": "Python 3", "name": "python3"}},
              "cells": [
                {
                  "id": "cell-1",
                  "cell_type": "code",
                  "metadata": {},
                  "execution_count": 3,
                  "source": ["print('ok')\n"],
                  "outputs": [{"output_type": "stream", "name": "stdout", "text": ["ok\n"]}]
                }
              ]
            }
        """.trimIndent()
        val parsed = NotebookEngine.parse(raw).getOrThrow()
        assertEquals(3, parsed.cells[0].executionCount)
        val updated = NotebookEngine.addCell(parsed, NotebookCellType.MARKDOWN, "# Audit")
        val serialized = NotebookEngine.serialize(updated)
        val reparsed = NotebookEngine.parse(serialized).getOrThrow()
        assertEquals(2, reparsed.cells.size)
        assertTrue(serialized.contains("custom_ext"))
        assertEquals("ok\n", reparsed.cells[0].outputs[0].text)
    }

    @Test
    fun `local dataset inspector streams bounded clinical csv and flags temporal leakage`() {
        val csv = """
            USUBJID,split,PROGRESS,PROGRESSDAY,LANDMARK_DAY,QTCF,ECG_last_day
            SUBJ-01,train,1,120,30,432.5,25
            SUBJ-02,test,0,100,140,418.0,60
        """.trimIndent()
        val preview = DatasetLocalInspector.inspectStream(
            ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)),
            "cohort.csv",
            maxRows = 250,
        )
        assertEquals(2, preview.previewedRowCount)
        assertFalse(preview.truncated)
        assertEquals("USUBJID", preview.patientIdCol)
        assertEquals(2, preview.ecgColumnsCount)
        assertEquals(1, preview.temporalFlagCount)
    }

    @Test
    fun `jupyter remote client enforces https rejects credentials and redacts secrets`() {
        val client = JupyterRemoteClient()
        assertEquals(JupyterConnectionStatus.DISCONNECTED, client.state.value.status)
        assertTrue(client.validateServerUrl("https://jupyter.internal:8888", false).isSuccess)
        assertTrue(client.validateServerUrl("http://remote.example.com:8888", false).isFailure)
        assertTrue(client.validateServerUrl("https://user:pass@jupyter.internal:8888", false).isFailure)
        assertTrue(client.validateServerUrl("https://jupyter.internal:8888?token=abc", false).isFailure)
        assertTrue(client.validateServerUrl("http://localhost:8888", true).isSuccess)
        val redacted = JupyterRemoteClient.redactSecretTokens("Failed with Bearer supersecrettoken123")
        assertFalse(redacted.contains("supersecrettoken123"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun `novartis api parses v3 landmark report calibration and honest ph status`() {
        val reportRaw = """
            {
              "run_id": "abc123def456",
              "engine_version": "3.0.0",
              "dataset_name": "breast_pfs_v3.csv",
              "time_origin_mode": "baseline_relative",
              "landmark_strategy": "landmark_specific",
              "primary_metric_name": "ipcw_c",
              "primary_metric_value": 0.729,
              "validation_status": "research_internal_only",
              "split_strategy": "patient_grouped_event_aware_holdout",
              "split_fingerprint": "0123456789abcdef",
              "patient_overlap_verified": 0,
              "unique_patients": 48,
              "train_patients": 38,
              "test_patients": 10,
              "total_rows": 92,
              "landmark_count": 2,
              "duplicate_rows": 0,
              "progression_events": 31,
              "censored_rows": 61,
              "horizons_days": [90, 180],
              "eval_horizon_days": 180,
              "random_seed": 42,
              "best_model": "CoxPH Ridge (Pure Python, Experimental)",
              "dataset_sha256": "cafebabe",
              "ph_formal_test_performed": false,
              "ph_method": "not_performed_lifelines_unavailable",
              "ph_status": "not_performed",
              "ph_note": "Formal Schoenfeld PH test requires lifelines",
              "ph_violations": [],
              "excluded_feature_count": 4,
              "model_metrics": [
                {
                  "estimator_id": "pure_python_cox_ridge_experimental",
                  "model_name": "CoxPH Ridge (Pure Python, Experimental)",
                  "implementation": "novartis_ml_engine.RidgeCoxModel",
                  "library_version": "3.0.0",
                  "experimental": true,
                  "cv_harrell_c_mean": 0.721,
                  "harrell_c": 0.742,
                  "ci_95_low": 0.612,
                  "ci_95_high": 0.875,
                  "ipcw_c": 0.729,
                  "eval_horizon_days": 180,
                  "td_auc": 0.781,
                  "ipcw_brier": 0.168,
                  "ibs": 0.159,
                  "km_baseline_ibs": 0.211,
                  "brier_skill_vs_km": 0.246,
                  "calibration_status": "Well calibrated (max |err|=0.045)"
                }
              ],
              "landmark_evaluations": [
                {
                  "landmark_day": 0.0,
                  "time_origin": "baseline_relative",
                  "eligible_episodes": 48,
                  "eligible_unique_patients": 48,
                  "excluded_pre_landmark_events": 0,
                  "excluded_pre_landmark_censored": 0,
                  "test_episodes": 10,
                  "test_unique_patients": 10,
                  "test_events": 5,
                  "eval_horizon_days": 180,
                  "models": [
                    {
                      "estimator_id": "pure_python_cox_ridge_experimental",
                      "model_name": "CoxPH Ridge",
                      "implementation": "novartis_ml_engine.RidgeCoxModel",
                      "library_version": "3.0.0",
                      "experimental": true,
                      "harrell_c": 0.742,
                      "ipcw_c": 0.729,
                      "ci_95_low": 0.612,
                      "ci_95_high": 0.875,
                      "ci_valid_resamples": 100,
                      "ci_total_resamples": 100,
                      "eval_horizon_days": 180,
                      "calibration_status": "ok"
                    }
                  ]
                }
              ],
              "calibration_bins": [
                {"bin":"low_surv","landmark_day":0.0,"horizon_days":180,"n_rows":4,"n_events":3,"mean_predicted":0.40,"observed_km":0.35,"abs_error":0.05}
              ],
              "feature_attribution": [
                {"model_name":"CoxPH Ridge","landmark_day":0.0,"feature":"QTCF","method":"standardized_log_hr_coef","value":0.32,"causal":false}
              ],
              "subgroup_metrics": [],
              "survival_curves": {"low": [[0.0, 1.0], [1.0, 0.82]], "mid": [[0.0, 1.0], [1.0, 0.61]], "high": [[0.0, 1.0], [1.0, 0.34]]},
              "duration_seconds": 0.42,
              "warnings": []
            }
        """.trimIndent()
        val report = NovartisApiClient.parseReportJson(reportRaw)
        assertEquals("3.0.0", report.engineVersion)
        assertEquals("baseline_relative", report.timeOriginMode)
        assertFalse(report.phFormalTestPerformed)
        assertEquals("not_performed", report.phStatus)
        assertEquals(1, report.landmarkEvaluations.size)
        assertEquals(1, report.calibrationBins.size)
        assertFalse(report.featureAttribution[0].causal)
        assertEquals(0, report.patientOverlapVerified)
        assertNotNull(report.survivalCurves)
    }

    @Test
    fun `readBoundedBytes enforces cap`() {
        val okBytes = ByteArray(1024) { 0x41 }
        assertEquals(1024, TrainingViewModel.readBoundedBytes(ByteArrayInputStream(okBytes), maxBytes = 2048).size)
        try {
            TrainingViewModel.readBoundedBytes(ByteArrayInputStream(ByteArray(4096) { 0x42 }), maxBytes = 2048)
            fail("Expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("limit"))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `jupyter remote client correlates execute_reply and idle status before finishing`() = runTest {
        val client = JupyterRemoteClient()
        val pendingOutputsField = JupyterRemoteClient::class.java.getDeclaredField("pendingOutputs").apply { isAccessible = true }
        val pendingDeferredsField = JupyterRemoteClient::class.java.getDeclaredField("pendingDeferreds").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val outputsMap = pendingOutputsField.get(client) as java.util.concurrent.ConcurrentHashMap<String, MutableList<com.example.data.NotebookOutputItem>>
        @Suppress("UNCHECKED_CAST")
        val deferredsMap = pendingDeferredsField.get(client) as java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<com.example.data.KernelExecutionResult>>

        val msgId = "msg-corr-1"
        val deferred = kotlinx.coroutines.CompletableDeferred<com.example.data.KernelExecutionResult>()
        outputsMap[msgId] = mutableListOf()
        deferredsMap[msgId] = deferred

        client.handleIncomingMessage("""{"msg_type":"execute_reply","parent_header":{"msg_id":"$msgId"},"content":{"status":"ok","execution_count":7}}""")
        assertFalse(deferred.isCompleted)
        client.handleIncomingMessage("""{"msg_type":"stream","parent_header":{"msg_id":"$msgId"},"content":{"name":"stdout","text":"done\n"}}""")
        assertFalse(deferred.isCompleted)
        client.handleIncomingMessage("""{"msg_type":"status","parent_header":{"msg_id":"other-msg"},"content":{"execution_state":"idle"}}""")
        assertFalse(deferred.isCompleted)
        client.handleIncomingMessage("""{"msg_type":"status","parent_header":{"msg_id":"$msgId"},"content":{"execution_state":"idle"}}""")

        val result = async { deferred.await() }.await()
        assertTrue(result.ok)
        assertEquals(7, result.executionCount)
        assertEquals("done\n", result.outputs[0].text)
    }
}
