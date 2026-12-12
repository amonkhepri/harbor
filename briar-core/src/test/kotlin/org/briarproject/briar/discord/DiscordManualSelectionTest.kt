package org.briarproject.briar.discord

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordManualSelectionTest {
	private val contract = DiscordManualSelection(true, "123", "user-a")
	private val target = DiscordSelectionTarget("message-a", "123", true, false)

	@Test
	fun `accepts an explicitly acknowledged selection in the approved scope`() {
		assertTrue(contract.allows("user-a", true, target))
	}

	@Test
	fun `rejects disabled or invalid channel and wrong channel`() {
		assertFalse(
			DiscordManualSelection(approvedChannelId = "123", boundUserId = "user-a")
				.allows("user-a", true, target),
		)
		assertFalse(DiscordManualSelection(true, "", "user-a").allows("user-a", true, target))
		assertFalse(contract.allows("user-a", true, target.copy(channelId = "456")))
		assertFalse(contract.allows("user-a", true, target.copy(channelId = null)))
	}

	@Test
	fun `rejects missing or mismatched user and missing disclosure`() {
		assertFalse(contract.allows("user-b", true, target))
		assertFalse(contract.allows(null, true, target))
		assertFalse(DiscordManualSelection(true, "123", " ").allows(" ", true, target))
		assertFalse(contract.allows("user-a", false, target))
	}

	@Test
	fun `rejects missing deleted or previously delivered targets`() {
		assertFalse(contract.allows("user-a", true, null))
		assertFalse(contract.allows("user-a", true, target.copy(id = "")))
		assertFalse(contract.allows("user-a", true, target.copy(available = false)))
		assertFalse(contract.allows("user-a", true, target.copy(alreadyDelivered = true)))
	}
}
