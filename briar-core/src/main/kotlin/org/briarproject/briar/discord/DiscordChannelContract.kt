package org.briarproject.briar.discord

/**
 * Offline scope check only. Enabling this contract does not establish consent,
 * verify Discord permissions, or activate a connector.
 */
class DiscordChannelContract(enabled: Boolean = false, approvedChannelId: String? = null) {
	private val channelId = approvedChannelId?.takeIf { enabled && isValidChannelId(it) }

	fun <T> filter(messages: Iterable<DiscordChannelMessage<T>>): List<DiscordChannelMessage<T>> =
		messages.filter { channelId != null && it.channelId == channelId }

	private fun isValidChannelId(id: String): Boolean {
		// Discord snowflakes are unsigned 64-bit integers in canonical decimal form.
		val max = "18446744073709551615"
		return id.isNotEmpty() &&
			id[0] in '1'..'9' &&
			id.all { it in '0'..'9' } &&
			(id.length < max.length || id.length == max.length && id <= max)
	}
}

/** A synthetic or already-obtained message; this type performs no transport. */
data class DiscordChannelMessage<T>(val channelId: String?, val value: T)
