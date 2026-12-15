package com.bitmovin.player.integration.mediatailor

import com.bitmovin.player.integration.mediatailor.api.MediaTailorEvent
import com.bitmovin.player.integration.mediatailor.eventEmitter.InternalEventEmitter
import com.bitmovin.player.integration.mediatailor.util.Disposable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

internal interface MediaTailorSessionEventEmitter : Disposable

internal class DefaultMediaTailorSessionEventEmitter(
    private val mediaTailorSession: MediaTailorSession,
    private val eventEmitter: InternalEventEmitter,
) : MediaTailorSessionEventEmitter {
    private val scope = CoroutineScope(Dispatchers.Main)
    private val adIdsWithReportedUndecodableAdVerifications = mutableSetOf<String>()

    init {
        scope.launch {
            mediaTailorSession.adBreaks.collect {
                eventEmitter.emit(MediaTailorEvent.AdBreakScheduleUpdated(it))
            }
        }
        scope.launch {
            mediaTailorSession.undecodableAdVerifications
                // Reported with every tracking response, but warned about only once per ad
                .filter { adIdsWithReportedUndecodableAdVerifications.add(it.adId) }
                .collect {
                    eventEmitter.emit(
                        MediaTailorEvent.Warning(
                            "Ad ${it.adId}: ${it.count} adVerifications entries could not be decoded and are skipped.",
                        ),
                    )
                }
        }
    }

    override fun dispose() {
        scope.cancel()
    }
}
