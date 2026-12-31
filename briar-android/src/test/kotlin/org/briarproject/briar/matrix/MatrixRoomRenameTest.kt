package org.briarproject.briar.matrix

import android.content.DialogInterface
import android.widget.EditText
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.bramble.api.system.Clock
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationActivity
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorRoomRenamer.RenameResult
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
import org.robolectric.fakes.RoboMenu
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = LifecycleApplication::class)
class MatrixRoomRenameTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()

	@After
	fun tearDown() = client.close().also { FakeMatrixSdkState.reset() }.also { ShadowToast.reset() }

	@Test
	fun renamesGroupRoomsOnlyAndKeepsTheTitleOnFailure() {
		val sdk = FakeMatrixSdkState
		val room = "!room:ex"
		val none = MatrixAuthSession.RecoverableErrorDetail.NONE
		assertEquals(none, client.login("https://matrix.example.org", "a", "p"))
		val stored = "Project  \uD83D\uDC69\u200D\uD83D\uDCBB " + "x".repeat(150)
		sdk.roomsToReturn = listOf(
			FakeRoomSpec(room, stored, isDirect = false),
			FakeRoomSpec("!dm:ex", isDirect = true),
			FakeRoomSpec("!unknown:ex"),
		)
		val auth = mock(MatrixAuthSession::class.java)
		`when`(auth.getSnapshot()).thenReturn(MatrixAuthSession.Snapshot(MatrixAuthState.READY, none))
		val conn = MatrixRoomConnector(client, auth, client, client, mock(Clock::class.java))
		for (other in listOf("!dm:ex", "!unknown:ex", "!missing:ex")) {
			val prepared = conn.prepareRoomRename(other)!!
			assertNull(prepared.currentName())
			assertEquals(RenameResult.FAILED, prepared.rename("New"))
		}
		sdk.rawNameFailureToThrow = ClientException.Generic("unexpected", "")
		assertNull(conn.prepareRoomRename(room)!!.currentName())
		sdk.rawNameFailureToThrow = null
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
		fun title() = act.supportActionBar!!.title.toString()
		fun dialog() = act.activeRenameDialog!!
		fun input() = dialog().findViewById<EditText>(android.R.id.edit)!!
		fun confirm() = dialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick().also { idle() }
		fun recreate() = ctrl.recreate().also { act = it.get() }.also { idle() }
		fun open() {
			val menu = RoboMenu(act)
			act.menuInflater.inflate(R.menu.connector_conversation_actions, menu)
			act.onPrepareOptionsMenu(menu)
			val item = menu.findItem(R.id.action_rename_connector_room)
			assertTrue(item.isVisible && item.isEnabled)
			act.onOptionsItemSelected(item)
		}
		fun submit(name: String): String? {
			ShadowToast.reset()
			open()
			input().setText(name)
			confirm()
			return ShadowToast.getTextOfLatestToast()
		}
		idle()
		open()
		assertEquals(stored, input().text.toString())
		sdk.roomsToReturn = listOf(FakeRoomSpec(room, "Renamed elsewhere", isDirect = false))
		recreate()
		confirm() // Unedited, so the other client's name must survive.
		assertTrue(act.activeRenameDialog == null && sdk.roomNameWrites.isEmpty())
		open()
		for (name in listOf("   ", "\u200B \u2060", "é".repeat(128), "two\u2028lines")) {
			input().setText(name)
			confirm()
			assertEquals(act.getString(R.string.connector_rename_room_invalid), input().error.toString())
		}
		assertTrue(dialog().isShowing && sdk.roomNameWrites.isEmpty())
		dialog().dismiss()
		fun api(k: ErrorKind, c: String) = ClientException.MatrixApi(k, c, c, "")
		listOf(
			api(ErrorKind.Forbidden, "M_FORBIDDEN") to R.string.connector_rename_room_forbidden,
			api(ErrorKind.ConnectionFailed, "M_UNKNOWN") to R.string.matrix_room_invite_offline,
			ClientException.Generic("unexpected", "") to R.string.connector_rename_room_failed,
		).forEach { (failure, message) ->
			sdk.setNameFailureToThrow = failure
			assertEquals(act.getString(message), submit("Other"))
			assertEquals("Project", title())
		}
		sdk.setNameFailureToThrow = null
		sdk.roomNameWrites.clear()
		open()
		input().setText("Typed")
		recreate()
		assertEquals("Typed", input().text.toString())
		sync = false
		input().setText("  Renamed  ")
		confirm()
		recreate()
		sync = true
		assertNull(act.activeRenameDialog)
		while (queue.isNotEmpty()) queue.removeFirst().run()
		idle()
		assertEquals(listOf(room to "Renamed"), sdk.roomNameWrites)
		assertEquals("Renamed", title())
		assertEquals("Room renamed", ShadowToast.getTextOfLatestToast())
		sdk.setNameFailureToThrow = api(ErrorKind.Forbidden, "M_UNKNOWN_TOKEN")
		assertEquals(act.getString(R.string.matrix_room_invite_session_lost), submit("Lost"))
		assertEquals("Renamed", title())
	}
}
