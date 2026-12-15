package com.bitmovin.player.integration.mediatailor

import com.bitmovin.player.integration.mediatailor.model.Ad
import com.bitmovin.player.integration.mediatailor.model.AdVerification
import com.bitmovin.player.integration.mediatailor.model.AdVerifications
import com.bitmovin.player.integration.mediatailor.model.Avail
import com.bitmovin.player.integration.mediatailor.model.TrackingEvent
import com.bitmovin.player.integration.mediatailor.model.VerificationJavaScriptResource
import io.kotest.core.spec.style.DescribeSpec
import strikt.api.expectThat
import strikt.assertions.containsExactly
import strikt.assertions.containsExactlyInAnyOrder
import strikt.assertions.hasSize
import strikt.assertions.isEmpty
import strikt.assertions.isEqualTo

class TrackingResponseMergerSpec : DescribeSpec({
    val merger = DefaultTrackingResponseMerger()

    describe("merge") {
        it("adds avails that are not known yet") {
            val result = merger.merge(listOf(avail("1", 10.0)), listOf(avail("2", 50.0)))

            expectThat(result.map { it.availId }).containsExactly("1", "2")
        }

        it("keeps known avails that are missing in the incoming avails") {
            val result = merger.merge(listOf(avail("1", 10.0), avail("2", 50.0)), emptyList())

            expectThat(result.map { it.availId }).containsExactly("1", "2")
        }

        it("sorts the result by start time") {
            val result = merger.merge(listOf(avail("2", 50.0)), listOf(avail("1", 10.0), avail("3", 90.0)))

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
                val result = merger.merge(listOf(existing), listOf(incoming))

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
            val result = merger.merge(listOf(existing), listOf(incoming))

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
            val result = merger.merge(listOf(existing), listOf(incoming)).single().ads.single()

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

                val result = merger.merge(listOf(existing), listOf(incoming))

                expectThat(result.single().ads.single().trackingEvents).hasSize(3)
            }
        }

        describe("adVerifications of a re-appearing ad") {
            val known = verifications("http://x/known.js")
            val existing = avail("1", 10.0, ads = listOf(ad("a1", 10.0, events("a1", 2), adVerifications = known)))

            fun mergedAd(incomingAd: Ad) = merger.merge(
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

        fun ids(cutoff: Double?) = merger.dropEndedBefore(avails, cutoff).map { it.availId }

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
            expectThat(merger.dropEndedBefore(dash, 50.0).map { it.availId }).containsExactly("PT30S_1", "PT50S_1")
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
