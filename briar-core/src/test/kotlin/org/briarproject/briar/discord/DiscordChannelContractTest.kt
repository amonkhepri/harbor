package org.briarproject.briar.discord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordChannelContractTest {
	private val matching = DiscordChannelMessage("123456789", "synthetic match")
	private val other = DiscordChannelMessage("987654321", "synthetic mismatch")
	private val missing = DiscordChannelMessage(null, "synthetic missing channel")
	private val messages = listOf(matching, other, missing)

	@Test
	fun `enabled valid scope keeps only matching messages`() {
		val contract = DiscordChannelContract(enabled = true, approvedChannelId = "123456789")
		assertEquals(listOf(matching), contract.filter(messages))
	}

	@Test
	fun `contract is off by default even with a valid channel`() {
		assertTrue(DiscordChannelContract().filter(messages).isEmpty())
		assertTrue(
			DiscordChannelContract(approvedChannelId = "123456789").filter(messages).isEmpty(),
		)
		assertTrue(DiscordChannelContract(false, "123456789").filter(messages).isEmpty())
	}

	@Test
	fun `missing and invalid scope always rejects messages`() {
		val invalidIds = listOf(
			null, "", " ", "0", "0123", "-1", "+1", "1 2", "1,2", "１２３",
			"18446744073709551616", "123456789012345678901",
		)
		for (id in invalidIds) {
			val contract = DiscordChannelContract(enabled = true, approvedChannelId = id)
			assertTrue("Accepted invalid scope: $id", contract.filter(messages).isEmpty())
		}
	}

	@Test
	fun `unsigned snowflake boundaries are accepted`() {
		for (id in listOf("1", "18446744073709551615")) {
			val message = DiscordChannelMessage(id, "synthetic")
			assertEquals(listOf(message), DiscordChannelContract(true, id).filter(listOf(message)))
		}
	}
}
