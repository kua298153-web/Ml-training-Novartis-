package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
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
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
        assertTrue(preview.hasProgressCol)
        assertTrue(preview.hasProgressDayCol)
        assertEquals("USUBJID", preview.patientIdCol)
        assertEquals("split", preview.splitCol)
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
    fun `novartis api client enforces https for remote endpoints`() {
        val api = NovartisApiClient()
        assertTrue(api.validateBaseUrl("https://ml.internal.example", false).isSuccess)
        assertTrue(api.validateBaseUrl("http://ml.internal.example", false).isFailure)
        assertTrue(api.validateBaseUrl("http://10.0.2.2:8000", true).isSuccess)
    }

    @Test
    fun `novartis api parses real experiment report and run status json`() {
        val statusJson = JSONObject(
            """
            {
              "run_id": "abc123def456",
              "dataset_name": "breast_pfs_v2.csv",
              "status": "completed",
              "progress": 1.0,
              "message": "Completed",
              "has_report": true,
              "has_model": true,
              "report_sha256": "deadbeef"
            }
            """.trimIndent(),
        )
        val status = NovartisApiClient.parseRunStatus(statusJson)
        assertEquals("abc123def456", status.runId)
        assertEquals("completed", status.status)
        assertEquals(1.0f, status.progress, 1e-4f)
        assertTrue(status.hasReport)
        assertEquals("deadbeef", status.reportSha256)

        val reportRaw = """
            {
              "run_id": "abc123def456",
              "engine_version": "2.1.0",
              "dataset_name": "breast_pfs_v2.csv",
              "split_strategy": "patient_grouped_holdout",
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
              "horizons_days": [90, 180, 300],
              "eval_horizon_days": 180,
              "random_seed": 42,
              "best_model": "CoxPH_Ridge",
              "dataset_sha256": "cafebabe",
              "ph_method": "event_time_rank_spearman_proxy",
              "ph_status": "ph_not_rejected",
              "ph_violations": [],
              "preserved_ecg_count": 2,
              "excluded_feature_count": 4,
              "biomarker_note": "Preserved ECG/PD-L1",
              "model_metrics": [
                {
                  "model_name": "CoxPH_Ridge",
                  "backend": "pure_python.RidgeCoxModel",
                  "cv_harrell_c_mean": 0.721,
                  "cv_patient_c_mean": 0.735,
                  "harrell_c": 0.742,
                  "patient_level_c": 0.761,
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
              "subgroup_metrics": [
                {"group": "ARM", "stratum": "Ribociclib+ET", "n_rows": 14, "c_index": 0.75}
              ],
              "survival_curves": {
                "low": [[0.0, 1.0], [1.0, 0.82]],
                "mid": [[0.0, 1.0], [1.0, 0.61]],
                "high": [[0.0, 1.0], [1.0, 0.34]]
              },
              "duration_seconds": 0.42,
              "warnings": []
            }
        """.trimIndent()
        val report = NovartisApiClient.parseReportJson(reportRaw)
        assertEquals("CoxPH_Ridge", report.bestModel)
        assertEquals(0, report.patientOverlapVerified)
        assertEquals(0.761, report.modelMetrics[0].patientLevelC!!, 1e-4)
        assertEquals(0.246, report.modelMetrics[0].brierSkillVsKm!!, 1e-4)
        assertEquals(0.612, report.modelMetrics[0].ci95Low!!, 1e-4)
        assertNotNull(report.survivalCurves)
        assertEquals(2, report.survivalCurves!!.low.size)
        assertEquals(reportRaw, report.rawJson)
    }

    @Test
    fun `readBoundedBytes enforces 10 MiB style cap`() {
        val okBytes = ByteArray(1024) { 0x41 }
        val read = TrainingViewModel.readBoundedBytes(ByteArrayInputStream(okBytes), maxBytes = 2048)
        assertEquals(1024, read.size)

        val tooBig = ByteArray(4096) { 0x42 }
        try {
            TrainingViewModel.readBoundedBytes(ByteArrayInputStream(tooBig), maxBytes = 2048)
            fail("Expected IllegalArgumentException for oversized stream")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("limit"))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `jupyter remote client correlates execute_reply and idle status before finishing`() = runTest {
        val client = JupyterRemoteClient()
        // Use reflection to register a pending execution cell directly without opening a live socket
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

        // 1. execute_reply arrives first — must NOT complete yet (waiting for trailing iopub stream + idle)
        client.handleIncomingMessage(
            """{"msg_type":"execute_reply","parent_header":{"msg_id":"$msgId"},"content":{"status":"ok","execution_count":7}}""",
        )
        assertFalse(deferred.isCompleted)

        // 2. Trailing stream arrives after execute_reply
        client.handleIncomingMessage(
            """{"msg_type":"stream","parent_header":{"msg_id":"$msgId"},"content":{"name":"stdout","text":"done\n"}}""",
        )
        assertFalse(deferred.isCompleted)

        // 3. Status idle for a different parent_msg_id must NOT finish our cell
        client.handleIncomingMessage(
            """{"msg_type":"status","parent_header":{"msg_id":"other-msg"},"content":{"execution_state":"idle"}}""",
        )
        assertFalse(deferred.isCompleted)

        // 4. Matching status idle completes execution with the trailing output preserved
        client.handleIncomingMessage(
            """{"msg_type":"status","parent_header":{"msg_id":"$msgId"},"content":{"execution_state":"idle"}}""",
        )
        val result = async { deferred.await() }.await()
        assertTrue(result.ok)
        assertEquals(7, result.executionCount)
        assertEquals(1, result.outputs.size)
        assertEquals("done\n", result.outputs[0].text)
    }
}
