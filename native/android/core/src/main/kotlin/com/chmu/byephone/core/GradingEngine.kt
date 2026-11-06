package com.chmu.byephone.core

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

data class Grade(val correct: Boolean, val normalizedAnswer: JSONObject)
object GradingEngine {
    private fun format(condition: Boolean) = requireGuard(condition, "INVALID_ANSWER_FORMAT")
    fun normalizePoem(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)
        .filterNot { it.isWhitespace() || it in Rules.POEM_PUNCTUATION }
    fun normalizeMath(text: String): String = text.trim().map { ch ->
        when (ch.code) {
            in 0xFF10..0xFF19, in 0xFF21..0xFF3A, in 0xFF41..0xFF5A -> (ch.code - 0xFEE0).toChar()
            else -> ch
        }
    }.joinToString("")
    fun normalizeInteger(text: String): String = text.trimStart('0').ifEmpty { "0" }
    fun grade(question: JSONObject, answer: JSONObject): Grade {
        requireGuard(question.optString("normalizationVersion") == Rules.NORMALIZATION_VERSION, "CONTENT_UNAVAILABLE")
        return when (question.getString("answerType")) {
            "english_select2" -> {
                format(answer.keys().asSequence().toSet() == setOf("optionIds"))
                val selected = answer.optJSONArray("optionIds") ?: throw GuardFailure("INVALID_ANSWER_FORMAT")
                format(selected.length() == 2)
                val ids = (0 until selected.length()).map {
                    val value = selected.opt(it)
                    format(value is String)
                    value as String
                }
                val options = question.getJSONArray("options")
                val allowed = (0 until options.length()).map { options.getJSONObject(it).getString("id") }.toSet()
                format(ids.toSet().size == 2 && ids.all { it in allowed })
                val correct = question.getJSONArray("correctOptionIds").strings().toSet()
                Grade(ids.toSet() == correct, obj("optionIds" to JSONArray(ids.sorted())))
            }
            "poem_text" -> {
                format(answer.keys().asSequence().toSet() == setOf("text"))
                val text = answer.opt("text")
                format(text is String)
                text as String
                format(text.codePointCount(0, text.length) <= 64)
                val normalized = normalizePoem(text)
                format(normalized.isNotEmpty())
                val accepted = question.getJSONArray("acceptedAnswers").strings().map(::normalizePoem)
                Grade(normalized in accepted, obj("text" to normalized))
            }
            "math_ascii" -> {
                format(answer.keys().asSequence().toSet() == setOf("text"))
                val text = answer.opt("text")
                format(text is String && text.length <= 256)
                val normalized = normalizeMath(text as String)
                format(normalized.length in 1..32 && normalized.matches(Regex("[A-Za-z0-9]+")))
                val mode = question.optString("mathAnswerMode", "token")
                format(mode != "integer" || normalized.all { it in '0'..'9' })
                val caseSensitive = question.optBoolean("caseSensitive", true)
                fun key(value: String): String = when {
                    mode == "integer" -> normalizeInteger(value)
                    !caseSensitive -> value.lowercase(Locale.ROOT)
                    else -> value
                }
                val normalizedKey = key(normalized)
                val accepted = question.getJSONArray("acceptedAnswers").strings().map { key(normalizeMath(it)) }
                Grade(normalizedKey in accepted, obj("text" to normalizedKey))
            }
            else -> throw GuardFailure("CONTENT_UNAVAILABLE")
        }
    }
}
