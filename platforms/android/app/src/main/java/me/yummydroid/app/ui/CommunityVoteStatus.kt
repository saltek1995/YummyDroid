package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import me.yummydroid.app.data.YummyAnimeRepository

@Composable
internal fun YummyAnimeRepository.voteStatus(profileId: Long?): ClientVoteStatus? {
    if (profileId == null) return null
    val state = communityVotes.state.collectAsState()
    return remember(communityVotes, profileId, state) { ClientVoteStatus(profileId, state) }
}
