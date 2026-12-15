package com.bitmovin.player.integration.mediatailor

import com.bitmovin.player.integration.mediatailor.model.Avail
import com.bitmovin.player.integration.mediatailor.model.MediaTailorTrackingResponse
import com.bitmovin.player.integration.mediatailor.network.HttpClient
import com.bitmovin.player.integration.mediatailor.network.HttpRequestResult
import com.bitmovin.player.integration.mediatailor.util.runCatchingCooperative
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
    private val trackingResponseMerger: TrackingResponseMerger = DefaultTrackingResponseMerger(),
    private val nextTokenUrlBuilder: NextTokenUrlBuilder = DefaultNextTokenUrlBuilder(),
) : TrackingDataFetcher {
    private var nextToken: String? = null
    private var knownAvails: List<Avail> = emptyList()

    override suspend fun fetchTrackingData(): List<Avail> {
        val requestToken = nextToken
        val response = runCatchingCooperative {
            val url = if (requestToken == null) {
                trackingUrl
            } else {
                nextTokenUrlBuilder.withNextToken(
                    trackingUrl,
                    requestToken,
                )
            }
            httpClient.getTrackingResponse(url)
        }.onFailure {
            if (requestToken != null && it.invalidatesNextToken()) nextToken = null
        }.getOrThrow()
        nextToken = response.nextToken?.takeIf { it.isNotBlank() && nextTokenUrlBuilder.isUsable(it) }
        val avails = if (requestToken == null) {
            response.avails
        } else {
            trackingResponseMerger.merge(knownAvails, response.avails)
        }
        knownAvails = trackingResponseMerger.dropEndedBefore(avails, pruningCutoff())
        return knownAvails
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
