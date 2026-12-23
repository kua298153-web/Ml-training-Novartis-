package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.DatasetLocalInspector
import com.example.data.JupyterConnectionStatus
import com.example.data.JupyterRemoteClient
import com.example.data.NotebookCellType
import com.example.data.NotebookEngine
import com.example.data.NovartisApiClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
}
