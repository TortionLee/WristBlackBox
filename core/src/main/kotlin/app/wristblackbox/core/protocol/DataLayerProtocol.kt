package app.wristblackbox.core.protocol

import kotlinx.serialization.json.Json

/**
 * Shared Wear OS Data Layer API paths and JSON codec.
 * Keeps metadata sync strictly separated from on-demand raw audio streaming.
 */
object DataLayerProtocol {
    const val PATH_INDEX_SNAPSHOT = "/wristblackbox/v1/index_snapshot"
    const val PATH_REQUEST_INDEX = "/wristblackbox/v1/request_index"
    const val PATH_REQUEST_EXPORT = "/wristblackbox/v1/request_export"
    const val PATH_EXPORT_MANIFEST = "/wristblackbox/v1/export_manifest"
    const val PATH_EXPORT_CHANNEL = "/wristblackbox/v1/export_audio_channel"
    const val PATH_EXPORT_ACK = "/wristblackbox/v1/export_ack"
    const val PATH_EXPORT_ERROR = "/wristblackbox/v1/export_error"
    const val PATH_TOGGLE_PIN = "/wristblackbox/v1/toggle_pin"
    const val PATH_UPDATE_SETTINGS = "/wristblackbox/v1/update_settings"
    const val PATH_REMOTE_BOOKMARK = "/wristblackbox/v1/add_bookmark"
    const val PATH_BATTERY_HANDOFF = "/wristblackbox/v1/battery_handoff"

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        coerceInputValues = true
    }
}
