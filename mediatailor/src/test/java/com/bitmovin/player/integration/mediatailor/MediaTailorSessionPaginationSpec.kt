package com.bitmovin.player.integration.mediatailor

import com.bitmovin.player.api.Player
import com.bitmovin.player.api.event.SourceEvent
import com.bitmovin.player.integration.mediatailor.api.LinearAssetTypeConfig
import com.bitmovin.player.integration.mediatailor.api.MediaTailorAssetType
import com.bitmovin.player.integration.mediatailor.api.MediaTailorSessionConfig
import com.bitmovin.player.integration.mediatailor.network.HttpClient
import com.bitmovin.player.integration.mediatailor.network.HttpRequestResult
import com.bitmovin.player.integration.mediatailor.util.eventFlow
import io.kotest.core.spec.style.DescribeSpec
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import strikt.api.expectThat
import strikt.assertions.containsExactly
import strikt.assertions.isEmpty
import strikt.assertions.isEqualTo
import util.mockkPlayerExtension
import util.unmockkPlayerExtension

@OptIn(ExperimentalCoroutinesApi::class)
class MediaTailorSessionPaginationSpec : DescribeSpec({
    val testDispatcher = UnconfinedTestDispatcher()
    val pollFrequency = 4.seconds

    class FakeHttpClient : HttpClient {
        val getRequests = mutableListOf<String>()
        val responses = ArrayDeque<HttpRequestResult>()

        /** Set when a request found no queued response. The session swallows the error, so `afterEach` checks it. */
        var ranOutOfResponses = false

        /** When set, a response is only returned once this completes, to simulate a request that is in flight. */
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun get(url: String): HttpRequestResult {
            getRequests.add(url)
            val response = responses.removeFirstOrNull()
                ?: run {
                    ranOutOfResponses = true
                    error("No response queued for $url")
                }
            gate?.await()
            return response
        }

        override suspend fun post(url: String, body: Map<String, Any>): HttpRequestResult = HttpRequestResult.Success(
            body = """{"manifestUrl": "$MANIFEST_URL", "trackingUrl": "$TRACKING_URL"}""",
        )
    }

    lateinit var httpClient: FakeHttpClient
    lateinit var session: DefaultMediaTailorSession
    lateinit var loadedFlow: MutableSharedFlow<SourceEvent.Loaded>
    lateinit var unloadedFlow: MutableSharedFlow<SourceEvent.Unloaded>

    var isPlaying = true
    var isLive = false
    var currentTime = 0.0
    var timeShift = 0.0
    var maxTimeShift = 0.0
    var minTimeShiftBufferDepth = -40.0

    suspend fun setUp(config: LinearAssetTypeConfig) {
        httpClient = FakeHttpClient()
        loadedFlow = MutableSharedFlow()
        unloadedFlow = MutableSharedFlow()
        val player = mockk<Player>(relaxed = true)
        every { player.eventFlow<SourceEvent.Loaded>() } returns loadedFlow
        every { player.eventFlow<SourceEvent.Unloaded>() } returns unloadedFlow
        isPlaying = true
        every { player.isPlaying } answers { isPlaying }
        isLive = false
        currentTime = 0.0
        timeShift = 0.0
        maxTimeShift = 0.0
        minTimeShiftBufferDepth = -40.0
        every { player.isLive } answers { isLive }
        every { player.currentTime } answers { currentTime }
        every { player.timeShift } answers { timeShift }
        every { player.maxTimeShift } answers { maxTimeShift }
        every { player.source?.config?.liveConfig?.minTimeShiftBufferDepth } answers { minTimeShiftBufferDepth }
        session = DefaultMediaTailorSession(player, httpClient, DefaultAdsMapper())
        session.initialize(
            MediaTailorSessionConfig(
                sessionInitUrl = "https://example.com/session-init",
                assetType = MediaTailorAssetType.Linear(config),
            ),
        )
    }

    suspend fun load() = loadedFlow.emit(SourceEvent.Loaded(source = mockk()))

    fun poll() = testDispatcher.scheduler.advanceTimeBy(pollFrequency.inWholeMilliseconds + 1)

    fun ok(avails: String = "", nextToken: String? = null) = HttpRequestResult.Success(
        body = """{"avails": [$avails], "nextToken": ${nextToken?.let { "\"$it\"" }}}""",
    )

    fun adIds() = session.adBreaks.value.map { breakAds -> breakAds.ads.map { it.id } }

    beforeSpec {
        Dispatchers.setMain(testDispatcher)
        mockkPlayerExtension()
    }

    afterSpec {
        Dispatchers.resetMain()
        unmockkPlayerExtension()
    }

    afterEach {
        session.dispose()
        check(!httpClient.ranOutOfResponses) { "A request found no queued response, add one to the test" }
    }

    describe("a linear session with pagination enabled") {
        beforeEach {
            setUp(
                LinearAssetTypeConfig(
                    trackingRequestPollFrequency = pollFrequency,
                    trackingRequestPaginationEnabled = true,
                ),
            )
        }

        it("sends the first request without a token") {
            httpClient.responses.add(ok(nextToken = "abc%3D"))

            load()

            expectThat(httpClient.getRequests).containsExactly(TRACKING_URL)
        }

        it("sends the token of the previous response with the next request") {
            httpClient.responses.add(ok(nextToken = "abc%3D"))
            httpClient.responses.add(ok(nextToken = "abc=="))
            httpClient.responses.add(ok(nextToken = "def=="))

            load()
            poll()
            poll()

            expectThat(httpClient.getRequests).containsExactly(
                TRACKING_URL,
                "$TRACKING_URL?aws.nextToken=abc%3D",
                "$TRACKING_URL?aws.nextToken=abc%3D%3D",
            )
        }

        it("replaces the ad breaks of a response without token and merges those of a response with token") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1", "a2"), nextToken = "t1"))
            httpClient.responses.add(
                ok(avail("1", 10.0, "a3", startOffset = 30.0) + "," + avail("2", 50.0, "b1"), nextToken = "t2"),
            )

            load()
            expectThat(adIds()).isEqualTo(listOf(listOf("a1", "a2")))

            poll()
            expectThat(adIds()).isEqualTo(listOf(listOf("a1", "a2", "a3"), listOf("b1")))
        }

        it("keeps the ad breaks when a response with token has no avails") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
            httpClient.responses.add(ok(nextToken = "t1"))

            load()
            poll()

            expectThat(adIds()).isEqualTo(listOf(listOf("a1")))
        }

        it("keeps the ad verifications of a known ad when a response with token omits them") {
            httpClient.responses.add(
                ok(avail("1", 10.0, "a1", adVerifications = """[{"vendor": "v"}]"""), nextToken = "t1"),
            )
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t2"))

            load()
            poll()

            expectThat(session.adBreaks.value.single().ads.single().adVerifications.map { it.vendor })
                .isEqualTo(listOf("v"))
        }

        it("falls back to a full request after an HTTP 4xx response to a request with token") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
            httpClient.responses.add(
                HttpRequestResult.Failure(body = """{"message": "bad token"}""", statusCode = 400),
            )
            httpClient.responses.add(ok(avail("1", 10.0, "a1", "a2"), nextToken = "t2"))
            httpClient.responses.add(ok(nextToken = "t2"))

            load()
            poll()
            expectThat(adIds()).isEqualTo(listOf(listOf("a1")))
            poll()
            poll()

            expectThat(httpClient.getRequests).containsExactly(
                TRACKING_URL,
                "$TRACKING_URL?aws.nextToken=t1",
                TRACKING_URL,
                "$TRACKING_URL?aws.nextToken=t2",
            )
            expectThat(adIds()).isEqualTo(listOf(listOf("a1", "a2")))
        }

        it("keeps the token after a network error and sends it again") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
            httpClient.responses.add(HttpRequestResult.Failure(exception = IOException("no connection")))
            httpClient.responses.add(ok(avail("2", 50.0, "b1"), nextToken = "t2"))

            load()
            poll()
            poll()

            expectThat(httpClient.getRequests).containsExactly(
                TRACKING_URL,
                "$TRACKING_URL?aws.nextToken=t1",
                "$TRACKING_URL?aws.nextToken=t1",
            )
            expectThat(adIds()).isEqualTo(listOf(listOf("a1"), listOf("b1")))
        }

        it("keeps the token after an HTTP 5xx response and sends it again") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
            httpClient.responses.add(HttpRequestResult.Failure(statusCode = 503))
            httpClient.responses.add(ok(nextToken = "t2"))

            load()
            poll()
            poll()

            expectThat(httpClient.getRequests).containsExactly(
                TRACKING_URL,
                "$TRACKING_URL?aws.nextToken=t1",
                "$TRACKING_URL?aws.nextToken=t1",
            )
            expectThat(adIds()).isEqualTo(listOf(listOf("a1")))
        }

        it("falls back to a full request when a response with token cannot be parsed") {
            httpClient.responses.add(ok(nextToken = "t1"))
            httpClient.responses.add(HttpRequestResult.Success(body = "not json"))
            httpClient.responses.add(ok(nextToken = "t2"))

            load()
            poll()
            poll()

            expectThat(httpClient.getRequests).containsExactly(
                TRACKING_URL,
                "$TRACKING_URL?aws.nextToken=t1",
                TRACKING_URL,
            )
        }

        it("keeps the token when a request without token fails") {
            httpClient.responses.add(HttpRequestResult.Failure())
            httpClient.responses.add(ok(nextToken = "t1"))
            httpClient.responses.add(ok(nextToken = "t1"))

            load()
            poll()
            poll()

            expectThat(httpClient.getRequests).containsExactly(
                TRACKING_URL,
                TRACKING_URL,
                "$TRACKING_URL?aws.nextToken=t1",
            )
        }

        it("sends a full request after a response with a null token") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
            httpClient.responses.add(ok(avail("2", 50.0, "b1"), nextToken = null))
            httpClient.responses.add(ok(avail("2", 50.0, "b1"), nextToken = "t2"))

            load()
            poll()
            poll()

            expectThat(httpClient.getRequests).containsExactly(
                TRACKING_URL,
                "$TRACKING_URL?aws.nextToken=t1",
                TRACKING_URL,
            )
            expectThat(adIds()).isEqualTo(listOf(listOf("b1")))
        }

        it("does not store a malformed token and sends a full request on the next poll") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t%zz"))
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t2"))
            httpClient.responses.add(ok(nextToken = "t3"))

            load()
            poll()
            poll()

            expectThat(httpClient.getRequests).containsExactly(
                TRACKING_URL,
                TRACKING_URL,
                "$TRACKING_URL?aws.nextToken=t2",
            )
            expectThat(adIds()).isEqualTo(listOf(listOf("a1")))
        }

        it("sends no token when the token of a response is blank") {
            httpClient.responses.add(ok(nextToken = ""))
            httpClient.responses.add(ok(nextToken = "t2"))

            load()
            poll()

            expectThat(httpClient.getRequests).containsExactly(TRACKING_URL, TRACKING_URL)
        }

        it("keeps the ad breaks and sends a full request after a response without avails") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
            httpClient.responses.add(HttpRequestResult.Success(body = """{"nextToken": "t2"}"""))
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t3"))

            load()
            poll()
            expectThat(adIds()).isEqualTo(listOf(listOf("a1")))
            poll()

            expectThat(httpClient.getRequests).containsExactly(
                TRACKING_URL,
                "$TRACKING_URL?aws.nextToken=t1",
                TRACKING_URL,
            )
            expectThat(adIds()).isEqualTo(listOf(listOf("a1")))
        }

        it("sends the first request of a re-initialized session without a token") {
            httpClient.responses.add(ok(nextToken = "t1"))
            httpClient.responses.add(ok(nextToken = "t2"))

            load()
            session.initialize(
                MediaTailorSessionConfig(
                    sessionInitUrl = "https://example.com/session-init",
                    assetType = MediaTailorAssetType.Linear(
                        LinearAssetTypeConfig(
                            trackingRequestPollFrequency = pollFrequency,
                            trackingRequestPaginationEnabled = true,
                        ),
                    ),
                ),
            )
            load()

            expectThat(httpClient.getRequests).containsExactly(TRACKING_URL, TRACKING_URL)
        }

        it("sends a full request after the source was unloaded") {
            httpClient.responses.add(ok(nextToken = "t1"))
            httpClient.responses.add(ok(nextToken = "t2"))

            load()
            unloadedFlow.emit(SourceEvent.Unloaded())
            load()

            expectThat(httpClient.getRequests).containsExactly(TRACKING_URL, TRACKING_URL)
        }

        it("sends no requests while paused and sends the kept token after resuming") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
            httpClient.responses.add(ok(nextToken = "t2"))

            load()
            isPlaying = false
            poll()
            poll()
            expectThat(httpClient.getRequests).containsExactly(TRACKING_URL)

            isPlaying = true
            poll()

            expectThat(httpClient.getRequests).containsExactly(TRACKING_URL, "$TRACKING_URL?aws.nextToken=t1")
            expectThat(adIds()).isEqualTo(listOf(listOf("a1")))
        }

        it("ignores a response that arrives after the source was unloaded") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
            httpClient.responses.add(ok(avail("2", 50.0, "b1"), nextToken = "late"))
            httpClient.responses.add(ok(avail("3", 90.0, "c1"), nextToken = "t2"))

            load()
            val gate = CompletableDeferred<Unit>()
            httpClient.gate = gate
            poll() // the request with t1 is in flight
            unloadedFlow.emit(SourceEvent.Unloaded())
            gate.complete(Unit)
            httpClient.gate = null
            load()

            // The late response neither added b1 nor stored its token: the next load sends a full request
            expectThat(httpClient.getRequests).containsExactly(
                TRACKING_URL,
                "$TRACKING_URL?aws.nextToken=t1",
                TRACKING_URL,
            )
            expectThat(adIds()).isEqualTo(listOf(listOf("c1")))
        }

        it("ignores a response that arrives after the session was disposed") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
            httpClient.responses.add(ok(avail("2", 50.0, "b1"), nextToken = "late"))

            load()
            val gate = CompletableDeferred<Unit>()
            httpClient.gate = gate
            poll() // the request with t1 is in flight
            session.dispose()
            gate.complete(Unit)

            expectThat(adIds()).isEqualTo(listOf(listOf("a1")))
        }

        it("sends a full request after a source was loaded without an unload in between") {
            httpClient.responses.add(ok(nextToken = "t1"))
            httpClient.responses.add(ok(nextToken = "t2"))

            load()
            load()

            expectThat(httpClient.getRequests).containsExactly(TRACKING_URL, TRACKING_URL)
        }
    }

    describe("a live linear session with pagination enabled") {
        // the avails end at 40, 60 and 80
        beforeEach {
            setUp(
                LinearAssetTypeConfig(
                    trackingRequestPollFrequency = pollFrequency,
                    trackingRequestPaginationEnabled = true,
                ),
            )
            isLive = true
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
            httpClient.responses.add(ok(avail("2", 30.0, "b1"), nextToken = "t2"))
            httpClient.responses.add(ok(avail("3", 50.0, "c1"), nextToken = "t3"))
        }

        it("drops ad breaks that ended before the time shift window") {
            maxTimeShift = -30.0
            currentTime = 50.0
            load()
            expectThat(adIds()).isEqualTo(listOf(listOf("a1")))

            // cutoff: 80 - 30 = 50
            currentTime = 80.0
            poll()
            expectThat(adIds()).isEqualTo(listOf(listOf("b1")))

            // cutoff: 110 - 30 = 80
            currentTime = 110.0
            poll()
            expectThat(adIds()).isEqualTo(listOf(listOf("c1")))
        }

        it("measures the time shift window from the live edge while time shifted") {
            maxTimeShift = -30.0
            currentTime = 50.0
            load()

            // 60 s behind the live edge at 170: cutoff 170 - 30 = 140
            currentTime = 110.0
            timeShift = -60.0
            poll()

            expectThat(adIds()).isEmpty()
        }

        it("keeps every ad break while the source is not live, e.g. while the live window is not known yet") {
            isLive = false
            currentTime = 1000.0
            load()
            poll()
            poll()

            expectThat(adIds()).isEqualTo(listOf(listOf("a1"), listOf("b1"), listOf("c1")))
        }

        it("keeps the ad breaks of a growing live window that is still too short for time shifting") {
            // maxTimeShift is 0 while the window is shorter than the min time shift buffer depth (40 s):
            // cutoff 75 - 40 = 35, so nothing has ended before it
            currentTime = 75.0
            load()
            poll()
            poll()

            expectThat(adIds()).isEqualTo(listOf(listOf("a1"), listOf("b1"), listOf("c1")))
        }

        it("drops ad breaks that ended more than the min time shift buffer depth ago without time shifting") {
            // cutoff: 110 - 40 = 70
            currentTime = 110.0
            load()
            poll()
            poll()

            expectThat(adIds()).isEqualTo(listOf(listOf("c1")))
        }

        it("uses the min time shift buffer depth of the source") {
            // cutoff: 110 - 100 = 10
            minTimeShiftBufferDepth = -100.0
            currentTime = 110.0
            load()
            poll()
            poll()

            expectThat(adIds()).isEqualTo(listOf(listOf("a1"), listOf("b1"), listOf("c1")))
        }
    }

    describe("a linear session with pagination disabled") {
        beforeEach {
            setUp(LinearAssetTypeConfig(trackingRequestPollFrequency = pollFrequency))
        }

        it("never sends a token and replaces the ad breaks on every response") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1", "a2"), nextToken = "t1"))
            httpClient.responses.add(ok(avail("2", 50.0, "b1"), nextToken = "t2"))
            httpClient.responses.add(HttpRequestResult.Failure())

            load()
            poll()
            expectThat(adIds()).isEqualTo(listOf(listOf("b1")))
            poll()

            expectThat(httpClient.getRequests).containsExactly(TRACKING_URL, TRACKING_URL, TRACKING_URL)
            expectThat(adIds()).isEqualTo(listOf(listOf("b1")))
        }

        it("keeps the ad breaks after a response without avails") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1")))
            httpClient.responses.add(HttpRequestResult.Success(body = """{"nextToken": "t2"}"""))

            load()
            poll()

            expectThat(adIds()).isEqualTo(listOf(listOf("a1")))
        }

        it("reports the ads with ad verifications that could not be decoded") {
            val reported = mutableListOf<UndecodableAdVerifications>()
            val collector = CoroutineScope(testDispatcher).launch { session.undecodableAdVerifications.toList(reported) }
            httpClient.responses.add(ok(avail("1", 10.0, "a1", "a2", adVerifications = """[{"vendor": {}}, {"vendor": "v"}]""")))

            load()
            collector.cancel()

            expectThat(reported.toList()).isEqualTo(
                listOf(UndecodableAdVerifications("a1", 1), UndecodableAdVerifications("a2", 1)),
            )
        }

        it("emits no ad breaks before a response") {
            expectThat(session.adBreaks.value).isEmpty()
        }
    }
})

private const val TRACKING_URL = "https://example.com/tracking"
private const val MANIFEST_URL = "https://example.com/manifest.m3u8"

private fun avail(availId: String, start: Double, vararg adIds: String, startOffset: Double = 0.0, adVerifications: String? = null): String {
    val ads = adIds.mapIndexed { index, adId ->
        val adStart = start + startOffset + index * 15
        val verifications = adVerifications?.let { """, "adVerifications": $it""" }.orEmpty()
        """{"adId": "$adId", "duration": "PT15S", "durationInSeconds": 15.0, "startTime": "PT${adStart}S",
            "startTimeInSeconds": $adStart, "trackingEvents": []$verifications}"""
    }
    return """{"availId": "$availId", "duration": "PT30S", "durationInSeconds": 30.0, "startTime": "PT${start}S",
        "startTimeInSeconds": $start, "adMarkerDuration": "PT30S", "ads": [${ads.joinToString(",")}]}"""
}
