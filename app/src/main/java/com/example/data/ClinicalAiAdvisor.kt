package com.example.data

import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * High-Thinking Clinical ML Methodology Advisor powered by Firebase AI Logic.
 *
 * Uses `gemini-4-carbon` with `ThinkingLevel.HIGH` and intentionally omits `maxOutputTokens`
 * to support deep reasoning on complex biostatistics, leakage audits, survival estimands,
 * proportional-hazards violations, and notebook code reviews.
 */
class ClinicalAiAdvisor {

    private val model: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_ID,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.HIGH
                }
            },
            systemInstruction = content {
                text(
                    """
                    You are a senior clinical biostatistician and oncology ML reviewer embedded in the Novartis ML Research App.
                    Focus strictly on breast-cancer progression and progression-free survival (PFS) reliability:
                    - Patient-level grouping (USUBJID), clean vs. leaky split metadata, repeated landmarks
                    - Excluding outcomes/identifiers/future data while protecting legitimate biomarkers (PD_L1, PD_1, ECG/QTc)
                    - Temporal leakage checks (LANDMARK_DAY or ECG_last_day > PROGRESSDAY)
                    - In-fold preprocessing isolation and censoring-aware survival metrics (Harrell C, Uno IPCW C, td-AUC, Brier, IBS)
                    - Proportional-hazards diagnostics (Schoenfeld residuals) and subgroup equity
                    - Never ask for or output real patient identifiers (PHI/PII).
                    Provide rigorous, structured, actionable engineering and statistical recommendations.
                    """.trimIndent(),
                )
            },
        )
    }

    fun streamAudit(prompt: String): Flow<String> = flow {
        val safePrompt = sanitizePromptForAi(prompt)
        val responseStream = model.generateContentStream(safePrompt)
        responseStream.collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                emit(delta)
            }
        }
    }

    companion object {
        const val MODEL_ID = "gemini-4-carbon"

        private val BEARER_OR_KEY_RX = Regex("(?i)(bearer|api[_-]?key|token|secret)\\s*[:=]?\\s*[A-Za-z0-9._~+/=-]{12,}")
        private val GOOGLE_KEY_RX = Regex("AIza[0-9A-Za-z\\-_]{20,}")
        private val SUBJECT_ID_RX = Regex("(?i)\\b(USUBJID|SUBJID|PATID|SUBJ|PAT|PATIENT)[-_]?[0-9]{2,}[A-Za-z0-9_-]*\\b")
        private val CSV_ROW_BLOCK_RX = Regex("(?m)^(?:[^,\\n]*,){5,}[^,\\n]*$")

        /**
         * De-identifies researcher text client-side before sending to Gemini:
         * - Redacts bearer tokens, API keys, and credential assignments
         * - Redacts raw patient/subject identifier tokens (e.g. SUBJ-001, PAT_1234)
         * - Redacts pasted multi-column CSV row dumps to prevent accidental PHI egress
         */
        fun sanitizePromptForAi(raw: String): String {
            var cleaned = raw
            cleaned = BEARER_OR_KEY_RX.replace(cleaned) { m -> "${m.groupValues[1]} [REDACTED_SECRET]" }
            cleaned = GOOGLE_KEY_RX.replace(cleaned, "[REDACTED_KEY]")
            cleaned = SUBJECT_ID_RX.replace(cleaned, "[REDACTED_SUBJECT_ID]")

            val lines = cleaned.lines()
            var consecutiveCsvRows = 0
            val out = ArrayList<String>(lines.size)
            for (line in lines) {
                val looksLikeCsvRow = CSV_ROW_BLOCK_RX.matches(line.trim()) && line.any { it.isDigit() }
                if (looksLikeCsvRow) {
                    consecutiveCsvRows++
                    if (consecutiveCsvRows == 1) {
                        out.add(line) // Keep at most a single line (e.g. header-like context)
                    } else if (consecutiveCsvRows == 2) {
                        out.add("[REDACTED_CSV_ROWS: raw tabular records omitted for patient privacy]")
                    }
                } else {
                    consecutiveCsvRows = 0
                    out.add(line)
                }
            }
            return out.joinToString("\n").take(12_000)
        }
    }
}
