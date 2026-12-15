package com.bitmovin.player.integration.mediatailor

import com.bitmovin.player.api.Player
import com.bitmovin.player.api.event.SourceEvent
import com.bitmovin.player.integration.mediatailor.api.MediaTailorAdBreak
import com.bitmovin.player.integration.mediatailor.api.MediaTailorAssetType
import com.bitmovin.player.integration.mediatailor.api.MediaTailorSessionConfig
import com.bitmovin.player.integration.mediatailor.api.SessionInitializationResult
import com.bitmovin.player.integration.mediatailor.model.MediaTailorSessionInitializationResponse
import com.bitmovin.player.integration.mediatailor.network.HttpClient
import com.bitmovin.player.integration.mediatailor.network.isSuccess
import com.bitmovin.player.integration.mediatailor.util.DependencyFactory
import com.bitmovin.player.integration.mediatailor.util.Disposable
import com.bitmovin.player.integration.mediatailor.util.eventFlow
import com.bitmovin.player.integration.mediatailor.util.runCatchingCooperative
import java.net.URI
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
    private val dependencyFactory: DependencyFactory = DependencyFactory(),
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

    init {
        mainScope.launch {
            player.eventFlow<SourceEvent.Loaded>().collect {
                val trackingUrl = trackingUrl ?: return@collect
                val assetType = sessionConfig?.assetType ?: return@collect
                refreshTrackingResponseJob?.cancel()
                // A new fetcher per loaded source, so that no state (e.g. a paging token) is carried over.
                val trackingDataFetcher = dependencyFactory.createTrackingDataFetcher(
                    player,
                    httpClient,
                    trackingUrl,
                    assetType,
                )
                refreshTrackingResponseJob = when (assetType) {
                    MediaTailorAssetType.Vod -> mainScope.launch { fetchTrackingData(trackingDataFetcher) }
                    is MediaTailorAssetType.Linear -> continuouslyFetchTrackingDataJob(
                        trackingDataFetcher,
                        assetType.config.trackingRequestPollFrequency,
                    )
                }
            }
        }
        mainScope.launch {
            player.eventFlow<SourceEvent.Unloaded>().collect {
                refreshTrackingResponseJob?.cancel()
                refreshTrackingResponseJob = null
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

            return@withContext SessionInitializationResult.Success(manifestUrl = manifestUrl)
        }

    private fun continuouslyFetchTrackingDataJob(trackingDataFetcher: TrackingDataFetcher, pollFrequency: Duration) =
        mainScope.launch {
            var initialFetchNeeded = true
            while (isActive) {
                if (initialFetchNeeded || player.isPlaying) {
                    initialFetchNeeded = false
                    fetchTrackingData(trackingDataFetcher)
                }
                delay(pollFrequency.inWholeMilliseconds)
            }
        }

    private suspend fun fetchTrackingData(trackingDataFetcher: TrackingDataFetcher) = runCatchingCooperative {
        val avails = trackingDataFetcher.fetchTrackingData()
        _adBreaks.update { adsMapper.mapAdBreaks(avails) }
        avails.flatMap { it.ads }
            .filter { it.adVerifications.undecodableCount > 0 }
            .forEach {
                _undecodableAdVerifications.tryEmit(
                    UndecodableAdVerifications(it.adId, it.adVerifications.undecodableCount),
                )
            }
    }

    override val isInitialized: Boolean
        get() = trackingUrl != null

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

    override fun dispose() {
        trackingUrl = null
        sessionConfig = null
        mainScope.cancel()
    }
}
