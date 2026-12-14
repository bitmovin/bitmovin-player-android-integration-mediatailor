package com.bitmovin.player.integration.mediatailor.api

/**
 * Represents a MediaTailor Avail.
 *
 * Reference:
 * https://docs.aws.amazon.com/mediatailor/latest/ug/ad-reporting-client-side-ad-tracking-schema.html
 */
public data class MediaTailorAdBreak(
    /**
     * Represents MediaTailor `availId`.
     */
    public val id: String,
    public val ads: List<MediaTailorLinearAd>,
    /**
     * Schedule time of the ad break in seconds.
     *
     * Represents MediaTailor `startTimeInSeconds`.
     */
    public val scheduleTime: Double,
    /**
     * Duration of the ad break in seconds.
     *
     * Represents MediaTailor `durationInSeconds`.
     */
    public val duration: Double,
    /**
     * Duration, in ISO 8601 seconds format.
     *
     * Represents MediaTailor `duration`.
     */
    public val formattedDuration: String,
    /**
     * The duration observed from the ad marker in the manifest.
     *
     * Represents MediaTailor `adMarkerDuration`.
     */
    public val adMarkerDuration: String,
)

/**
 * Represents a MediaTailor Linear Ad.
 */
public data class MediaTailorLinearAd(
    /**
     * Represents MediaTailor `adId`.
     */
    public val id: String,
    /**
     * Schedule time of the ad in seconds.
     *
     * Represents MediaTailor `startTimeInSeconds`.
     */
    public val scheduleTime: Double,
    /**
     * Duration of the ad in seconds.
     *
     * Represents MediaTailor `durationInSeconds`.
     */
    public val duration: Double,
    /**
     * Duration, in ISO 8601 seconds format.
     *
     * Represents MediaTailor `duration`.
     */
    public val formattedDuration: String,
    public val trackingEvents: List<MediaTailorTrackingEvent>,
    /**
     * Ad verifications of this ad, e.g. for an Open Measurement SDK integration. Empty if the ad has none.
     *
     * Represents MediaTailor `adVerifications`.
     */
    public val adVerifications: List<MediaTailorAdVerification> = emptyList(),
    /**
     * The JSON text of each MediaTailor `adVerifications` entry of this ad that could not be decoded into a
     * [MediaTailorAdVerification]. Empty if all entries could be decoded.
     *
     * A [MediaTailorEvent.Warning] is emitted once per ad that has such entries.
     */
    public val undecodableAdVerificationsJson: List<String> = emptyList(),
) {
    /**
     * Ad click through url, if present.
     *
     * To track the click through event,
     * use the [MediaTailorSessionManager.sendTrackingEvent] with [TrackingEvent.ClickTracking].
     */
    public val clickThroughUrl: String?
        get() = trackingEvents
            .find { it.eventType == "clickThrough" }
            ?.beaconUrls
            ?.find { it.isNotBlank() }
}

public data class MediaTailorTrackingEvent(
    /**
     * Represents MediaTailor `eventId`.
     */
    public val id: String,
    /**
     * Schedule time of the tracking event in seconds.
     *
     * Represents MediaTailor `startTimeInSeconds`.
     */
    public val scheduleTime: Double,
    /**
     * Duration of the tracking event in seconds.
     *
     * Represents MediaTailor `durationInSeconds`.
     */
    public val duration: Double,
    /**
     * Type of the tracking event.
     *
     * See [TrackingEvent] for the list of supported event types.
     */
    public val eventType: String,
    /**
     * [MediaTailorSessionManager] will send a GET request to each of these URLs when tracking the event.
     */
    public val beaconUrls: List<String>,
)
