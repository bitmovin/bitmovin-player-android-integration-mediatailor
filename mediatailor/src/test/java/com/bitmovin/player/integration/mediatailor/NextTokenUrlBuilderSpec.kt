package com.bitmovin.player.integration.mediatailor

import io.kotest.core.spec.style.DescribeSpec
import strikt.api.expectThat
import strikt.assertions.isEqualTo
import strikt.assertions.isFalse
import strikt.assertions.isTrue

class NextTokenUrlBuilderSpec : DescribeSpec({
    val builder = DefaultNextTokenUrlBuilder()

    describe("isUsable") {
        it("accepts raw and percent-encoded base64 tokens") {
            expectThat(builder.isUsable("UFQyTV8yMDI2LTEyLTAyVDA5OjMzOjU4LjM5MDgyMzg0OVpfMQ==")).isTrue()
            expectThat(builder.isUsable("UFQyTV8yMDI2LTEyLTAyVDA5OjMzOjU4LjM5MDgyMzg0OVpfMQ%3D%3D")).isTrue()
        }

        it("rejects a token with a malformed percent-encoding") {
            expectThat(builder.isUsable("t%zz")).isFalse()
            expectThat(builder.isUsable("t%")).isFalse()
        }
    }

    describe("withNextToken") {
        val url = "https://example.com/v1/tracking/hash/config/session"
        val base64Token = "UFQxSDQxTTMyLjQ5MDAwMVNfMjAyNi0xMC0zMFQwMTo1OTozMi44MzA1OTA3MTlaXzE="
        val expected = "$url?aws.nextToken=UFQxSDQxTTMyLjQ5MDAwMVNfMjAyNi0xMC0zMFQwMTo1OTozMi44MzA1OTA3MTlaXzE%3D"

        it("encodes a raw token once") {
            expectThat(builder.withNextToken(url, base64Token)).isEqualTo(expected)
        }

        it("does not encode an already encoded token twice") {
            expectThat(builder.withNextToken(url, base64Token.replace("=", "%3D"))).isEqualTo(expected)
        }

        it("encodes base64 special characters and keeps a literal plus") {
            expectThat(builder.withNextToken(url, "ab+c/d=="))
                .isEqualTo("$url?aws.nextToken=ab%2Bc%2Fd%3D%3D")
            expectThat(builder.withNextToken(url, "ab%2Bc%2Fd%3D%3D"))
                .isEqualTo("$url?aws.nextToken=ab%2Bc%2Fd%3D%3D")
        }

        it("preserves existing query parameters") {
            expectThat(builder.withNextToken("$url?foo=bar", "abc=")).isEqualTo("$url?foo=bar&aws.nextToken=abc%3D")
        }
    }
})
