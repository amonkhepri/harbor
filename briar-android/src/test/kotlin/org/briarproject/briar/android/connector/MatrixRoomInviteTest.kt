package org.briarproject.briar.android.connector

import android.content.DialogInterface
import android.widget.EditText
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationActivity.MemberListView
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorRoomInviter
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = LifecycleApplication::class)
class MatrixRoomInviteTest {
	private val client = org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient()

	@After
	fun tearDown() {
		client.close()
		FakeMatrixSdkState.reset()
		ShadowToast.reset()
	}

	@Test
	fun invitesFromRosterAndHandlesErrorsSessionLossRoomSwitchAndLargeRooms() {
		val disabled: Any = org.briarproject.briar.matrix.DisabledMatrixConnector()
		assertFalse(disabled is ConnectorRoomInviter)
		val sdk = FakeMatrixSdkState
		val room = "!room:ex"
		val large = "!large:ex"
		val ok = MatrixAuthSession.RecoverableErrorDetail.NONE
		val ready = MatrixAuthSession.Snapshot(MatrixAuthState.READY, ok, userId = "@self:ex")
		var snap = ready
		var expired = 0
		client.setOnSessionExpiredListener { expired++ }
		assertEquals(ok, client.login("https://matrix.example.org", "a", "p"))
		fun m(id: String, s: MembershipState = MembershipState.Join) = RoomMember(id, id, s)
		val inv = org.matrix.rustcomponents.sdk.Membership.INVITED
		sdk.roomsToReturn =
			listOf(FakeRoomSpec(room), FakeRoomSpec("!inv:ex", membership = inv), FakeRoomSpec(large))
		val invSt = MembershipState.Invite
		val extra = listOf(m("@late1:ex"), m("@late2:ex", invSt), m("@left:ex", MembershipState.Leave))
		sdk.roomMembersByRoom = mapOf(
			room to listOf(m("@alice:ex"), m("@bob:ex", invSt)),
			large to (1..50).map { m("@u$it:ex") } + extra,
		)
		val auth = mock(MatrixAuthSession::class.java)
		`when`(auth.getSnapshot()).thenAnswer { snap }
		val clock = mock(org.briarproject.bramble.api.system.Clock::class.java)
		val conn = org.briarproject.briar.matrix.MatrixRoomConnector(client, auth, client, client, clock)
		val queue = ArrayDeque<Runnable>()
		var sync = true
		val app = org.robolectric.RuntimeEnvironment.getApplication() as LifecycleApplication
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		with(app.component) {
			`when`(accountManager().hasDatabaseKey()).thenReturn(true)
			`when`(lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
			`when`(connectorRegistry().connectors).thenReturn(listOf(conn))
			`when`(matrixAuthSession()).thenReturn(auth)
			`when`(ioExecutor()).thenReturn { if (sync) it.run() else queue.addLast(it) }
		}
		val src = org.briarproject.briar.api.connector.ConnectorSources.MATRIX_ID
		val intent = ConnectorConversationActivity.intent(app, src, room, "Project")
		val ctrl = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		val act = ctrl.get().apply { setTheme(R.style.BriarTheme) }.also { ctrl.setup() }
		fun idle() = org.robolectric.Shadows.shadowOf(act.mainLooper).idle()
		fun dlg() = act.activeInviteDialog!!
		fun clickPos() = dlg().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		fun openRoster(): MemberListView {
			act.showRoomMembers()
			if (!sync) queue.removeFirst().run().also { idle() } else idle()
			return MemberListView.findIn(act.activeMembersDialog!!)!!
		}
		fun submit(view: MemberListView, id: String, confirm: Boolean = true): String? {
			ShadowToast.reset()
			view.invite.performClick()
			dlg().findViewById<EditText>(android.R.id.edit)!!.setText(id)
			clickPos()
			if (confirm) clickPos().also { idle() }
			return ShadowToast.getTextOfLatestToast()
		}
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
		val msg = dlg().findViewById<android.widget.TextView>(android.R.id.message)!!.text.toString()
		assertTrue(msg.contains("@carol:ex") && msg.contains("Project"))
		dlg().getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		assertEquals("Invited @carol:ex", submit(view, "@carol:ex"))
		assertEquals(listOf(room to "@carol:ex"), sdk.invitedUsers)
		assertTrue(sdk.roomCloseCount >= 3 && view.renderedText().contains("@carol:ex (Invited)"))
		fun api(k: ErrorKind, c: String) = ClientException.MatrixApi(k, c, c, "")
		listOf(
			api(ErrorKind.Forbidden, "M_FORBIDDEN") to R.string.matrix_room_invite_forbidden,
			api(ErrorKind.ConnectionFailed, "M_UNKNOWN") to R.string.matrix_room_invite_offline,
			ClientException.Generic("error sending request", "") to R.string.matrix_room_invite_offline,
			ClientException.Generic("unexpected", "") to R.string.matrix_room_invite_failed,
		).forEach { (ex, res) ->
			sdk.inviteUserFailureToThrow = ex
			assertEquals(act.getString(res), submit(view, "@dave:ex"))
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
			assertEquals(lost, ShadowToast.getTextOfLatestToast())
		}
		sdk.inviteUserFailureToThrow = api(ErrorKind.Forbidden, "M_UNKNOWN_TOKEN")
		submit(view, "@dave:ex")
		assertEquals(1, expired)
		assertLost()
		sdk.inviteUserFailureToThrow = null
		sync = false
		submit(openRoster(), "@erin:ex", confirm = false)
		val expDetail = MatrixAuthSession.RecoverableErrorDetail.SESSION_EXPIRED
		snap = MatrixAuthSession.Snapshot(MatrixAuthState.RECOVERABLE_ERROR, expDetail)
		clickPos()
		assertEquals(6, sdk.invitedUsers.size)
		assertLost()
		assertNull(conn.prepareRoomInvite(room))
		snap = ready
		submit(openRoster(), "@frank:ex")
		client.logout()
		queue.removeFirst().run().also { idle() }
		assertLost()
		assertEquals(ok, client.login("https://matrix.example.org", "a", "p"))
		submit(openRoster(), "@grace:ex")
		val inFlight = queue.removeFirst()
		val loadsBefore = sdk.roomMembersCallCount
		ctrl.newIntent(ConnectorConversationActivity.intent(act, src, large, "Large"))
		assertTrue(act.activeInviteDialog == null && act.activeMembersDialog == null)
		inFlight.run().also { idle() }
		assertNull(ShadowToast.getTextOfLatestToast())
		assertEquals(loadsBefore, sdk.roomMembersCallCount)
		sync = true
		sdk.invitedUsers.clear()
		val largeView = openRoster()
		assertTrue(largeView.footer.text.toString().contains("50"))
		sdk.inviteUserFailureToThrow = api(ErrorKind.Forbidden, "M_FORBIDDEN")
		listOf(
			"@late1:ex" to R.string.matrix_room_invite_already_member,
			"@late1:EX" to R.string.matrix_room_invite_already_member,
			"@late2:ex" to R.string.matrix_room_invite_already_invited,
			"@outsider:ex" to R.string.matrix_room_invite_forbidden,
		).forEach { (id, res) -> assertEquals(act.getString(res), submit(largeView, id)) }
		sdk.inviteUserFailureToThrow = null
		assertEquals("Invited @left:ex", submit(largeView, "@left:ex"))
		assertEquals(listOf(large to "@outsider:ex", large to "@left:ex"), sdk.invitedUsers)
	}
}
