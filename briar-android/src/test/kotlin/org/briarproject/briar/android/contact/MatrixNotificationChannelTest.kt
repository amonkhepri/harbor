package org.briarproject.briar.android.contact

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import org.briarproject.briar.android.AndroidComponent
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.Success
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorRoomNotifications
import org.briarproject.briar.api.connector.ConnectorRoomNotifications.PreparedNotifications
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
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
class MatrixNotificationChannelTest {
	private val app: Application = RuntimeEnvironment.getApplication()
	private val manager = app.getSystemService(NotificationManager::class.java)

	@After fun cleanup() = MatrixPostedNotifications.cancelAll()

	private fun posted(): List<Notification> = Shadows.shadowOf(manager).allNotifications

	/** Posts a message alert and an invitation through the notifier, then a reply failure. */
	private fun postAllKinds() {
		val connector = Mockito.mock(
			ReadOnlyConnector::class.java,
			Mockito.withSettings().extraInterfaces(ConnectorRoomNotifications::class.java),
		)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		val preferences = Mockito.mock(PreparedNotifications::class.java)
		Mockito.`when`(preferences.isCurrent()).thenReturn(true)
		Mockito.`when`(preferences.readMuted()).thenReturn(false)
		Mockito.`when`((connector as ConnectorRoomNotifications).prepareRoomNotifications("room"))
			.thenReturn(preferences)
		val message = ConnectorMessage(
			ConnectorSources.MATRIX,
			"room",
			"new",
			1,
			false,
			"",
			1,
			ConnectorMessageType.TEXT,
		)
		Mockito.`when`(connector.getRecentMessageReadResult("room", 50))
			.thenReturn(Success(emptyList()), Success(listOf(message)))
		val room = Mockito.mock(ConnectorThread::class.java)
		Mockito.`when`(room.threadId).thenReturn("room")
		val invite = Mockito.mock(ConnectorThread::class.java)
		Mockito.`when`(invite.threadId).thenReturn("invite")
		Mockito.`when`(invite.isInvited).thenReturn(true)

		val notifier = MatrixActiveNotifications(app) { it() }
		try {
			notifier.onActivityResumed(Robolectric.buildActivity(Activity::class.java).setup().get())
			val session = Any()
			notifier.update(connector, session, listOf(room)) { true }
			notifier.update(connector, session, listOf(room, invite)) { true }
		} finally {
			notifier.close()
		}
		val reply = MatrixNotificationReply(
			Mockito.mock(AndroidComponent::class.java),
			"room",
			Mockito.mock(ConnectorTextSender::class.java),
		) { true }
		MatrixPostedNotifications.post(app, "failed", reply.failedAlert(app))
	}

	@Test
	@Config(sdk = [26, 28])
	fun everyAlertKindUsesTheMatrixChannel() {
		postAllKinds()

		assertEquals(List(3) { MATRIX_CHANNEL_ID }, posted().map { it.channelId })
		val channel = manager.notificationChannels.single()
		assertEquals(MATRIX_CHANNEL_ID, channel.id)
		assertEquals("Matrix messages", channel.name.toString())
		assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
		assertEquals(Notification.VISIBILITY_SECRET, channel.lockscreenVisibility)
	}

	@Test fun repeatPostingKeepsOneChannelAndLeavesBriarChannelsAlone() {
		val contacts =
			NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_LOW)
		manager.createNotificationChannel(contacts)

		postAllKinds()
		postAllKinds()

		assertEquals(
			setOf("contacts", MATRIX_CHANNEL_ID),
			manager.notificationChannels.map { it.id }.toSet(),
		)
		assertEquals(2, manager.notificationChannels.size)
		assertEquals(contacts, manager.getNotificationChannel("contacts"))
		assertEquals(NotificationManager.IMPORTANCE_LOW, contacts.importance)
	}

	@Test
	@Config(sdk = [25])
	fun alertsStillPostWithoutChannelSupport() {
		postAllKinds()

		assertEquals(3, posted().size)
	}
}
