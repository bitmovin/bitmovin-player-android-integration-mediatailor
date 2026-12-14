package com.bitmovin.player.integration.mediatailor

import com.bitmovin.player.api.Player
import com.bitmovin.player.integration.mediatailor.model.Ad
import com.bitmovin.player.integration.mediatailor.model.AdVerification
import com.bitmovin.player.integration.mediatailor.model.AdVerifications
import com.bitmovin.player.integration.mediatailor.model.Avail
import com.bitmovin.player.integration.mediatailor.model.TrackingEvent
import com.bitmovin.player.integration.mediatailor.model.VerificationJavaScriptResource
import com.bitmovin.player.integration.mediatailor.util.dvrPruningCutoff
import io.kotest.core.spec.style.DescribeSpec
import io.mockk.every
import io.mockk.mockk
import strikt.api.expectThat
import strikt.assertions.containsExactly
import strikt.assertions.containsExactlyInAnyOrder
import strikt.assertions.hasSize
import strikt.assertions.isEmpty
import strikt.assertions.isEqualTo
import strikt.assertions.isFalse
import strikt.assertions.isNull
import strikt.assertions.isTrue

class TrackingResponseMergerSpec : DescribeSpec({
    describe("mergeAvails") {
        it("adds avails that are not known yet") {
            val result = mergeAvails(listOf(avail("1", 10.0)), listOf(avail("2", 50.0)))

            expectThat(result.map { it.availId }).containsExactly("1", "2")
        }

        it("keeps known avails that are missing in the incoming avails") {
            val result = mergeAvails(listOf(avail("1", 10.0), avail("2", 50.0)), emptyList())

            expectThat(result.map { it.availId }).containsExactly("1", "2")
        }

        it("sorts the result by start time") {
            val result = mergeAvails(listOf(avail("2", 50.0)), listOf(avail("1", 10.0), avail("3", 90.0)))

            expectThat(result.map { it.availId }).containsExactly("1", "2", "3")
        }

        describe("when a known avail re-appears with only the new ad") {
            val existing = avail(
                "1",
                10.0,
                ads = listOf(ad("a1", 10.0, events("a1", 3)), ad("a2", 25.0, events("a2", 2))),
            )
            val incoming = avail("1", 10.0, ads = listOf(ad("a3", 40.0, events("a3", 2))))

            it("keeps the known ads and adds the new one") {
                val result = mergeAvails(listOf(existing), listOf(incoming))

                expectThat(result).hasSize(1)
                expectThat(result.single().ads.map { it.adId }).containsExactly("a1", "a2", "a3")
            }
        }

        describe("when the timings of the same ids jitter") {
            val existing = avail(
                "1",
                10.0,
                duration = 90.08,
                ads = listOf(ad("a1", 6130.02, events("a1", 2))),
            )
            val incoming = avail(
                "1",
                10.0,
                duration = 90.156,
                ads = listOf(ad("a1", 6130.077, events("a1", 2))),
            )
            val result = mergeAvails(listOf(existing), listOf(incoming))

            it("does not duplicate avails or ads") {
                expectThat(result).hasSize(1)
                expectThat(result.single().ads).hasSize(1)
            }

            it("takes the latest timings") {
                expectThat(result.single().durationInSeconds).isEqualTo(90.156)
                expectThat(result.single().ads.single().startTimeInSeconds).isEqualTo(6130.077)
            }
        }

        describe("when an ad re-appears with new tracking events") {
            val existing = avail(
                "1",
                10.0,
                ads = listOf(
                    ad(
                        "a1",
                        10.0,
                        listOf(
                            event("a1", "impression", "http://x/impression-1"),
                            event("a1", "impression", "http://x/impression-2"),
                            event("a1", "start", "http://x/start"),
                        ),
                    ),
                ),
            )
            val incoming = avail(
                "1",
                10.0,
                ads = listOf(
                    ad(
                        "a1",
                        10.0,
                        listOf(
                            event("a1", "start", "http://x/start", startTime = 11.0),
                            event("a1", "firstQuartile", "http://x/q1"),
                            event("a1", "firstQuartile", "http://x/q1-other"),
                        ),
                    ),
                ),
            )
            val result = mergeAvails(listOf(existing), listOf(incoming)).single().ads.single()

            it("keeps events that share an eventId but have different beacon urls") {
                expectThat(result.trackingEvents.map { it.eventType to it.beaconUrls.single() })
                    .containsExactlyInAnyOrder(
                        "impression" to "http://x/impression-1",
                        "impression" to "http://x/impression-2",
                        "start" to "http://x/start",
                        "firstQuartile" to "http://x/q1",
                        "firstQuartile" to "http://x/q1-other",
                    )
            }

            it("takes the incoming event when the key collides") {
                expectThat(result.trackingEvents.single { it.eventType == "start" }.startTimeInSeconds)
                    .isEqualTo(11.0)
            }
        }

        describe("when an ad re-appears without tracking events") {
            it("keeps the known tracking events") {
                val existing = avail("1", 10.0, ads = listOf(ad("a1", 10.0, events("a1", 3))))
                val incoming = avail("1", 10.0, ads = listOf(ad("a1", 10.0, emptyList())))

                val result = mergeAvails(listOf(existing), listOf(incoming))

                expectThat(result.single().ads.single().trackingEvents).hasSize(3)
            }
        }

        describe("adVerifications of a re-appearing ad") {
            val known = verifications("http://x/known.js")
            val existing = avail("1", 10.0, ads = listOf(ad("a1", 10.0, events("a1", 2), adVerifications = known)))

            fun mergedAd(incomingAd: Ad) = mergeAvails(
                listOf(existing),
                listOf(avail("1", 10.0, ads = listOf(incomingAd))),
            ).single().ads.single()

            it("keeps the known adVerifications when the incoming ad has none") {
                // MediaTailor sends `"adVerifications": []` for a repeated ad, which decodes to an empty list
                expectThat(mergedAd(ad("a1", 10.0, emptyList())).adVerifications.entries).isEqualTo(known)
            }

            it("takes the incoming adVerifications when present") {
                val new = verifications("http://x/new.js")

                expectThat(mergedAd(ad("a1", 10.0, emptyList(), adVerifications = new)).adVerifications.entries)
                    .isEqualTo(new)
            }

            it("takes incoming adVerifications that only have undecodable entries") {
                val incoming = ad("a1", 10.0, emptyList()).copy(adVerifications = AdVerifications(undecodableCount = 1))

                expectThat(mergedAd(incoming).adVerifications).isEqualTo(AdVerifications(undecodableCount = 1))
            }

            it("still merges the tracking events while keeping the adVerifications") {
                val result = mergedAd(ad("a1", 10.0, listOf(event("a1", "newType", "http://x/new"))))

                expectThat(result.trackingEvents).hasSize(3)
                expectThat(result.adVerifications.entries).isEqualTo(known)
            }
        }
    }

    describe("dropEndedBefore") {
        // ends at 40, 60 and 80
        val avails = listOf(avail("386", 10.0), avail("392", 30.0), avail("398", 50.0))

        fun ids(cutoff: Double?) = avails.dropEndedBefore(cutoff).map { it.availId }

        it("keeps everything without a cutoff") {
            expectThat(ids(null)).containsExactly("386", "392", "398")
        }

        it("keeps an avail that ends exactly at the cutoff") {
            expectThat(ids(40.0)).containsExactly("386", "392", "398")
        }

        it("drops avails that ended before the cutoff") {
            expectThat(ids(50.0)).containsExactly("392", "398")
        }

        it("drops everything that ended before the cutoff") {
            expectThat(ids(100.0)).isEmpty()
        }

        it("does not depend on the avail ids, so DASH style ids are pruned too") {
            val dash = listOf(avail("PT10S_1", 10.0), avail("PT30S_1", 30.0), avail("PT50S_1", 50.0))
            expectThat(dash.dropEndedBefore(50.0).map { it.availId }).containsExactly("PT30S_1", "PT50S_1")
        }
    }

    describe("Player.dvrPruningCutoff") {
        fun cutoff(isLive: Boolean = true, currentTime: Double = 1000.0, timeShift: Double = 0.0, maxTimeShift: Double = 0.0, minTimeShiftBufferDepth: Double = -40.0): Double? {
            val player = mockk<Player>(relaxed = true)
            every { player.isLive } returns isLive
            every { player.currentTime } returns currentTime
            every { player.timeShift } returns timeShift
            every { player.maxTimeShift } returns maxTimeShift
            every { player.source?.config?.liveConfig?.minTimeShiftBufferDepth } returns minTimeShiftBufferDepth
            return player.dvrPruningCutoff()
        }

        it("is null when the source is not live, e.g. while the live window is not known yet") {
            expectThat(cutoff(isLive = false, maxTimeShift = -120.0)).isNull()
        }

        it("is the start of the time shift window when time shifting is possible") {
            // live edge 1000, window 120 s
            expectThat(cutoff(maxTimeShift = -120.0)).isEqualTo(880.0)
        }

        it("uses the live edge, not the current position, when the player is time shifted") {
            // current position 950 is 50 s behind the live edge 1000
            expectThat(cutoff(currentTime = 950.0, timeShift = -50.0, maxTimeShift = -120.0))
                .isEqualTo(880.0)
        }

        it("is the current position minus the min time shift buffer depth when time shifting is not possible") {
            expectThat(cutoff(maxTimeShift = 0.0, minTimeShiftBufferDepth = -40.0)).isEqualTo(960.0)
        }

        it("uses a custom min time shift buffer depth") {
            expectThat(cutoff(maxTimeShift = 0.0, minTimeShiftBufferDepth = -600.0)).isEqualTo(400.0)
        }

        it("keeps every ad break of a growing live window that is still too short for time shifting") {
            // The stream started at 1000 and is 30 s old, so every avail ended at or after 1000
            val avails = listOf(avail("1", 1000.0, duration = 10.0), avail("2", 1015.0, duration = 10.0))

            val result = avails.dropEndedBefore(cutoff(currentTime = 1030.0, maxTimeShift = 0.0))

            expectThat(result.map { it.availId }).containsExactly("1", "2")
        }
    }

    describe("isUsableAsNextToken") {
        it("accepts raw and percent-encoded base64 tokens") {
            expectThat("UFQyTV8yMDI2LTEyLTAyVDA5OjMzOjU4LjM5MDgyMzg0OVpfMQ==".isUsableAsNextToken()).isTrue()
            expectThat("UFQyTV8yMDI2LTEyLTAyVDA5OjMzOjU4LjM5MDgyMzg0OVpfMQ%3D%3D".isUsableAsNextToken()).isTrue()
        }

        it("rejects a token with a malformed percent-encoding") {
            expectThat("t%zz".isUsableAsNextToken()).isFalse()
            expectThat("t%".isUsableAsNextToken()).isFalse()
        }
    }

    describe("withNextToken") {
        val url = "https://example.com/v1/tracking/hash/config/session"
        val base64Token = "UFQxSDQxTTMyLjQ5MDAwMVNfMjAyNi0xMC0zMFQwMTo1OTozMi44MzA1OTA3MTlaXzE="
        val expected = "$url?aws.nextToken=UFQxSDQxTTMyLjQ5MDAwMVNfMjAyNi0xMC0zMFQwMTo1OTozMi44MzA1OTA3MTlaXzE%3D"

        it("encodes a raw token once") {
            expectThat(url.withNextToken(base64Token)).isEqualTo(expected)
        }

        it("does not encode an already encoded token twice") {
            expectThat(url.withNextToken(base64Token.replace("=", "%3D"))).isEqualTo(expected)
        }

        it("encodes base64 special characters and keeps a literal plus") {
            expectThat(url.withNextToken("ab+c/d=="))
                .isEqualTo("$url?aws.nextToken=ab%2Bc%2Fd%3D%3D")
            expectThat(url.withNextToken("ab%2Bc%2Fd%3D%3D"))
                .isEqualTo("$url?aws.nextToken=ab%2Bc%2Fd%3D%3D")
        }

        it("preserves existing query parameters") {
            expectThat("$url?foo=bar".withNextToken("abc=")).isEqualTo("$url?foo=bar&aws.nextToken=abc%3D")
        }
    }
})

