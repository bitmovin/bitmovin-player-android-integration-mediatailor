package com.bitmovin.player.integration.mediatailor

import com.bitmovin.player.api.Player
import com.bitmovin.player.api.event.SourceEvent
import com.bitmovin.player.integration.mediatailor.api.MediaTailorAdBreak
import com.bitmovin.player.integration.mediatailor.api.MediaTailorAssetType
import com.bitmovin.player.integration.mediatailor.api.MediaTailorSessionConfig
import com.bitmovin.player.integration.mediatailor.api.SessionInitializationResult
import com.bitmovin.player.integration.mediatailor.model.Avail
import com.bitmovin.player.integration.mediatailor.model.MediaTailorSessionInitializationResponse
import com.bitmovin.player.integration.mediatailor.model.MediaTailorTrackingResponse
import com.bitmovin.player.integration.mediatailor.network.HttpClient
import com.bitmovin.player.integration.mediatailor.network.HttpRequestResult
import com.bitmovin.player.integration.mediatailor.network.isSuccess
import com.bitmovin.player.integration.mediatailor.util.Disposable
import com.bitmovin.player.integration.mediatailor.util.dvrPruningCutoff
import com.bitmovin.player.integration.mediatailor.util.eventFlow
import com.bitmovin.player.integration.mediatailor.util.runCatchingCooperative
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okio.IOException

internal interface MediaTailorSession : Disposable {
    suspend fun initialize(sessionConfig: MediaTailorSessionConfig): SessionInitializationResult
    val isInitialized: Boolean
    val adBreaks: StateFlow<List<MediaTailorAdBreak>>

    /** Ads with `adVerifications` entries that could not be decoded, reported with every tracking response. */
    val undecodableAdVerifications: Flow<UndecodableAdVerifications>
}

internal data class UndecodableAdVerifications(val adId: String, val count: Int)

