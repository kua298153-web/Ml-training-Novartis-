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
        val responseStream = model.generateContentStream(prompt)
        responseStream.collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                emit(delta)
            }
        }
    }

    companion object {
        const val MODEL_ID = "gemini-4-carbon"
    }
}
