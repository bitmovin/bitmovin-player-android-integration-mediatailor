@file:JvmName("PlayerExtension")

package com.bitmovin.player.integration.mediatailor.util

import com.bitmovin.player.api.Player
import com.bitmovin.player.api.event.Event
import kotlin.math.abs
import kotlin.reflect.KClass
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

internal inline fun <reified T : Event> Player.eventFlow(): Flow<T> = eventFlow(T::class)

internal fun <T : Event> Player.eventFlow(eventType: KClass<T>): Flow<T> = callbackFlow {
    val listener: (T) -> Unit = { event ->
        trySend(event)
    }
    on(eventType, listener)
    awaitClose { off(eventType, listener) }
}

/**
 * The minimum buffer depth (negative, in seconds) needed to enable time shifting for the active source, resolved like
 * the player does: the source's live config, falling back to the player's live config.
 */
internal val Player.minTimeShiftBufferDepth: Double
    @Suppress("DEPRECATION")
    get() = source?.config?.liveConfig?.minTimeShiftBufferDepth ?: config.liveConfig.minTimeShiftBufferDepth

/**
 * The playback time before which ended avails can be dropped from paged tracking data, because the player cannot time
 * shift there anymore, or `null` if nothing must be dropped. All values are in seconds, as the player reports them.
 *
 * - Not live (e.g. the live window is not known yet): `null`.
 * - Time shifting possible ([Player.maxTimeShift] `< 0`): the start of the time shift (DVR) window.
 * - Time shifting not possible ([Player.maxTimeShift] `0`): it is disabled, or the window is shorter than
 *   [minTimeShiftBufferDepth]. Then the current position minus `|minTimeShiftBufferDepth|`, so that a growing live
 *   window that becomes long enough for time shifting later does not lose its ad breaks before that.
 */
internal fun Player.dvrPruningCutoff(): Double? {
    if (!isLive) return null
    if (maxTimeShift < 0) {
        val liveEdge = currentTime - timeShift
        return liveEdge + maxTimeShift
    }
    return currentTime - abs(minTimeShiftBufferDepth)
}
