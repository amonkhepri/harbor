package org.briarproject.briar.matrix

import android.content.DialogInterface
import android.widget.CheckedTextView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.bramble.api.system.Clock
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationActivity
import org.briarproject.briar.android.connector.ConnectorConversationActivity.MemberListView
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorRoomMemberRemover.RemoveResult
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.ErrorKind
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.MembershipState
import org.matrix.rustcomponents.sdk.RoomMember
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = LifecycleApplication::class)
class MatrixMemberRemovalTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()

	@After
	fun tearDown() = client.close().also { FakeMatrixSdkState.reset() }

	@Test
	fun removesOnlyOtherPresentMembersOfGroupRoomsAndReportsOutcomes() {
		val sdk = FakeMatrixSdkState
		val (room, self, alice) = Triple("!room:ex", "@self:ex", "@alice:Ex.org")
		val bob = "@bob:ex"
		val none = MatrixAuthSession.RecoverableErrorDetail.NONE
		assertEquals(none, client.login("https://matrix.example.org", "self", "p"))
		val dm = FakeRoomSpec("!dm:ex", isDirect = true)
		sdk.roomsToReturn = listOf(FakeRoomSpec(room, isDirect = false), dm)
		val roster = listOf(self to "Self", alice to "Alice", bob to "Bob")
			.map { RoomMember(it.first, it.second) }
		sdk.roomMembersByRoom = mapOf(room to roster, "!dm:ex" to roster)
		val auth = mock(MatrixAuthSession::class.java)
		`when`(auth.getSnapshot()).thenReturn(
			MatrixAuthSession.Snapshot(MatrixAuthState.READY, none, userId = self),
		)
		val conn = MatrixRoomConnector(client, auth, client, client, mock(Clock::class.java))

		val direct = conn.prepareMemberRemoval("!dm:ex")!!
		assertFalse(direct.canRemove())
		assertEquals(RemoveResult.FAILED, direct.remove(alice))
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
			ConnectorConversationActivity.intent(app, ConnectorSources.MATRIX_ID, room, "Room")
		val ctrl = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		val act = ctrl.get().apply { setTheme(R.style.BriarTheme) }.also { ctrl.setup() }
		fun idle() = shadowOf(act.mainLooper).idle()
		fun openRoster(): MemberListView {
			act.activeMembersDialog?.dismiss()
			act.showRoomMembers()
			idle()
			return MemberListView.findIn(act.activeMembersDialog!!)!!
		}
		fun rows(v: MemberListView) = (0 until v.memberRows.childCount)
			.map { v.memberRows.getChildAt(it) as CheckedTextView }
		fun select(v: MemberListView, id: String) = rows(v).first { it.tag == id }.performClick()
		fun press(b: Int) = act.activeRemoveDialog!!.getButton(b).performClick().also { idle() }
		fun remove(v: MemberListView, id: String): String? {
			ShadowToast.reset()
			select(v, id)
			v.remove.performClick()
			press(DialogInterface.BUTTON_POSITIVE)
			return ShadowToast.getTextOfLatestToast()
		}
		idle()
		val composer = act.findViewById<EditText>(R.id.connectorConversationComposeText)
		fun suggested(): List<String> {
			composer.setText("").also { composer.append("@") }.also { idle() }
			val bar = act.findViewById<ScrollView>(R.id.connectorConversationMentionSuggestions)
			val list = bar.getChildAt(0) as LinearLayout
			return (0 until list.childCount).map { (list.getChildAt(it) as TextView).text.toString() }
		}
		assertTrue("Alice" in suggested())
		var view = openRoster()
		select(view, self)
		assertFalse(view.remove.isEnabled)
		select(view, alice)
		view.remove.performClick()
		val message = act.activeRemoveDialog!!.findViewById<TextView>(android.R.id.message)!!
		assertEquals("Remove Alice · $alice from this room?", message.text.toString())
		press(DialogInterface.BUTTON_NEGATIVE)
		assertTrue(sdk.kickedUsers.isEmpty())
		fun api(k: ErrorKind, c: String) = ClientException.MatrixApi(k, c, c, "")
		listOf(
			api(ErrorKind.Forbidden, "M_FORBIDDEN") to R.string.matrix_member_remove_forbidden,
			api(ErrorKind.ConnectionFailed, "M_UNKNOWN") to R.string.matrix_member_remove_offline,
			ClientException.Generic("unexpected", "") to R.string.matrix_member_remove_failed,
		).forEach { (failure, text) ->
			sdk.kickUserFailureToThrow = failure
			assertEquals(act.getString(text, "Alice · $alice"), remove(view, alice))
			assertTrue(rows(view).any { it.tag == alice } && view.remove.isEnabled)
		}
		sdk.kickUserFailureToThrow = null
		assertEquals("Removed Alice · $alice", remove(view, alice))
		assertEquals(Triple(room, alice, null as String?), sdk.kickedUsers.last())
		assertTrue(rows(view).none { it.tag == alice })
		assertTrue("Alice" !in suggested() && "Bob" in suggested())
		view.invite.performClick()
		act.activeInviteDialog!!.findViewById<EditText>(android.R.id.edit)!!.setText("@carol:ex")
		val ok = DialogInterface.BUTTON_POSITIVE
		repeat(2) { act.activeInviteDialog!!.getButton(ok).performClick().also { idle() } }
		assertTrue(rows(view).any { it.tag == "@carol:ex" } && rows(view).none { it.tag == alice })
		val left = RoomMember(bob, "Bob", MembershipState.Leave)
		sdk.roomMembersByRoom = mapOf(room to roster - roster[2] + left)
		assertEquals("Bob · $bob is no longer in this room", remove(view, bob))
		assertTrue(rows(view).none { it.tag == bob })
		sdk.roomMembersByRoom = mapOf(room to roster + (1..50).map { RoomMember("@z$it:ex", "Z$it") })
		assertTrue(rows(openRoster()).none { it.tag == alice } && "Alice" !in suggested())
		org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(1))
		view = openRoster() // Rejoined elsewhere: the filter has expired.
		assertTrue(rows(view).any { it.tag == alice } && "Alice" in suggested())
		sync = false
		select(view, bob)
		view.remove.performClick()
		press(DialogInterface.BUTTON_POSITIVE)
		assertFalse(view.remove.isEnabled)
		client.close()
		ShadowToast.reset()
		queue.removeLast().run()
		idle()
		assertEquals(4, sdk.kickedUsers.size) // Three failures and Alice; never Bob.
		val lost = act.getString(R.string.matrix_member_remove_session_lost, "Bob · $bob")
		assertEquals(lost, ShadowToast.getTextOfLatestToast())
		assertFalse(act.activeMembersDialog?.isShowing == true)
	}
}
