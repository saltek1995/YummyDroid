package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.SavedAccountConsent.Refresh
import me.yummydroid.app.data.SavedAccountConsent.Remember
import me.yummydroid.app.data.SavedAccountConsent.Temporary

class ClientSavedAccountPolicyTest {
    private val alice = UserProfile(1L, "Alice", "")
    private val bob = UserProfile(2L, "Bob", "")
    private val current = ClientAuthSession("rotated-alice", alice)
    private val saved = mutableMapOf(alice.id to "old-alice", bob.id to "bob-token")
    private val policy = ClientSavedAccountPolicy(saved::get)

    @Test
    fun sameViewerLoginOnlyActivatesTheRememberedIncomingCredential() {
        val next = ClientAuthSession("new-alice", alice)
        for (incoming in listOf(Temporary, Remember)) for (outgoing in listOf(Temporary, Remember)) {
            val plan = policy.login(next, incoming, current, outgoing)
            val expected = when {
                incoming == Remember -> listOf(next)
                outgoing == Remember -> listOf(current)
                else -> emptyList()
            }
            assertEquals(expected, plan.writes)
            assertEquals(if (incoming == Remember) alice.id else null, plan.activeSavedId)
            assertEquals(next, plan.session)
            assertFalse(plan.toString().contains(next.token))
        }
    }

    @Test
    fun switchRefreshesAnOptedInViewerAndNeverRecreatesAForgottenLogin() {
        fun switch(consent: SavedAccountConsent) =
            assertNotNull(policy.switch(bob.id, "bob-token", bob, current, consent))
        val plan = switch(Refresh)
        assertEquals(listOf(current.token, "bob-token"), plan.writes.map { it.token })
        assertEquals(bob.id, plan.activeSavedId)
        assertEquals(bob, plan.session.profile)
        saved.remove(alice.id)
        assertEquals(listOf(bob), switch(Refresh).writes.map { it.profile })
        assertEquals(listOf(bob), switch(Temporary).writes.map { it.profile })
        assertEquals(listOf(alice, bob), switch(Remember).writes.map { it.profile })
        assertTrue(policy.login(current, Refresh).writes.isEmpty())
        assertEquals(listOf(current), policy.login(current, Remember).writes)
    }

    @Test
    fun switchRequiresTheSameSelectedLoginAndACompleteVerifiedProfile() {
        fun switch(user: UserProfile) = policy.switch(bob.id, "bob-token", user, null, Temporary)
        assertNull(switch(alice))
        assertNull(switch(bob.copy(nickname = " ")))
        assertNotNull(switch(bob))
        saved[bob.id] = "replacement"
        assertNull(switch(bob))
        saved.remove(bob.id)
        assertNull(switch(bob))
        assertFailsWith<IllegalArgumentException> { policy.login(ClientAuthSession("", bob), Remember) }
    }

    @Test
    fun aRejectionOrPasswordChangeCanOnlyAffectTheCheckedLogin() {
        val rejected = RejectedSession(alice.id, current.token, "old-alice")
        assertEquals(alice.id, policy.rejectedId(rejected))
        assertNull(policy.replacement(current, "new-alice"))
        saved[alice.id] = current.token
        assertEquals("new-alice", policy.replacement(current, "new-alice")?.token)
        assertEquals(alice.id, policy.rejectedId(rejected))
        saved[alice.id] = "new-alice"
        assertNull(policy.rejectedId(rejected))
        assertNull(policy.replacement(current, "again"))
        assertNull(policy.rejectedId(RejectedSession(bob.id, "new-alice")))
    }
}
