package org.briarproject.briar.discord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordRevocationTest {
	private class FakeStore(var reference: String? = "synthetic-reference") : DiscordReferenceStore {
		var calls = 0
		var succeeds = true
		var throws = false

		override fun wipe(): Boolean {
			calls++
			if (throws) throw IllegalStateException(reference)
			if (succeeds) reference = null
			return succeeds
		}
	}

	@Test
	fun `authorization failures wipe once and stop subsequent attempts`() {
		for (status in listOf(401, 403)) {
			val store = FakeStore()
			val coordinator = DiscordRevocation(store)
			assertTrue(coordinator.mayAttempt)
			assertEquals(DiscordRevocationState.ACTIVE, coordinator.onResponse(200))
			assertEquals(0, store.calls)
			assertEquals(DiscordRevocationState.RECONSENT_REQUIRED, coordinator.onResponse(status))
			assertEquals(null, store.reference)
			assertFalse(coordinator.mayAttempt)
			assertEquals(DiscordRevocationState.RECONSENT_REQUIRED, coordinator.onResponse(403))
			assertEquals(1, store.calls)
		}
	}

	@Test
	fun `failed wipe remains terminal and results contain no reference or exception`() {
		for (throws in listOf(false, true)) {
			val store = FakeStore().apply {
				succeeds = false
				this.throws = throws
			}
			val coordinator = DiscordRevocation(store)
			val result = coordinator.onResponse(401)
			assertEquals(DiscordRevocationState.RECONSENT_REQUIRED_WIPE_FAILED, result)
			assertFalse(result.toString().contains(store.reference!!))
			assertFalse(coordinator.mayAttempt)
			assertEquals(result, coordinator.onResponse(403))
			assertEquals(1, store.calls)
		}
	}
}
