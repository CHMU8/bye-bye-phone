package com.chmu.byephone.core

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

private const val RECOVERY_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"

/** Passwords and recovery codes never enter the general command-result or audit tables. */
class ParentAuth(private val db: SqlDatabase, private val clock: TimeAuthority, private val vault: SecretVault) {
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()
    private val iterations = 600_000
    private val ticketLifetimeMs = 120_000L
    private val actions = setOf("saveConfiguration", "startSession", "parentRelease", "endSession", "viewHistory", "exportDiagnostics", "rotateRecoveryCode")

    fun isConfigured(): Boolean = db.one("SELECT singleton_id FROM parent_credential WHERE singleton_id=1") != null
    private fun randomBytes(count: Int): ByteArray = ByteArray(count).also(random::nextBytes)
    private fun derive(value: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(value.toCharArray(), salt, iterations, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }
    private fun validatePassword(password: String) = requireGuard(password.matches(Regex("[0-9]{6,12}")), "INVALID_PARENT_SECRET_FORMAT")
    private fun normalizeRecovery(code: String): String = code.replace("-", "").replace(" ", "").uppercase()

    fun initialize(password: String): JSONObject = db.transaction {
        validatePassword(password)
        requireGuard(!isConfigured(), "PARENT_AUTH_ALREADY_CONFIGURED")
        requireGuard(db.one("SELECT id FROM control_session WHERE ended_at_ms IS NULL") == null, "INVALID_PHASE")
        val code = writeCredential(password)
        obj("recoveryCode" to code, "configured" to true)
    }

    private fun writeCredential(password: String): String {
        val salt = randomBytes(16)
        return writeRecoveryCode(obj(
            "version" to 1, "iterations" to iterations,
            "salt" to encoder.encodeToString(salt), "derived" to encoder.encodeToString(derive(password, salt)),
        ))
    }

    /** Call in the transaction that consumes the parent's scoped rotation ticket. */
    internal fun rotateRecoveryCode(): JSONObject =
        obj("recoveryCode" to writeRecoveryCode(record()), "configured" to true)

    private fun writeRecoveryCode(record: JSONObject): String {
        var recovery: String
        do {
            recovery = CharArray(10) { RECOVERY_ALPHABET[random.nextInt(RECOVERY_ALPHABET.length)] }.concatToString()
        } while (recovery.none(Char::isLetter) || recovery.none(Char::isDigit))
        val recoverySalt = randomBytes(16)
        record.put("recoverySalt", encoder.encodeToString(recoverySalt))
        record.put("recoveryDerived", encoder.encodeToString(derive(recovery, recoverySalt)))
        val protected = vault.seal(record.toString().toByteArray(Charsets.UTF_8))
        db.run("INSERT OR REPLACE INTO parent_credential(singleton_id,protected_record,updated_at_ms) VALUES(1,?,?)", protected, clock.now().wallMs)
        db.run("DELETE FROM parent_action_ticket")
        resetThrottle()
        return recovery
    }

    private fun record(): JSONObject {
        val row = db.one("SELECT protected_record FROM parent_credential WHERE singleton_id=1") ?: throw GuardFailure("PARENT_AUTH_REQUIRED")
        return try {
            JSONObject(String(vault.open(row.bytes("protected_record")), Charsets.UTF_8)).also {
                requireGuard(it.getInt("version") == 1 && it.getInt("iterations") == iterations, "STORAGE_UNAVAILABLE")
            }
        } catch (_: Exception) { throw GuardFailure("STORAGE_UNAVAILABLE") }
    }

    private fun remainingWait(): Long {
        val state = db.one("SELECT * FROM parent_auth_throttle WHERE singleton_id=1") ?: throw GuardFailure("STORAGE_UNAVAILABLE")
        val duration = state.long("wait_duration_ms")
        if (duration == 0L) return 0
        val now = clock.now()
        val start = (state["wait_started_mono_ms"] as? Number)?.toLong() ?: now.monotonicMs
        if (state.optionalString("boot_id") != now.bootId || now.monotonicMs < start) {
            // A reboot must not erase the persisted rate limit.
            db.run("UPDATE parent_auth_throttle SET wait_started_mono_ms=?,boot_id=? WHERE singleton_id=1", now.monotonicMs, now.bootId)
            return duration
        }
        return (duration - (now.monotonicMs - start)).coerceAtLeast(0)
    }

    private fun resetThrottle() {
        db.run("UPDATE parent_auth_throttle SET failures=0,lock_level=0,wait_started_mono_ms=NULL,wait_duration_ms=0,boot_id=NULL WHERE singleton_id=1")
    }

    private fun noteFailure() {
        val state = db.one("SELECT * FROM parent_auth_throttle WHERE singleton_id=1") ?: throw GuardFailure("STORAGE_UNAVAILABLE")
        val failures = state.int("failures") + 1
        val level = state.int("lock_level") + if (failures % 5 == 0) 1 else 0
        val now = clock.now()
        val wait = if (failures % 5 == 0) (300_000L * (1L shl (level - 1).coerceIn(0, 4))).coerceAtMost(3_600_000L) else 0L
        db.run("UPDATE parent_auth_throttle SET failures=?,lock_level=?,wait_started_mono_ms=?,wait_duration_ms=?,boot_id=? WHERE singleton_id=1",
            failures, level, now.monotonicMs, wait, now.bootId)
    }

    private fun verifyValue(value: String, recovery: Boolean): String? {
        if (remainingWait() > 0) return "PARENT_AUTH_RATE_LIMITED"
        val record = record()
        val salt = decoder.decode(record.getString(if (recovery) "recoverySalt" else "salt"))
        val expected = decoder.decode(record.getString(if (recovery) "recoveryDerived" else "derived"))
        val normalized = if (recovery) normalizeRecovery(value) else value
        if (normalized.length > 128 || !MessageDigest.isEqual(expected, derive(normalized, salt))) {
            noteFailure()
            return if (remainingWait() > 0) "PARENT_AUTH_RATE_LIMITED" else "PARENT_AUTH_FAILED"
        }
        resetThrottle()
        return null
    }

    fun verify(password: String, action: String, sessionId: String?, stateVersion: Int): JSONObject {
        requireGuard(action in actions, "INVALID_ARGUMENT")
        // Return a failure value inside the transaction, then throw outside it. Rate limits must commit.
        val result = db.transaction {
            val failure = verifyValue(password, false)
            if (failure != null) obj("error" to failure, "retryAfterSeconds" to (remainingWait() + 999) / 1000)
            else {
                val now = clock.now()
                val token = encoder.encodeToString(randomBytes(32))
                db.run("DELETE FROM parent_action_ticket WHERE consumed=1 OR boot_id<>? OR issued_mono_ms<?", now.bootId, now.monotonicMs - ticketLifetimeMs)
                db.run("INSERT INTO parent_action_ticket(token_hash,action,session_id,state_version,issued_mono_ms,boot_id) VALUES(?,?,?,?,?,?)",
                    sha256(token), action, sessionId, stateVersion, now.monotonicMs, now.bootId)
                obj("authorizationTicket" to token, "expiresInSeconds" to ticketLifetimeMs / 1000)
            }
        }
        return result
    }

    /** Must be called within the same transaction as the protected business action. */
    fun consume(token: String?, action: String, sessionId: String?, stateVersion: Int) {
        requireGuard(!token.isNullOrBlank() && token.length <= 128, "PARENT_AUTH_REQUIRED")
        val row = db.one("SELECT * FROM parent_action_ticket WHERE token_hash=?", sha256(token!!)) ?: throw GuardFailure("PARENT_AUTH_REQUIRED")
        val now = clock.now()
        requireGuard(row.int("consumed") == 0 && row.string("action") == action && row.optionalString("session_id") == sessionId
            && row.int("state_version") == stateVersion && row.string("boot_id") == now.bootId
            && now.monotonicMs - row.long("issued_mono_ms") in 0 until ticketLifetimeMs, "PARENT_AUTH_REQUIRED")
        db.run("UPDATE parent_action_ticket SET consumed=1 WHERE token_hash=?", sha256(token))
    }

    fun recover(code: String, newPassword: String): JSONObject {
        validatePassword(newPassword)
        return db.transaction {
            val failure = verifyValue(code, true)
            if (failure != null) obj("error" to failure, "retryAfterSeconds" to (remainingWait() + 999) / 1000)
            else obj("recoveryCode" to writeCredential(newPassword), "configured" to true)
        }
    }

    fun status(): JSONObject = db.transaction {
        obj("configured" to isConfigured(), "retryAfterSeconds" to (remainingWait() + 999) / 1000)
    }
}
