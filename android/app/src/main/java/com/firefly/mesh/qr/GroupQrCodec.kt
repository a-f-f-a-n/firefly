package com.firefly.mesh.qr

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64

data class ParsedGroupQr(
    val groupId: String,
    val name: String,
    val epoch: Int,
    val groupKey: ByteArray,
    val creatorDeviceId: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParsedGroupQr) return false
        return groupId == other.groupId &&
            name == other.name &&
            epoch == other.epoch &&
            groupKey.contentEquals(other.groupKey) &&
            creatorDeviceId == other.creatorDeviceId
    }

    override fun hashCode(): Int {
        var result = groupId.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + epoch
        result = 31 * result + groupKey.contentHashCode()
        result = 31 * result + creatorDeviceId.hashCode()
        return result
    }
}

object GroupQrCodec {
    const val SCHEME = "firefly"
    const val HOST = "group"
    const val PATH = "/v1"
    const val KEY_LENGTH_BYTES = 32
    const val MAX_NAME_LENGTH = 64

    private val UTF_8_NAME: String = StandardCharsets.UTF_8.name()
    private val URL_ENCODER: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    private val URL_DECODER: Base64.Decoder = Base64.getUrlDecoder()

    fun encode(
        groupId: String,
        name: String,
        epoch: Int,
        groupKey: ByteArray,
        creatorDeviceId: String
    ): String {
        val cleanGroupId = groupId.trim()
        require(cleanGroupId.isNotEmpty()) { "Group ID must not be blank" }
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Group name must not be blank" }
        require(cleanName.length <= MAX_NAME_LENGTH) {
            "Group name must be at most $MAX_NAME_LENGTH characters"
        }
        require(epoch >= 1) { "Group epoch must be at least 1" }
        require(groupKey.size == KEY_LENGTH_BYTES) {
            "Group key must be $KEY_LENGTH_BYTES bytes"
        }
        val cleanCreatorId = creatorDeviceId.trim()
        require(cleanCreatorId.isNotEmpty()) { "Creator device ID must not be blank" }

        val encodedGid = URLEncoder.encode(cleanGroupId, UTF_8_NAME).replace("+", "%20")
        val encodedName = URLEncoder.encode(cleanName, UTF_8_NAME).replace("+", "%20")
        val encodedKey = URL_ENCODER.encodeToString(groupKey)
        val encodedCreator = URLEncoder.encode(cleanCreatorId, UTF_8_NAME).replace("+", "%20")
        return "$SCHEME://$HOST$PATH?gid=$encodedGid&n=$encodedName&e=$epoch&k=$encodedKey&c=$encodedCreator"
    }

    fun decode(uri: String): Result<ParsedGroupQr> = runCatching {
        val parsedUri = URI(uri.trim())
        require(parsedUri.scheme == SCHEME) { "Unsupported URI scheme: ${parsedUri.scheme}" }
        require(parsedUri.host == HOST) { "Unsupported URI host: ${parsedUri.host}" }
        require(parsedUri.path == PATH) { "Unsupported URI path: ${parsedUri.path}" }

        val rawQuery = parsedUri.rawQuery
        require(!rawQuery.isNullOrBlank()) { "QR URI is missing query parameters" }

        val params = parseQuery(rawQuery)
        val rawGid = params["gid"] ?: throw IllegalArgumentException("Missing 'gid' parameter")
        val groupId = URLDecoder.decode(rawGid, UTF_8_NAME).trim()
        require(groupId.isNotEmpty()) { "Group ID must not be blank" }

        val rawName = params["n"] ?: throw IllegalArgumentException("Missing 'n' parameter")
        val name = URLDecoder.decode(rawName, UTF_8_NAME).trim()
        require(name.isNotEmpty()) { "Group name must not be blank" }
        require(name.length <= MAX_NAME_LENGTH) {
            "Group name must be at most $MAX_NAME_LENGTH characters"
        }

        val rawEpoch = params["e"] ?: throw IllegalArgumentException("Missing 'e' parameter")
        val epoch = rawEpoch.toIntOrNull()
            ?: throw IllegalArgumentException("Parameter 'e' must be an integer")
        require(epoch >= 1) { "Group epoch must be at least 1" }

        val rawKey = params["k"] ?: throw IllegalArgumentException("Missing 'k' parameter")
        val groupKey = decodeKey(rawKey, "k")

        val rawCreator = params["c"] ?: throw IllegalArgumentException("Missing 'c' parameter")
        val creatorDeviceId = URLDecoder.decode(rawCreator, UTF_8_NAME).trim()
        require(creatorDeviceId.isNotEmpty()) { "Creator device ID must not be blank" }

        ParsedGroupQr(
            groupId = groupId,
            name = name,
            epoch = epoch,
            groupKey = groupKey,
            creatorDeviceId = creatorDeviceId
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
