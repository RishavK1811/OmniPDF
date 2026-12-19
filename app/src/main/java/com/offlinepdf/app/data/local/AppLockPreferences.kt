package com.offlinepdf.app.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.offlinepdf.app.data.security.BiometricAuthHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.inject.Inject
import javax.inject.Singleton

enum class AppLockMode(val displayName: String) {
    NONE("Off"),
    PIN_ONLY("PIN Only"),
    FINGERPRINT_ONLY("Fingerprint Only"),
    BOTH("PIN + Fingerprint");

    val isEnabled: Boolean
        get() = this != NONE

    val usesPin: Boolean
        get() = this == PIN_ONLY || this == BOTH

    val usesFingerprint: Boolean
        get() = this == FINGERPRINT_ONLY || this == BOTH
}

enum class BiometricStatus {
    AVAILABLE,
    NONE_ENROLLED,
    NO_HARDWARE,
    HARDWARE_UNAVAILABLE
}

sealed interface PinVerificationResult {
    data object Success : PinVerificationResult
    data class Incorrect(
        val failedAttempts: Int,
        val remainingAttemptsBeforeLockout: Int
    ) : PinVerificationResult

    data class LockedOut(val remainingSeconds: Int) : PinVerificationResult
}

private val Context.appLockDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "app_lock_prefs"
)