private fun avail(id: String, start: Double, duration: Double = 30.0, ads: List<Ad> = emptyList()) = Avail(
    ads = ads,
    availId = id,
    duration = "PT${duration}S",
    durationInSeconds = duration,
    startTime = "PT${start}S",
    startTimeInSeconds = start,
    adMarkerDuration = "PT${duration}S",
)

private fun ad(id: String, start: Double, trackingEvents: List<TrackingEvent>, adVerifications: List<AdVerification> = emptyList()) = Ad(
    adId = id,
    duration = "PT15S",
    durationInSeconds = 15.0,
    startTime = "PT${start}S",
    startTimeInSeconds = start,
    trackingEvents = trackingEvents,
    adVerifications = AdVerifications(entries = adVerifications),
)

private fun event(eventId: String, eventType: String, beaconUrl: String, startTime: Double = 10.0) = TrackingEvent(
    beaconUrls = listOf(beaconUrl),
    duration = "PT0S",
    durationInSeconds = 0.0,
    eventId = eventId,
    eventType = eventType,
    startTime = "PT${startTime}S",
    startTimeInSeconds = startTime,
)

private fun events(eventId: String, count: Int) = (1..count).map { event(eventId, "type$it", "http://x/$eventId/$it") }

private fun verifications(resource: String) = listOf(
    AdVerification(vendor = "vendor", javaScriptResource = listOf(VerificationJavaScriptResource(uri = resource))),
)
