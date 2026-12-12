package org.briarproject.briar.discord

/** Synthetic transport only. Pages must be in ascending snowflake order and contain the
 * earliest available messages after the requested cursor. A full page is continued by
 * calling again with the returned cursor; an empty page leaves the cursor unchanged.
 */
interface DiscordPollingTransport<T> {
	fun fetch(channelId: String, after: String?): DiscordPollingResponse<T>
}

data class DiscordPollingMessage<T>(val channelId: String, val id: String, val value: T)

sealed class DiscordPollingResponse<out T> {
	data class Page<T>(val messages: List<DiscordPollingMessage<T>>) : DiscordPollingResponse<T>()
	data class RateLimited(val retryAfterMillis: Long, val global: Boolean) :
		DiscordPollingResponse<Nothing>()
	data class Unauthorized(val status: Int) : DiscordPollingResponse<Nothing>()
}

sealed class DiscordPollingResult<out T> {
	data class Delivered<T>(val messages: List<DiscordPollingMessage<T>>) : DiscordPollingResult<T>()
	object Disabled : DiscordPollingResult<Nothing>()
	object Stopped : DiscordPollingResult<Nothing>()
	object InvalidPage : DiscordPollingResult<Nothing>()
	data class Waiting(val retryAfterMillis: Long) : DiscordPollingResult<Nothing>()
}

/** In-memory polling state; callers provide a monotonic time in milliseconds. */
class DiscordPolling<T>(
	private val transport: DiscordPollingTransport<T>,
	private val channelId: String?,
	enabled: Boolean = false,
) {
	private val active = enabled && channelId != null && isSnowflake(channelId)
	var cursor: String? = null
		private set
	private var stopped = false
	private var retryAt: Long? = null

	fun poll(nowMillis: Long): DiscordPollingResult<T> {
		if (!active) return DiscordPollingResult.Disabled
		if (stopped) return DiscordPollingResult.Stopped
		retryAt?.let {
			if (nowMillis < it) return DiscordPollingResult.Waiting(remaining(it, nowMillis))
		}
		retryAt = null
		return when (val response = transport.fetch(channelId!!, cursor)) {
			is DiscordPollingResponse.Page -> accept(response.messages)
			is DiscordPollingResponse.RateLimited -> {
				val delay = response.retryAfterMillis.coerceAtLeast(0)
				retryAt = if (nowMillis > Long.MAX_VALUE - delay) Long.MAX_VALUE else nowMillis + delay
				DiscordPollingResult.Waiting(delay)
			}
			is DiscordPollingResponse.Unauthorized -> {
				if (response.status == 401 || response.status == 403) {
					stopped = true
					DiscordPollingResult.Stopped
				} else {
					DiscordPollingResult.InvalidPage
				}
			}
		}
	}

	private fun accept(messages: List<DiscordPollingMessage<T>>): DiscordPollingResult<T> {
		var previous: String? = null
		for (message in messages) {
			if (message.channelId != channelId ||
				!isSnowflake(message.id) ||
				(previous != null && compareSnowflakes(message.id, previous) <= 0)
			) {
				return DiscordPollingResult.InvalidPage
			}
			previous = message.id
		}
		val fresh = messages.filter { cursor == null || compareSnowflakes(it.id, cursor!!) > 0 }
		if (fresh.isNotEmpty()) cursor = fresh.last().id
		return DiscordPollingResult.Delivered(fresh)
	}
}

private fun remaining(deadline: Long, now: Long): Long =
	if (now < 0 && deadline > Long.MAX_VALUE + now) Long.MAX_VALUE else deadline - now

private fun compareSnowflakes(a: String, b: String): Int =
	if (a.length != b.length) a.length.compareTo(b.length) else a.compareTo(b)

private fun isSnowflake(id: String): Boolean {
	val max = "18446744073709551615"
	return id.isNotEmpty() &&
		id[0] in '1'..'9' &&
		id.all { it in '0'..'9' } &&
		(id.length < max.length || id.length == max.length && id <= max)
}
