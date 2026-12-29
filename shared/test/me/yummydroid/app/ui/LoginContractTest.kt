package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.LoginFormState
import me.yummydroid.app.clearPasswordInput
import me.yummydroid.app.hasLoginCredentials

class LoginContractTest {
    @Test
    fun blankFieldsDoNotCountAsCredentials() {
        assertFalse(hasLoginCredentials(" \t", "secret"))
        assertFalse(hasLoginCredentials("viewer", "\n "))
        assertTrue(hasLoginCredentials(" viewer ", " x "))
    }

    @Test
    fun submissionTrimsOnlyTheLoginAndRespectsThePasswordLifetime() {
        val form = LoginFormState()
        form.login = " viewer@example.invalid "
        form.password.edit { replace(0, length, " pass word ") }
        assertTrue(form.complete)
        val submissions = mutableListOf<Pair<String, String>>()
        fun record(login: String, password: String) {
            submissions += login to password
        }
        form.submit(enabled = false, onLogin = ::record)
        assertTrue(submissions.isEmpty())
        form.submit(enabled = true, onLogin = ::record)
        assertEquals(" pass word ", form.password.text.toString())
        form.password.clearPasswordInput()
        form.submit(enabled = true, onLogin = ::record)
        assertEquals(listOf("viewer@example.invalid" to " pass word "), submissions)
        assertTrue(form.password.text.isEmpty())
        assertFalse(form.complete)
    }

    @Test
    fun comparisonKeepsLeadingZeroesAndRejectsAnythingExceptSixAsciiDigits() {
        assertEquals("001 042", pairingComparisonCode("001042"))
        for (invalid in listOf("12345", "1234567", "123 456", "12345a", "１２３４５６")) {
            assertFailsWith<IllegalArgumentException> { pairingComparisonCode(invalid) }
        }
    }

    @Test
    fun qrEncodingKeepsTheQuietZoneAndRejectsEmptyOffers() {
        val matrix = pairingQr("https://example.invalid/account")
        assertEquals(matrix.width, matrix.height)
        val bounds = matrix.enclosingRectangle
        assertEquals(listOf(4, 4, matrix.width - 8, matrix.height - 8), bounds.toList())
        assertFailsWith<IllegalArgumentException> { pairingQr("") }
    }
}
