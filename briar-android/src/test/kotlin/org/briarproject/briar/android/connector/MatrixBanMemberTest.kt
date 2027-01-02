package org.briarproject.briar.android.connector

import android.content.DialogInterface
import android.view.View
import android.widget.CheckedTextView
import android.widget.TextView
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.bramble.api.system.Clock
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationActivity.MemberListView
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorRoomMemberRemover.RemoveResult
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.matrix.MatrixRoomConnector
import org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient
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
class MatrixBanMemberTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()

	@After
	fun tearDown() = client.close().also { FakeMatrixSdkState.reset() }

	@Test
	fun bansOtherMembersOfGroupRoomsWhenPermittedAndReportsOutcomes() {
		val sdk = FakeMatrixSdkState
		val (room, self, alice) = Triple("!room:ex", "@self:ex", "@alice:Ex.org")
		val bob = "@bob:ex"
		val none = MatrixAuthSession.RecoverableErrorDetail.NONE
		assertEquals(none, client.login("https://matrix.example.org", "self", "p"))
		sdk.roomsToReturn =
			listOf(FakeRoomSpec(room, isDirect = false), FakeRoomSpec("!dm:ex", isDirect = true))
		val roster = listOf(self to "Self", alice to "Alice", bob to "Bob")
			.map { RoomMember(it.first, it.second) }
		sdk.roomMembersByRoom = mapOf(room to roster, "!dm:ex" to roster)
		val auth = mock(MatrixAuthSession::class.java)
		`when`(auth.getSnapshot()).thenReturn(
			MatrixAuthSession.Snapshot(MatrixAuthState.READY, none, userId = self),
		)
		val conn = MatrixRoomConnector(client, auth, client, client, mock(Clock::class.java))

		val direct = conn.prepareMemberBan("!dm:ex")!!
		assertFalse(direct.canBan())
		assertEquals(RemoveResult.FAILED, direct.ban(alice))
		assertTrue(sdk.bannedUsers.isEmpty())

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
		fun ban(v: MemberListView, id: String): String? {
			ShadowToast.reset()
			select(v, id)
			v.ban.performClick()
			press(DialogInterface.BUTTON_POSITIVE)
			return ShadowToast.getTextOfLatestToast()
		}
		idle()

		sdk.canBan = false
		assertEquals(View.GONE, openRoster().ban.visibility)
		sdk.canBan = true
		var view = openRoster()
		assertEquals(View.VISIBLE, view.ban.visibility)
		select(view, self)
		assertFalse(view.ban.isEnabled)
		select(view, alice)
		view.ban.performClick()
		val message = act.activeRemoveDialog!!.findViewById<TextView>(android.R.id.message)!!
		assertEquals(
			act.getString(R.string.matrix_member_ban_confirm, "Alice · $alice", "Room"),
			message.text.toString(),
		)
		press(DialogInterface.BUTTON_NEGATIVE)
		assertTrue(sdk.bannedUsers.isEmpty())

		fun api(k: ErrorKind, c: String) = ClientException.MatrixApi(k, c, c, "")
		listOf(
			api(ErrorKind.Forbidden, "M_FORBIDDEN") to R.string.matrix_member_ban_forbidden,
			api(ErrorKind.ConnectionFailed, "M_UNKNOWN") to R.string.matrix_member_ban_offline,
			ClientException.Generic("unexpected", "") to R.string.matrix_member_ban_failed,
		).forEach { (failure, text) ->
			sdk.banUserFailureToThrow = failure
			assertEquals(act.getString(text, "Alice · $alice"), ban(view, alice))
			assertTrue(rows(view).any { it.tag == alice } && view.ban.isEnabled)
		}
		sdk.banUserFailureToThrow = null
		assertEquals("Banned Alice · $alice", ban(view, alice))
		assertEquals(Triple(room, alice, null as String?), sdk.bannedUsers.last())
		assertTrue(rows(view).none { it.tag == alice })

		// Bob left after the roster loaded; the ban must still stop a rejoin.
		val left = RoomMember(bob, "Bob", MembershipState.Leave)
		sdk.roomMembersByRoom = mapOf(room to roster - roster[2] + left)
		assertEquals("Banned Bob · $bob", ban(view, bob))
		assertTrue(rows(view).none { it.tag == bob })
		assertTrue(sdk.kickedUsers.isEmpty())

		val carol = "@carol:ex"
		sdk.roomMembersByRoom = mapOf(room to roster + RoomMember(carol, "Carol"))
		view = openRoster()
		sync = false
		select(view, carol)
		view.ban.performClick()
		press(DialogInterface.BUTTON_POSITIVE)
		assertFalse(view.ban.isEnabled)
		assertFalse(view.remove.isEnabled)
		client.close()
		ShadowToast.reset()
		queue.removeLast().run()
		idle()
		assertEquals(5, sdk.bannedUsers.size) // Three failures, Alice and Bob; never Carol.
		val lost = act.getString(R.string.matrix_member_ban_session_lost, "Carol · $carol")
		assertEquals(lost, ShadowToast.getTextOfLatestToast())
		assertFalse(act.activeMembersDialog?.isShowing == true)
	}
}
