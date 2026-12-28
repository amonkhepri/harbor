package org.briarproject.briar.android.contact

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import org.briarproject.bramble.test.ImmediateExecutor
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.Success
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorReadMarker
import org.briarproject.briar.api.connector.ConnectorRoomNotifications
import org.briarproject.briar.api.connector.ConnectorRoomNotifications.PreparedNotifications
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixNotificationActionReceiverTest {
	private val app: Application = RuntimeEnvironment.getApplication()
	private val manager = app.getSystemService(NotificationManager::class.java)
	private val connector = Mockito.mock(
		ReadOnlyConnector::class.java,
		Mockito.withSettings().extraInterfaces(
			ConnectorRoomNotifications::class.java,
			ConnectorReadMarker::class.java,
		),
	)
	private val marker = connector as ConnectorReadMarker
	private val prefs = Mockito.mock(PreparedNotifications::class.java)
	private val notifier = MatrixActiveNotifications(app, ImmediateExecutor()) { it() }

	@Before fun postAlert() {
		manager.createNotificationChannel(
			NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_DEFAULT),
		)
		notifier.onActivityResumed(Robolectric.buildActivity(android.app.Activity::class.java).get())
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`((connector as ConnectorRoomNotifications).prepareRoomNotifications("room"))
			.thenReturn(prefs)
		Mockito.`when`(prefs.isCurrent()).thenReturn(true)
		Mockito.`when`(prefs.readMuted()).thenReturn(false)
		val room = ConnectorThread(
			ConnectorSources.MATRIX,
			"room",
			"Room",
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
		)
		val session = Any()
		listOf("baseline", "incoming").forEach { id ->
			val message = ConnectorMessage(
				ConnectorSources.MATRIX,
				"room",
				id,
				1,
				false,
				"",
				1,
				ConnectorMessageType.TEXT,
			)
			Mockito.`when`(connector.getRecentMessageReadResult("room", 50))
				.thenReturn(Success(listOf(message)))
			notifier.update(connector, session, listOf(room)) { true }
		}
		// Tapping must work after the inbox-scoped notifier is gone.
		notifier.close()
	}

	@After fun cancelAlerts() = MatrixPostedNotifications.cancelAll()

	private fun action() = manager.activeNotifications.single().notification.actions
		.single { it.title.toString() == "Mark read" }

	private fun tap() {
		val intent = Shadows.shadowOf(action().actionIntent).savedIntent
		MatrixNotificationActionReceiver().onReceive(app, intent)
	}

	@Test fun successMarksReadAndDismisses() {
		Mockito.`when`(marker.markThreadRead("room")).thenReturn(true)
		assertEquals("Mark read", action().title.toString())
		tap()
		Mockito.verify(marker).markThreadRead("room")
		assertEquals(0, manager.activeNotifications.size)
	}

	@Test fun failureAndExceptionKeepAlert() {
		tap()
		Mockito.`when`(marker.markThreadRead("room")).thenThrow(IllegalStateException())
		tap()
		Mockito.verify(marker, Mockito.times(2)).markThreadRead("room")
		assertEquals(1, manager.activeNotifications.size)
	}

	@Test fun staleSessionDoesNotMarkRead() {
		Mockito.`when`(prefs.isCurrent()).thenReturn(false)
		tap()
		Mockito.verify(marker, Mockito.never()).markThreadRead("room")
		assertEquals(1, manager.activeNotifications.size)
	}

	@Test fun replacementWithoutActionDropsEarlierAction() {
		val intent = Shadows.shadowOf(action().actionIntent).savedIntent
		val notification = manager.activeNotifications.single().notification
		MatrixPostedNotifications.post(app, "room", notification)
		MatrixNotificationActionReceiver().onReceive(app, intent)
		Mockito.verify(marker, Mockito.never()).markThreadRead("room")
	}

	@Test fun deadProcessDoesNothing() {
		val intent = Shadows.shadowOf(action().actionIntent).savedIntent
		val notification = manager.activeNotifications.single().notification
		// A restarted process keeps the posted alert but none of the in-memory state.
		MatrixPostedNotifications.cancelAll()
		manager.notify("matrix:room", 0, notification)
		MatrixNotificationActionReceiver().onReceive(app, intent)
		Mockito.verify(marker, Mockito.never()).markThreadRead("room")
		assertEquals(1, manager.activeNotifications.size)
	}

	@Test fun broadcastFinishesOnceEvenIfMarkingStalls() {
		var stalled = 0
		var completed = 0
		val late = MatrixNotificationActionReceiver.finishOnceWithin { stalled++ }
		MatrixNotificationActionReceiver.finishOnceWithin { completed++ }()
		assertEquals(0, stalled)
		assertEquals(1, completed)
		ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
		late()
		assertEquals(1, stalled)
		assertEquals(1, completed)
	}

	@Test fun pendingIntentIsImmutableAndReceiverNotExported() {
		val pending = Shadows.shadowOf(action().actionIntent)
		assertTrue(pending.isBroadcastIntent)
		assertTrue(pending.flags and android.app.PendingIntent.FLAG_IMMUTABLE != 0)
		val component = ComponentName(app, MatrixNotificationActionReceiver::class.java)
		assertEquals(component, pending.savedIntent.component)
		assertFalse(app.packageManager.getReceiverInfo(component, 0).exported)
	}
}
