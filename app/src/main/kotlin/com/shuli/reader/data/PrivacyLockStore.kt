package com.shuli.reader.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom

enum class UnlockMode(val key: String, val label: String) {
    Pattern("pattern", "图案"),
    Pin("pin", "密码");

    companion object {
        fun fromKey(raw: String?): UnlockMode =
            entries.firstOrNull { it.key == raw } ?: Pattern
    }
}

sealed interface UnlockAttemptResult {
    data object Success : UnlockAttemptResult
    data class Invalid(val remainingAttempts: Int) : UnlockAttemptResult
    data class LockedOut(val remainingSeconds: Int) : UnlockAttemptResult
}

data class PrivacyLockState(
    val appLockEnabled: Boolean = false,
    val hasPin: Boolean = false,
    val pinLength: Int = 0,
    val hasPattern: Boolean = false,
    val preferredUnlockMode: UnlockMode = UnlockMode.Pattern,
    val useDeviceAuth: Boolean = true,
    val hideRecentsPreview: Boolean = false,
    val hiddenGroupIds: Set<String> = emptySet(),
    val failedAttempts: Int = 0,
    val lockoutUntilMs: Long = 0L,
) {
    val defaultActiveMode: UnlockMode
        get() = when {
            preferredUnlockMode == UnlockMode.Pattern && hasPattern -> UnlockMode.Pattern
            preferredUnlockMode == UnlockMode.Pin && hasPin -> UnlockMode.Pin
            hasPattern -> UnlockMode.Pattern
            hasPin -> UnlockMode.Pin
            else -> UnlockMode.Pin
        }
}

/**
 * 隐私书架与应用锁状态存储：
 * - PIN（最短 4 位）与九宫格图案均仅保存加盐 SHA-256 哈希，不保存明文；
 * - 连续错误 5 次触发 30 秒锁定并持久化到期时间戳（防杀进程绕过）；
 * - 支持隐藏指定书架分组与最近任务缩略图 `FLAG_SECURE`。
 */
class PrivacyLockStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<PrivacyLockState> = _state.asStateFlow()

    val isAppLockConfigured: Boolean
        get() {
            val s = _state.value
            return s.appLockEnabled && (s.hasPin || s.hasPattern || s.useDeviceAuth)
        }

    fun setAppLockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LOCK_ENABLED, enabled).apply()
        _state.value = _state.value.copy(appLockEnabled = enabled)
    }

    fun setUseDeviceAuth(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_USE_DEVICE_AUTH, enabled).apply()
        _state.value = _state.value.copy(useDeviceAuth = enabled)
    }

    fun setHideRecentsPreview(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HIDE_RECENTS, enabled).apply()
        _state.value = _state.value.copy(hideRecentsPreview = enabled)
    }

    fun setPreferredUnlockMode(mode: UnlockMode) {
        prefs.edit().putString(KEY_PREFERRED_MODE, mode.key).apply()
        _state.value = _state.value.copy(preferredUnlockMode = mode)
    }

    fun setPin(pin: String): Boolean {
        if (!isValidPinFormat(pin)) return false
        val salt = generateSaltHex()
        val hash = hashSecret(pin, salt)
        prefs.edit()
            .putString(KEY_PIN_SALT, salt)
            .putString(KEY_PIN_HASH, hash)
            .putInt(KEY_PIN_LEN, pin.length)
            .apply()
        _state.value = _state.value.copy(hasPin = true, pinLength = pin.length)
        return true
    }

    fun clearPin() {
        prefs.edit()
            .remove(KEY_PIN_SALT)
            .remove(KEY_PIN_HASH)
            .remove(KEY_PIN_LEN)
            .apply()
        val cur = _state.value
        val nextMode = if (cur.preferredUnlockMode == UnlockMode.Pin && cur.hasPattern) UnlockMode.Pattern else cur.preferredUnlockMode
        if (nextMode != cur.preferredUnlockMode) {
            prefs.edit().putString(KEY_PREFERRED_MODE, nextMode.key).apply()
        }
        _state.value = cur.copy(hasPin = false, pinLength = 0, preferredUnlockMode = nextMode)
    }

    fun verifyPin(pin: String): Boolean {
        val salt = prefs.getString(KEY_PIN_SALT, null) ?: return false
        val stored = prefs.getString(KEY_PIN_HASH, null) ?: return false
        return MessageDigest.isEqual(
            hashSecret(pin, salt).toByteArray(Charsets.UTF_8),
            stored.toByteArray(Charsets.UTF_8),
        )
    }

    fun setPattern(nodes: List<Int>): Boolean {
        if (!isValidPattern(nodes)) return false
        val canonical = canonicalizePattern(nodes)
        val salt = generateSaltHex()
        val hash = hashSecret(canonical, salt)
        prefs.edit()
            .putString(KEY_PATTERN_SALT, salt)
            .putString(KEY_PATTERN_HASH, hash)
            .apply()
        _state.value = _state.value.copy(hasPattern = true)
        return true
    }

    fun clearPattern() {
        prefs.edit()
            .remove(KEY_PATTERN_SALT)
            .remove(KEY_PATTERN_HASH)
            .apply()
        val cur = _state.value
        val nextMode = if (cur.preferredUnlockMode == UnlockMode.Pattern && cur.hasPin) UnlockMode.Pin else cur.preferredUnlockMode
        if (nextMode != cur.preferredUnlockMode) {
            prefs.edit().putString(KEY_PREFERRED_MODE, nextMode.key).apply()
        }
        _state.value = cur.copy(hasPattern = false, preferredUnlockMode = nextMode)
    }

    fun verifyPattern(nodes: List<Int>): Boolean {
        if (!isValidPattern(nodes)) return false
        val salt = prefs.getString(KEY_PATTERN_SALT, null) ?: return false
        val stored = prefs.getString(KEY_PATTERN_HASH, null) ?: return false
        val canonical = canonicalizePattern(nodes)
        return MessageDigest.isEqual(
            hashSecret(canonical, salt).toByteArray(Charsets.UTF_8),
            stored.toByteArray(Charsets.UTF_8),
        )
    }

    fun remainingLockoutSeconds(nowMs: Long = System.currentTimeMillis()): Int {
        val until = _state.value.lockoutUntilMs
        return computeRemainingLockoutSeconds(until, nowMs)
    }

    fun attemptPin(pin: String, nowMs: Long = System.currentTimeMillis()): UnlockAttemptResult {
        val locked = remainingLockoutSeconds(nowMs)
        if (locked > 0) return UnlockAttemptResult.LockedOut(locked)
        return if (verifyPin(pin)) {
            resetLockout()
            UnlockAttemptResult.Success
        } else {
            recordFailure(nowMs)
        }
    }

    fun attemptPattern(nodes: List<Int>, nowMs: Long = System.currentTimeMillis()): UnlockAttemptResult {
        val locked = remainingLockoutSeconds(nowMs)
        if (locked > 0) return UnlockAttemptResult.LockedOut(locked)
        return if (verifyPattern(nodes)) {
            resetLockout()
            UnlockAttemptResult.Success
        } else {
            recordFailure(nowMs)
        }
    }

    fun recordBiometricFailure(nowMs: Long = System.currentTimeMillis()): UnlockAttemptResult {
        val locked = remainingLockoutSeconds(nowMs)
        if (locked > 0) return UnlockAttemptResult.LockedOut(locked)
        return recordFailure(nowMs)
    }

    fun resetLockout() {
        if (_state.value.failedAttempts == 0 && _state.value.lockoutUntilMs == 0L) return
        prefs.edit()
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_UNTIL, 0L)
            .apply()
        _state.value = _state.value.copy(failedAttempts = 0, lockoutUntilMs = 0L)
    }

    private fun recordFailure(nowMs: Long): UnlockAttemptResult {
        val next = evaluateFailure(_state.value.failedAttempts, nowMs)
        prefs.edit()
            .putInt(KEY_FAILED_ATTEMPTS, next.failedAttempts)
            .putLong(KEY_LOCKOUT_UNTIL, next.lockoutUntilMs)
            .apply()
        _state.value = _state.value.copy(
            failedAttempts = next.failedAttempts,
            lockoutUntilMs = next.lockoutUntilMs,
        )
        return next.result
    }

    fun isGroupHidden(groupId: String): Boolean = groupId in _state.value.hiddenGroupIds

    fun setGroupHidden(groupId: String, hidden: Boolean) {
        val cur = _state.value.hiddenGroupIds
        val next = if (hidden) cur + groupId else cur - groupId
        if (next == cur) return
        prefs.edit().putStringSet(KEY_HIDDEN_GROUPS, next.toSet()).apply()
        _state.value = _state.value.copy(hiddenGroupIds = next)
    }

    fun removeDeletedGroupIds(validGroupIds: Set<String>) {
        val cur = _state.value.hiddenGroupIds
        val next = cur.intersect(validGroupIds)
        if (next.size == cur.size) return
        prefs.edit().putStringSet(KEY_HIDDEN_GROUPS, next.toSet()).apply()
        _state.value = _state.value.copy(hiddenGroupIds = next)
    }

    fun reload() {
        _state.value = loadState()
    }

    private fun loadState(): PrivacyLockState = PrivacyLockState(
        appLockEnabled = prefs.getBoolean(KEY_LOCK_ENABLED, false),
        hasPin = !prefs.getString(KEY_PIN_HASH, null).isNullOrEmpty(),
        pinLength = prefs.getInt(KEY_PIN_LEN, 0),
        hasPattern = !prefs.getString(KEY_PATTERN_HASH, null).isNullOrEmpty(),
        preferredUnlockMode = UnlockMode.fromKey(prefs.getString(KEY_PREFERRED_MODE, null)),
        useDeviceAuth = prefs.getBoolean(KEY_USE_DEVICE_AUTH, true),
        hideRecentsPreview = prefs.getBoolean(KEY_HIDE_RECENTS, false),
        hiddenGroupIds = prefs.getStringSet(KEY_HIDDEN_GROUPS, emptySet())?.toSet().orEmpty(),
        failedAttempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0),
        lockoutUntilMs = prefs.getLong(KEY_LOCKOUT_UNTIL, 0L),
    )

    internal data class FailureTransition(
        val failedAttempts: Int,
        val lockoutUntilMs: Long,
        val result: UnlockAttemptResult,
    )

    companion object {
        const val PREFS_NAME = "privacy_lock_v1"
        const val MIN_PIN_LENGTH = 4
        const val MAX_PIN_LENGTH = 16
        const val MIN_PATTERN_NODES = 4
        const val MAX_ATTEMPTS = 5
        const val LOCKOUT_DURATION_MS = 30_000L

        private const val KEY_LOCK_ENABLED = "lock_enabled"
        private const val KEY_USE_DEVICE_AUTH = "use_device_auth"
        private const val KEY_HIDE_RECENTS = "hide_recents"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_PIN_LEN = "pin_len"
        private const val KEY_PATTERN_SALT = "pattern_salt"
        private const val KEY_PATTERN_HASH = "pattern_hash"
        private const val KEY_PREFERRED_MODE = "preferred_mode"
        private const val KEY_HIDDEN_GROUPS = "hidden_groups"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_UNTIL = "lockout_until_ms"

        /** PIN 仅限制最短 4 位纯数字（宽松上限 16 位防误贴超长串）。 */
        fun isValidPinFormat(pin: String): Boolean =
            pin.length in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it in '0'..'9' }

        fun isValidPattern(nodes: List<Int>): Boolean =
            nodes.size in MIN_PATTERN_NODES..9 &&
                nodes.all { it in 0..8 } &&
                nodes.distinct().size == nodes.size

        fun canonicalizePattern(nodes: List<Int>): String = nodes.joinToString("-")

        /** 自动吸附九宫格直连路径上的中间节点（如 0→2 自动经过 1）。 */
        fun expandPatternMidpoint(prev: Int, next: Int): Int? {
            if (prev !in 0..8 || next !in 0..8 || prev == next) return null
            val r1 = prev / 3
            val c1 = prev % 3
            val r2 = next / 3
            val c2 = next % 3
            if ((r1 + r2) % 2 != 0 || (c1 + c2) % 2 != 0) return null
            val mid = ((r1 + r2) / 2) * 3 + ((c1 + c2) / 2)
            return if (mid != prev && mid != next) mid else null
        }

        internal fun computeRemainingLockoutSeconds(lockoutUntilMs: Long, nowMs: Long): Int {
            val diff = lockoutUntilMs - nowMs
            if (diff <= 0L) return 0
            return ((diff + 999L) / 1000L).toInt()
        }

        internal fun evaluateFailure(currentFailures: Int, nowMs: Long): FailureTransition {
            val nextCount = currentFailures + 1
            return if (nextCount >= MAX_ATTEMPTS) {
                FailureTransition(
                    failedAttempts = 0,
                    lockoutUntilMs = nowMs + LOCKOUT_DURATION_MS,
                    result = UnlockAttemptResult.LockedOut((LOCKOUT_DURATION_MS / 1000L).toInt()),
                )
            } else {
                FailureTransition(
                    failedAttempts = nextCount,
                    lockoutUntilMs = 0L,
                    result = UnlockAttemptResult.Invalid(MAX_ATTEMPTS - nextCount),
                )
            }
        }

        internal fun generateSaltHex(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        internal fun hashSecret(secret: String, salt: String): String {
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest("$salt:$secret".toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
