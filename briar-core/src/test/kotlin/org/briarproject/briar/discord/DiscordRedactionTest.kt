package org.briarproject.briar.discord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DiscordRedactionTest {
	@Test
	fun `removes credentials headers and explicit secrets`() {
		val input = "Bot syntheticBot Bearer syntheticBearer\nAuthorization: Basic syntheticHeader\n" +
			"Authorization: Bot syntheticHeaderBot\nother syntheticExplicit"
		val output = DiscordRedaction.redact(input, listOf("syntheticExplicit", ""))
		listOf("syntheticBot", "syntheticBearer", "syntheticHeader", "syntheticExplicit").forEach {
			assertFalse(output.contains(it))
		}
		assertEquals(5, Regex(Regex.escape(DiscordRedaction.MARKER)).findAll(output).count())
	}

	@Test
	fun `removes JSON bodies with escapes and multiline text`() {
		val input = """{"content":"synthetic \"quoted\" body\nnext", "id":"42"}
			|{"content": "synthetic multiline
			|body"} {"content":"unfinished synthetic body
		""".trimMargin()
		val output = DiscordRedaction.redact(input)
		assertFalse(output.contains("synthetic"))
		assertFalse(output.contains("quoted"))
		assertFalse(output.contains("multiline"))
		assertEquals(3, Regex(Regex.escape(DiscordRedaction.MARKER)).findAll(output).count())
	}

	@Test
	fun `summary permits only bounded metadata`() {
		assertEquals(
			"category=NETWORK, status=503, messageCount=2, id=18446744073709551615",
			DiscordRedaction.summary(503, DiscordRedaction.Category.NETWORK, 2, "18446744073709551615"),
		)
		listOf("42\nsecret", "-1", "18446744073709551616", "123456789012345678901", "").forEach {
			assertEquals(
				"category=OTHER",
				DiscordRedaction.summary(99, DiscordRedaction.Category.OTHER, -1, it),
			)
		}
	}
}