internal class DefaultMediaTailorSession(
    private val player: Player,
    private val httpClient: HttpClient,
    private val adsMapper: AdsMapper,
) : MediaTailorSession {
    private val mainScope = CoroutineScope(Dispatchers.Main)
    private val json = Json { ignoreUnknownKeys = true }
    private val _adBreaks = MutableStateFlow<List<MediaTailorAdBreak>>(emptyList())
    override val adBreaks: StateFlow<List<MediaTailorAdBreak>>
        get() = _adBreaks
    private val _undecodableAdVerifications = MutableSharedFlow<UndecodableAdVerifications>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val undecodableAdVerifications: Flow<UndecodableAdVerifications>
        get() = _undecodableAdVerifications

    private var trackingUrl: String? = null
    private var sessionConfig: MediaTailorSessionConfig? = null
    private var refreshTrackingResponseJob: Job? = null
    private var nextToken: String? = null
    private var pagedAvails: List<Avail> = emptyList()

    init {
        mainScope.launch {
            player.eventFlow<SourceEvent.Loaded>().collect {
                when (val assetType = sessionConfig?.assetType) {
                    MediaTailorAssetType.Vod -> mainScope.launch { fetchTrackingData() }
                    is MediaTailorAssetType.Linear -> {
                        refreshTrackingResponseJob?.cancel()
                        clearPaginationState()
                        refreshTrackingResponseJob = continuouslyFetchTrackingDataJob(
                            assetType.config.trackingRequestPollFrequency,
                        )
                    }

                    else -> Unit
                }
            }
        }
        mainScope.launch {
            player.eventFlow<SourceEvent.Unloaded>().collect {
                refreshTrackingResponseJob?.cancel()
                refreshTrackingResponseJob = null
                clearPaginationState()
            }
        }
    }

    override suspend fun initialize(sessionConfig: MediaTailorSessionConfig): SessionInitializationResult =
        withContext(Dispatchers.Main) {
            val response = runCatchingCooperative {
                requestSessionInitialization(sessionConfig)
            }

            if (response.isFailure) {
                return@withContext SessionInitializationResult.Failure(response.exceptionOrNull()!!.message)
            }

            val successResponse = response.getOrThrow()
            val baseUri = URI(sessionConfig.sessionInitUrl)
            val manifestUrl = baseUri.resolve(successResponse.manifestUrl).toString()
            val trackingUrl = baseUri.resolve(successResponse.trackingUrl).toString()

            this@DefaultMediaTailorSession.sessionConfig = sessionConfig
            this@DefaultMediaTailorSession.trackingUrl = trackingUrl
            clearPaginationState()

            return@withContext SessionInitializationResult.Success(manifestUrl = manifestUrl)
        }

    private fun continuouslyFetchTrackingDataJob(pollFrequency: Duration) = mainScope.launch {
        var initialFetchNeeded = true
        while (isActive) {
            if (initialFetchNeeded || player.isPlaying) {
                initialFetchNeeded = false
                fetchTrackingData()
            }
            delay(pollFrequency.inWholeMilliseconds)
        }
    }

    private suspend fun fetchTrackingData(): Boolean = runCatchingCooperative {
        requestTrackingData()
    }.isSuccess

    override val isInitialized: Boolean
        get() = trackingUrl != null

    private suspend fun requestTrackingData() {
        val trackingUrl = trackingUrl ?: return
        val assetType = sessionConfig?.assetType
        if (assetType is MediaTailorAssetType.Linear && assetType.config.trackingRequestPaginationEnabled) {
            requestPagedTrackingData(trackingUrl)
            return
        }
        val response = requestTrackingData(trackingUrl)
        updateAdBreaks(response.avails)
    }

    /**
     * Requests the tracking data with the `aws.nextToken` of the previous response, if there is one.
     *
     * - Without a token, the response contains all avails and replaces the known avails.
     * - With a token, the response only contains what is new and is merged into the known avails.
     * - If a request with a token fails in a way that makes the token unusable, the token is dropped so that the next
     *   request is a full one: an HTTP 4xx response (e.g. an expired token) or a response that cannot be parsed. A
     *   token that cannot be put into the URL is not stored in the first place. On a network error or any other HTTP
     *   error (e.g. 5xx), the token is kept and sent again with the next request, because it does not depend on server
     *   state. The known avails are kept either way.
     */
    private suspend fun requestPagedTrackingData(trackingUrl: String) {
        // Captured before sending, the state must not be read again to decide how to handle the response.
        val requestToken = nextToken
        val response = try {
            val url = if (requestToken == null) trackingUrl else trackingUrl.withNextToken(requestToken)
            requestTrackingData(url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (requestToken != null && e.invalidatesNextToken()) {
                nextToken = null
            }
            throw e
        }
        pagedAvails = (if (requestToken == null) response.avails else mergeAvails(pagedAvails, response.avails))
            .dropEndedBefore(player.dvrPruningCutoff())
        // A token that cannot be sent is not stored, so the next poll is a full request instead of no request.
        nextToken = response.nextToken?.takeIf { it.isNotBlank() && it.isUsableAsNextToken() }
        updateAdBreaks(pagedAvails)
    }

    private fun updateAdBreaks(avails: List<Avail>) {
        _adBreaks.update { adsMapper.mapAdBreaks(avails) }
        avails.flatMap { it.ads }
            .filter { it.adVerifications.undecodableCount > 0 }
            .forEach {
                _undecodableAdVerifications.tryEmit(
                    UndecodableAdVerifications(it.adId, it.adVerifications.undecodableCount),
                )
            }
    }

    private fun clearPaginationState() {
        nextToken = null
        pagedAvails = emptyList()
    }

    /**
     * Throws:
     * - [IOException] if the request fails
     * - [kotlinx.serialization.SerializationException] if the response cannot be parsed
     */
    private suspend fun requestSessionInitialization(
        sessionConfig: MediaTailorSessionConfig,
    ): MediaTailorSessionInitializationResponse {
        val response = httpClient.post(
            sessionConfig.sessionInitUrl,
            sessionConfig.sessionInitParams,
        )
        return if (response.isSuccess) {
            json.decodeFromString<MediaTailorSessionInitializationResponse>(response.body!!)
        } else {
            throw IOException("Failed to initialize MediaTailor session")
        }
    }

    /**
     * Throws:
     * - [IOException] if the request fails
     * - [kotlinx.serialization.SerializationException] if the response cannot be parsed
     */
    private suspend fun requestTrackingData(trackingUrl: String): MediaTailorTrackingResponse {
        val response = httpClient.get(trackingUrl)
        return if (response is HttpRequestResult.Failure) {
            throw TrackingRequestException(response.statusCode)
        } else {
            json.decodeFromString<MediaTailorTrackingResponse>(response.body!!)
        }
    }

    override fun dispose() {
        trackingUrl = null
        sessionConfig = null
        clearPaginationState()
        mainScope.cancel()
    }
}

/**
 * A failed tracking request. [statusCode] is the HTTP response code, or `null` if no response was received.
 */
internal class TrackingRequestException(val statusCode: Int?) :
    IOException("Failed to refresh MediaTailor session" + (statusCode?.let { " (HTTP $it)" } ?: ""))

/**
 * Whether a failed paged request makes its `aws.nextToken` unusable:
 * - HTTP 4xx: the token was rejected, e.g. because it expired.
 * - A response that cannot be parsed, or a token that cannot be put into the URL
 *   (both [IllegalArgumentException], which includes [kotlinx.serialization.SerializationException]).
 *
 * A network error or any other HTTP error (e.g. 5xx) does not: the token encodes a stream position, not server state.
 */
private fun Throwable.invalidatesNextToken(): Boolean = when (this) {
    is TrackingRequestException -> statusCode in 400..499
    is IOException -> false
    else -> true
}
