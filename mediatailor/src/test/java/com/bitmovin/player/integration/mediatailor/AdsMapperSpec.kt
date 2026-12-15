package com.bitmovin.player.integration.mediatailor

import com.bitmovin.player.integration.mediatailor.api.MediaTailorAdBreak
import com.bitmovin.player.integration.mediatailor.api.MediaTailorAdVerification
import com.bitmovin.player.integration.mediatailor.api.MediaTailorLinearAd
import com.bitmovin.player.integration.mediatailor.api.MediaTailorVerificationExecutableResource
import com.bitmovin.player.integration.mediatailor.api.MediaTailorVerificationJavaScriptResource
import com.bitmovin.player.integration.mediatailor.api.MediaTailorVerificationTrackingEvent
import com.bitmovin.player.integration.mediatailor.model.Ad
import com.bitmovin.player.integration.mediatailor.model.Avail
import com.bitmovin.player.integration.mediatailor.model.TrackingEvent
import io.kotest.core.spec.style.DescribeSpec
import kotlinx.serialization.json.Json
import strikt.api.expectThat
import strikt.assertions.first
import strikt.assertions.hasSize
import strikt.assertions.isEmpty
import strikt.assertions.isEqualTo

class AdsMapperSpec : DescribeSpec({
    val adsMapper = DefaultAdsMapper()
    val avails = listOf(
        Avail(
            availId = "avail1",
            startTimeInSeconds = 10.0,
            durationInSeconds = 30.0,
            ads = listOf(
                Ad(
                    adId = "ad1",
                    startTimeInSeconds = 10.0,
                    durationInSeconds = 20.0,
                    startTime = "startTime1",
                    duration = "duration1",
                    trackingEvents = listOf(
                        TrackingEvent(
                            eventId = "event1",
                            startTimeInSeconds = 10.0,
                            durationInSeconds = 5.0,
                            eventType = "start",
                            beaconUrls = listOf("http://example.com/beacon1"),
                            startTime = "startTimeEvent1",
                            duration = "durationEvent1",
                        ),
                    ),
                ),
                Ad(
                    adId = "ad2",
                    startTimeInSeconds = 40.0,
                    durationInSeconds = 15.0,
                    startTime = "startTime2",
                    duration = "duration2",
                    trackingEvents = listOf(
                        TrackingEvent(
                            eventId = "event2",
                            startTimeInSeconds = 40.0,
                            durationInSeconds = 5.0,
                            eventType = "complete",
                            beaconUrls = listOf("http://example.com/beacon2"),
                            startTime = "startTimeEvent2",
                            duration = "durationEvent2",
                        ),
                    ),
                ),
            ),
            duration = "duration1",
            startTime = "startTime1",
            adMarkerDuration = "adMarkerDuration1",
        ),
        Avail(
            availId = "avail2",
            startTimeInSeconds = 50.0,
            durationInSeconds = 30.0,
            ads = emptyList(),
            duration = "duration2",
            startTime = "startTime2",
            adMarkerDuration = "adMarkerDuration2",
        ),
    )

    it("maps avails to media tailor ad break") {
        val adBreaks: List<MediaTailorAdBreak> = adsMapper.mapAdBreaks(avails)

        expectThat(adBreaks)
            .hasSize(2)
            .and {
                get { first() }.and {
                    get { id } isEqualTo "avail1"
                    get { scheduleTime } isEqualTo 10.0
                    get { duration } isEqualTo 30.0
                    get { ads }.hasSize(2)
                    get { formattedDuration } isEqualTo "duration1"
                    get { adMarkerDuration } isEqualTo "adMarkerDuration1"
                }
            }
            .and {
                get { get(1) }.and {
                    get { id } isEqualTo "avail2"
                    get { scheduleTime } isEqualTo 50.0
                    get { duration } isEqualTo 30.0
                    get { ads }.hasSize(0)
                    get { formattedDuration } isEqualTo "duration2"
                    get { adMarkerDuration } isEqualTo "adMarkerDuration2"
                }
            }
    }

    it("maps ads to media tailor linear ad") {
        val adBreaks: List<MediaTailorAdBreak> = adsMapper.mapAdBreaks(avails)

        expectThat(adBreaks.first().ads)
            .hasSize(2)
            .and {
                get { first() }.and {
                    get { id } isEqualTo "ad1"
                    get { scheduleTime } isEqualTo 10.0
                    get { duration } isEqualTo 20.0
                    get { trackingEvents }.hasSize(1)
                }
            }
            .and {
                get { get(1) }.and {
                    get { id } isEqualTo "ad2"
                    get { scheduleTime } isEqualTo 40.0
                    get { duration } isEqualTo 15.0
                    get { trackingEvents }.hasSize(1)
                }
            }
    }

    it("maps tracking events to media tailor tracking event") {
        val adBreaks: List<MediaTailorAdBreak> = adsMapper.mapAdBreaks(avails)

        expectThat(adBreaks.first().ads.first().trackingEvents)
            .hasSize(1)
            .and {
                get { first() }.and {
                    get { id } isEqualTo "event1"
                    get { scheduleTime } isEqualTo 10.0
                    get { duration } isEqualTo 5.0
                    get { eventType } isEqualTo "start"
                    get { beaconUrls }.hasSize(1).first() isEqualTo "http://example.com/beacon1"
                }
            }
    }

    describe("adVerifications") {
        fun decodeAd(adVerificationsEntry: String): Ad {
            val adJson = """
                {
                    "adId": "ad1",
                    "duration": "PT20S",
                    "durationInSeconds": 20.0,
                    "startTime": "PT10S",
                    "startTimeInSeconds": 10.0,
                    "trackingEvents": []$adVerificationsEntry
                }
            """.trimIndent()
            return Json { ignoreUnknownKeys = true }.decodeFromString<Ad>(adJson)
        }

        fun mapLinearAd(adVerificationsEntry: String): MediaTailorLinearAd {
            val ad = decodeAd(adVerificationsEntry)
            val avail = Avail(
                availId = "avail1",
                startTimeInSeconds = 10.0,
                durationInSeconds = 20.0,
                ads = listOf(ad),
                duration = "PT20S",
                startTime = "PT10S",
                adMarkerDuration = "PT20S",
            )
            return adsMapper.mapAdBreaks(listOf(avail)).first().ads.first()
        }

        fun mapAd(adVerificationsEntry: String): List<MediaTailorAdVerification> = mapLinearAd(adVerificationsEntry).adVerifications

        it("maps the adVerifications of the AWS documentation example") {
            // https://docs.aws.amazon.com/mediatailor/latest/ug/ad-reporting-client-side-ad-tracking-integrations.html
            val result = mapAd(
                """, "adVerifications": [{
                    "executableResource": [],
                    "javaScriptResource": [{
                        "apiFramework": "omid",
                        "browserOptional": "true",
                        "uri": "https://verification.com/omid_verification.js"
                    }],
                    "trackingEvents": [{
                        "event": "verificationNotExecuted",
                        "uri": "https://verification.com/trackingurl"
                    }],
                    "vendor": "company.com-omid",
                    "verificationParameters": "verification params key value pairs"
                }]""",
            )

            expectThat(result).isEqualTo(
                listOf(
                    MediaTailorAdVerification(
                        vendor = "company.com-omid",
                        javaScriptResources = listOf(
                            MediaTailorVerificationJavaScriptResource(
                                apiFramework = "omid",
                                browserOptional = "true",
                                uri = "https://verification.com/omid_verification.js",
                            ),
                        ),
                        executableResources = emptyList(),
                        trackingEvents = listOf(
                            MediaTailorVerificationTrackingEvent(
                                event = "verificationNotExecuted",
                                uri = "https://verification.com/trackingurl",
                            ),
                        ),
                        verificationParameters = "verification params key value pairs",
                    ),
                ),
            )
        }

        it("maps an executableResource") {
            val result = mapAd(
                """, "adVerifications": [{"executableResource": [
                    {"apiFramework": "f", "type": "t", "uri": "u", "language": "l"}
                ]}]""",
            )

            expectThat(result.single().executableResources).isEqualTo(
                listOf(MediaTailorVerificationExecutableResource(apiFramework = "f", type = "t", uri = "u", language = "l")),
            )
        }

        it("maps missing fields to null or empty lists") {
            expectThat(mapAd(""", "adVerifications": [{}]""")).isEqualTo(
                listOf(
                    MediaTailorAdVerification(
                        vendor = null,
                        javaScriptResources = emptyList(),
                        executableResources = emptyList(),
                        trackingEvents = emptyList(),
                        verificationParameters = null,
                    ),
                ),
            )
        }

        it("maps nested null lists to empty lists") {
            val result = mapAd(""", "adVerifications": [{"vendor": "v", "javaScriptResource": null}]""")

            expectThat(result.single().javaScriptResources).isEmpty()
        }

        it("maps missing, null or empty adVerifications to an empty list") {
            listOf("", """, "adVerifications": null""", """, "adVerifications": []""").forEach { entry ->
                expectThat(mapAd(entry)).isEmpty()
                expectThat(decodeAd(entry).adVerifications.undecodableCount).isEqualTo(0)
            }
        }

        it("maps a non-array adVerifications value to an empty list and counts it as undecodable") {
            val entry = """, "adVerifications": {"vendor": "v"}"""

            expectThat(mapAd(entry)).isEmpty()
            expectThat(decodeAd(entry).adVerifications.undecodableCount).isEqualTo(1)
        }

        it("skips and counts an entry that cannot be decoded and decodes the others") {
            val entry = """, "adVerifications": [{"vendor": {"not": "a string"}}, {"vendor": "v"}]"""

            expectThat(mapAd(entry).map { it.vendor }).isEqualTo(listOf("v"))
            expectThat(decodeAd(entry).adVerifications.undecodableCount).isEqualTo(1)
        }

        it("accepts a boolean browserOptional, as VAST defines it") {
            val result = mapAd(""", "adVerifications": [{"javaScriptResource": [{"browserOptional": true}]}]""")

            expectThat(result.single().javaScriptResources.single().browserOptional).isEqualTo("true")
        }

        it("keeps verificationParameters that are not a string as JSON text") {
            val result = mapAd(""", "adVerifications": [{"verificationParameters": {"key": "value"}}]""")

            expectThat(result.single().verificationParameters).isEqualTo("""{"key":"value"}""")
        }
    }
})
