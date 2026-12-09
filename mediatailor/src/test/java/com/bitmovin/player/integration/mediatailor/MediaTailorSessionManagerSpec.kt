package com.bitmovin.player.integration.mediatailor

import com.bitmovin.player.integration.mediatailor.api.LinearAssetTypeConfig
import com.bitmovin.player.integration.mediatailor.api.MediaTailorAssetType
import com.bitmovin.player.integration.mediatailor.api.MediaTailorEvent
import com.bitmovin.player.integration.mediatailor.api.MediaTailorSessionConfig
import com.bitmovin.player.integration.mediatailor.api.MediaTailorSessionManager
import com.bitmovin.player.integration.mediatailor.api.SessionInitializationResult
import com.bitmovin.player.integration.mediatailor.api.SessionInitializationResult.Success
import com.bitmovin.player.integration.mediatailor.api.TrackingEvent
import com.bitmovin.player.integration.mediatailor.eventEmitter.DefaultEventEmitter
import com.bitmovin.player.integration.mediatailor.eventEmitter.InternalEventEmitter
import com.bitmovin.player.integration.mediatailor.util.DependencyFactory
import io.kotest.core.spec.style.DescribeSpec
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import strikt.api.expectThat
import strikt.assertions.isA
import strikt.assertions.isFalse
import util.mockkPlayerExtension
import util.unmockkPlayerExtension

