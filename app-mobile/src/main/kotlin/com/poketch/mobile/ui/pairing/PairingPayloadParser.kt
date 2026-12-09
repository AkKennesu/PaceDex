package com.poketch.mobile.ui.pairing

import java.net.URLDecoder

/**
 * Result of parsing the payload encoded inside the Wear OS pairing QR code.
 *
 * The watch renders `poketch://pair?nodeId=...&name=...`, but for robustness the
 * parser also accepts a raw node id string or a query-only payload.
 */
data class ParsedWatchPairing(
    val nodeId: String?,
    val watchName: String
)

/**
 * Pure, Android-free parser for pairing QR payloads so it can be unit tested
 * without Robolectric or a device.
 */
object PairingPayloadParser {

    private const val DEFAULT_WATCH_NAME = "Pokétch Watch"

    fun parse(rawPayload: String): ParsedWatchPairing {
        val trimmed = rawPayload.trim()
        if (trimmed.isEmpty()) {
            return ParsedWatchPairing(nodeId = null, watchName = DEFAULT_WATCH_NAME)
        }

        val query = when {
            trimmed.contains('?') -> trimmed.substringAfter('?')
            trimmed.contains('=') -> trimmed
            else -> ""
        }

        val nodeId = extractParam(query, "nodeId")
            ?: if (!trimmed.contains("://") && !trimmed.contains('=')) {
                // Raw node id, e.g. a watch that displays only its node identity.
                trimmed.ifBlank { null }
            } else {
                null
            }

        val name = extractParam(query, "name")
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_WATCH_NAME

        return ParsedWatchPairing(nodeId = nodeId, watchName = name)
    }

    private fun extractParam(query: String, key: String): String? {
        if (query.isBlank()) return null
        val rawValue = query
            .split('&')
            .asSequence()
            .map { it.substringBefore('=') to it.substringAfter('=', missingDelimiterValue = "") }
            .firstOrNull { (name, _) -> name.equals(key, ignoreCase = true) }
            ?.second
            ?: return null

        return runCatching {
            URLDecoder.decode(rawValue, "UTF-8")
        }.getOrDefault(rawValue)
    }
}
