package org.briarproject.briar.discord

/** Offline sanitization for diagnostic text. Callers must supply any other known secrets. */
object DiscordRedaction {
	const val MARKER = "[REDACTED]"

	private val authorization = Regex("(?im)(authorization\\s*:\\s*)[^\\r\\n]*")
	private val credentials = Regex("(?i)\\b(?:bot|bearer)\\s+[^\\s,;\"}]+")
	private val content =
		Regex("(\"content\"\\s*:\\s*)\"(?:\\\\[\\s\\S]|[^\"\\\\])*\"?", RegexOption.IGNORE_CASE)
	private val snowflake = Regex("[0-9]{1,20}")

	fun redact(text: String, secrets: Collection<String> = emptyList()): String {
		var result = authorization.replace(text) { it.groupValues[1] + MARKER }
		result = credentials.replace(result, MARKER)
		result = content.replace(result) { it.groupValues[1] + "\"$MARKER\"" }
		secrets.filter { it.isNotEmpty() }.sortedByDescending { it.length }.forEach {
			result = result.replace(it, MARKER)
		}
		return result
	}

	enum class Category { NETWORK, AUTHORIZATION, RATE_LIMIT, INVALID_RESPONSE, OTHER }

	/** Accepts only bounded metadata, never exception messages or arbitrary category text. */
	fun summary(status: Int?, category: Category, messageCount: Int?, id: String? = null): String {
		val fields = mutableListOf("category=${category.name}")
		if (status != null && status in 100..599) fields.add("status=$status")
		if (messageCount != null && messageCount >= 0) fields.add("messageCount=$messageCount")
		if (id != null &&
			snowflake.matches(id) &&
			(id.length < 20 || id <= "18446744073709551615")
		) {
			fields.add("id=$id")
		}
		return fields.joinToString(", ")
	}
}
