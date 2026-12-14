package com.bitmovin.player.integration.mediatailor

import com.bitmovin.player.integration.mediatailor.api.MediaTailorAdBreak
import com.bitmovin.player.integration.mediatailor.api.MediaTailorEvent
import com.bitmovin.player.integration.mediatailor.eventEmitter.InternalEventEmitter
import com.bitmovin.player.integration.mediatailor.util.Disposable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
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
            mediaTailorSession.adBreaks.collect { adBreaks ->
                eventEmitter.emit(MediaTailorEvent.AdBreakScheduleUpdated(adBreaks))
                warnAboutUndecodableAdVerifications(adBreaks)
            }
        }
    }

    /**
     * Emits a [MediaTailorEvent.Warning] once per ad with `adVerifications` entries that could not be decoded. The
     * same ad is part of many updates, so ads that were already reported are skipped.
     */
    private suspend fun warnAboutUndecodableAdVerifications(adBreaks: List<MediaTailorAdBreak>) {
        adBreaks
            .flatMap { it.ads }
            .filter { it.undecodableAdVerificationsJson.isNotEmpty() }
            .filter { adIdsWithReportedUndecodableAdVerifications.add(it.id) }
            .forEach { ad ->
                eventEmitter.emit(
                    MediaTailorEvent.Warning(
                        "Ad ${ad.id}: ${ad.undecodableAdVerificationsJson.size} adVerifications entries could not be " +
                            "decoded, see MediaTailorLinearAd.undecodableAdVerificationsJson.",
                    ),
                )
            }
    }

    override fun dispose() {
        scope.cancel()
    }
}
