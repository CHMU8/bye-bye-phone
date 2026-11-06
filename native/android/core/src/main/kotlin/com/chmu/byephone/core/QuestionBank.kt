package com.chmu.byephone.core

import org.json.JSONArray
import org.json.JSONObject

open class QuestionBank(raw: String, private val allowDevelopment: Boolean = false) {
    private val bundle = JSONObject(raw)
    val id: String = bundle.getString("id")
    val version: String = bundle.getString("version")
    val hash: String = sha256(raw)
    val development: Boolean = bundle.optString("channel") == "development"
    private val definitions: List<JSONObject> = bundle.getJSONArray("questions").let { list ->
        (0 until list.length()).map { list.getJSONObject(it) }
    }
    private val byId = definitions.associateBy { it.getString("id") }

    init {
        requireGuard(bundle.getInt("schemaVersion") == 1 && bundle.getString("ruleVersion") == Rules.VERSION, "CONTENT_UNAVAILABLE")
        requireGuard(byId.size == definitions.size, "CONTENT_UNAVAILABLE")
        definitions.forEach(::validateQuestion)
    }

    private fun validateQuestion(q: JSONObject) {
        requireGuard(q.optString("subject") in Rules.SUBJECTS && q.optString("stage") in Rules.STAGES, "CONTENT_UNAVAILABLE")
        requireGuard(q.optInt("difficulty") in 1..3 && q.optString("normalizationVersion") == Rules.NORMALIZATION_VERSION, "CONTENT_UNAVAILABLE")
        requireGuard(q.optString("prompt").isNotBlank() && q.optString("explanation").isNotBlank() && q.optString("sourceNote").isNotBlank(), "CONTENT_UNAVAILABLE")
        requireGuard(q.optJSONArray("gradeTags") != null && q.optJSONArray("knowledgePointIds")?.length()?.let { it > 0 } == true, "CONTENT_UNAVAILABLE")
        requireGuard(q.optString("reviewStatus") == "approved" || development && allowDevelopment && q.optString("reviewStatus") == "pending", "CONTENT_UNAVAILABLE")
        val type = q.optString("answerType")
        requireGuard(type == mapOf("english" to "english_select2", "chinese" to "poem_text", "math" to "math_ascii")[q.optString("subject")], "CONTENT_UNAVAILABLE")
        try {
            if (type == "english_select2") {
                val options = q.getJSONArray("options")
                val optionIds = (0 until options.length()).map { options.getJSONObject(it).getString("id") }
                val texts = (0 until options.length()).map { options.getJSONObject(it).getString("text") }
                val correct = q.getJSONArray("correctOptionIds").strings()
                requireGuard(options.length() == 7 && optionIds.toSet().size == 7 && texts.toSet().size == 7 && texts.none { it.isBlank() }, "CONTENT_UNAVAILABLE")
                requireGuard(correct.size == 2 && correct.toSet().size == 2 && correct.all { it in optionIds }, "CONTENT_UNAVAILABLE")
                requireGuard(GradingEngine.grade(q, obj("optionIds" to JSONArray(correct))).correct, "CONTENT_UNAVAILABLE")
            } else {
                val accepted = q.getJSONArray("acceptedAnswers").strings()
                requireGuard(accepted.isNotEmpty(), "CONTENT_UNAVAILABLE")
                if (type == "math_ascii") requireGuard(q.optString("mathAnswerMode") in setOf("integer", "token"), "CONTENT_UNAVAILABLE")
                accepted.forEach { requireGuard(GradingEngine.grade(q, obj("text" to it)).correct, "CONTENT_UNAVAILABLE") }
            }
        } catch (_: Exception) { throw GuardFailure("CONTENT_UNAVAILABLE") }
    }

    private fun candidates(stage: String, grade: String?): List<JSONObject> = definitions.filter { q ->
        q.getString("stage") == stage && (grade == null || q.getJSONArray("gradeTags").strings().let { it.isEmpty() || grade in it })
    }

    fun checkReady(stage: String, grade: String?) {
        requireGuard(!development || allowDevelopment, "CONTENT_UNAVAILABLE")
        val matching = candidates(stage, grade)
        Rules.SUBJECTS.forEach { subject ->
            requireGuard(matching.count { it.getString("subject") == subject } >= Rules.REQUIRED_SUBJECT_CAPACITY, "CONTENT_UNAVAILABLE")
        }
    }

    fun initial(stage: String, grade: String?, seed: String): List<JSONObject> {
        val matching = candidates(stage, grade)
        val choices = Rules.SUBJECTS.associateWith { subject ->
            matching.filter { it.getString("subject") == subject }
                .sortedBy { sha256("$seed:${it.getString("id")}") }.take(2)
                .also { requireGuard(it.size == 2, "CONTENT_UNAVAILABLE") }
        }
        return (0..1).flatMap { round -> Rules.SUBJECTS.map { choices.getValue(it)[round] } }
            .map { fixedSnapshot(it, seed) }
    }

    open fun extras(current: JSONObject, stage: String, grade: String?, used: Set<String>, seed: String): List<JSONObject> {
        val points = current.getJSONArray("knowledgePointIds").strings().toSet()
        val difficulty = current.getInt("difficulty")
        val available = candidates(stage, grade).filter {
            it.getString("subject") == current.getString("subject") && it.getString("id") !in used
        }
        fun rank(q: JSONObject): Int {
            val samePoint = q.getJSONArray("knowledgePointIds").strings().any { it in points }
            return when {
                samePoint && q.getInt("difficulty") == difficulty -> 0
                samePoint && kotlin.math.abs(q.getInt("difficulty") - difficulty) == 1 -> 1
                q.getInt("difficulty") == difficulty -> 2
                else -> 3
            }
        }
        // No cross-subject/stage fallback or automatic difficulty escalation.
        val selected = available.filter { rank(it) < 3 }.sortedWith(compareBy<JSONObject> { rank(it) }
            .thenBy { sha256("$seed:${it.getString("id")}") }).take(2)
        requireGuard(selected.size == 2, "CONTENT_UNAVAILABLE")
        return selected.map { fixedSnapshot(it, seed) }
    }

    private fun fixedSnapshot(q: JSONObject, seed: String): JSONObject = JSONObject(q.toString()).also { copy ->
        if (copy.has("options")) {
            val options = copy.getJSONArray("options")
            val fixed = (0 until options.length()).map { options.getJSONObject(it) }
                .sortedBy { sha256("$seed:${copy.getString("id")}:${it.getString("id")}") }
            copy.put("options", JSONArray(fixed))
        }
    }

    fun publicQuestion(snapshot: JSONObject): JSONObject = JSONObject(snapshot.toString()).also { copy ->
        listOf("acceptedAnswers", "correctOptionIds", "explanation", "sourceNote", "reviewStatus").forEach(copy::remove)
    }

    fun summary(): JSONObject = obj("id" to id, "version" to version, "development" to development,
        "questionCount" to definitions.size, "reviewStatus" to if (development) "pending" else "approved")
}
