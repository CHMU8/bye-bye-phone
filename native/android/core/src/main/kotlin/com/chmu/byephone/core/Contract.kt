package com.chmu.byephone.core

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

object Rules {
    const val VERSION = "1.0.0"
    const val DEFAULT_ENTERTAINMENT_MINUTES = 20
    const val DEFAULT_REST_MINUTES = 60
    const val MAX_DURATION_MINUTES = 120
    const val MILLIS_PER_MINUTE = 60_000L
    const val BUDGET_MS = DEFAULT_ENTERTAINMENT_MINUTES * MILLIS_PER_MINUTE
    const val REST_MS = DEFAULT_REST_MINUTES * MILLIS_PER_MINUTE
    const val INITIAL_COUNT = 6
    const val EXTRA_COUNT = 2
    const val QUESTION_LIMIT = 100
    const val MAX_INCORRECT = 47
    const val REQUIRED_SUBJECT_CAPACITY = 96
    const val NORMALIZATION_VERSION = "1.0.0"
    const val POEM_PUNCTUATION = "，。！？；：、,.!?;:…—“”‘’「」『』（）()《》〈〉【】[]·"
    val SUBJECTS = listOf("english", "chinese", "math")
    val STAGES = setOf("primary", "junior", "senior")
}

class GuardFailure(val code: String) : RuntimeException(code)
fun requireGuard(condition: Boolean, code: String) { if (!condition) throw GuardFailure(code) }
fun opaqueId(): String = UUID.randomUUID().toString()
fun sha256(value: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(value).joinToString("") { "%02x".format(it) }
fun sha256(value: String): String = sha256(value.toByteArray(Charsets.UTF_8))

data class ClockMark(val wallMs: Long, val monotonicMs: Long, val bootId: String)
fun interface TimeAuthority { fun now(): ClockMark }

/** No implementation may replace this with an unencrypted preference store. */
interface SecretVault {
    fun seal(plaintext: ByteArray): ByteArray
    fun open(ciphertext: ByteArray): ByteArray
}

data class Capabilities(
    val platform: String,
    val systemVersion: String,
    val authorizationMode: String,
    val restrictionMechanism: String,
    val selectionSemantics: String = "selected_apps",
    val measurementScope: String = "selected_apps",
    val groupQuotaSupported: Boolean,
    val canOpenQuizFromShield: Boolean,
    val supportsManagedMode: Boolean,
    val preventsUserForceStop: Boolean = false,
    val preventsAppRemoval: Boolean = false,
    val measurementPrecision: String = "estimated",
    val missingPermissions: List<String> = emptyList(),
    val unresolvedValidationIds: List<String> = emptyList(),
    val developmentBuild: Boolean = false,
) {
    fun json(): JSONObject = obj(
        "platform" to platform, "systemVersion" to systemVersion,
        "authorizationMode" to authorizationMode, "restrictionMechanism" to restrictionMechanism,
        "selectionSemantics" to selectionSemantics, "measurementScope" to measurementScope,
        "groupQuotaSupported" to groupQuotaSupported, "canOpenQuizFromShield" to canOpenQuizFromShield,
        "supportsManagedMode" to supportsManagedMode, "preventsUserForceStop" to preventsUserForceStop,
        "preventsAppRemoval" to preventsAppRemoval, "measurementPrecision" to measurementPrecision,
        "missingPermissions" to JSONArray(missingPermissions),
        "unresolvedValidationIds" to JSONArray(unresolvedValidationIds), "developmentBuild" to developmentBuild,
    )
    fun checkStart(mode: String) {
        requireGuard(platform in setOf("android", "ios", "harmony"), "UNSUPPORTED_PLATFORM")
        requireGuard(missingPermissions.isEmpty(), "PERMISSION_REQUIRED")
        requireGuard(groupQuotaSupported && selectionSemantics == "selected_apps", "CORE_CAPABILITY_UNVERIFIED")
        requireGuard(mode != "managed" || supportsManagedMode, "CORE_CAPABILITY_UNVERIFIED")
        requireGuard(developmentBuild || unresolvedValidationIds.isEmpty(), "CORE_CAPABILITY_UNVERIFIED")
    }
}

data class PolicyIntent(
    val operationKey: String,
    val kind: String,
    val sessionId: String,
    val cycleId: String?,
    val generation: Int,
    val selectionId: String,
    val mode: String,
    val remainingMs: Long,
    val budgetMs: Long = Rules.BUDGET_MS,
)

data class PolicyReceipt(
    val success: Boolean,
    val observedRestriction: String = "unknown",
    val verificationLevel: String = "api_accepted",
    val monitorGeneration: Int? = null,
    val reference: String? = null,
    val errorCode: String? = null,
) {
    fun json(): JSONObject = obj(
        "success" to success, "observedRestriction" to observedRestriction,
        "verificationLevel" to verificationLevel, "monitorGeneration" to monitorGeneration,
        "reference" to reference, "errorCode" to errorCode,
    )
}

/** Native system adapters only. This is never exposed as a UI method. */
interface PlatformPolicy {
    fun capabilities(): Capabilities
    fun perform(intent: PolicyIntent): PolicyReceipt
    fun inspect(sessionId: String): PolicyReceipt
}

fun obj(vararg pairs: Pair<String, Any?>): JSONObject = JSONObject().also { json ->
    pairs.forEach { (key, value) -> json.put(key, value ?: JSONObject.NULL) }
}
fun JSONObject.nullableString(key: String): String? = if (!has(key) || isNull(key)) null else getString(key)
fun JSONObject.requiredString(key: String, maxLength: Int = 200): String {
    val value = opt(key)
    requireGuard(value is String && value.isNotEmpty() && value.length <= maxLength, "INVALID_ARGUMENT")
    return value as String
}
fun JSONObject.requiredInt(key: String): Int {
    val value = opt(key)
    requireGuard(value is Number && value.toDouble().isFinite() && value.toLong().toDouble() == value.toDouble()
        && value.toLong() in Int.MIN_VALUE..Int.MAX_VALUE, "INVALID_ARGUMENT")
    return (value as Number).toInt()
}
fun JSONArray.strings(): List<String> = (0 until length()).map {
    val value = get(it)
    requireGuard(value is String, "INVALID_ARGUMENT")
    value as String
}

fun canonical(value: Any?): String = when (value) {
    null, JSONObject.NULL -> "null"
    is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") {
        JSONObject.quote(it) + ":" + canonical(value.get(it))
    }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
    is String -> JSONObject.quote(value)
    is Boolean, is Number -> value.toString()
    else -> throw GuardFailure("INVALID_ARGUMENT")
}

fun commandDigest(name: String, envelope: JSONObject): String {
    val copy = JSONObject(envelope.toString())
    copy.remove("requestId")
    copy.optJSONObject("payload")?.remove("authorizationTicket")
    return sha256(name + "\n" + canonical(copy))
}
