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

	private fun post(room: String): Intent {
		val reply = MatrixNotificationReply(component, room, sender) { current }
		val action = reply.action(app)
		val notification = Notification.Builder(app, "contacts").setSmallIcon(1).build()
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
		ConnectorDraftStore.appendListeners.clear()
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

	@Test fun signedOutAccountOrSessionNeitherSendsNorSaves() {
		Mockito.`when`(component.accountManager().hasDatabaseKey()).thenReturn(false)
		deliver()
		Mockito.`when`(component.accountManager().hasDatabaseKey()).thenReturn(true)
		deliver(target = post("room"))
		current = false
		runWorker()
		deliver(target = post("room"))
		Mockito.verifyNoInteractions(sender)
		assertEquals(1, work.size)
		assertNull(ConnectorDraftStore.getDraft(MATRIX_ID, "room"))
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
		fun set(name: String, value: Any) = type.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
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

	@Test fun repliesHeldDuringUploadAppearOnce() {
		val (activity, view) = composer("")
		val sending = activity.javaClass.getDeclaredField("sendInFlight").apply { isAccessible = true }
		sending.set(activity, true)
		repeat(2) { ConnectorDraftStore.appendUnsentDraft(MATRIX_ID, "room", "r$it", ConnectorDraftStore.nextSend()) }
		sending.set(activity, false)
		activity.javaClass.getDeclaredMethod("setComposeEnabled", Boolean::class.javaPrimitiveType)
			.apply { isAccessible = true }.invoke(activity, true)
		assertEquals("r0\nr1", view.text.toString())
	}

	@Test fun olderComposerSendGoesBeforeReply() {
		val older = ConnectorDraftStore.nextSend()
		deliver()
		runWorker()
		ConnectorDraftStore.restoreUnsentDraft(MATRIX_ID, "room", "older", older)
		assertEquals("older\n$text", ConnectorDraftStore.getDraft(MATRIX_ID, "room"))
	}

	@Test fun failureRestoresTextAndPreservesReplacementAlert() {
		deliver()
		post("room")
		runWorker()
		assertEquals(text, ConnectorDraftStore.getDraft(MATRIX_ID, "room"))
		assertEquals(1, manager.activeNotifications.size)
		deliver()
		assertEquals(1, work.size)
	}

	@Test fun exceptionKeepsNewDraftAndReplyWithoutLoggingText() {
		Mockito.`when`(sender.sendText("room", text)).thenThrow(IllegalStateException(text))
		deliver()
		ConnectorDraftStore.setDraft(MATRIX_ID, "room", "new draft")
		runWorker()
		assertEquals("new draft\n$text", ConnectorDraftStore.getDraft(MATRIX_ID, "room"))
	}
}
