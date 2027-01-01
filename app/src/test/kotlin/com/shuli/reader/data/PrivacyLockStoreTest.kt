package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyLockStoreTest {

    @Test
    fun pinValidation_enforcesMin4DigitsWithoutFixed6Cap() {
        assertFalse(PrivacyLockStore.isValidPinFormat(""))
        assertFalse(PrivacyLockStore.isValidPinFormat("123"))
        assertFalse(PrivacyLockStore.isValidPinFormat("12a4"))
        assertTrue(PrivacyLockStore.isValidPinFormat("1234"))
        assertTrue(PrivacyLockStore.isValidPinFormat("12345"))
        assertTrue(PrivacyLockStore.isValidPinFormat("123456"))
        assertTrue(PrivacyLockStore.isValidPinFormat("12345678"))
        assertTrue(PrivacyLockStore.isValidPinFormat("1234567890123456"))
        assertFalse(PrivacyLockStore.isValidPinFormat("12345678901234567"))
    }

    @Test
    fun patternValidation_andCanonicalizationWork() {
        assertFalse(PrivacyLockStore.isValidPattern(listOf(0, 1, 2)))
        assertFalse(PrivacyLockStore.isValidPattern(listOf(0, 1, 1, 2)))
        assertFalse(PrivacyLockStore.isValidPattern(listOf(0, 1, 2, 9)))
        assertTrue(PrivacyLockStore.isValidPattern(listOf(0, 1, 2, 5, 4)))
        assertEquals("0-1-2-5-4", PrivacyLockStore.canonicalizePattern(listOf(0, 1, 2, 5, 4)))
    }

    @Test
    fun expandPatternMidpoint_snapsStraightAndDiagonalJumpsOnly() {
        assertEquals(1, PrivacyLockStore.expandPatternMidpoint(0, 2))
        assertEquals(3, PrivacyLockStore.expandPatternMidpoint(0, 6))
        assertEquals(4, PrivacyLockStore.expandPatternMidpoint(0, 8))
        assertEquals(4, PrivacyLockStore.expandPatternMidpoint(2, 6))
        assertEquals(4, PrivacyLockStore.expandPatternMidpoint(1, 7))
        assertEquals(4, PrivacyLockStore.expandPatternMidpoint(3, 5))
        // 骑士跳/相邻点不触发自动吸附
        assertNull(PrivacyLockStore.expandPatternMidpoint(0, 1))
        assertNull(PrivacyLockStore.expandPatternMidpoint(0, 5))
        assertNull(PrivacyLockStore.expandPatternMidpoint(1, 6))
    }

    @Test
    fun lockoutPolicy_triggers30sOnFifthFailureAndCountsDown() {
        val t0 = 1_000_000L
        val f1 = PrivacyLockStore.evaluateFailure(0, t0)
        assertEquals(1, f1.failedAttempts)
        assertEquals(UnlockAttemptResult.Invalid(4), f1.result)

        val f4 = PrivacyLockStore.evaluateFailure(3, t0)
        assertEquals(4, f4.failedAttempts)
        assertEquals(UnlockAttemptResult.Invalid(1), f4.result)

        val f5 = PrivacyLockStore.evaluateFailure(4, t0)
        assertEquals(0, f5.failedAttempts)
        assertEquals(t0 + 30_000L, f5.lockoutUntilMs)
        assertEquals(UnlockAttemptResult.LockedOut(30), f5.result)

        assertEquals(30, PrivacyLockStore.computeRemainingLockoutSeconds(f5.lockoutUntilMs, t0))
        assertEquals(15, PrivacyLockStore.computeRemainingLockoutSeconds(f5.lockoutUntilMs, t0 + 15_000L))
        assertEquals(1, PrivacyLockStore.computeRemainingLockoutSeconds(f5.lockoutUntilMs, t0 + 29_900L))
        assertEquals(0, PrivacyLockStore.computeRemainingLockoutSeconds(f5.lockoutUntilMs, t0 + 30_000L))
    }

    @Test
    fun hashSecret_isSaltedAndDeterministic() {
        val h1 = PrivacyLockStore.hashSecret("0-1-2-5-4", "saltA")
        val h2 = PrivacyLockStore.hashSecret("0-1-2-5-4", "saltA")
        val h3 = PrivacyLockStore.hashSecret("0-1-2-5-4", "saltB")
        assertEquals(h1, h2)
        assertNotEquals(h1, h3)
    }

    @Test
    fun defaultActiveMode_respectsPreferenceAndAvailability() {
        assertEquals(
            UnlockMode.Pattern,
            PrivacyLockState(hasPattern = true, hasPin = true, preferredUnlockMode = UnlockMode.Pattern).defaultActiveMode,
        )
        assertEquals(
            UnlockMode.Pin,
            PrivacyLockState(hasPattern = true, hasPin = true, preferredUnlockMode = UnlockMode.Pin).defaultActiveMode,
        )
        assertEquals(
            UnlockMode.Pin,
            PrivacyLockState(hasPattern = false, hasPin = true, preferredUnlockMode = UnlockMode.Pattern).defaultActiveMode,
        )
        assertEquals(
            UnlockMode.Pattern,
            PrivacyLockState(hasPattern = true, hasPin = false, preferredUnlockMode = UnlockMode.Pin).defaultActiveMode,
        )
    }
}
