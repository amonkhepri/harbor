package org.briarproject.briar.discord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordPollingTest {
	private class FakeTransport : DiscordPollingTransport<String> {
		val calls = mutableListOf<Pair<String, String?>>()
		val responses = ArrayDeque<DiscordPollingResponse<String>>()
		override fun fetch(channelId: String, after: String?): DiscordPollingResponse<String> {
			calls.add(channelId to after)
			return responses.removeFirst()
		}
	}

	private fun message(id: String, channel: String = "123") =
		DiscordPollingMessage(channel, id, "synthetic $id")

	@Test
	fun `disabled and invalid scopes make no calls`() {
		val fake = FakeTransport()
		for (poller in listOf(
			DiscordPolling(fake, "123"),
			DiscordPolling(fake, null, true),
			DiscordPolling(fake, "0123", true),
		)) {
			assertEquals(DiscordPollingResult.Disabled, poller.poll(0))
		}
		assertTrue(fake.calls.isEmpty())
	}

	@Test
	fun `ascending pages continue from cursor without duplicate delivery`() {
		val fake = FakeTransport()
		fake.responses.add(DiscordPollingResponse.Page(listOf(message("1"), message("2"))))
		fake.responses.add(DiscordPollingResponse.Page(listOf(message("2"), message("10"))))
		fake.responses.add(DiscordPollingResponse.Page(listOf(message("10"))))
		fake.responses.add(DiscordPollingResponse.Page(emptyList()))
		val poller = DiscordPolling(fake, "123", true)
		assertEquals(DiscordPollingResult.Delivered(listOf(message("1"), message("2"))), poller.poll(0))
		assertEquals(DiscordPollingResult.Delivered(listOf(message("10"))), poller.poll(0))
		assertEquals(DiscordPollingResult.Delivered(emptyList<StringMessage>()), poller.poll(0))
		assertEquals(DiscordPollingResult.Delivered(emptyList<StringMessage>()), poller.poll(0))
		assertEquals("10", poller.cursor)
		assertEquals(listOf("123" to null, "123" to "2", "123" to "10", "123" to "10"), fake.calls)
	}

	@Test
	fun `invalid pages do not advance or partially deliver`() {
		val fake = FakeTransport()
		fake.responses.add(DiscordPollingResponse.Page(listOf(message("1"))))
		fake.responses.add(DiscordPollingResponse.Page(listOf(message("2"), message("3", "456"))))
		fake.responses.add(DiscordPollingResponse.Page(listOf(message("4"), message("3"))))
		fake.responses.add(DiscordPollingResponse.Page(listOf(message("00"))))
		fake.responses.add(DiscordPollingResponse.Page(listOf(message("2"))))
		val poller = DiscordPolling(fake, "123", true)
		poller.poll(0)
		repeat(3) {
			assertEquals(DiscordPollingResult.InvalidPage, poller.poll(0))
			assertEquals("1", poller.cursor)
		}
		assertEquals(DiscordPollingResult.Delivered(listOf(message("2"))), poller.poll(0))
	}

	@Test
	fun `authorization failures stop permanently`() {
		for (status in listOf(401, 403)) {
			val fake = FakeTransport()
			fake.responses.add(DiscordPollingResponse.Unauthorized(status))
			val poller = DiscordPolling(fake, "123", true)
			assertEquals(DiscordPollingResult.Stopped, poller.poll(0))
			assertEquals(DiscordPollingResult.Stopped, poller.poll(100))
			assertEquals(1, fake.calls.size)
		}
	}

	@Test
	fun `global and route rate limits defer calls until deadline`() {
		for (global in listOf(false, true)) {
			val fake = FakeTransport()
			fake.responses.add(DiscordPollingResponse.RateLimited(50, global))
			fake.responses.add(DiscordPollingResponse.Page(listOf(message("1"))))
			val poller = DiscordPolling(fake, "123", true)
			assertEquals(DiscordPollingResult.Waiting(50), poller.poll(100))
			assertEquals(DiscordPollingResult.Waiting(1), poller.poll(149))
			assertEquals(1, fake.calls.size)
			assertEquals(DiscordPollingResult.Delivered(listOf(message("1"))), poller.poll(150))
			assertEquals(2, fake.calls.size)
		}
	}
}

private typealias StringMessage = DiscordPollingMessage<String>
