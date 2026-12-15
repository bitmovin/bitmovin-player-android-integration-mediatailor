package com.bitmovin.player.integration.mediatailor

import androidx.annotation.VisibleForTesting
import com.bitmovin.player.integration.mediatailor.model.Ad
import com.bitmovin.player.integration.mediatailor.model.Avail
import com.bitmovin.player.integration.mediatailor.model.MediaTailorTrackingResponse
import com.bitmovin.player.integration.mediatailor.model.TrackingEvent
import com.bitmovin.player.integration.mediatailor.network.HttpClient
import com.bitmovin.player.integration.mediatailor.network.HttpRequestResult
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.Json
import okio.IOException

internal interface TrackingDataFetcher {
    /** Returns all known avails. Throws if the request or parsing fails. */
    suspend fun fetchTrackingData(): List<Avail>
}

internal class DefaultTrackingDataFetcher(
    private val trackingUrl: String,
    private val httpClient: HttpClient,
) : TrackingDataFetcher {
    override suspend fun fetchTrackingData(): List<Avail> = httpClient.getTrackingResponse(trackingUrl).avails
}

/**
 * Pages the tracking requests with `aws.nextToken` and merges the responses into the known avails.
 *
 * @param pruningCutoff Playback time in seconds before which ended avails are dropped (`null`: keep all). Read for
 * each response, as the playback position and the DVR window move.
 */
internal class PagedTrackingDataFetcher(
    private val trackingUrl: String,
    private val httpClient: HttpClient,
    private val pruningCutoff: () -> Double?,
) : TrackingDataFetcher {
    private var nextToken: String? = null
    private var knownAvails: List<Avail> = emptyList()

    override suspend fun fetchTrackingData(): List<Avail> {
        val requestToken = nextToken
        val response = try {
            val url = if (requestToken == null) trackingUrl else withNextToken(trackingUrl, requestToken)
            httpClient.getTrackingResponse(url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (requestToken != null && e.invalidatesNextToken()) {
                nextToken = null
            }
            throw e
        }
        nextToken = response.nextToken?.takeIf { it.isNotBlank() && isUsableAsNextToken(it) }
        val avails = if (requestToken == null) response.avails else mergeAvails(knownAvails, response.avails)
        knownAvails = dropEndedBefore(avails, pruningCutoff())
        return knownAvails
    }

    internal companion object {
        /**
         * Merges a paged response into the known avails. Only adds or updates: missing items mean nothing new.
         * Matched by `availId`, `adId` and `(eventId, eventType, beaconUrls)`, as times jitter between responses. Known
         * ad verifications are kept if the incoming ad has none.
         */
        @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
        internal fun mergeAvails(existing: List<Avail>, incoming: List<Avail>): List<Avail> {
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

        /** Drops avails that ended before [cutoff], a playback time in seconds. `null` keeps all. */
        @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
        internal fun dropEndedBefore(avails: List<Avail>, cutoff: Double?): List<Avail> {
            if (cutoff == null) return avails
            return avails.filter { it.startTimeInSeconds + it.durationInSeconds >= cutoff }
        }

        /**
         * Appends the `aws.nextToken` query parameter. MediaTailor returns the token sometimes percent-encoded and
         * sometimes not, so it is decoded first and then encoded exactly once.
         */
        @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
        internal fun withNextToken(trackingUrl: String, nextToken: String): String {
            // URLEncoder encodes a space as `+`, which is not a valid percent-encoding in this context.
            val encodedToken = URLEncoder.encode(decodeNextToken(nextToken), "UTF-8").replace("+", "%20")
            val separator = if (trackingUrl.contains('?')) "&" else "?"
            return "$trackingUrl${separator}aws.nextToken=$encodedToken"
        }

        /** Whether [nextToken] has no malformed percent-encoding, so it can be sent. */
        @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
        internal fun isUsableAsNextToken(nextToken: String): Boolean = try {
            decodeNextToken(nextToken)
            true
        } catch (e: IllegalArgumentException) {
            false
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

        // URLDecoder turns `+` into a space, but in a base64 token it is a literal plus.
        private fun decodeNextToken(nextToken: String): String =
            URLDecoder.decode(nextToken.replace("+", "%2B"), "UTF-8")
    }
}

/** [statusCode] is `null` if no response was received. */
internal class TrackingRequestException(val statusCode: Int?) :
    IOException("Failed to refresh MediaTailor session" + (statusCode?.let { " (HTTP $it)" } ?: ""))

private val trackingJson = Json { ignoreUnknownKeys = true }

private suspend fun HttpClient.getTrackingResponse(url: String): MediaTailorTrackingResponse {
    val response = get(url)
    if (response is HttpRequestResult.Failure) throw TrackingRequestException(response.statusCode)
    val body = response.body ?: throw IllegalStateException("Tracking response has no body")
    return trackingJson.decodeFromString<MediaTailorTrackingResponse>(body)
}

/** HTTP 4xx (e.g. expired) or an unparsable response invalidates the token, other failures don't. */
private fun Throwable.invalidatesNextToken(): Boolean = when (this) {
    is TrackingRequestException -> statusCode in 400..499
    is IOException -> false
    else -> true
}
