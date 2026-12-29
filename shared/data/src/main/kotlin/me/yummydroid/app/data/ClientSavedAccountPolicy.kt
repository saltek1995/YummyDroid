package me.yummydroid.app.data

/** A refresh can update a previously remembered viewer, but cannot create consent.
 * A temporary login leaves any other saved credential for that viewer alone. */
enum class SavedAccountConsent {
    Temporary, Remember, Refresh;

    companion object {
        fun explicit(remember: Boolean) = if (remember) Remember else Temporary
    }
}

/** Resolve against a snapshot. The vault must guard the affected records against
 * concurrent changes until commit. Never include a credential in a data-class dump. */
class ClientSavedAccountPolicy(private val credential: (Long) -> String?) {
    class Activation internal constructor(
        val session: ClientAuthSession,
        val writes: List<ClientAuthSession>,
        val activeSavedId: Long?,
    )

    /** A switch can only activate the exact saved login which passed validation. */
    fun switch(
        selectedId: Long,
        token: String,
        verified: UserProfile,
        outgoing: ClientAuthSession?,
        rememberOutgoing: SavedAccountConsent,
    ): Activation? {
        if (verified.validateSessionOwner(selectedId) !is SessionValidation.Valid ||
            token.isBlank() || credential(selectedId) != token
        ) return null
        return login(ClientAuthSession(token, verified), SavedAccountConsent.Remember, outgoing, rememberOutgoing)
    }

    fun login(
        incoming: ClientAuthSession,
        rememberIncoming: SavedAccountConsent,
        outgoing: ClientAuthSession? = null,
        rememberOutgoing: SavedAccountConsent = SavedAccountConsent.Temporary,
    ): Activation {
        require(incoming.profile.id > 0 && incoming.profile.nickname.isNotBlank() && incoming.token.isNotBlank())
        val incomingId = incoming.profile.id.takeIf { shouldSave(it, rememberIncoming) }
        // For a same-viewer login, a remembered incoming credential takes precedence.
        val previous = outgoing?.takeUnless { it.profile.id == incomingId }
        val writes = listOfNotNull(
            outgoingToSave(previous, rememberOutgoing),
            incoming.takeIf { incomingId != null },
        )
        return Activation(incoming, writes, incomingId)
    }

    fun outgoingToSave(current: ClientAuthSession?, consent: SavedAccountConsent): ClientAuthSession? =
        current?.takeIf {
            shouldSave(it.profile.id, consent) &&
                (consent == SavedAccountConsent.Refresh || credential(it.profile.id) != it.token)
        }

    private fun shouldSave(id: Long, consent: SavedAccountConsent): Boolean = when (consent) {
        SavedAccountConsent.Temporary -> false
        SavedAccountConsent.Remember -> true
        SavedAccountConsent.Refresh -> !credential(id).isNullOrBlank()
    }

    fun rejectedId(rejected: RejectedSession): Long? =
        rejected.profileId.takeIf { rejected.matches(it, credential(it)) }

    fun replacement(current: ClientAuthSession, token: String): ClientAuthSession? =
        if (token.isNotBlank() && credential(current.profile.id) == current.token)
            ClientAuthSession(token, current.profile)
        else null
}
