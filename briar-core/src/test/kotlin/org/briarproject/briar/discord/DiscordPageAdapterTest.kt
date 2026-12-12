package org.briarproject.briar.discord

import org.junit.Assert.assertEquals
import org.junit.Test

class DiscordPageAdapterTest {
	private fun message(id: String, channel: String = "123") =
		DiscordPollingMessage(channel, id, "synthetic $id")

	@Test
	fun `established pages are emitted earliest first across page boundaries`() {
		val pages = listOf(listOf(message("12"), message("10")), listOf(message("3"), message("2")))
		val result = adaptDiscordPages("123", "1", pages, true)
		assertEquals(
			DiscordPageAdapter.Complete(
				DiscordPollingResponse.Page(listOf(message("2"), message("3"), message("10"), message("12"))),
			),
			result,
		)
	}

	@Test
	fun `ambiguous full or multiple pages never produce a complete page`() {
		val pages = listOf(listOf(message("4"), message("3")), listOf(message("2"), message("1")))
		assertEquals(
			DiscordPageAdapter.Incomplete,
			adaptDiscordPages("123", null, pages.take(1), false),
		)
		assertEquals(DiscordPageAdapter.Incomplete, adaptDiscordPages("123", null, pages, false))
		assertEquals(
			DiscordPageAdapter.Incomplete,
			adaptDiscordPages<String>("123", null, emptyList(), false),
		)
	}

	@Test
	fun `duplicates disorder and invalid scope are rejected regardless of boundary`() {
		val invalidPages = listOf(
			listOf(listOf(message("3"), message("3"))),
			listOf(listOf(message("3")), listOf(message("3"))),
			listOf(listOf(message("2"), message("3"))),
			listOf(listOf(message("2", "456"))),
			listOf(listOf(message("01"))),
			listOf(listOf(message("1"))),
		)
		for (boundaryEstablished in listOf(false, true)) {
			for (pages in invalidPages) {
				assertEquals(
					DiscordPageAdapter.Invalid,
					adaptDiscordPages("123", "1", pages, boundaryEstablished),
				)
			}
			assertEquals(
				DiscordPageAdapter.Invalid,
				adaptDiscordPages<String>("01", "1", emptyList(), boundaryEstablished),
			)
			assertEquals(
				DiscordPageAdapter.Invalid,
				adaptDiscordPages<String>("123", "01", emptyList(), boundaryEstablished),
			)
		}
	}

	@Test
	fun `established empty interval produces an empty page`() {
		assertEquals(
			DiscordPageAdapter.Complete(DiscordPollingResponse.Page(emptyList<AdapterStringMessage>())),
			adaptDiscordPages<String>("123", "1", emptyList(), true),
		)
	}
}

private typealias AdapterStringMessage = DiscordPollingMessage<String>
