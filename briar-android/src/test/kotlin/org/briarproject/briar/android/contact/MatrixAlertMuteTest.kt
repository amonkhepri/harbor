package org.briarproject.briar.android.contact

import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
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
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixAlertMuteTest {
	private val app: Application = RuntimeEnvironment.getApplication()
	private val manager = app.getSystemService(NotificationManager::class.java)
	private val connector = Mockito.mock(
		ReadOnlyConnector::class.java,
		Mockito.withSettings().extraInterfaces(
			ConnectorRoomNotifications::class.java,
			ConnectorReadMarker::class.java,
		),
	)
	private val prefs = Mockito.mock(PreparedNotifications::class.java)
	private val writes = ArrayDeque<Runnable>()
	private val notifier = MatrixActiveNotifications(app, Executor { writes.add(it) }) { it() }
	private val session = Any()
	private var order = 0L

	@Before fun postAlert() {
		manager.createNotificationChannel(
			NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_DEFAULT),
		)
		notifier.onActivityResumed(Robolectric.buildActivity(Activity::class.java).get())
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`((connector as ConnectorRoomNotifications).prepareRoomNotifications("room"))
			.thenReturn(prefs)
		Mockito.`when`(prefs.isCurrent()).thenReturn(true)
		Mockito.`when`(prefs.readMuted()).thenReturn(false)
		Mockito.`when`(prefs.setMuted(true)).thenReturn(true)
		receive()
		receive()
	}

	@After fun cancelAlerts() = MatrixPostedNotifications.cancelAll()

	/** The first call is the baseline; each later one alerts. */
	private fun receive() {
		val room = ConnectorThread(
			ConnectorSources.MATRIX,
			"room",
			"Room",
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
		)
		order++
		val message = ConnectorMessage(
			ConnectorSources.MATRIX,
			"room",
			"message-$order",
			order.toInt(),
			false,
			"",
			order,
			ConnectorMessageType.TEXT,
		)
		Mockito.`when`(connector.getRecentMessageReadResult("room", 50))
			.thenReturn(Success(listOf(message)))
		notifier.update(connector, session, listOf(room)) { true }
	}

	private fun muteIntent(): Intent {
		val action = manager.activeNotifications.single().notification.actions
			.single { it.title.toString() == "Mute" }
		return Shadows.shadowOf(action.actionIntent).savedIntent
	}

	private fun tap(intent: Intent = muteIntent()) =
		MatrixNotificationActionReceiver().onReceive(app, intent)

	private fun runWrites() {
		while (writes.isNotEmpty()) writes.removeFirst().run()
	}

	private fun alerts() = manager.activeNotifications.size

	@Test fun dismissesOnlyAfterTheWriteSucceeds() {
		tap()
		assertEquals(1, alerts())
		runWrites()
		Mockito.verify(prefs).setMuted(true)
		assertEquals(0, alerts())
	}

	@Test fun markReadStaysBesideMute() {
		val titles = manager.activeNotifications.single().notification.actions
			.map { it.title.toString() }
		assertEquals(listOf("Mark read", "Mute"), titles)
	}

	@Test fun failureKeepsAlertAndAllowsRetry() {
		Mockito.`when`(prefs.setMuted(true))
			.thenReturn(null)
			.thenReturn(false)
			.thenThrow(IllegalStateException())
			.thenReturn(true)
		repeat(3) {
			tap()
			runWrites()
			assertEquals(1, alerts())
		}
		tap()
		runWrites()
		assertEquals(0, alerts())
	}

	@Test fun duplicateTapsWriteOnce() {
		val intent = muteIntent()
		tap(intent)
		tap(intent)
		runWrites()
		tap(intent)
		runWrites()
		Mockito.verify(prefs).setMuted(true)
	}

	@Test fun staleSessionDoesNotWrite() {
		Mockito.`when`(prefs.isCurrent()).thenReturn(false)
		tap()
		runWrites()
		Mockito.verify(prefs, Mockito.never()).setMuted(true)
		assertEquals(1, alerts())
	}

	@Test fun sessionEndingDuringWriteKeepsAlert() {
		Mockito.`when`(prefs.isCurrent()).thenReturn(true, false)
		tap()
		runWrites()
		Mockito.verify(prefs).setMuted(true)
		assertEquals(1, alerts())
	}

	@Test fun successAlsoDismissesReplacementAlert() {
		tap()
		receive()
		runWrites()
		assertEquals(0, alerts())
	}

	@Test fun unknownProcessDoesNothing() {
		val intent = muteIntent()
		val notification = manager.activeNotifications.single().notification
		// A restarted process keeps the posted alert but none of the in-memory state.
		MatrixPostedNotifications.cancelAll()
		manager.notify("matrix:room", 0, notification)
		tap(intent)
		runWrites()
		Mockito.verify(prefs, Mockito.never()).setMuted(true)
		assertEquals(1, alerts())
	}
}
