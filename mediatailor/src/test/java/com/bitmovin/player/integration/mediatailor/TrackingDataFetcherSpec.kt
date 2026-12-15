package com.bitmovin.player.integration.mediatailor

import com.bitmovin.player.integration.mediatailor.model.Avail
import com.bitmovin.player.integration.mediatailor.network.HttpClient
import com.bitmovin.player.integration.mediatailor.network.HttpRequestResult
import io.kotest.core.spec.style.DescribeSpec
import java.io.IOException
import kotlinx.serialization.SerializationException
import strikt.api.expectThat
import strikt.api.expectThrows
import strikt.assertions.containsExactly
import strikt.assertions.isEmpty
import strikt.assertions.isEqualTo

class TrackingDataFetcherSpec : DescribeSpec({
    class QueuedHttpClient : HttpClient {
        val getRequests = mutableListOf<String>()
        val responses = ArrayDeque<HttpRequestResult>()

        override suspend fun get(url: String): HttpRequestResult {
            getRequests.add(url)
            return responses.removeFirst()
        }

        override suspend fun post(url: String, body: Map<String, Any>): HttpRequestResult = error("Not used by the fetchers")
    }

    lateinit var httpClient: QueuedHttpClient

    fun ok(avails: String = "", nextToken: String? = null) = HttpRequestResult.Success(
        body = """{"avails": [$avails], "nextToken": ${nextToken?.let { "\"$it\"" }}}""",
    )

    fun List<Avail>?.adIds() = orEmpty().map { avail -> avail.ads.map { it.adId } }

    beforeEach {
        httpClient = QueuedHttpClient()
    }

    afterEach {
        expectThat(httpClient.responses).isEmpty()
    }

    describe("DefaultTrackingDataFetcher") {
        lateinit var fetcher: DefaultTrackingDataFetcher

        beforeEach {
            fetcher = DefaultTrackingDataFetcher(TRACKING_URL, httpClient)
        }

        it("never sends a token and returns all avails of every response") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
            httpClient.responses.add(ok(avail("2", 50.0, "b1"), nextToken = "t2"))

            expectThat(fetcher.fetchTrackingData().adIds()).isEqualTo(listOf(listOf("a1")))
            expectThat(fetcher.fetchTrackingData().adIds()).isEqualTo(listOf(listOf("b1")))
            expectThat(httpClient.getRequests).containsExactly(TRACKING_URL, TRACKING_URL)
        }

        it("throws a TrackingRequestException with the status code of a failed request") {
            httpClient.responses.add(HttpRequestResult.Failure(statusCode = 503))

            expectThrows<TrackingRequestException> { fetcher.fetchTrackingData() }
                .get { statusCode }
                .isEqualTo(503)
        }
    }

    describe("PagedTrackingDataFetcher") {
        var pruningCutoff: Double? = null
        lateinit var fetcher: PagedTrackingDataFetcher

        beforeEach {
            pruningCutoff = null
            fetcher = PagedTrackingDataFetcher(TRACKING_URL, httpClient, pruningCutoff = { pruningCutoff })
        }

        suspend fun fetchIgnoringFailure() {
            runCatching { fetcher.fetchTrackingData() }
        }

        it("sends the first request without a token and the token of the previous response with the next one") {
            httpClient.responses.add(ok(nextToken = "t1"))
            httpClient.responses.add(ok(nextToken = "t2"))
            httpClient.responses.add(ok(nextToken = "t3"))

            repeat(3) { fetcher.fetchTrackingData() }

            expectThat(httpClient.getRequests).containsExactly(
                TRACKING_URL,
                "$TRACKING_URL?aws.nextToken=t1",
                "$TRACKING_URL?aws.nextToken=t2",
            )
        }

        it("replaces the avails with a response without token and merges those of a response with token") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1", "a2"), nextToken = "t1"))
            httpClient.responses.add(
                ok(avail("1", 10.0, "a3", startOffset = 30.0) + "," + avail("2", 50.0, "b1"), nextToken = "t2"),
            )

            expectThat(fetcher.fetchTrackingData().adIds()).isEqualTo(listOf(listOf("a1", "a2")))
            expectThat(fetcher.fetchTrackingData().adIds()).isEqualTo(listOf(listOf("a1", "a2", "a3"), listOf("b1")))
        }

        it("returns the known avails when a response with token contains nothing new") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
            httpClient.responses.add(ok(nextToken = "t2"))
            httpClient.responses.add(ok(avail("2", 50.0, "b1"), nextToken = "t3"))

            fetcher.fetchTrackingData()
            expectThat(fetcher.fetchTrackingData().adIds()).isEqualTo(listOf(listOf("a1")))
            expectThat(fetcher.fetchTrackingData().adIds()).isEqualTo(listOf(listOf("a1"), listOf("b1")))
            expectThat(httpClient.getRequests.last()).isEqualTo("$TRACKING_URL?aws.nextToken=t2")
        }

        it("keeps the ad verifications of a known ad when a response with token omits them") {
            httpClient.responses.add(
                ok(avail("1", 10.0, "a1", adVerifications = """[{"vendor": "v"}]"""), nextToken = "t1"),
            )
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t2"))

            fetcher.fetchTrackingData()
            val avails = fetcher.fetchTrackingData()

            expectThat(avails).get { single().ads.single().adVerifications.entries.map { it.vendor } }
                .isEqualTo(listOf("v"))
        }

        describe("when a request with token fails") {
            beforeEach {
                httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
                fetcher.fetchTrackingData()
            }

            it("drops the token after an HTTP 4xx response, so the next request is a full one") {
                httpClient.responses.add(HttpRequestResult.Failure(statusCode = 400))
                httpClient.responses.add(ok(avail("1", 10.0, "a1", "a2"), nextToken = "t2"))

                fetchIgnoringFailure()
                val avails = fetcher.fetchTrackingData()

                expectThat(httpClient.getRequests.drop(1)).containsExactly(
                    "$TRACKING_URL?aws.nextToken=t1",
                    TRACKING_URL,
                )
                expectThat(avails.adIds()).isEqualTo(listOf(listOf("a1", "a2")))
            }

            it("drops the token after a response that cannot be parsed") {
                httpClient.responses.add(HttpRequestResult.Success(body = "not json"))
                httpClient.responses.add(ok(nextToken = "t2"))

                expectThrows<SerializationException> { fetcher.fetchTrackingData() }
                fetcher.fetchTrackingData()

                expectThat(httpClient.getRequests.last()).isEqualTo(TRACKING_URL)
            }

            it("drops the token after a response without body") {
                httpClient.responses.add(HttpRequestResult.Success(body = null))
                httpClient.responses.add(ok(nextToken = "t2"))

                expectThrows<IllegalStateException> { fetcher.fetchTrackingData() }
                fetcher.fetchTrackingData()

                expectThat(httpClient.getRequests.last()).isEqualTo(TRACKING_URL)
            }

            it("drops the token after a response without avails, and keeps the known avails") {
                httpClient.responses.add(HttpRequestResult.Success(body = """{"nextToken": "t2"}"""))
                httpClient.responses.add(ok(avail("2", 50.0, "b1"), nextToken = "t3"))

                fetchIgnoringFailure()
                val avails = fetcher.fetchTrackingData()

                expectThat(httpClient.getRequests.last()).isEqualTo(TRACKING_URL)
                expectThat(avails.adIds()).isEqualTo(listOf(listOf("b1")))
            }

            it("keeps the token after a network error and sends it again") {
                httpClient.responses.add(HttpRequestResult.Failure(exception = IOException("no connection")))
                httpClient.responses.add(ok(avail("2", 50.0, "b1"), nextToken = "t2"))

                expectThrows<TrackingRequestException> { fetcher.fetchTrackingData() }
                val avails = fetcher.fetchTrackingData()

                expectThat(httpClient.getRequests.last()).isEqualTo("$TRACKING_URL?aws.nextToken=t1")
                expectThat(avails.adIds()).isEqualTo(listOf(listOf("a1"), listOf("b1")))
            }

            it("keeps the token after an HTTP 5xx response and sends it again") {
                httpClient.responses.add(HttpRequestResult.Failure(statusCode = 503))
                httpClient.responses.add(ok(nextToken = "t2"))

                fetchIgnoringFailure()
                fetcher.fetchTrackingData()

                expectThat(httpClient.getRequests.last()).isEqualTo("$TRACKING_URL?aws.nextToken=t1")
            }
        }

        it("sends a full request when the previous full request failed") {
            httpClient.responses.add(HttpRequestResult.Failure())
            httpClient.responses.add(ok(nextToken = "t1"))
            httpClient.responses.add(ok(nextToken = "t2"))

            fetchIgnoringFailure()
            repeat(2) { fetcher.fetchTrackingData() }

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

            repeat(2) { fetcher.fetchTrackingData() }
            val avails = fetcher.fetchTrackingData()

            expectThat(httpClient.getRequests.last()).isEqualTo(TRACKING_URL)
            expectThat(avails.adIds()).isEqualTo(listOf(listOf("b1")))
        }

        it("does not store a malformed or blank token, so the next request is a full one") {
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t%zz"))
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = ""))
            httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t3"))

            repeat(3) { fetcher.fetchTrackingData() }

            expectThat(httpClient.getRequests).containsExactly(TRACKING_URL, TRACKING_URL, TRACKING_URL)
        }

        describe("pruning") {
            // the avails end at 40, 60 and 80
            beforeEach {
                httpClient.responses.add(ok(avail("1", 10.0, "a1"), nextToken = "t1"))
                httpClient.responses.add(ok(avail("2", 30.0, "b1"), nextToken = "t2"))
                httpClient.responses.add(ok(avail("3", 50.0, "c1"), nextToken = "t3"))
            }

            it("keeps every avail without a cutoff") {
                repeat(2) { fetcher.fetchTrackingData() }

                expectThat(fetcher.fetchTrackingData().adIds()).isEqualTo(listOf(listOf("a1"), listOf("b1"), listOf("c1")))
            }

            it("drops the avails that ended before the cutoff at the time of the response") {
                pruningCutoff = 50.0
                expectThat(fetcher.fetchTrackingData().adIds()).isEmpty()
                expectThat(fetcher.fetchTrackingData().adIds()).isEqualTo(listOf(listOf("b1")))

                pruningCutoff = 80.0
                expectThat(fetcher.fetchTrackingData().adIds()).isEqualTo(listOf(listOf("c1")))
            }
        }
    }
})

private const val TRACKING_URL = "https://example.com/tracking"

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
