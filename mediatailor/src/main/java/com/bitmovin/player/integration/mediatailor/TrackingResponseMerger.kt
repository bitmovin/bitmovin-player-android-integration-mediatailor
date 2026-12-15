package com.bitmovin.player.integration.mediatailor

import com.bitmovin.player.integration.mediatailor.model.Ad
import com.bitmovin.player.integration.mediatailor.model.Avail
import com.bitmovin.player.integration.mediatailor.model.TrackingEvent

internal interface TrackingResponseMerger {
    /**
     * Merges a paged response into the known avails. Only adds or updates: missing items mean nothing new. Matched by
     * `availId`, `adId` and `(eventId, eventType, beaconUrls)`, as times jitter between responses. Known ad
     * verifications are kept if the incoming ad has none.
     */
    fun merge(existing: List<Avail>, incoming: List<Avail>): List<Avail>

    /** Drops avails that ended before [cutoff], a playback time in seconds. `null` keeps all. */
    fun dropEndedBefore(avails: List<Avail>, cutoff: Double?): List<Avail>
}

internal class DefaultTrackingResponseMerger : TrackingResponseMerger {
    override fun merge(existing: List<Avail>, incoming: List<Avail>): List<Avail> {
        val merged = LinkedHashMap<String, Avail>()
        existing.forEach { merged[it.availId] = it }
        incoming.forEach { incomingAvail ->
            val existingAvail = merged[incomingAvail.availId]
            merged[incomingAvail.availId] = if (existingAvail == null) {
                incomingAvail
            } else {
                incomingAvail.copy(ads = mergeAds(existingAvail.ads, incomingAvail.ads))
            }
        }
        return merged.values.sortedBy { it.startTimeInSeconds }
    }

    override fun dropEndedBefore(avails: List<Avail>, cutoff: Double?): List<Avail> {
        if (cutoff == null) return avails
        return avails.filter { it.startTimeInSeconds + it.durationInSeconds >= cutoff }
    }

    private fun mergeAds(existing: List<Ad>, incoming: List<Ad>): List<Ad> {
        val merged = LinkedHashMap<String, Ad>()
        existing.forEach { merged[it.adId] = it }
        incoming.forEach { incomingAd ->
            val existingAd = merged[incomingAd.adId]
            merged[incomingAd.adId] = if (existingAd == null) {
                incomingAd
            } else {
                incomingAd.copy(
                    trackingEvents = mergeTrackingEvents(existingAd.trackingEvents, incomingAd.trackingEvents),
                    // MediaTailor repeats a known ad with `"adVerifications": []`, which must not drop the known ones
                    adVerifications = incomingAd.adVerifications.takeUnless { it.isEmpty }
                        ?: existingAd.adVerifications,
                )
            }
        }
        return merged.values.sortedBy { it.startTimeInSeconds }
    }

    private fun mergeTrackingEvents(
        existing: List<TrackingEvent>,
        incoming: List<TrackingEvent>,
    ): List<TrackingEvent> {
        val merged = LinkedHashMap<Triple<String, String, List<String>>, TrackingEvent>()
        (existing + incoming).forEach { merged[Triple(it.eventId, it.eventType, it.beaconUrls)] = it }
        return merged.values.toList()
    }
}
