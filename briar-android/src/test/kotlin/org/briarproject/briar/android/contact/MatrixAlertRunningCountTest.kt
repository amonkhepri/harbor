package org.briarproject.briar.android.contact

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixAlertRunningCountTest {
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

	private val session = Any()
	private val rooms = listOf("a", "b").map {
		ConnectorThread(ConnectorSources.MATRIX, it, it, 0, "", false, ConnectorMessageType.TEXT)
	}

	@Before fun baseline() {
		manager.createNotificationChannel(
			NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_DEFAULT),
		)
		notifier.onActivityResumed(Robolectric.buildActivity(android.app.Activity::class.java).get())
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(prefs.isCurrent()).thenReturn(true)
		Mockito.`when`(prefs.readMuted()).thenReturn(false)
		val settings = connector as ConnectorRoomNotifications
		rooms.forEach { Mockito.`when`(settings.prepareRoomNotifications(it.threadId)).thenReturn(prefs) }
		refresh(0)
	}

	@After fun tearDown() {
		notifier.close()
		MatrixPostedNotifications.cancelAll()
	}

	private fun refresh(a: Int, b: Int = 0) {
		rooms.forEach { room ->
			val id = room.threadId
			val events = (1..(if (id == "a") a else b)).map {
				ConnectorMessage(
					ConnectorSources.MATRIX,
					id,
					"event-$it",
					1,
					false,
					"",
					1,
					ConnectorMessageType.TEXT,
				)
			}
			Mockito.`when`(connector.getRecentMessageReadResult(id, 50)).thenReturn(Success(events))
		}
		notifier.update(connector, session, rooms) { true }
	}

	private fun alert(room: String) =
		manager.activeNotifications.single { it.tag == "matrix:$room" }.notification

	private fun text(room: String) = alert(room).extras.getCharSequence("android.text").toString()

	@Test fun accumulatesDistinctEventsPerRoomAndIgnoresLateDismissal() {
		refresh(5, 1)
		val old = Shadows.shadowOf(alert("a").deleteIntent).savedIntent
		refresh(5, 1)
		refresh(6, 3)
		MatrixNotificationActionReceiver().onReceive(app, old)
		assertEquals("6 new Matrix messages.", text("a"))
		assertEquals("3 new Matrix messages.", text("b"))
		refresh(7, 3)
		assertEquals("7 new Matrix messages.", text("a"))
	}

	@Test fun swipeResetsOnlyDismissedRoom() {
		refresh(5, 2)
		val intent = Shadows.shadowOf(alert("a").deleteIntent).savedIntent
		manager.cancel("matrix:a", 0)
		MatrixNotificationActionReceiver().onReceive(app, intent)
		refresh(6, 3)
		assertEquals("New Matrix message.", text("a"))
		assertEquals("3 new Matrix messages.", text("b"))
	}

	@Test fun openingRoomResetsCount() {
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		refresh(5)
		val intent = createMatrixRoomNotificationIntent(app, "a", "A")
		val activity = Robolectric.buildActivity(
			org.briarproject.briar.android.connector.ConnectorConversationActivity::class.java,
			intent,
		).get()
		MatrixPostedNotifications.onActivityResumed(activity)
		refresh(6)
		assertEquals("New Matrix message.", text("a"))
	}

	@Test fun successfulMarkReadAndLogoutResetCounts() {
		refresh(5, 2)
		Mockito.`when`(marker.markThreadRead("a")).thenReturn(true)
		MatrixPostedNotifications.markRead("a") {}
		refresh(6, 2)
		assertEquals("New Matrix message.", text("a"))
		MatrixPostedNotifications.cancelAll()
		refresh(7, 3)
		assertEquals("New Matrix message.", text("a"))
		assertEquals("New Matrix message.", text("b"))
	}
}
