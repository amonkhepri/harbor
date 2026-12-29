package org.briarproject.briar.android.connector

import android.content.DialogInterface.BUTTON_NEGATIVE
import android.content.DialogInterface.BUTTON_POSITIVE
import android.widget.EditText
import android.widget.TextView
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationActivity.MemberListView
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorRoomInviter
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.matrix.MatrixRoomConnector
import org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = LifecycleApplication::class)
class MatrixRoomInviteTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()

	@After
	fun tearDown() {
		client.close()
		FakeMatrixSdkState.reset()
		ShadowToast.reset()
	}

	@Test
	fun invitesFromRosterAndHandlesErrorsSessionLossAndRoomSwitch() {
		val disabled: Any = org.briarproject.briar.matrix.DisabledMatrixConnector()
		assertFalse(disabled is ConnectorRoomInviter)
		val sdk = FakeMatrixSdkState
		val room = "!room:ex"
		val ok = MatrixAuthSession.RecoverableErrorDetail.NONE
		val ready = MatrixAuthSession.Snapshot(MatrixAuthState.READY, ok, userId = "@self:ex")
		var snap = ready
		var expired = 0
		client.setOnSessionExpiredListener { expired++ }
		assertEquals(ok, client.login("https://matrix.example.org", "a", "p"))
		val inv = org.matrix.rustcomponents.sdk.Membership.INVITED
		sdk.roomsToReturn = listOf(FakeRoomSpec(room), FakeRoomSpec("!inv:ex", membership = inv))
		val a = RoomMember("@alice:ex", "Alice", MembershipState.Join)
		val b = RoomMember("@bob:ex", "Bob", MembershipState.Invite)
		sdk.roomMembersByRoom = mapOf(room to listOf(a, b))
		val auth = mock(MatrixAuthSession::class.java)
		`when`(auth.getSnapshot()).thenAnswer { snap }
		val clock = mock(org.briarproject.bramble.api.system.Clock::class.java)
		val conn = MatrixRoomConnector(client, auth, client, client, clock)
		val queue = ArrayDeque<Runnable>()
		var sync = true
		val app = org.robolectric.RuntimeEnvironment.getApplication() as LifecycleApplication
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		with(app.component) {
			`when`(accountManager().hasDatabaseKey()).thenReturn(true)
			`when`(lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
			`when`(connectorRegistry().connectors).thenReturn(listOf(conn))
			`when`(matrixAuthSession()).thenReturn(auth)
			`when`(ioExecutor()).thenReturn(Executor { if (sync) it.run() else queue.addLast(it) })
		}
		val src = org.briarproject.briar.api.connector.ConnectorSources.MATRIX_ID
		val intent = ConnectorConversationActivity.intent(app, src, room, "Project")
		val ctrl = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		val act = ctrl.get().apply { setTheme(R.style.BriarTheme) }
		ctrl.create().start().resume().visible()
		fun idle() = shadowOf(act.mainLooper).idle()
		fun toast() = ShadowToast.getTextOfLatestToast()
		fun dlg() = act.activeInviteDialog!!
		fun clickPos() = dlg().getButton(BUTTON_POSITIVE).performClick()
		fun openRoster(): MemberListView {
			ShadowToast.reset()
			act.showRoomMembers()
			if (!sync) queue.removeFirst().run()
			idle()
			return MemberListView.findIn(act.activeMembersDialog!!)!!
		}
		fun enterId(view: MemberListView, id: String, confirm: Boolean = true) {
			view.invite.performClick()
			dlg().findViewById<EditText>(android.R.id.edit)!!.setText(id)
			clickPos()
			if (confirm) clickPos().also { idle() }
		}
		idle()
		val view = openRoster()
		view.invite.performClick()
		val input = dlg().findViewById<EditText>(android.R.id.edit)!!
		fun rejected(id: String, res: Int) {
			input.setText(id)
			clickPos()
			assertEquals(act.getString(res), input.error.toString())
		}
		listOf("", "alice", "@a", "@a:", "@a:b c", "@a:ex:99999", "@a\u200Bb:ex")
			.forEach { rejected(it, R.string.matrix_room_invite_invalid_id) }
		listOf("@alice:ex", "@alice:EX", "@self:ex")
			.forEach { rejected(it, R.string.matrix_room_invite_already_member) }
		rejected("@bob:ex", R.string.matrix_room_invite_already_invited)
		assertTrue(dlg().isShowing && sdk.invitedUsers.isEmpty())
		input.setText("  @carol:ex  ")
		clickPos()
		val msg = dlg().findViewById<TextView>(android.R.id.message)!!.text.toString()
		assertTrue(msg.contains("@carol:ex") && msg.contains("Project"))
		dlg().getButton(BUTTON_NEGATIVE).performClick()
		assertTrue(sdk.invitedUsers.isEmpty())
		enterId(view, "@carol:ex")
		assertEquals(listOf(room to "@carol:ex"), sdk.invitedUsers)
		assertEquals("Invited @carol:ex", toast())
		assertEquals(2, sdk.roomMembersCallCount)
		assertTrue(sdk.roomCloseCount >= 3 && view.renderedText().contains("@carol:ex (Invited)"))
		fun api(k: ErrorKind, c: String) = ClientException.MatrixApi(k, c, c, "")
		listOf(
			api(ErrorKind.Forbidden, "M_FORBIDDEN") to R.string.matrix_room_invite_forbidden,
			api(ErrorKind.ConnectionFailed, "M_UNKNOWN") to R.string.matrix_room_invite_offline,
			ClientException.Generic("error sending request", "") to R.string.matrix_room_invite_offline,
			ClientException.Generic("unexpected", "") to R.string.matrix_room_invite_failed,
		).forEach { (ex, res) ->
			sdk.inviteUserFailureToThrow = ex
			enterId(view, "@dave:ex")
			assertEquals(act.getString(res), toast())
			assertTrue(act.activeMembersDialog!!.isShowing && view.invite.isEnabled)
		}
		assertEquals(0, expired)
		assertEquals(2, sdk.roomMembersCallCount)
		val failed = ConnectorRoomInviter.InviteResult.FAILED
		assertEquals(failed, conn.prepareRoomInvite("!inv:ex")!!.invite("@dave:ex"))
		assertEquals(failed, conn.prepareRoomInvite(room)!!.invite("bad-id"))
		val lost = act.getString(R.string.matrix_room_invite_session_lost)
		fun assertLost() {
			assertFalse(act.activeMembersDialog?.isShowing == true)
			assertEquals(lost, toast())
		}
		sdk.inviteUserFailureToThrow = api(ErrorKind.Forbidden, "M_UNKNOWN_TOKEN")
		enterId(view, "@dave:ex")
		assertEquals(1, expired)
		assertLost()
		sdk.inviteUserFailureToThrow = null
		sync = false
		enterId(openRoster(), "@erin:ex", confirm = false)
		val expDetail = MatrixAuthSession.RecoverableErrorDetail.SESSION_EXPIRED
		snap = MatrixAuthSession.Snapshot(MatrixAuthState.RECOVERABLE_ERROR, expDetail)
		val beforeCount = sdk.invitedUsers.size
		clickPos()
		assertEquals(beforeCount, sdk.invitedUsers.size)
		assertLost()
		assertNull(conn.prepareRoomInvite(room))
		snap = ready
		enterId(openRoster(), "@frank:ex")
		client.logout()
		queue.removeFirst().run()
		idle()
		assertLost()
		assertEquals(ok, client.login("https://matrix.example.org", "a", "p"))
		enterId(openRoster(), "@grace:ex")
		val inFlight = queue.removeFirst()
		val loadsBefore = sdk.roomMembersCallCount
		ctrl.newIntent(ConnectorConversationActivity.intent(act, src, "!o:ex"))
		assertNull(act.activeInviteDialog)
		assertNull(act.activeMembersDialog)
		inFlight.run()
		idle()
		assertNull(toast())
		assertEquals(loadsBefore, sdk.roomMembersCallCount)
	}

	@Test
	fun checksRoomMembershipBeyondFirstFiftyMembers() {
		val sdk = FakeMatrixSdkState
		val room = "!large:ex"
		val ok = MatrixAuthSession.RecoverableErrorDetail.NONE
		val ready = MatrixAuthSession.Snapshot(MatrixAuthState.READY, ok, userId = "@self:ex")
		assertEquals(ok, client.login("https://matrix.example.org", "a", "p"))
		sdk.roomsToReturn = listOf(FakeRoomSpec(room))
		val firstPage = (1..50).map { RoomMember("@u$it:ex", "User $it", MembershipState.Join) }
		sdk.roomMembersByRoom = mapOf(
			room to firstPage + listOf(
				RoomMember("@latejoin:ex", "Late Join", MembershipState.Join),
				RoomMember("@lateinvite:ex", "Late Invite", MembershipState.Invite),
				RoomMember("@former:ex", "Former", MembershipState.Leave),
			),
		)
		val auth = mock(MatrixAuthSession::class.java)
		`when`(auth.getSnapshot()).thenReturn(ready)
		val clock = mock(org.briarproject.bramble.api.system.Clock::class.java)
		val conn = MatrixRoomConnector(client, auth, client, client, clock)
		val app = org.robolectric.RuntimeEnvironment.getApplication() as LifecycleApplication
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		with(app.component) {
			`when`(accountManager().hasDatabaseKey()).thenReturn(true)
			`when`(lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
			`when`(connectorRegistry().connectors).thenReturn(listOf(conn))
			`when`(matrixAuthSession()).thenReturn(auth)
			`when`(ioExecutor()).thenReturn(Executor { it.run() })
		}
		val src = org.briarproject.briar.api.connector.ConnectorSources.MATRIX_ID
		val intent = ConnectorConversationActivity.intent(app, src, room, "Large")
		val ctrl = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		val act = ctrl.get().apply { setTheme(R.style.BriarTheme) }
		ctrl.create().start().resume().visible()
		fun idle() = shadowOf(act.mainLooper).idle()
		fun submitInvite(view: MemberListView, id: String) {
			ShadowToast.reset()
			view.invite.performClick()
			val dlg = act.activeInviteDialog!!
			dlg.findViewById<EditText>(android.R.id.edit)!!.setText(id)
			dlg.getButton(BUTTON_POSITIVE).performClick()
			act.activeInviteDialog!!.getButton(BUTTON_POSITIVE).performClick()
			idle()
		}
		idle()
		act.showRoomMembers()
		idle()
		val view = MemberListView.findIn(act.activeMembersDialog!!)!!
		assertTrue(view.footer.text.toString().contains("50"))
		sdk.inviteUserFailureToThrow = ClientException.MatrixApi(
			ErrorKind.Forbidden,
			"M_FORBIDDEN",
			"already in room",
			"",
		)
		submitInvite(view, "@latejoin:ex")
		assertEquals(
			act.getString(R.string.matrix_room_invite_already_member),
			ShadowToast.getTextOfLatestToast(),
		)
		submitInvite(view, "@latejoin:EX")
		assertEquals(
			act.getString(R.string.matrix_room_invite_already_member),
			ShadowToast.getTextOfLatestToast(),
		)
		submitInvite(view, "@lateinvite:ex")
		assertEquals(
			act.getString(R.string.matrix_room_invite_already_invited),
			ShadowToast.getTextOfLatestToast(),
		)
		assertTrue(sdk.invitedUsers.isEmpty())
		submitInvite(view, "@outsider:ex")
		assertEquals(
			act.getString(R.string.matrix_room_invite_forbidden),
			ShadowToast.getTextOfLatestToast(),
		)
		assertEquals(listOf(room to "@outsider:ex"), sdk.invitedUsers)
		sdk.inviteUserFailureToThrow = null
		submitInvite(view, "@former:ex")
		assertEquals("Invited @former:ex", ShadowToast.getTextOfLatestToast())
		assertEquals(listOf(room to "@outsider:ex", room to "@former:ex"), sdk.invitedUsers)
	}
}
