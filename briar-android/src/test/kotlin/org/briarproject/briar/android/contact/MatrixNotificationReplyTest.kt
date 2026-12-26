package org.briarproject.briar.android.contact

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import androidx.core.app.RemoteInput
import androidx.core.widget.doAfterTextChanged
import java.util.concurrent.Executor
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState.RUNNING
import org.briarproject.briar.android.AndroidComponent
import org.briarproject.briar.android.connector.ConnectorConversationActivity
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.briarproject.briar.api.connector.ConnectorSources.MATRIX_ID
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.NONE
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.SESSION_EXPIRED
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.matrix.MatrixMessageSendClient
import org.briarproject.briar.matrix.MatrixRoomConnector
import org.briarproject.briar.matrix.MatrixRoomSnapshotClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixNotificationReplyTest {
	private val app: Application = RuntimeEnvironment.getApplication()
	private val manager = app.getSystemService(NotificationManager::class.java)
	private val component = Mockito.mock(AndroidComponent::class.java, Mockito.RETURNS_DEEP_STUBS)
	private val sender = Mockito.mock(ConnectorTextSender::class.java)
	private val work = mutableListOf<Runnable>()
	private var current = true
	private val text = "synthetic-private-reply"
	private lateinit var intent: Intent

	@Before fun setup() {
		manager.createNotificationChannel(
			NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_DEFAULT),
		)
		Mockito.`when`(component.lifecycleManager().lifecycleState).thenReturn(RUNNING)
		Mockito.`when`(component.accountManager().hasDatabaseKey()).thenReturn(true)
		Mockito.`when`(component.ioExecutor()).thenReturn(Executor { work.add(it) })
		intent = post("room")
	}

	private fun post(
		room: String,
		via: ConnectorTextSender = sender,
		live: () -> Boolean = { current },
	): Intent {
		val reply = MatrixNotificationReply(component, room, via, live)
		val action = reply.action(app)
		val open = createMatrixRoomPendingIntent(app, room, null)
		val notification = Notification.Builder(
			app,
			"contacts",
		).setSmallIcon(1).setContentIntent(open).build()
		MatrixPostedNotifications.post(app, room, notification, reply = reply)
		return Intent(Shadows.shadowOf(action.actionIntent!!).savedIntent)
	}

	private fun deliver(value: String = text, target: Intent = intent) {
		val input = RemoteInput.Builder(MatrixNotificationReply.INPUT).build()
		RemoteInput.addResultsToIntent(
			arrayOf(input),
			target,
			Bundle().apply { putCharSequence(input.resultKey, value) },
		)
		MatrixNotificationActionReceiver().onReceive(app, target)
	}

	private fun runWorker() {
		Thread(work.single()).apply { start() }.join()
		ShadowLooper.idleMainLooper()
	}

	@After fun cleanup() {
		MatrixPostedNotifications.cancelAll()
		ConnectorDraftStore.clearSource(MATRIX_ID)
		ConnectorDraftStore.mergeListeners.clear()
		assertFalse(
			ShadowLog.getLogs().any {
				text in it.msg.orEmpty() ||
					text in it.throwable?.stackTraceToString().orEmpty()
			},
		)
	}

	@Test fun sendsOnceAndClearsOnlyItsRoom() {
		post("other")
		Mockito.`when`(sender.sendText("room", text)).thenReturn(true)
		deliver(" $text ")
		deliver()
		Mockito.verifyNoInteractions(sender)
		runWorker()
		deliver()
		Mockito.verify(sender).sendText("room", text)
		assertEquals(1, work.size)
		assertEquals("matrix:other", manager.activeNotifications.single().tag)
		assertNull(ConnectorDraftStore.getDraft(MATRIX_ID, "room"))
	}

	@Test fun blankWrongRoomAndForgottenAlertDoNothing() {
		deliver("  \n")
		post("other")
		deliver(target = Intent(intent).putExtra(MatrixNotificationActionReceiver.THREAD_ID, "other"))
		MatrixPostedNotifications.cancelAll()
		deliver()
		assertTrue(work.isEmpty())
	}

	// Every unsent reply says so; its text is kept only while signed in and not logged out.
	@Test fun unsentRepliesFromARealConnector() {
		val auth = Mockito.mock(MatrixAuthSession::class.java)
		val rooms = Mockito.mock(MatrixRoomSnapshotClient::class.java, Mockito.RETURNS_DEEP_STUBS)
		val client = Mockito.mock(MatrixMessageSendClient::class.java)
		val connector = MatrixRoomConnector(rooms, auth, Mockito.mock(), client, Mockito.mock())
		Mockito.`when`(rooms.prepareRoomNotifications("room")!!.isCurrent()).thenReturn(true)
		fun session(state: MatrixAuthState, error: RecoverableErrorDetail = NONE) {
			Mockito.`when`(auth.getSnapshot()).thenReturn(MatrixAuthSession.Snapshot(state, error))
		}
		fun signedIn(value: Boolean) {
			Mockito.`when`(component.accountManager().hasDatabaseKey()).thenReturn(value)
		}
		Mockito.`when`(client.sendTextMessage("room", text)).thenReturn(false)
		for (row in listOf("signedOut", "loggedOut", "expired", "locked", "refused")) {
			ConnectorDraftStore.clearAll()
			signedIn(true)
			session(MatrixAuthState.READY)
			val preferences = connector.prepareRoomNotifications("room")!!
			val target = post("room", connector, preferences::isCurrent)
			Mockito.`when`(component.lockManager().isLocked).thenReturn(row == "locked")
			if (row == "signedOut") signedIn(false)
			if (row == "expired") session(MatrixAuthState.RECOVERABLE_ERROR, SESSION_EXPIRED)
			if (row == "loggedOut") {
				ConnectorDraftStore.clearSource(MATRIX_ID)
				session(MatrixAuthState.CREDENTIAL_ENTRY)
			}
			deliver(target = target)
			if (row == "refused") runWorker()
			val kept = text.takeUnless { row == "signedOut" || row == "loggedOut" }
			assertEquals(row, kept, ConnectorDraftStore.getDraft(MATRIX_ID, "room"))
			val alert = manager.activeNotifications.single().notification
			val shown = alert.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
			val failed = app.getString(org.briarproject.briar.R.string.matrix_alert_reply_failed)
			assertEquals(row, failed, shown)
			assertEquals(createMatrixRoomPendingIntent(app, "room", null), alert.contentIntent)
			assertNull(alert.actions)
		}
		Mockito.verify(client).sendTextMessage("room", text)
	}

	// Alert state before delivery or mid-send x send result: sent, or kept and reported.
	@Test fun everyDeliveredReplyIsSentOrKeptAndReported() {
		val failed = app.getString(org.briarproject.briar.R.string.matrix_alert_reply_failed)
		for (state in listOf("latest", "replaced", "removed", "expired")) {
			for ((midSend, sent) in listOf(false to false, false to true, true to false, true to true)) {
				MatrixPostedNotifications.cancelAll()
				ConnectorDraftStore.clearAll()
				work.clear()
				current = true
				Mockito.`when`(sender.sendText("room", text)).thenReturn(sent)
				val target = post("room")
				fun change() {
					if (state == "replaced") post("room")
					if (state == "removed") MatrixPostedNotifications.cancel("room")
					if (state == "expired") current = false
				}
				if (!midSend) change()
				deliver(target = target)
				if (midSend) change()
				if (work.isNotEmpty()) runWorker()
				deliver(target = target)
				val delivered = sent && state != "expired"
				val cell = "$state midSend=$midSend sent=$sent"
				assertTrue(cell, work.size <= 1)
				val kept = text.takeUnless { delivered }
				assertEquals(cell, kept, ConnectorDraftStore.getDraft(MATRIX_ID, "room"))
				val expected = mutableMapOf<String, String?>()
				if (state == "replaced") expected["matrix:room"] = null
				if (!delivered) expected["matrix-reply-failed:room"] = failed
				val shown = manager.activeNotifications.associate {
					it.tag to it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
				}
				assertEquals(cell, expected, shown)
			}
		}
	}

	@Test fun logoutDiscardsAReplyInFlight() {
		deliver()
		MatrixPostedNotifications.cancelAll()
		ConnectorDraftStore.clearSource(MATRIX_ID)
		runWorker()
		assertNull(ConnectorDraftStore.getDraft(MATRIX_ID, "room"))
		assertEquals(0, manager.activeNotifications.size)
	}

	@Test fun openingTheRoomDismissesItsFailureNotice() {
		current = false
		deliver()
		val room = composer("").first
		room.intent.putExtra(ConnectorConversationActivity.THREAD_ID, "room")
		MatrixPostedNotifications.onActivityResumed(room)
		assertEquals(0, manager.activeNotifications.size)
	}

	@Test fun lockBlocksQueuedAndNewSendsAndKeepsDrafts() {
		deliver()
		Mockito.`when`(component.lockManager().isLocked).thenReturn(true)
		runWorker()
		deliver(target = post("room"))
		Mockito.verifyNoInteractions(sender)
		assertEquals(1, work.size)
		assertEquals("$text\n$text", ConnectorDraftStore.getDraft(MATRIX_ID, "room"))
	}

	@Test fun lockDuringFailedSendKeepsBothTexts() {
		ConnectorDraftStore.setDraft(MATRIX_ID, "room", "existing")
		Mockito.`when`(sender.sendText("room", text)).thenAnswer {
			Mockito.`when`(component.lockManager().isLocked).thenReturn(true)
			false
		}
		deliver()
		runWorker()
		assertEquals("existing\n$text", ConnectorDraftStore.getDraft(MATRIX_ID, "room"))
	}

	private fun composer(shown: String): Pair<ConnectorConversationActivity, EditText> {
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		val source = Intent().putExtra(ConnectorConversationActivity.SOURCE_ID, MATRIX_ID)
		val type = ConnectorConversationActivity::class.java
		val activity = Robolectric.buildActivity(type, source).get()
		val view = EditText(app).apply { setText(shown) }
		fun set(name: String, value: Any) =
			type.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
		set("composeText", view)
		set("threadId", "room")
		set("sendButton", android.widget.Button(app))
		set("attachButton", android.widget.ImageButton(app))
		set("fileButton", android.widget.ImageButton(app))
		view.doAfterTextChanged { activity.saveDraft() }
		ConnectorDraftStore.setDraft(MATRIX_ID, "room", shown)
		activity.restoreDraft(Bundle())
		return activity to view
	}

	@Test fun liveComposerKeepsFailedReplyWhenItSaves() {
		val (activity, view) = composer("existing")
		deliver()
		runWorker()
		activity.saveDraft()
		assertEquals("existing\n$text", view.text.toString())
		assertEquals("existing\n$text", ConnectorDraftStore.getDraft(MATRIX_ID, "room"))
	}

	private fun reply(number: Int) = ConnectorDraftStore
		.appendUnsentDraft(MATRIX_ID, "room", "r$number", ConnectorDraftStore.nextSend())

	@Test fun heldTextMergesOnceWhenTheComposerIsEnabled() {
		for (typed in listOf("", "typed")) {
			ConnectorDraftStore.clearAll()
			ConnectorDraftStore.mergeListeners.clear()
			val older = ConnectorDraftStore.nextSend()
			val (activity, view) = composer(typed)
			val sending = activity.javaClass.getDeclaredField("sendInFlight").apply { isAccessible = true }
			sending.set(activity, true)
			reply(1)
			ConnectorDraftStore.restoreUnsentDraft(MATRIX_ID, "room", "sent", older)
			reply(2)
			sending.set(activity, false)
			activity.javaClass.getDeclaredMethod("setComposeEnabled", Boolean::class.javaPrimitiveType)
				.apply { isAccessible = true }.invoke(activity, true)
			val expected = listOf("sent", typed, "r1", "r2").filter { it.isNotEmpty() }.joinToString("\n")
			assertEquals(expected, view.text.toString())
			assertEquals(expected, ConnectorDraftStore.getDraft(MATRIX_ID, "room"))
		}
	}

	// Composer send pending, failed or succeeded x 0..2 alert replies x room empty, typed or closed.
	@Test fun unsentTextMergeMatrix() {
		for (send in listOf("pending", "failed", "failedFirst", "succeeded")) {
			for (count in 0..2) {
				for (room in listOf("empty", "typed", "closed")) {
					ConnectorDraftStore.clearAll()
					ConnectorDraftStore.mergeListeners.clear()
					val number = ConnectorDraftStore.nextSend()
					val typed = if (room == "typed") room else ""
					val view = if (room == "closed") null else composer(typed).second
					fun fail() = ConnectorDraftStore.restoreUnsentDraft(MATRIX_ID, "room", "sent", number)
					if (send == "failedFirst") fail()
					(1..count).forEach(::reply)
					if (send == "failed") fail()
					// Without a reply before the failure, a typed draft still replaces the failed text.
					val kept = send.startsWith("failed") &&
						(typed.isEmpty() || (send == "failed" && count > 0))
					val expected = (listOf(if (kept) "sent" else "", typed) + (1..count).map { "r$it" })
						.filter { it.isNotEmpty() }.joinToString("\n")
					val cell = "$send x $count x $room"
					assertEquals(cell, expected, ConnectorDraftStore.getDraft(MATRIX_ID, "room").orEmpty())
					if (view != null) assertEquals(cell, expected, view.text.toString())
				}
			}
		}
	}

	@Test fun exceptionKeepsNewDraftAndReplyWithoutLoggingText() {
		Mockito.`when`(sender.sendText("room", text)).thenThrow(IllegalStateException(text))
		deliver()
		ConnectorDraftStore.setDraft(MATRIX_ID, "room", "new draft")
		runWorker()
		assertEquals("new draft\n$text", ConnectorDraftStore.getDraft(MATRIX_ID, "room"))
	}
}
