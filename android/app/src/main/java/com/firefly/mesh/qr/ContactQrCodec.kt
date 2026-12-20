package com.firefly.mesh.qr

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

data class ParsedContactQr(
    val deviceId: String,
    val displayName: String,
    val signPublicKey: ByteArray,
    val boxPublicKey: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParsedContactQr) return false
        return deviceId == other.deviceId &&
            displayName == other.displayName &&
            signPublicKey.contentEquals(other.signPublicKey) &&
            boxPublicKey.contentEquals(other.boxPublicKey)
    }

    override fun hashCode(): Int {
        var result = deviceId.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + signPublicKey.contentHashCode()
        result = 31 * result + boxPublicKey.contentHashCode()
        return result
    }
}

object ContactQrCodec {
    const val SCHEME = "firefly"
    const val HOST = "contact"
    const val PATH = "/v1"
    const val KEY_LENGTH_BYTES = 32
    const val MAX_DISPLAY_NAME_LENGTH = 64

    private val DEVICE_ID_REGEX = Regex("^[0-9a-f]{32}$")
    private val UTF_8_NAME: String = StandardCharsets.UTF_8.name()
    private val URL_ENCODER: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    private val URL_DECODER: Base64.Decoder = Base64.getUrlDecoder()

    fun encode(
        deviceId: String,
        displayName: String,
        signPublicKey: ByteArray,
        boxPublicKey: ByteArray
    ): String {
        val normalizedId = deviceId.trim().lowercase(Locale.ROOT)
        require(DEVICE_ID_REGEX.matches(normalizedId)) {
            "Device ID must be 32 lowercase hex characters"
        }
        val cleanName = displayName.trim()
        require(cleanName.isNotEmpty()) { "Display name must not be blank" }
        require(cleanName.length <= MAX_DISPLAY_NAME_LENGTH) {
            "Display name must be at most $MAX_DISPLAY_NAME_LENGTH characters"
        }
        require(signPublicKey.size == KEY_LENGTH_BYTES) {
            "Signing public key must be $KEY_LENGTH_BYTES bytes"
        }
        require(boxPublicKey.size == KEY_LENGTH_BYTES) {
            "Box public key must be $KEY_LENGTH_BYTES bytes"
        }

        val encodedName = URLEncoder.encode(cleanName, UTF_8_NAME).replace("+", "%20")
        val encodedSignPk = URL_ENCODER.encodeToString(signPublicKey)
        val encodedBoxPk = URL_ENCODER.encodeToString(boxPublicKey)
        return "$SCHEME://$HOST$PATH?id=$normalizedId&n=$encodedName&sk=$encodedSignPk&bk=$encodedBoxPk"
    }

    fun decode(
        uri: String,
        deriveDeviceId: (ByteArray, ByteArray) -> String
    ): Result<ParsedContactQr> = runCatching {
        val parsedUri = URI(uri.trim())
        require(parsedUri.scheme == SCHEME) { "Unsupported URI scheme: ${parsedUri.scheme}" }
        require(parsedUri.host == HOST) { "Unsupported URI host: ${parsedUri.host}" }
        require(parsedUri.path == PATH) { "Unsupported URI path: ${parsedUri.path}" }

        val rawQuery = parsedUri.rawQuery
        require(!rawQuery.isNullOrBlank()) { "QR URI is missing query parameters" }

        val params = parseQuery(rawQuery)
        val id = params["id"] ?: throw IllegalArgumentException("Missing 'id' parameter")
        require(DEVICE_ID_REGEX.matches(id)) { "Device ID must be 32 lowercase hex characters" }

        val rawName = params["n"] ?: throw IllegalArgumentException("Missing 'n' parameter")
        val displayName = URLDecoder.decode(rawName, UTF_8_NAME).trim()
        require(displayName.isNotEmpty()) { "Display name must not be blank" }
        require(displayName.length <= MAX_DISPLAY_NAME_LENGTH) {
            "Display name must be at most $MAX_DISPLAY_NAME_LENGTH characters"
        }

        val rawSignPk = params["sk"] ?: throw IllegalArgumentException("Missing 'sk' parameter")
        val rawBoxPk = params["bk"] ?: throw IllegalArgumentException("Missing 'bk' parameter")
        val signPublicKey = decodeKey(rawSignPk, "sk")
        val boxPublicKey = decodeKey(rawBoxPk, "bk")

        val derivedId = deriveDeviceId(signPublicKey, boxPublicKey)
        require(derivedId == id) { "Device ID does not match public keys" }

        ParsedContactQr(
            deviceId = id,
            displayName = displayName,
            signPublicKey = signPublicKey,
            boxPublicKey = boxPublicKey
        )
    }

    private fun parseQuery(rawQuery: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            require(pair.isNotEmpty()) { "Empty query parameter" }
            val eqIndex = pair.indexOf('=')
            require(eqIndex > 0) { "Malformed query parameter" }
            val key = pair.substring(0, eqIndex)
            val value = pair.substring(eqIndex + 1)
            require(!result.containsKey(key)) { "Duplicate query parameter: $key" }
            result[key] = value
        }
        return result
    }

    private fun decodeKey(encoded: String, paramName: String): ByteArray {
        require(encoded.isNotEmpty()) { "Parameter '$paramName' must not be empty" }
        require(!encoded.contains('=')) { "Parameter '$paramName' must be unpadded base64url" }
        val bytes = try {
            URL_DECODER.decode(encoded)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid base64url in parameter '$paramName'", e)
        }
        require(bytes.size == KEY_LENGTH_BYTES) {
            "Parameter '$paramName' must decode to $KEY_LENGTH_BYTES bytes"
        }
        return bytes
    }
}
