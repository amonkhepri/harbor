package org.briarproject.briar.discord

/** An offline, bounded representation. A null content means content is unavailable. */
data class DiscordParsedMessage(val channelId: String, val id: String, val content: String?)

/** Parses synthetic Discord message objects; this does not enable a connector or fetch data. */
class DiscordMessageParser(private val channelId: String, private val botId: String) {
	fun parse(json: String): DiscordParsedMessage? {
		if (!snowflake(channelId) || !snowflake(botId) || json.length > 65536) return null
		return try {
			val root = Json(json).read() as? Map<*, *> ?: return null
			val channel = root["channel_id"] as? String ?: return null
			val id = root["id"] as? String ?: return null
			if (channel != channelId || !snowflake(channel) || !snowflake(id)) return null
			val rawContent = root["content"]
			if (rawContent != null && rawContent !is String) return null
			val mentions = root["mentions"]
			if (mentions != null && mentions !is List<*>) return null
			val mentioned = (mentions as? List<*>)?.any {
				it is Map<*, *> && it["id"] == botId
			} == true
			DiscordParsedMessage(
				channel,
				id,
				(rawContent as? String)?.takeIf {
					it.isNotEmpty() && mentioned
				},
			)
		} catch (_: IllegalArgumentException) {
			null
		}
	}
}

private fun snowflake(id: String): Boolean {
	val max = "18446744073709551615"
	return id.isNotEmpty() &&
		id[0] in '1'..'9' &&
		id.all { it in '0'..'9' } &&
		(id.length < max.length || id.length == max.length && id <= max)
}

/** Strict JSON reader with a size limit at entry and a nesting limit. */
private class Json(private val input: String) {
	private var pos = 0

	fun read(): Any? {
		val value = value(0)
		space()
		require(pos == input.length)
		return value
	}

	private fun value(depth: Int): Any? {
		require(depth <= 32)
		space()
		require(pos < input.length)
		return when (input[pos]) {
			'{' -> obj(depth + 1)
			'[' -> array(depth + 1)
			'"' -> string()
			't' -> literal("true", true)
			'f' -> literal("false", false)
			'n' -> literal("null", null)
			else -> number()
		}
	}

	private fun obj(depth: Int): Map<String, Any?> {
		pos++
		val result = mutableMapOf<String, Any?>()
		space()
		if (take('}')) return result
		do {
			space()
			require(pos < input.length && input[pos] == '"')
			val key = string()
			require(!result.containsKey(key))
			space()
			require(take(':'))
			result[key] = value(depth)
			space()
			if (take('}')) return result
		} while (take(','))
		throw IllegalArgumentException()
	}

	private fun array(depth: Int): List<Any?> {
		pos++
		val result = mutableListOf<Any?>()
		space()
		if (take(']')) return result
		do {
			result.add(value(depth))
			space()
			if (take(']')) return result
		} while (take(','))
		throw IllegalArgumentException()
	}

	private fun string(): String {
		require(take('"'))
		val result = StringBuilder()
		while (pos < input.length) {
			val c = input[pos++]
			if (c == '"') return result.toString()
			if (c == '\\') {
				require(pos < input.length)
				when (val escaped = input[pos++]) {
					'"', '\\', '/' -> result.append(escaped)
					'b' -> result.append('\b')
					'f' -> result.append('\u000c')
					'n' -> result.append('\n')
					'r' -> result.append('\r')
					't' -> result.append('\t')
					'u' -> {
						require(pos + 4 <= input.length)
						val hex = input.substring(pos, pos + 4)
						require(hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
						result.append(hex.toInt(16).toChar())
						pos += 4
					}
					else -> throw IllegalArgumentException()
				}
			} else {
				require(c >= ' ')
				result.append(c)
			}
		}
		throw IllegalArgumentException()
	}

	private fun number(): Any {
		val start = pos
		if (take('-')) require(pos < input.length)
		if (!take('0')) {
			require(pos < input.length && input[pos] in '1'..'9')
			while (pos < input.length && input[pos] in '0'..'9') pos++
		}
		if (take('.')) digits()
		if (take('e') || take('E')) {
			if (!take('+')) take('-')
			digits()
		}
		require(pos > start)
		return Unit
	}

	private fun digits() {
		val start = pos
		while (pos < input.length && input[pos] in '0'..'9') pos++
		require(pos > start)
	}

	private fun literal(text: String, result: Any?): Any? {
		require(input.startsWith(text, pos))
		pos += text.length
		return result
	}

	private fun space() {
		while (pos < input.length && input[pos] in " \t\r\n") pos++
	}

	private fun take(c: Char): Boolean {
		if (pos >= input.length || input[pos] != c) return false
		pos++
		return true
	}
}
