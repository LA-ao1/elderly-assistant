package com.elderly.assistant.elder

import com.elderly.assistant.core.storage.SessionStore

sealed class PinVerifyResult {
    data object Success : PinVerifyResult()
    data class WrongPin(val remainingAttempts: Int) : PinVerifyResult()
    data class LockedOut(val remainingSeconds: Long) : PinVerifyResult()
}

/**
 * Pure 4-digit child maintenance PIN verifier with 3-strike lockout (ticket 005, spec §3.1.4).
 */
class ElderGuardPinManager(
    private val expectedPinProvider: () -> String,
    private val maxFailedAttempts: Int = DEFAULT_MAX_FAILED_ATTEMPTS,
    private val lockoutDurationMs: Long = DEFAULT_LOCKOUT_DURATION_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    constructor(
        sessionStore: SessionStore,
        maxFailedAttempts: Int = DEFAULT_MAX_FAILED_ATTEMPTS,
        lockoutDurationMs: Long = DEFAULT_LOCKOUT_DURATION_MS,
        clock: () -> Long = { System.currentTimeMillis() },
    ) : this(
        expectedPinProvider = { sessionStore.guardPin },
        maxFailedAttempts = maxFailedAttempts,
        lockoutDurationMs = lockoutDurationMs,
        clock = clock,
    )

    private var failedAttempts: Int = 0
    private var lockedUntilMs: Long = 0L

    fun isLockedOut(): Boolean = remainingLockoutSeconds() > 0L

    fun remainingLockoutSeconds(): Long {
        val now = clock()
        if (lockedUntilMs <= now) return 0L
        return ((lockedUntilMs - now) + 999L) / 1000L
    }

    fun verify(inputPin: String): PinVerifyResult {
        val now = clock()
        if (lockedUntilMs > now) {
            return PinVerifyResult.LockedOut(remainingLockoutSeconds())
        }
        // Clear expired lockout window.
        if (lockedUntilMs != 0L && now >= lockedUntilMs) {
            lockedUntilMs = 0L
            failedAttempts = 0
        }

        val expected = expectedPinProvider().trim()
        val candidate = inputPin.trim()

        if (candidate.length == PIN_LENGTH && candidate == expected) {
            failedAttempts = 0
            lockedUntilMs = 0L
            return PinVerifyResult.Success
        }

        failedAttempts += 1
        val remaining = (maxFailedAttempts - failedAttempts).coerceAtLeast(0)
        return if (remaining == 0) {
            lockedUntilMs = now + lockoutDurationMs
            PinVerifyResult.LockedOut(remainingLockoutSeconds())
        } else {
            PinVerifyResult.WrongPin(remainingAttempts = remaining)
        }
    }

    fun reset() {
        failedAttempts = 0
        lockedUntilMs = 0L
    }

    companion object {
        const val PIN_LENGTH = 4
        const val DEFAULT_MAX_FAILED_ATTEMPTS = 3
        const val DEFAULT_LOCKOUT_DURATION_MS = 60_000L

        fun isValidPinFormat(pin: String): Boolean =
            pin.length == PIN_LENGTH && pin.all { it.isDigit() }
    }
}