@Singleton
class AppLockPreferences internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val clock: () -> Long = System::currentTimeMillis
) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        dataStore = context.appLockDataStore,
        clock = System::currentTimeMillis
    )

    val lockMode: Flow<AppLockMode> = dataStore.data.map { prefs ->
        val raw = prefs[KEY_LOCK_MODE]
        AppLockMode.entries.firstOrNull { it.name == raw } ?: AppLockMode.NONE
    }

    val hasPinConfigured: Flow<Boolean> = dataStore.data.map { prefs ->
        !prefs[KEY_PIN_HASH].isNullOrBlank() && !prefs[KEY_PIN_SALT].isNullOrBlank()
    }

    val hasRecoveryKeyFlow: Flow<Boolean> = dataStore.data.map { prefs ->
        !prefs[KEY_RECOVERY_HASH].isNullOrBlank() && !prefs[KEY_RECOVERY_SALT].isNullOrBlank()
    }

    val lockoutUntilMs: Flow<Long> = dataStore.data.map { prefs ->
        prefs[KEY_LOCKOUT_UNTIL_MS] ?: 0L
    }

    val recoveryLockoutUntilMs: Flow<Long> = dataStore.data.map { prefs ->
        prefs[KEY_RECOVERY_LOCKOUT_UNTIL_MS] ?: 0L
    }

    val autoClearClipboard: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_AUTO_CLEAR_CLIPBOARD] ?: true
    }

    suspend fun setAutoClearClipboard(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_AUTO_CLEAR_CLIPBOARD] = enabled
        }
    }

    suspend fun setPin(pin: String) {
        require(isValidPinFormat(pin)) { "PIN must be 4 or 6 digits." }
        val (hash, salt) = createSaltedPinHash(pin, PBKDF2_ITERATIONS)
        dataStore.edit { prefs ->
            prefs[KEY_PIN_HASH] = hash
            prefs[KEY_PIN_SALT] = salt
            prefs[KEY_PIN_ITERATIONS] = PBKDF2_ITERATIONS
            prefs.remove(KEY_FAILED_ATTEMPTS)
            prefs.remove(KEY_LOCKOUT_UNTIL_MS)
        }
    }

    suspend fun verifyPin(pin: String): Boolean {
        return verifyPinWithStatus(pin) == PinVerificationResult.Success
    }

    suspend fun verifyPinWithStatus(pin: String): PinVerificationResult {
        val now = clock()
        val prefs = dataStore.data.first()
        val currentLockoutUntil = prefs[KEY_LOCKOUT_UNTIL_MS] ?: 0L
        if (now < currentLockoutUntil) {
            val remainingSeconds = ((currentLockoutUntil - now + 999L) / 1000L)
                .toInt()
                .coerceAtLeast(1)
            return PinVerificationResult.LockedOut(remainingSeconds)
        }

        val storedHash = prefs[KEY_PIN_HASH]
        val storedSalt = prefs[KEY_PIN_SALT]
        val storedIterations = (prefs[KEY_PIN_ITERATIONS] ?: LEGACY_PBKDF2_ITERATIONS)
            .coerceAtLeast(LEGACY_PBKDF2_ITERATIONS)

        if (!isValidPinFormat(pin) || storedHash.isNullOrBlank() || storedSalt.isNullOrBlank()) {
            return recordFailedAttempt(now)
        }

        val matches = verifySaltedPinHash(
            pin = pin,
            storedHashBase64 = storedHash,
            storedSaltBase64 = storedSalt,
            iterations = storedIterations
        )

        if (matches) {
            val shouldUpgradeIterations = storedIterations < PBKDF2_ITERATIONS
            val upgraded = if (shouldUpgradeIterations) {
                createSaltedPinHash(pin, PBKDF2_ITERATIONS)
            } else {
                null
            }
            dataStore.edit { editable ->
                editable.remove(KEY_FAILED_ATTEMPTS)
                editable.remove(KEY_LOCKOUT_UNTIL_MS)
                if (upgraded != null) {
                    editable[KEY_PIN_HASH] = upgraded.first
                    editable[KEY_PIN_SALT] = upgraded.second
                    editable[KEY_PIN_ITERATIONS] = PBKDF2_ITERATIONS
                }
            }
            return PinVerificationResult.Success
        }

        return recordFailedAttempt(now)
    }

    private suspend fun recordFailedAttempt(nowMs: Long): PinVerificationResult {
        var result: PinVerificationResult = PinVerificationResult.Incorrect(1, MAX_FAILED_PIN_ATTEMPTS - 1)
        dataStore.edit { editable ->
            val attempts = (editable[KEY_FAILED_ATTEMPTS] ?: 0) + 1
            editable[KEY_FAILED_ATTEMPTS] = attempts
            if (attempts >= MAX_FAILED_PIN_ATTEMPTS) {
                val lockoutMs = calculateLockoutDurationMs(attempts)
                editable[KEY_LOCKOUT_UNTIL_MS] = nowMs + lockoutMs
                val seconds = ((lockoutMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                result = PinVerificationResult.LockedOut(seconds)
            } else {
                editable.remove(KEY_LOCKOUT_UNTIL_MS)
                result = PinVerificationResult.Incorrect(
                    failedAttempts = attempts,
                    remainingAttemptsBeforeLockout = (MAX_FAILED_PIN_ATTEMPTS - attempts).coerceAtLeast(0)
                )
            }
        }
        return result
    }

    suspend fun resetFailedPinAttempts() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_FAILED_ATTEMPTS)
            prefs.remove(KEY_LOCKOUT_UNTIL_MS)
        }
    }

    suspend fun hasRecoveryKey(): Boolean {
        val prefs = dataStore.data.first()
        return !prefs[KEY_RECOVERY_HASH].isNullOrBlank() && !prefs[KEY_RECOVERY_SALT].isNullOrBlank()
    }

    /**
     * Generates a fresh 16-character recovery key, stores ONLY its salted PBKDF2-HMAC-SHA256
     * hash/salt in DataStore, and returns the formatted plaintext key once for the user to save.
     */
    suspend fun generateAndStoreRecoveryKey(): String {
        val key = generateRecoveryKey()
        val (hash, salt) = createSaltedRecoveryKeyHash(key, PBKDF2_ITERATIONS)
        dataStore.edit { prefs ->
            prefs[KEY_RECOVERY_HASH] = hash
            prefs[KEY_RECOVERY_SALT] = salt
            prefs[KEY_RECOVERY_ITERATIONS] = PBKDF2_ITERATIONS
            prefs.remove(KEY_RECOVERY_FAILED_ATTEMPTS)
            prefs.remove(KEY_RECOVERY_LOCKOUT_UNTIL_MS)
        }
        return key
    }

    suspend fun verifyRecoveryKeyWithStatus(rawKey: String): PinVerificationResult {
        val now = clock()
        val prefs = dataStore.data.first()
        val currentLockoutUntil = prefs[KEY_RECOVERY_LOCKOUT_UNTIL_MS] ?: 0L
        if (now < currentLockoutUntil) {
            val remainingSeconds = ((currentLockoutUntil - now + 999L) / 1000L)
                .toInt()
                .coerceAtLeast(1)
            return PinVerificationResult.LockedOut(remainingSeconds)
        }

        val storedHash = prefs[KEY_RECOVERY_HASH]
        val storedSalt = prefs[KEY_RECOVERY_SALT]
        val storedIterations = (prefs[KEY_RECOVERY_ITERATIONS] ?: PBKDF2_ITERATIONS)
            .coerceAtLeast(LEGACY_PBKDF2_ITERATIONS)

        if (!isValidRecoveryKeyFormat(rawKey) || storedHash.isNullOrBlank() || storedSalt.isNullOrBlank()) {
            return recordFailedRecoveryAttempt(now)
        }

        val matches = verifySaltedRecoveryKeyHash(
            rawKey = rawKey,
            storedHashBase64 = storedHash,
            storedSaltBase64 = storedSalt,
            iterations = storedIterations
        )

        if (matches) {
            dataStore.edit { editable ->
                editable.remove(KEY_RECOVERY_FAILED_ATTEMPTS)
                editable.remove(KEY_RECOVERY_LOCKOUT_UNTIL_MS)
            }
            return PinVerificationResult.Success
        }

        return recordFailedRecoveryAttempt(now)
    }

    private suspend fun recordFailedRecoveryAttempt(nowMs: Long): PinVerificationResult {
        var result: PinVerificationResult = PinVerificationResult.Incorrect(1, MAX_FAILED_PIN_ATTEMPTS - 1)
        dataStore.edit { editable ->
            val attempts = (editable[KEY_RECOVERY_FAILED_ATTEMPTS] ?: 0) + 1
            editable[KEY_RECOVERY_FAILED_ATTEMPTS] = attempts
            if (attempts >= MAX_FAILED_PIN_ATTEMPTS) {
                val lockoutMs = calculateLockoutDurationMs(attempts)
                editable[KEY_RECOVERY_LOCKOUT_UNTIL_MS] = nowMs + lockoutMs
                val seconds = ((lockoutMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                result = PinVerificationResult.LockedOut(seconds)
            } else {
                editable.remove(KEY_RECOVERY_LOCKOUT_UNTIL_MS)
                result = PinVerificationResult.Incorrect(
                    failedAttempts = attempts,
                    remainingAttemptsBeforeLockout = (MAX_FAILED_PIN_ATTEMPTS - attempts).coerceAtLeast(0)
                )
            }
        }
        return result
    }

    /**
     * Overwrites ONLY the PIN hash/salt and resets failed-attempt counters.
     * Never deletes or modifies Room databases, files, signatures, caches, or other preferences.
     */
    suspend fun resetPinPreservingData(newPin: String) {
        require(isValidPinFormat(newPin)) { "PIN must be 4 or 6 digits." }
        val (hash, salt) = createSaltedPinHash(newPin, PBKDF2_ITERATIONS)
        dataStore.edit { prefs ->
            prefs[KEY_PIN_HASH] = hash
            prefs[KEY_PIN_SALT] = salt
            prefs[KEY_PIN_ITERATIONS] = PBKDF2_ITERATIONS
            prefs.remove(KEY_FAILED_ATTEMPTS)
            prefs.remove(KEY_LOCKOUT_UNTIL_MS)
            prefs.remove(KEY_RECOVERY_FAILED_ATTEMPTS)
            prefs.remove(KEY_RECOVERY_LOCKOUT_UNTIL_MS)
        }
    }

    suspend fun setLockMode(mode: AppLockMode) {
        dataStore.edit { prefs ->
            prefs[KEY_LOCK_MODE] = mode.name
        }
    }

    suspend fun clearPin() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_PIN_HASH)
            prefs.remove(KEY_PIN_SALT)
            prefs.remove(KEY_PIN_ITERATIONS)
            prefs.remove(KEY_FAILED_ATTEMPTS)
            prefs.remove(KEY_LOCKOUT_UNTIL_MS)
            val currentMode = AppLockMode.entries.firstOrNull { it.name == prefs[KEY_LOCK_MODE] }
                ?: AppLockMode.NONE
            prefs[KEY_LOCK_MODE] = resolveModeAfterPinToggle(currentMode, enablePin = false).name
        }
    }

    suspend fun clearLock() {
        dataStore.edit { prefs ->
            prefs[KEY_LOCK_MODE] = AppLockMode.NONE.name
            prefs.remove(KEY_PIN_HASH)
            prefs.remove(KEY_PIN_SALT)
            prefs.remove(KEY_PIN_ITERATIONS)
            prefs.remove(KEY_FAILED_ATTEMPTS)
            prefs.remove(KEY_LOCKOUT_UNTIL_MS)
        }
    }

    fun isBiometricAvailable(context: Context): BiometricStatus {
        return Companion.isBiometricAvailable(context)
    }

    companion object {
        private val KEY_LOCK_MODE = stringPreferencesKey("lock_mode")
        private val KEY_PIN_HASH = stringPreferencesKey("pin_hash")
        private val KEY_PIN_SALT = stringPreferencesKey("pin_salt")
        private val KEY_PIN_ITERATIONS = intPreferencesKey("pin_iterations")
        private val KEY_FAILED_ATTEMPTS = intPreferencesKey("failed_pin_attempts")
        private val KEY_LOCKOUT_UNTIL_MS = longPreferencesKey("pin_lockout_until_ms")
        private val KEY_RECOVERY_HASH = stringPreferencesKey("recovery_key_hash")
        private val KEY_RECOVERY_SALT = stringPreferencesKey("recovery_key_salt")
        private val KEY_RECOVERY_ITERATIONS = intPreferencesKey("recovery_key_iterations")
        private val KEY_RECOVERY_FAILED_ATTEMPTS = intPreferencesKey("failed_recovery_attempts")
        private val KEY_RECOVERY_LOCKOUT_UNTIL_MS = longPreferencesKey("recovery_lockout_until_ms")
        private val KEY_AUTO_CLEAR_CLIPBOARD = booleanPreferencesKey("auto_clear_clipboard")

        const val RECOVERY_KEY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        const val RECOVERY_KEY_LENGTH = 16
        private const val RECOVERY_GROUP_SIZE = 4
        private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
        const val PBKDF2_ITERATIONS = 120_000
        private const val LEGACY_PBKDF2_ITERATIONS = 10_000
        private const val KEY_LENGTH_BITS = 256
        private const val SALT_BYTES = 16
        const val MAX_FAILED_PIN_ATTEMPTS = 5
        const val BASE_LOCKOUT_DURATION_MS = 30_000L
        private const val MAX_PROGRESSIVE_SHIFT = 3

        fun calculateLockoutDurationMs(failedAttempts: Int): Long {
            if (failedAttempts < MAX_FAILED_PIN_ATTEMPTS) return 0L
            val extraFailures = (failedAttempts - MAX_FAILED_PIN_ATTEMPTS)
                .coerceIn(0, MAX_PROGRESSIVE_SHIFT)
            return BASE_LOCKOUT_DURATION_MS shl extraFailures
        }

        fun isValidPinFormat(pin: String): Boolean {
            return (pin.length == 4 || pin.length == 6) && pin.all { it.isDigit() }
        }

        fun generateRecoveryKey(random: SecureRandom = SecureRandom()): String {
            val builder = StringBuilder(RECOVERY_KEY_LENGTH + 3)
            for (i in 0 until RECOVERY_KEY_LENGTH) {
                if (i > 0 && i % RECOVERY_GROUP_SIZE == 0) {
                    builder.append('-')
                }
                builder.append(RECOVERY_KEY_ALPHABET[random.nextInt(RECOVERY_KEY_ALPHABET.length)])
            }
            return builder.toString()
        }

        fun normalizeRecoveryKey(raw: String): String {
            return raw.uppercase(Locale.US)
                .filter { it != ' ' && it != '-' && it != '\t' && it != '\n' && it != '\r' }
        }

        fun isValidRecoveryKeyFormat(raw: String): Boolean {
            val normalized = normalizeRecoveryKey(raw)
            return normalized.length == RECOVERY_KEY_LENGTH &&
                normalized.all { it in RECOVERY_KEY_ALPHABET }
        }

        fun createSaltedRecoveryKeyHash(
            rawKey: String,
            iterations: Int = PBKDF2_ITERATIONS
        ): Pair<String, String> {
            val normalized = normalizeRecoveryKey(rawKey)
            require(normalized.length == RECOVERY_KEY_LENGTH && normalized.all { it in RECOVERY_KEY_ALPHABET }) {
                "Invalid recovery key format."
            }
            return createSaltedPinHash(normalized, iterations)
        }

        fun verifySaltedRecoveryKeyHash(
            rawKey: String,
            storedHashBase64: String,
            storedSaltBase64: String,
            iterations: Int = PBKDF2_ITERATIONS
        ): Boolean {
            val normalized = normalizeRecoveryKey(rawKey)
            if (normalized.length != RECOVERY_KEY_LENGTH || normalized.any { it !in RECOVERY_KEY_ALPHABET }) {
                return false
            }
            return runCatching {
                val decoder = Base64.getDecoder()
                val expectedHash = decoder.decode(storedHashBase64)
                val salt = decoder.decode(storedSaltBase64)
                if (expectedHash.isEmpty() || salt.isEmpty()) return false
                val candidateHash = hashPin(normalized, salt, iterations)
                MessageDigest.isEqual(candidateHash, expectedHash)
            }.getOrDefault(false)
        }

        fun createSaltedPinHash(
            pin: String,
            iterations: Int = PBKDF2_ITERATIONS
        ): Pair<String, String> {
            val salt = ByteArray(SALT_BYTES)
            SecureRandom().nextBytes(salt)
            val hash = hashPin(pin, salt, iterations)
            val encoder = Base64.getEncoder()
            return encoder.encodeToString(hash) to encoder.encodeToString(salt)
        }

        fun verifySaltedPinHash(
            pin: String,
            storedHashBase64: String,
            storedSaltBase64: String,
            iterations: Int = PBKDF2_ITERATIONS
        ): Boolean {
            if (!isValidPinFormat(pin)) return false
            return runCatching {
                val decoder = Base64.getDecoder()
                val expectedHash = decoder.decode(storedHashBase64)
                val salt = decoder.decode(storedSaltBase64)
                if (expectedHash.isEmpty() || salt.isEmpty()) return false
                val candidateHash = hashPin(pin, salt, iterations)
                MessageDigest.isEqual(candidateHash, expectedHash)
            }.getOrDefault(false)
        }

        fun resolveModeAfterPinToggle(
            currentMode: AppLockMode,
            enablePin: Boolean
        ): AppLockMode {
            return if (enablePin) {
                when (currentMode) {
                    AppLockMode.NONE, AppLockMode.PIN_ONLY -> AppLockMode.PIN_ONLY
                    AppLockMode.FINGERPRINT_ONLY, AppLockMode.BOTH -> AppLockMode.BOTH
                }
            } else {
                when (currentMode) {
                    AppLockMode.NONE, AppLockMode.PIN_ONLY -> AppLockMode.NONE
                    AppLockMode.FINGERPRINT_ONLY, AppLockMode.BOTH -> AppLockMode.FINGERPRINT_ONLY
                }
            }
        }

        fun resolveModeAfterFingerprintToggle(
            currentMode: AppLockMode,
            enableFingerprint: Boolean
        ): AppLockMode {
            return if (enableFingerprint) {
                when (currentMode) {
                    AppLockMode.NONE, AppLockMode.FINGERPRINT_ONLY -> AppLockMode.FINGERPRINT_ONLY
                    AppLockMode.PIN_ONLY, AppLockMode.BOTH -> AppLockMode.BOTH
                }
            } else {
                when (currentMode) {
                    AppLockMode.NONE, AppLockMode.FINGERPRINT_ONLY -> AppLockMode.NONE
                    AppLockMode.PIN_ONLY, AppLockMode.BOTH -> AppLockMode.PIN_ONLY
                }
            }
        }

        fun isBiometricAvailable(context: Context): BiometricStatus {
            return BiometricAuthHelper.getBiometricStatus(context)
        }

        private fun hashPin(pin: String, salt: ByteArray, iterations: Int): ByteArray {
            val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, KEY_LENGTH_BITS)
            return try {
                SecretKeyFactory.getInstance(PBKDF2_ALGORITHM).generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }
    }
}
