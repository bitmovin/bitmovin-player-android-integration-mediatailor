package com.bitmovin.player.integration.mediatailor.model

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

@Serializable
internal data class MediaTailorTrackingResponse(
    val avails: List<Avail>,
    val nextToken: String? = null,
)

@Serializable
internal data class Avail(
    val ads: List<Ad>,
    val availId: String,
    val duration: String,
    val durationInSeconds: Double,
    val startTime: String,
    val startTimeInSeconds: Double,
    val adMarkerDuration: String,
)

@Serializable
internal data class Ad(
    val adId: String,
    val duration: String,
    val durationInSeconds: Double,
    val startTime: String,
    val startTimeInSeconds: Double,
    val trackingEvents: List<TrackingEvent>,
    @Serializable(with = AdVerificationsSerializer::class)
    val adVerifications: AdVerifications = AdVerifications(),
)

/**
 * The decoded MediaTailor `adVerifications` of an ad.
 *
 * [undecodable] holds the JSON text of each entry that could not be decoded, so it is not lost.
 */
internal data class AdVerifications(
    val entries: List<AdVerification> = emptyList(),
    val undecodable: List<String> = emptyList(),
) {
    val isEmpty: Boolean
        get() = entries.isEmpty() && undecodable.isEmpty()
}

/**
 * MediaTailor `adVerifications` entry, mapped from VAST `AdVerifications/Verification`.
 *
 * All fields are optional, because neither MediaTailor nor VAST guarantee their presence in the JSON.
 *
 * Reference: https://docs.aws.amazon.com/mediatailor/latest/ug/ad-reporting-client-side-ad-tracking-schema.html
 */
@Serializable
internal data class AdVerification(
    val vendor: String? = null,
    val javaScriptResource: List<VerificationJavaScriptResource>? = null,
    val executableResource: List<VerificationExecutableResource>? = null,
    val trackingEvents: List<VerificationTrackingEvent>? = null,
    @Serializable(with = AnyJsonAsStringSerializer::class)
    val verificationParameters: String? = null,
)

@Serializable
internal data class VerificationJavaScriptResource(
    val apiFramework: String? = null,
    /** MediaTailor documents a string (`"true"`/`"false"`), VAST a boolean, so both are accepted. */
    @Serializable(with = AnyJsonAsStringSerializer::class)
    val browserOptional: String? = null,
    val uri: String? = null,
)

@Serializable
internal data class VerificationExecutableResource(
    val apiFramework: String? = null,
    val type: String? = null,
    val uri: String? = null,
    val language: String? = null,
)

@Serializable
internal data class VerificationTrackingEvent(
    val event: String? = null,
    val uri: String? = null,
)

/**
 * Decodes `adVerifications` entry by entry: an entry that cannot be decoded is kept as JSON text in
 * [AdVerifications.undecodable] instead of failing the whole tracking response. `null` decodes to no entries, any
 * other non-array value is kept as a single undecodable entry.
 */
internal object AdVerificationsSerializer : KSerializer<AdVerifications> {
    private val delegate = ListSerializer(AdVerification.serializer())
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun deserialize(decoder: Decoder): AdVerifications {
        val jsonDecoder = decoder as? JsonDecoder ?: return AdVerifications(entries = delegate.deserialize(decoder))
        val array = when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonNull -> return AdVerifications()
            is JsonArray -> element
            else -> return AdVerifications(undecodable = listOf(element.toString()))
        }
        val entries = mutableListOf<AdVerification>()
        val undecodable = mutableListOf<String>()
        array.forEach { element ->
            try {
                entries += jsonDecoder.json.decodeFromJsonElement(AdVerification.serializer(), element)
            } catch (e: IllegalArgumentException) {
                // Includes SerializationException
                undecodable += element.toString()
            }
        }
        return AdVerifications(entries, undecodable)
    }

    override fun serialize(encoder: Encoder, value: AdVerifications) = delegate.serialize(encoder, value.entries)
}

/**
 * Decodes any JSON value into a string: a primitive to its content, an object or array to its JSON text and `null` to
 * `null`. Used for fields whose JSON type is not reliable, so that a different type does not drop the whole entry.
 */
internal object AnyJsonAsStringSerializer : KSerializer<String?> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("AnyJsonAsString", PrimitiveKind.STRING).nullable

    override fun deserialize(decoder: Decoder): String? {
        val jsonDecoder = decoder as? JsonDecoder ?: return decoder.decodeString()
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonNull -> null
            is JsonPrimitive -> element.content
            else -> element.toString()
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: String?) {
        if (value == null) encoder.encodeNull() else encoder.encodeString(value)
    }
}

@Serializable
internal data class TrackingEvent(
    val beaconUrls: List<String>,
    val duration: String,
    val durationInSeconds: Double,
    val eventId: String,
    val eventType: String,
    val startTime: String,
    val startTimeInSeconds: Double,
)
