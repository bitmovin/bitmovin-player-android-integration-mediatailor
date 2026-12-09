package com.bitmovin.player.integration.mediatailor.api

/**
 * Represents a MediaTailor `adVerifications` entry: the resources and metadata needed to run third-party
 * verification code, e.g. with the Open Measurement SDK.
 *
 * MediaTailor maps it from VAST `AdVerifications/Verification` (VAST 4.2, section 3.17).
 * All values are passed through as MediaTailor returns them, the plugin does not interpret them.
 *
 * Reference:
 * https://docs.aws.amazon.com/mediatailor/latest/ug/ad-reporting-client-side-ad-tracking-schema.html
 * https://docs.aws.amazon.com/mediatailor/latest/ug/ad-reporting-client-side-ad-tracking-integrations.html
 */
public data class MediaTailorAdVerification(
    /**
     * Identifier of the verification vendor, e.g. `company.com-omid`.
     *
     * Represents MediaTailor `vendor`.
     */
    public val vendor: String?,
    /**
     * JavaScript resources of the verification code.
     *
     * Represents MediaTailor `javaScriptResource`.
     */
    public val javaScriptResources: List<MediaTailorVerificationJavaScriptResource>,
    /**
     * Non-JavaScript or custom-integration resources of the verification code.
     *
     * Represents MediaTailor `executableResource`.
     */
    public val executableResources: List<MediaTailorVerificationExecutableResource>,
    /**
     * Tracking events of the verification vendor, e.g. `verificationNotExecuted`.
     *
     * Represents MediaTailor `trackingEvents`.
     */
    public val trackingEvents: List<MediaTailorVerificationTrackingEvent>,
    /**
     * Vendor-specific string to bootstrap the verification code. Pass it on verbatim.
     *
     * Represents MediaTailor `verificationParameters`.
     */
    public val verificationParameters: String?,
)

/**
 * Represents a MediaTailor `javaScriptResource` of an [MediaTailorAdVerification].
 */
public data class MediaTailorVerificationJavaScriptResource(
    /**
     * API framework of the resource, e.g. `omid`.
     *
     * Represents MediaTailor `apiFramework`.
     */
    public val apiFramework: String?,
    /**
     * Whether the resource can run without a browser environment, as a string (`"true"` or `"false"`).
     *
     * Represents MediaTailor `browserOptional`.
     */
    public val browserOptional: String?,
    /**
     * URL of the JavaScript resource.
     *
     * Represents MediaTailor `uri`.
     */
    public val uri: String?,
)

/**
 * Represents a MediaTailor `executableResource` of an [MediaTailorAdVerification].
 */
public data class MediaTailorVerificationExecutableResource(
    /**
     * API framework of the resource.
     *
     * Represents MediaTailor `apiFramework`.
     */
    public val apiFramework: String?,
    /**
     * Type of the resource, as agreed between the verification vendor and the integrator.
     *
     * Represents MediaTailor `type`.
     */
    public val type: String?,
    /**
     * Reference to the resource, usually a URL.
     *
     * Represents MediaTailor `uri`.
     */
    public val uri: String?,
    /**
     * Programming language of the resource.
     *
     * Represents MediaTailor `language`.
     */
    public val language: String?,
)

/**
 * Represents a MediaTailor `trackingEvents` entry of an [MediaTailorAdVerification].
 */
public data class MediaTailorVerificationTrackingEvent(
    /**
     * Name of the event, e.g. `verificationNotExecuted`.
     *
     * Represents MediaTailor `event`.
     */
    public val event: String?,
    /**
     * URL to request when the event occurs.
     *
     * Represents MediaTailor `uri`.
     */
    public val uri: String?,
)
