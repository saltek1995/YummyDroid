package me.yummydroid.app.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.coroutineScope
import me.yummydroid.app.data.SiteDomainResolver

private fun networkChanges(connected: () -> Boolean): Flow<Unit> = flow {
    while (true) {
        emit(connected())
        delay(2_000)
    }
}.distinctUntilChanged().drop(1).map { Unit }.flowOn(Dispatchers.IO)

internal suspend fun DesktopState.observeConnectivity(foreground: StateFlow<Boolean>) = coroutineScope {
    val resolver = SiteDomainResolver(candidates = preferences.current.siteDomains)
    monitorConnectivity(
        this, foreground, networkChanges(catalog.connected),
        checkSite = {
            resolver.updateCandidates(preferences.current.siteDomains)
            resolver.checkReachableBaseUrl()
        },
    ).join()
}
