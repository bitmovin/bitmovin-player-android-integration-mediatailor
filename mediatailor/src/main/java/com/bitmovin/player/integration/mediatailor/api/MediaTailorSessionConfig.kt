package com.bitmovin.player.integration.mediatailor.api

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Configuration for session initialization with [MediaTailorSessionManager].
 */
public data class MediaTailorSessionConfig(
    /**
     * Url to the MediaTailor explicit session initialization endpoint.
     *
     * Reference: https://docs.aws.amazon.com/mediatailor/latest/ug/ad-reporting-client-side.html
     */
    public val sessionInitUrl: String,
    /**
     * Optional session initialization parameters.
     *
     * Reference: https://docs.aws.amazon.com/mediatailor/latest/ug/manifest-query-parameters-hls-and-dash-explicit-session-initialization.html
     */
    public val sessionInitParams: Map<String, Any> = emptyMap(),
    /**
     * The asset type of the MediaTailor session.
     */
    public val assetType: MediaTailorAssetType,
    /**
     * Whether automatic ad tracking events are enabled for the session.
     * - When set to `true`, the player will automatically send tracking events,
     *   Check out [PlayerTrackingEvents] and [LinearAdTrackingEvents]
     *   to see which events are tracked by default.
     * - When set to `false`, no ad tracking events will be sent automatically.
     */
    public val automaticAdTrackingEnabled: Boolean = true,
)

public sealed class MediaTailorAssetType {
    /**
     * Vod asset type.
     *
     * https://docs.aws.amazon.com/mediatailor/latest/ug/channel-assembly-working-vod-sources.html
     */
    public object Vod : MediaTailorAssetType()

    /**
     * Linear asset type.
     *
     * https://docs.aws.amazon.com/mediatailor/latest/ug/channel-assembly-working-live-sources.html
     */
    public class Linear(
        /**
         * The configuration for the linear asset.
         */
        public val config: LinearAssetTypeConfig = LinearAssetTypeConfig(),
    ) : MediaTailorAssetType()
}

/**
 * Configuration for the linear asset types.
 */
public class LinearAssetTypeConfig(
    /**
     * The interval in seconds at which the TrackingUrl is polled.
     *
     * Reference: https://docs.aws.amazon.com/mediatailor/latest/ug/ad-reporting-client-side.html#ad-reporting-client-side-best-practices
     */
    public val trackingRequestPollFrequency: Duration = 4.seconds,
    /**
     * Whether the TrackingUrl is paged with the `aws.nextToken` query parameter.
     * - When set to `true`, the `nextToken` of each tracking response is sent with the next request, so MediaTailor
     *   only returns the beacons that are new since the previous response. The partial responses are merged into the
     *   already known ad breaks. On an HTTP 4xx response (e.g. an expired token) or a response that cannot be parsed,
     *   the token is dropped and the next request returns (and replaces) all ad breaks. On a network error or any
     *   other HTTP error (e.g. 5xx), the token is kept and sent again with the next poll. The known ad breaks are kept
     *   until a response arrives.
     *
     *   Paged responses never report ad breaks that left MediaTailor's window, so the known ad breaks are pruned by the
     *   player's DVR window instead: ad breaks that ended before the start of the time shift window are dropped. When
     *   time shifting is not possible ([com.bitmovin.player.api.Player.maxTimeShift] is `0`), ad breaks that ended more
     *   than the source's `minTimeShiftBufferDepth` before the current position are dropped, so that nothing is dropped
     *   while a growing live window is still too short for time shifting.
     * - When set to `false`, every request returns (and replaces) all ad breaks.
     *
     * Reference: https://docs.aws.amazon.com/mediatailor/latest/ug/ad-reporting-client-side.html#gettracking
     */
    public val trackingRequestPaginationEnabled: Boolean = false,
)
