package com.bitmovin.player.integration.mediatailor

import java.net.URLDecoder
import java.net.URLEncoder

internal interface NextTokenUrlBuilder {
    /**
     * Appends the `aws.nextToken` query parameter. MediaTailor returns the token sometimes percent-encoded and
     * sometimes not, so it is decoded first and then encoded exactly once.
     */
    fun withNextToken(trackingUrl: String, nextToken: String): String

    /** Whether [nextToken] has no malformed percent-encoding, so it can be sent. */
    fun isUsable(nextToken: String): Boolean
}

internal class DefaultNextTokenUrlBuilder : NextTokenUrlBuilder {
    override fun withNextToken(trackingUrl: String, nextToken: String): String {
        // URLEncoder encodes a space as `+`, which is not a valid percent-encoding in this context.
        val encodedToken = URLEncoder.encode(decode(nextToken), "UTF-8").replace("+", "%20")
        val separator = if (trackingUrl.contains('?')) "&" else "?"
        return "$trackingUrl${separator}aws.nextToken=$encodedToken"
    }

    override fun isUsable(nextToken: String): Boolean = try {
        decode(nextToken)
        true
    } catch (e: IllegalArgumentException) {
        false
    }

    // URLDecoder turns `+` into a space, but in a base64 token it is a literal plus.
    private fun decode(nextToken: String): String {
        return URLDecoder.decode(nextToken.replace("+", "%2B"), "UTF-8")
    }
}
