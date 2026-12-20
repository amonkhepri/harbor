package org.briarproject.briar.discord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DiscordConnectorGateTest {
	@Test
	fun `default gate never constructs or operates`() {
		var factories = 0
		var operations = 0
		val gate = DiscordConnectorGate(factory = {
			factories++
			Any()
		})
		repeat(3) {
			assertNull(gate.acquire())
			assertNull(gate.withActive { operations++ })
		}
		gate.close()
		assertEquals(0, factories)
		assertEquals(0, operations)
	}

	@Test
	fun `enabled gate constructs lazily and reuses instance`() {
		var factories = 0
		val gate = DiscordConnectorGate(enabled = true, factory = {
			factories++
			Any()
		})
		assertEquals(0, factories)
		val first = gate.acquire()
		assertSame(first, gate.acquire())
		assertSame(first, gate.withActive { it })
		assertEquals(1, factories)
	}

	@Test
	fun `closing before use prevents construction and cleanup`() {
		var factories = 0
		var cleanups = 0
		val gate = DiscordConnectorGate(true, {
			factories++
			Any()
		}, { cleanups++ })
		gate.close()
		gate.close()
		assertNull(gate.acquire())
		assertNull(gate.withActive<Unit> { error("closed gate operated") })
		assertEquals(0, factories)
		assertEquals(0, cleanups)
	}

	@Test
	fun `closing after use cleans up once and prevents further access`() {
		var factories = 0
		var cleanups = 0
		val gate = DiscordConnectorGate(true, {
			factories++
			Any()
		}, { cleanups++ })
		gate.acquire()
		gate.close()
		gate.close()
		assertNull(gate.acquire())
		assertNull(gate.withActive<Unit> { error("closed gate operated") })
		assertEquals(1, factories)
		assertEquals(1, cleanups)
	}
}
