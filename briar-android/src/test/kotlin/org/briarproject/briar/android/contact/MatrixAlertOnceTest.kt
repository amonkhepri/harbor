package org.briarproject.briar.android.contact

import android.app.Notification
import android.app.NotificationManager
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.Success
import org.briarproject.briar.api.connector.ConnectorMessageType.TEXT
import org.briarproject.briar.api.connector.ConnectorRoomNotifications
import org.briarproject.briar.api.connector.ConnectorSources.MATRIX
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert
import org.mockito.Mockito

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [23], application = android.app.Application::class)
class MatrixAlertOnceTest {
	private interface RoomConnector :
		ReadOnlyConnector,
		ConnectorRoomNotifications

	@org.junit.Test fun onlyRoomUpdatesSuppressRepeatAlerts() {
		val app = org.robolectric.RuntimeEnvironment.getApplication()
		val manager = app.getSystemService(NotificationManager::class.java)
		val notifier = MatrixActiveNotifications(app) { it() }
		notifier.onActivityResumed(android.app.Activity())
		val connector = Mockito.mock(RoomConnector::class.java)
		val prefs = Mockito.mock(ConnectorRoomNotifications.PreparedNotifications::class.java)
		Mockito.`when`(connector.source).thenReturn(MATRIX)
		Mockito.`when`(connector.prepareRoomNotifications("r")).thenReturn(prefs)
		Mockito.`when`(prefs.isCurrent()).thenReturn(true)
		Mockito.`when`(prefs.readMuted()).thenReturn(false)
		val room = ConnectorThread(MATRIX, "r", "Room", 0, "", false, TEXT)
		fun refresh(vararg ids: String) {
			val messages = ids.map { ConnectorMessage(MATRIX, "r", it, 1, false, "", 1, TEXT) }
			Mockito.`when`(connector.getRecentMessageReadResult("r", 50)).thenReturn(Success(messages))
			notifier.update(connector, this, listOf(room)) { true }
		}
		val once = Notification.FLAG_ONLY_ALERT_ONCE
		fun alert() = manager.activeNotifications.single().notification.also {
			Assert.assertEquals(once, it.flags and once)
		}
		refresh()
		refresh("a")
		val first = alert().extras.getCharSequence(Notification.EXTRA_TEXT)
		refresh("b", "c")
		Assert.assertNotEquals(first, alert().extras.getCharSequence(Notification.EXTRA_TEXT))
		MatrixPostedNotifications.cancel("r")
		Assert.assertTrue(manager.activeNotifications.isEmpty())
		refresh("d")
		alert()
		MatrixPostedNotifications.cancelAll()
		val invite = room.copy(threadId = "i", isInvited = true)
		notifier.update(connector, this, listOf(invite)) { true }
		Assert.assertEquals(0, manager.activeNotifications.single().notification.flags and once)
		MatrixPostedNotifications.cancelAll()
		notifier.close()
	}
}
