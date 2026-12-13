package org.briarproject.briar.android.contact

import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorRoomObserver
import org.briarproject.briar.api.connector.ConnectorRoomObserver.RoomSubscription
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.withSettings
import org.mockito.Mockito.`when`
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ConnectorInboxRoomObserversTest {
	private class Subscription(val callback: () -> Unit) : RoomSubscription {
		var cancelled = false
		override fun cancel() {
			cancelled = true
		}
		override fun close() = cancel()
	}

	private val source = ConnectorSources.MATRIX
	private fun room(id: String) = ConnectorThread(
		source,
		id,
		"",
		0,
		"",
		false,
		ConnectorMessageType.TEXT,
	)

	private fun connector(observe: (String, () -> Unit) -> RoomSubscription): ReadOnlyConnector = mock(
		ReadOnlyConnector::class.java,
		withSettings()
			.extraInterfaces(ConnectorRoomObserver::class.java).defaultAnswer {
				if (it.method.name == "observeRoom") {
					observe(it.getArgument(0), it.getArgument(1))
				} else {
					RETURNS_DEFAULTS.answer(it)
				}
			},
	).also { `when`(it.source).thenReturn(source) }

	@Test
	fun `new fence wins over an in-flight old subscription`() {
		val entered = CountDownLatch(1)
		val release = CountDownLatch(1)
		val newEntered = CountDownLatch(1)
		val newRelease = CountDownLatch(1)
		lateinit var old: Subscription
		lateinit var current: Subscription
		val oldConnector = connector { _, callback ->
			old = Subscription(callback)
			entered.countDown()
			check(release.await(10, TimeUnit.SECONDS))
			old
		}
		val newConnector = connector { _, callback ->
			current = Subscription(callback)
			newEntered.countDown()
			check(newRelease.await(10, TimeUnit.SECONDS))
			current
		}
		var updates = 0
		val observers = ConnectorInboxRoomObservers { updates++ }
		val worker = thread { observers.update(oldConnector, Any(), listOf(room("a"))) }
		var newer: Thread? = null
		try {
			assertTrue(entered.await(10, TimeUnit.SECONDS))
			newer = thread { observers.update(newConnector, Any(), listOf(room("a"))) }
			assertTrue(newEntered.await(10, TimeUnit.SECONDS))
			release.countDown()
			worker.join(10000)
			assertFalse(worker.isAlive)
		} finally {
			release.countDown()
			newRelease.countDown()
			worker.join(10000)
			newer?.join(10000)
		}
		assertFalse(newer!!.isAlive)
		assertTrue(old.cancelled)
		assertFalse(current.cancelled)
		old.callback()
		current.callback()
		assertEquals(1, updates)
	}

	@Test
	fun `clear and close reject in-flight subscriptions and callbacks`() {
		for (close in listOf(false, true)) {
			val entered = CountDownLatch(1)
			val release = CountDownLatch(1)
			lateinit var late: Subscription
			val connector = connector { _, callback ->
				late = Subscription(callback)
				entered.countDown()
				check(release.await(10, TimeUnit.SECONDS))
				late
			}
			var updates = 0
			val observers = ConnectorInboxRoomObservers { updates++ }
			val worker = thread { observers.update(connector, null, listOf(room("a"))) }
			try {
				assertTrue(entered.await(10, TimeUnit.SECONDS))
				if (close) observers.close() else observers.clear(source)
			} finally {
				release.countDown()
				worker.join(10000)
			}
			assertFalse(worker.isAlive)
			assertTrue(late.cancelled)
			late.callback()
			assertEquals(0, updates)
		}
	}

	@Test
	fun `same fence retains wanted subscriptions and cancels removed rooms`() {
		val subscriptions = mutableMapOf<String, Subscription>()
		var calls = 0
		val connector = connector { id, callback ->
			calls++
			Subscription(callback).also { subscriptions[id] = it }
		}
		var updates = 0
		val observers = ConnectorInboxRoomObservers { updates++ }
		val fence = Any()
		observers.update(connector, fence, listOf(room("a"), room("b")))
		observers.update(connector, fence, listOf(room("a")))
		assertEquals(2, calls)
		assertFalse(subscriptions.getValue("a").cancelled)
		assertTrue(subscriptions.getValue("b").cancelled)
		subscriptions.getValue("a").callback()
		subscriptions.getValue("b").callback()
		assertEquals(1, updates)
	}
}
