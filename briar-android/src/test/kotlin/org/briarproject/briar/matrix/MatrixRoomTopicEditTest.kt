package org.briarproject.briar.matrix

import android.content.DialogInterface
import android.view.View
import android.widget.EditText
import android.widget.TextView
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.bramble.api.system.Clock
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationActivity
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.ErrorKind
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = LifecycleApplication::class)
class MatrixRoomTopicEditTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()

	@After
	fun tearDown() = client.close().also { FakeMatrixSdkState.reset() }.also { ShadowToast.reset() }

	@Test
	fun editsGroupRoomTopicFromDetails() {
		val sdk = FakeMatrixSdkState
		val room = "!room:ex"
		val none = MatrixAuthSession.RecoverableErrorDetail.NONE
		assertEquals(none, client.login("https://matrix.example.org", "a", "p"))
		sdk.roomsToReturn = listOf(
			FakeRoomSpec(room, "Project", isDirect = false, topic = "Old topic"),
			FakeRoomSpec("!dm:ex", isDirect = true),
		)
		val auth = mock(MatrixAuthSession::class.java)
		`when`(auth.getSnapshot()).thenReturn(MatrixAuthSession.Snapshot(MatrixAuthState.READY, none))
		val conn = MatrixRoomConnector(client, auth, client, client, mock(Clock::class.java))
		assertNull(conn.prepareTopicEdit("!dm:ex")!!.currentTopic())
		val queue = ArrayDeque<Runnable>()
		var sync = true
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		with(app.component) {
			`when`(accountManager().hasDatabaseKey()).thenReturn(true)
			`when`(lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
			`when`(connectorRegistry().connectors).thenReturn(listOf(conn))
			`when`(matrixAuthSession()).thenReturn(auth)
			`when`(ioExecutor()).thenReturn { if (sync) it.run() else queue.addLast(it) }
		}
		val intent =
			ConnectorConversationActivity.intent(app, ConnectorSources.MATRIX_ID, room, "Project")
		val ctrl = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		var act = ctrl.get().apply { setTheme(R.style.BriarTheme) }.also { ctrl.setup() }
		fun idle() = shadowOf(act.mainLooper).idle()
		fun details(): androidx.appcompat.app.AlertDialog {
			act.findViewById<View>(androidx.appcompat.R.id.action_bar).performClick()
			idle()
			return ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
		}
		fun shown() = details().run {
			findViewById<TextView>(android.R.id.message)!!.text.toString().also { dismiss() }
				.also { idle() }
		}
		fun open() {
			val button = details().getButton(DialogInterface.BUTTON_POSITIVE)
			assertEquals("Edit topic", button.text.toString())
			button.performClick()
			idle()
		}
		fun input() = act.activeTopicDialog!!.findViewById<EditText>(android.R.id.edit)!!
		fun confirm() = act.activeTopicDialog!!.getButton(DialogInterface.BUTTON_POSITIVE)
			.performClick().also { idle() }
		fun submit(topic: String): String? {
			ShadowToast.reset()
			open()
			input().setText(topic)
			confirm()
			return ShadowToast.getTextOfLatestToast()
		}
		idle()
		open()
		assertEquals("Old topic", input().text.toString())
		input().setText("Old topic\n ")
		confirm()
		assertNull(act.activeTopicDialog)
		open()
		input().setText("é".repeat(2049))
		confirm()
		assertEquals(act.getString(R.string.connector_edit_topic_too_long), input().error.toString())
		input().setText("Typed\nlines")
		ctrl.recreate()
		act = ctrl.get()
		idle()
		assertEquals("Typed\nlines", input().text.toString())
		assertTrue(sdk.roomTopicWrites.isEmpty())
		act.activeTopicDialog!!.dismiss()
		idle()
		fun api(k: ErrorKind, c: String) = ClientException.MatrixApi(k, c, c, "")
		listOf(
			api(ErrorKind.Forbidden, "M_FORBIDDEN") to R.string.connector_edit_topic_forbidden,
			api(ErrorKind.ConnectionFailed, "M_UNKNOWN") to R.string.matrix_room_invite_offline,
			ClientException.Generic("unexpected", "") to R.string.connector_edit_topic_failed,
		).forEach { (failure, message) ->
			sdk.setTopicFailureToThrow = failure
			assertEquals(act.getString(message), submit("Other"))
			assertTrue(shown().endsWith("Old topic"))
		}
		sdk.setTopicFailureToThrow = null
		sdk.roomTopicWrites.clear()
		assertEquals("Topic updated", submit(" First\r\nSecond "))
		assertTrue(shown().endsWith("First\nSecond"))
		assertEquals("Topic updated", submit(""))
		assertTrue(shown().endsWith(room))
		assertEquals(listOf(room to "First\nSecond", room to ""), sdk.roomTopicWrites)
		sync = false
		submit("Pending")
		val ok = details().getButton(DialogInterface.BUTTON_POSITIVE)
		sync = true
		while (queue.isNotEmpty()) queue.removeFirst().run()
		idle()
		ok.performClick() // The save finished behind the dialog; OK must still only close it.
		idle()
		assertNull(act.activeTopicDialog)
		sdk.setTopicFailureToThrow = api(ErrorKind.Forbidden, "M_UNKNOWN_TOKEN")
		assertEquals(act.getString(R.string.matrix_room_invite_session_lost), submit("Lost"))
	}
}
