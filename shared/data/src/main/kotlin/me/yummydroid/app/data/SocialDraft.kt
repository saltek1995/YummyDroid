package me.yummydroid.app.data

import kotlinx.serialization.Serializable

@Serializable
data class SocialDraft(val text: String, val replyId: Long? = null) {
    fun matchesSubmission(sent: SocialDraft): Boolean =
        replyId == sent.replyId && text.trim() == sent.text.trim()
}