@OptIn(ExperimentalCoroutinesApi::class)
class MediaTailorSessionManagerSpec : DescribeSpec({
    lateinit var adPlaybackTracker: AdPlaybackTracker
    lateinit var adPlaybackEventEmitter: AdPlaybackEventEmitter
    lateinit var mediaTailorSessionEmitter: MediaTailorSessionEventEmitter
    lateinit var adBeaconing: AdBeaconing
    lateinit var eventEmitter: InternalEventEmitter
    lateinit var mediaTailorSession: MediaTailorSession
    lateinit var mediaTailorSessionManager: MediaTailorSessionManager
    lateinit var dependencyFactory: DependencyFactory
    lateinit var scope: CoroutineScope

    beforeEach {
        adPlaybackTracker = mockk(relaxed = true)
        adPlaybackEventEmitter = mockk(relaxed = true)
        mediaTailorSessionEmitter = mockk(relaxed = true)
        adBeaconing = mockk(relaxed = true)
        eventEmitter = mockk(relaxed = true)
        mediaTailorSession = mockk(relaxed = true)
        scope = CoroutineScope(Dispatchers.Main)
        dependencyFactory = mockk<DependencyFactory> {
            every { createHttpClient() } returns mockk(relaxed = true)
            every { createAdsMapper() } returns mockk(relaxed = true)
            every { createEventEmitter() } returns eventEmitter
            every { createMediaTailorSession(any(), any(), any()) } returns mediaTailorSession
            every { createAdPlaybackTracker(any(), any()) } returns adPlaybackTracker
            every { createAdPlaybackEventEmitter(any(), any()) } returns adPlaybackEventEmitter
            every {
                createMediaTailorSessionEventEmitter(
                    any(),
                    any(),
                )
            } returns mediaTailorSessionEmitter
            every { createAdBeaconing(any(), any(), any(), any(), any()) } returns adBeaconing
            every { createScope(any()) } returns scope
        }
        mediaTailorSessionManager = InternalMediaTailorSessionManager(
            mockk(relaxed = true),
            dependencyFactory,
        )
    }

    beforeSpec {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkPlayerExtension()
    }

    afterSpec {
        Dispatchers.resetMain()
        unmockkPlayerExtension()
    }

    describe("initializing a media tailor session") {
        describe("when initialization is successful") {
            beforeEach {
                coEvery { mediaTailorSession.initialize(any()) } returns Success("")
            }

            it("creates dependencies") {
                mediaTailorSessionManager.initializeSession(
                    sessionConfig = MediaTailorSessionConfig(
                        sessionInitUrl = "https://example.com/session-init",
                        assetType = MediaTailorAssetType.Vod,
                    ),
                )

                verify {
                    dependencyFactory.createAdPlaybackTracker(any(), any())
                    dependencyFactory.createAdPlaybackEventEmitter(any(), any())
                    dependencyFactory.createMediaTailorSessionEventEmitter(any(), any())
                    dependencyFactory.createAdBeaconing(any(), any(), any(), any(), any())
                }
            }

            describe("unbounded paging warning") {
                suspend fun initializeLinear(config: LinearAssetTypeConfig) {
                    mediaTailorSessionManager.initializeSession(
                        sessionConfig = MediaTailorSessionConfig(
                            sessionInitUrl = "https://example.com/session-init",
                            assetType = MediaTailorAssetType.Linear(config),
                        ),
                    )
                }

                it("emits a warning when pagination is enabled without a retention") {
                    initializeLinear(LinearAssetTypeConfig(trackingRequestPaginationEnabled = true))

                    coVerify(exactly = 1) { eventEmitter.emit(ofType<MediaTailorEvent.Warning>()) }
                }

                it("emits no warning when pagination is enabled with a retention") {
                    initializeLinear(
                        LinearAssetTypeConfig(
                            trackingRequestPaginationEnabled = true,
                            trackingRetention = 1.hours,
                        ),
                    )

                    coVerify(exactly = 0) { eventEmitter.emit(ofType<MediaTailorEvent.Warning>()) }
                }

                it("emits no warning when pagination is disabled") {
                    initializeLinear(LinearAssetTypeConfig())

                    coVerify(exactly = 0) { eventEmitter.emit(ofType<MediaTailorEvent.Warning>()) }
                }

                it("emits the warning when initializeSession is called from inside an events collector") {
                    every { dependencyFactory.createEventEmitter() } returns DefaultEventEmitter()
                    val manager = InternalMediaTailorSessionManager(mockk(relaxed = true), dependencyFactory)
                    var initResult: SessionInitializationResult? = null

                    val warning = withTimeout(5.seconds) {
                        val firstWarning = async(start = CoroutineStart.UNDISPATCHED) {
                            manager.events
                                .onEach { event ->
                                    if (event is MediaTailorEvent.Error) {
                                        initResult = manager.initializeSession(
                                            MediaTailorSessionConfig(
                                                sessionInitUrl = "https://example.com/session-init",
                                                assetType = MediaTailorAssetType.Linear(
                                                    LinearAssetTypeConfig(trackingRequestPaginationEnabled = true),
                                                ),
                                            ),
                                        )
                                    }
                                }
                                .filterIsInstance<MediaTailorEvent.Warning>()
                                .first()
                        }
                        // Emits an Error event, which makes the collector call initializeSession
                        manager.sendTrackingEvent(TrackingEvent.ClickTracking)
                        firstWarning.await()
                    }

                    expectThat(initResult).isA<Success>()
                    expectThat(warning).isA<MediaTailorEvent.Warning>()
                }
            }
        }

        describe("when initialization fails") {
            beforeEach {
                coEvery { mediaTailorSession.initialize(any()) } returns SessionInitializationResult.Failure(
                    "Initialization failed",
                )
            }

            it("does not create dependencies") {
                mediaTailorSessionManager.initializeSession(
                    sessionConfig = MediaTailorSessionConfig(
                        sessionInitUrl = "https://example.com/session-init",
                        assetType = MediaTailorAssetType.Vod,
                    ),
                )

                verify(exactly = 0) {
                    dependencyFactory.createAdPlaybackTracker(any(), any())
                    dependencyFactory.createAdPlaybackEventEmitter(any(), any())
                    dependencyFactory.createMediaTailorSessionEventEmitter(any(), any())
                    dependencyFactory.createAdBeaconing(any(), any(), any(), any(), any())
                }
            }

            describe("sending a tracking event") {
                it("emits an error event") {
                    mediaTailorSessionManager.sendTrackingEvent(TrackingEvent.ClickTracking)
                    val slot = slot<MediaTailorEvent>()
                    coVerify { eventEmitter.emit(capture(slot)) }

                    expectThat(slot.captured).isA<MediaTailorEvent.Error>()
                }
            }
        }

        describe("when session is already initialized") {
            beforeEach {
                coEvery { mediaTailorSession.initialize(any()) } returns Success("")
                mediaTailorSessionManager.initializeSession(
                    sessionConfig = MediaTailorSessionConfig(
                        sessionInitUrl = "https://example.com/session-init",
                        assetType = MediaTailorAssetType.Vod,
                    ),
                )
            }

            it("does not allow re-initialization") {
                val result = mediaTailorSessionManager.initializeSession(
                    sessionConfig = MediaTailorSessionConfig(
                        sessionInitUrl = "https://example.com/session-init",
                        assetType = MediaTailorAssetType.Vod,
                    ),
                )

                expectThat(result).isA<SessionInitializationResult.Failure>()
            }

            describe("sending a tracking event") {
                beforeEach {
                    coEvery { mediaTailorSession.initialize(any()) } returns Success("")
                    mediaTailorSessionManager.initializeSession(
                        sessionConfig = MediaTailorSessionConfig(
                            sessionInitUrl = "https://example.com/session-init",
                            assetType = MediaTailorAssetType.Vod,
                        ),
                    )
                }

                it("tracks the event using ad beaconing") {
                    mediaTailorSessionManager.sendTrackingEvent(TrackingEvent.ClickTracking)

                    verify { adBeaconing.track(TrackingEvent.ClickTracking.eventType) }
                }

                it("tracks other event using ad beaconing") {
                    mediaTailorSessionManager.sendTrackingEvent(TrackingEvent.Other("otherEvent"))

                    verify { adBeaconing.track("otherEvent") }
                }
            }
        }
    }

    describe("before media tailor session is initialized") {
        it("does not allow sending tracking events") {
            mediaTailorSessionManager.sendTrackingEvent(TrackingEvent.ClickTracking)

            val slot = slot<MediaTailorEvent>()
            coVerify { eventEmitter.emit(capture(slot)) }

            expectThat(slot.captured).isA<MediaTailorEvent.Error>()
        }
    }

    describe("stopping a media tailor session") {
        beforeEach {
            coEvery { mediaTailorSession.initialize(any()) } returns Success("")
            mediaTailorSessionManager.initializeSession(
                sessionConfig = MediaTailorSessionConfig(
                    sessionInitUrl = "https://example.com/session-init",
                    assetType = MediaTailorAssetType.Vod,
                ),
            )
        }

        it("disposes the dependencies") {
            mediaTailorSessionManager.stopSession()

            verify {
                mediaTailorSession.dispose()
                adPlaybackTracker.dispose()
                adPlaybackEventEmitter.dispose()
                mediaTailorSessionEmitter.dispose()
                adBeaconing.dispose()
            }
        }
    }

    describe("destroying a media tailor session manager") {
        beforeEach {
            coEvery { mediaTailorSession.initialize(any()) } returns Success("")
            mediaTailorSessionManager.initializeSession(
                sessionConfig = MediaTailorSessionConfig(
                    sessionInitUrl = "https://example.com/session-init",
                    assetType = MediaTailorAssetType.Vod,
                ),
            )
        }

        it("stops the session and disposes all dependencies") {
            mediaTailorSessionManager.destroy()

            verify {
                mediaTailorSession.dispose()
                adPlaybackTracker.dispose()
                adPlaybackEventEmitter.dispose()
                mediaTailorSessionEmitter.dispose()
                adBeaconing.dispose()
            }
        }

        it("cancels the session manager scope") {
            mediaTailorSessionManager.destroy()

            expectThat(scope.isActive).isFalse()
        }
    }
})
