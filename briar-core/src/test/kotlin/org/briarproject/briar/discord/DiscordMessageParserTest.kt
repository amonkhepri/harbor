package org.briarproject.briar.discord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscordMessageParserTest {
	private val parser = DiscordMessageParser("1", "2")

	@Test
	fun `only explicit bot mention retains synthetic content`() {
		val mentioned = """{"id":"3","channel_id":"1","content":"synthetic hello",
			"mentions":[{"id":"2"}]}"""
		assertEquals(DiscordParsedMessage("1", "3", "synthetic hello"), parser.parse(mentioned))
		val other = mentioned.replace("\"id\":\"2\"", "\"id\":\"4\"")
		assertEquals(DiscordParsedMessage("1", "3", null), parser.parse(other))
		val stripped = mentioned.replace("synthetic hello", "")
		assertEquals(DiscordParsedMessage("1", "3", null), parser.parse(stripped))
		assertEquals(
			DiscordParsedMessage("1", "3", null),
			parser.parse("""{"id":"3","channel_id":"1"}"""),
		)
	}

	@Test
	fun `invalid identifiers channels and JSON are rejected`() {
		val invalid = listOf(
			"""{"id":"0","channel_id":"1"}""",
			"""{"id":"18446744073709551616","channel_id":"1"}""",
			"""{"id":3,"channel_id":"1"}""",
			"""{"id":"3","channel_id":"4"}""",
			"""{"id":"3","channel_id":"1","id":"4"}""",
			"""{"id":"3","channel_id":"1",}""",
			"""{"id":"3","channel_id":"1","mentions":true}""",
		)
		for (fixture in invalid) assertNull(parser.parse(fixture))
		assertNull(DiscordMessageParser("01", "2").parse("{}"))
		assertNull(DiscordMessageParser("1", "0").parse("{}"))
		assertNull(parser.parse(" ".repeat(65537)))
	}
}
