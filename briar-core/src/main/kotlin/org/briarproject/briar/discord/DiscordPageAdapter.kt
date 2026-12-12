package org.briarproject.briar.discord

/**
 * Adapts synthetic newest-first pages collected for one channel and cursor.
 *
 * [boundaryEstablished] is a caller assertion that the pages cover the entire contiguous
 * interval from their newest message down to the earliest available message after [after]
 * (or the beginning of the history when [after] is null). A full response alone does not
 * establish this boundary. This adapter does not fetch pages or infer a paging policy.
 */
fun <T> adaptDiscordPages(
	channelId: String,
	after: String?,
	pages: List<List<DiscordPollingMessage<T>>>,
	boundaryEstablished: Boolean,
): DiscordPageAdapter<T> {
	if (!boundaryEstablished) return DiscordPageAdapter.Incomplete
	if (!validAdapterSnowflake(channelId) || after != null && !validAdapterSnowflake(after)) {
		return DiscordPageAdapter.Invalid
	}
	val newestFirst = pages.flatten()
	var previous: String? = null
	for (message in newestFirst) {
		if (message.channelId != channelId ||
			!validAdapterSnowflake(message.id) ||
			(after != null && compareAdapterSnowflakes(message.id, after) <= 0) ||
			(previous != null && compareAdapterSnowflakes(message.id, previous) >= 0)
		) {
			return DiscordPageAdapter.Invalid
		}
		previous = message.id
	}
	return DiscordPageAdapter.Complete(DiscordPollingResponse.Page(newestFirst.reversed()))
}

sealed class DiscordPageAdapter<out T> {
	data class Complete<T>(val page: DiscordPollingResponse.Page<T>) : DiscordPageAdapter<T>()
	object Incomplete : DiscordPageAdapter<Nothing>()
	object Invalid : DiscordPageAdapter<Nothing>()
}

private fun compareAdapterSnowflakes(a: String, b: String): Int =
	if (a.length != b.length) a.length.compareTo(b.length) else a.compareTo(b)

private fun validAdapterSnowflake(id: String): Boolean {
	val max = "18446744073709551615"
	return id.isNotEmpty() &&
		id[0] in '1'..'9' &&
		id.all { it in '0'..'9' } &&
		(id.length < max.length || id.length == max.length && id <= max)
}
