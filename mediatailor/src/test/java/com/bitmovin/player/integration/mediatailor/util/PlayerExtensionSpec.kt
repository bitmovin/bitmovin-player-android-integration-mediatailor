package com.bitmovin.player.integration.mediatailor.util

import com.bitmovin.player.api.Player
import io.kotest.core.spec.style.DescribeSpec
import io.mockk.every
import io.mockk.mockk
import strikt.api.expectThat
import strikt.assertions.isEqualTo
import strikt.assertions.isNull

class PlayerExtensionSpec : DescribeSpec({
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

        it("is before the start of a growing live window that is still too short for time shifting") {
            // The stream started at 1000 and is 30 s old, so no ad break of it ended before the cutoff
            expectThat(cutoff(currentTime = 1030.0, maxTimeShift = 0.0)).isEqualTo(990.0)
        }
    }
})
