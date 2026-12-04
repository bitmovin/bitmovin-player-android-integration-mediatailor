package com.bitmovin.player.integration.mediatailor.api

import io.kotest.core.spec.style.DescribeSpec
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import strikt.api.expectThat
import strikt.api.expectThrows
import strikt.assertions.isEqualTo
import strikt.assertions.isNull

class LinearAssetTypeConfigSpec : DescribeSpec({
    describe("trackingRetention") {
        it("is null by default") {
            expectThat(LinearAssetTypeConfig().trackingRetention).isNull()
        }

        it("accepts a positive duration") {
            expectThat(LinearAssetTypeConfig(trackingRetention = 60.seconds).trackingRetention).isEqualTo(60.seconds)
        }

        it("accepts zero") {
            expectThat(LinearAssetTypeConfig(trackingRetention = Duration.ZERO).trackingRetention)
                .isEqualTo(Duration.ZERO)
        }

        it("accepts an infinite duration") {
            expectThat(LinearAssetTypeConfig(trackingRetention = Duration.INFINITE).trackingRetention)
                .isEqualTo(Duration.INFINITE)
        }

        it("rejects a negative duration") {
            expectThrows<IllegalArgumentException> { LinearAssetTypeConfig(trackingRetention = (-1).seconds) }
        }
    }
})
