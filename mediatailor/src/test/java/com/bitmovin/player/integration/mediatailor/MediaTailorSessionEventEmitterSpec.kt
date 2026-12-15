package com.bitmovin.player.integration.mediatailor

import com.bitmovin.player.integration.mediatailor.api.MediaTailorAdBreak
import com.bitmovin.player.integration.mediatailor.api.MediaTailorEvent
import io.kotest.core.spec.style.DescribeSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import strikt.api.expectThat
import strikt.assertions.contains
import strikt.assertions.containsSequence
import strikt.assertions.hasSize
import strikt.assertions.isA
import strikt.assertions.isEmpty
import strikt.assertions.single
import util.TestEventEmitter
import util.TestMediaTailorSession

@OptIn(ExperimentalCoroutinesApi::class)
class MediaTailorSessionEventEmitterSpec : DescribeSpec({
    val testDispatcher = UnconfinedTestDispatcher()
    lateinit var testEventEmitter: TestEventEmitter
    lateinit var adBreaksFlow: MutableStateFlow<List<MediaTailorAdBreak>>
    lateinit var undecodableFlow: MutableSharedFlow<UndecodableAdVerifications>
    lateinit var mediaTailorSession: MediaTailorSession
    lateinit var mediaTailorSessionEventEmitter: MediaTailorSessionEventEmitter

    beforeSpec {
        Dispatchers.setMain(testDispatcher)
    }

    afterSpec {
        Dispatchers.resetMain()
    }

    fun setUp(adBreaks: List<MediaTailorAdBreak> = listOf()) {
        adBreaksFlow = MutableStateFlow(adBreaks)
        undecodableFlow = MutableSharedFlow()
        testEventEmitter = TestEventEmitter()
        mediaTailorSession = TestMediaTailorSession(
            isInitialized = true,
            adBreaks = adBreaksFlow,
            undecodableAdVerifications = undecodableFlow,
        )
        mediaTailorSessionEventEmitter = DefaultMediaTailorSessionEventEmitter(
            mediaTailorSession = mediaTailorSession,
            eventEmitter = testEventEmitter,
        )
        testEventEmitter.emittedEvents.clear()
    }

    beforeEach {
        setUp()
    }

    describe("when media tailor session ad breaks are updated with new values") {
        describe("and ad breaks are empty") {
            beforeEach {
                setUp(
                    adBreaks = listOf(
                        MediaTailorAdBreak(
                            id = "adBreak1",
                            ads = emptyList(),
                            scheduleTime = 0.0,
                            duration = 10.0,
                            formattedDuration = "10",
                            adMarkerDuration = "10",
                        ),
                    ),
                )
            }
            it("emits an empty ad break schedule updated event") {
                adBreaksFlow.update { listOf() }

                expectThat(testEventEmitter.emittedEvents)
                    .single()
                    .isA<MediaTailorEvent.AdBreakScheduleUpdated>()
                    .and {
                        get { adBreaks }.isEmpty()
                    }
            }
        }

        describe("and ad breaks are not empty") {
            it("emits the ad break schedule updated event with the current ad breaks") {
                val adBreak1 = MediaTailorAdBreak(
                    id = "adBreak1",
                    ads = emptyList(),
                    scheduleTime = 0.0,
                    duration = 10.0,
                    formattedDuration = "10",
                    adMarkerDuration = "10",
                )
                val adBreak2 = MediaTailorAdBreak(
                    id = "adBreak2",
                    ads = emptyList(),
                    scheduleTime = 10.0,
                    duration = 15.0,
                    formattedDuration = "15",
                    adMarkerDuration = "15",
                )
                adBreaksFlow.update { (listOf(adBreak1, adBreak2)) }

                expectThat(testEventEmitter.emittedEvents)
                    .single()
                    .isA<MediaTailorEvent.AdBreakScheduleUpdated>()
                    .and {
                        get { adBreaks }.containsSequence(adBreak1, adBreak2)
                    }
            }
        }
    }

    describe("when ads with undecodable ad verifications are reported") {
        it("emits a warning once per ad, although the same ad is reported with every tracking response") {
            undecodableFlow.emit(UndecodableAdVerifications("a1", 1))
            undecodableFlow.emit(UndecodableAdVerifications("a2", 2))
            undecodableFlow.emit(UndecodableAdVerifications("a1", 1))

            expectThat(testEventEmitter.emittedEvents.filterIsInstance<MediaTailorEvent.Warning>().map { it.message })
                .hasSize(2)
                .and {
                    get { first() }.contains("Ad a1: 1 adVerifications entries")
                    get { last() }.contains("Ad a2: 2 adVerifications entries")
                }
        }

        it("emits no warning when nothing is reported") {
            adBreaksFlow.update { emptyList() }

            expectThat(testEventEmitter.emittedEvents.filterIsInstance<MediaTailorEvent.Warning>()).isEmpty()
        }
    }
})
