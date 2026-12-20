package org.briarproject.briar.android.connector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class ConnectorRoomUpdateCoalescerTest {

	@Test
	fun singleUpdateTriggersRefreshImmediately() {
		var refreshCount = 0
		val coalescer = ConnectorRoomUpdateCoalescer { refreshCount++ }

		coalescer.onUpdate()
		assertEquals(1, refreshCount)

		coalescer.onRefreshCompleted()
		assertEquals(1, refreshCount)
	}

	@Test
	fun multipleUpdatesWhileRefreshingAreCoalescedIntoOneFollowUp() {
		var refreshCount = 0
		val coalescer = ConnectorRoomUpdateCoalescer { refreshCount++ }

		coalescer.onUpdate()
		assertEquals(1, refreshCount)

		// Fire 5 updates while first refresh is in-flight
		repeat(5) { coalescer.onUpdate() }
		assertEquals(1, refreshCount)

		// First refresh completes -> follow-up refresh fires once
		coalescer.onRefreshCompleted()
		assertEquals(2, refreshCount)

		// Second refresh completes -> back to idle
		coalescer.onRefreshCompleted()
		assertEquals(2, refreshCount)

		// Subsequent update triggers a fresh refresh
		coalescer.onUpdate()
		assertEquals(3, refreshCount)
		coalescer.onRefreshCompleted()
		assertEquals(3, refreshCount)
	}

	@Test
	fun cancelStopsUpdatesAndPendingRefreshes() {
		var refreshCount = 0
		val coalescer = ConnectorRoomUpdateCoalescer { refreshCount++ }

		coalescer.onUpdate()
		assertEquals(1, refreshCount)

		coalescer.onUpdate() // pending = true
		coalescer.cancel()

		coalescer.onRefreshCompleted()
		assertEquals(1, refreshCount) // pending was cleared by cancel

		coalescer.onUpdate()
		assertEquals(1, refreshCount) // inactive after cancel
	}

	@Test
	fun failedInitialLaunchPropagatesAndAllowsNextUpdate() {
		var attempts = 0
		val failure = RuntimeException("launch failed")
		val coalescer = ConnectorRoomUpdateCoalescer {
			if (++attempts == 1) throw failure
		}

		try {
			coalescer.onUpdate()
			fail("Expected launch failure")
		} catch (t: RuntimeException) {
			assertSame(failure, t)
		}
		coalescer.onUpdate()
		assertEquals(2, attempts)
	}

	@Test
	fun failedFollowUpLaunchPropagatesAndAllowsNextUpdate() {
		var attempts = 0
		val failure = RuntimeException("follow-up launch failed")
		val coalescer = ConnectorRoomUpdateCoalescer {
			if (++attempts == 2) throw failure
		}

		coalescer.onUpdate()
		coalescer.onUpdate()
		try {
			coalescer.onRefreshCompleted()
			fail("Expected launch failure")
		} catch (t: RuntimeException) {
			assertSame(failure, t)
		}
		coalescer.onUpdate()
		assertEquals(3, attempts)
	}

	@Test
	fun cancelAfterLaunchFailurePreventsFurtherRefreshes() {
		var attempts = 0
		val failure = RuntimeException("launch failed")
		val coalescer = ConnectorRoomUpdateCoalescer {
			attempts++
			throw failure
		}

		try {
			coalescer.onUpdate()
			fail("Expected launch failure")
		} catch (t: RuntimeException) {
			assertSame(failure, t)
		}
		coalescer.cancel()
		coalescer.onUpdate()
		coalescer.onRefreshCompleted()
		assertEquals(1, attempts)
	}
}
