package org.briarproject.briar.android.contact

import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent.FLAG_IMMUTABLE
import android.content.Context
import android.content.Intent
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState.RUNNING
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorMessageType.TEXT
import org.briarproject.briar.api.connector.ConnectorRoomInvitationDecliner.PreparedDecline
import org.briarproject.briar.api.connector.ConnectorSources.MATRIX
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.matrix.MatrixRoomConnector
import org.briarproject.briar.matrix.MatrixRoomSnapshotClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = LifecycleApplication::class)
class MatrixInviteAlertDeclineTest {
	private val app = RuntimeEnvironment.getApplication() as LifecycleApplication
	private val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
	private val auth = mock(MatrixAuthSession::class.java)
	private val rooms = FakeRooms()
	private val connector = MatrixRoomConnector(rooms, auth, mock(), mock(), mock())
	private val writes = ArrayDeque<Runnable>()
	private val notifier = MatrixActiveNotifications(app, { writes.add(it) }) { it() }
	private val room = "!inv:example.org"

	private class FakeRooms : MatrixRoomSnapshotClient {
		var session: Any? = Any()
		val invited = LinkedHashSet<String>()
		val joined = LinkedHashSet<String>()
		var calls = 0
		var onDecline: (String) -> Boolean = { it !in joined && invited.remove(it) }

		override fun getJoinedRooms(limit: Int) =
			emptyList<org.briarproject.briar.matrix.MatrixRoomSnapshot>()

		override fun prepareDeclineInvitation(roomId: String): PreparedDecline? {
			val captured = session ?: return null
			return object : PreparedDecline {
				override fun isCurrent() = session === captured
				override fun decline() = isCurrent() && (++calls > 0) && onDecline(roomId)
			}
		}
	}

	@Before fun setUp() {
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(RUNNING)
		setAppAuth()
		notifier.onActivityResumed(Robolectric.buildActivity(Activity::class.java).get())
		startSession(rooms.session)
	}

	@After fun tearDown() {
		notifier.close()
		MatrixPostedNotifications.cancelAll()
	}

	private fun setAppAuth(signedIn: Boolean = true, locked: Boolean = false) {
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(signedIn)
		`when`(app.component.lockManager().isLocked).thenReturn(locked)
	}

	private fun setAuth(
		state: MatrixAuthState,
		error: RecoverableErrorDetail = RecoverableErrorDetail.NONE,
	) = `when`(auth.getSnapshot()).thenReturn(MatrixAuthSession.Snapshot(state, error))

	private fun startSession(session: Any?) {
		rooms.session = session
		setAuth(MatrixAuthState.READY)
		notifier.update(connector, session, emptyList()) { true }
	}

	private fun thread(id: String, invited: Boolean = true) =
		ConnectorThread(MATRIX, id, "Secret $id", 0, "Alice", false, TEXT, isInvited = invited)

	private fun post(vararg ids: String) {
		rooms.invited.addAll(ids)
		notifier.update(connector, rooms.session, ids.map { thread(it) }) { true }
	}

	private fun alert(id: String = room) = shadowOf(manager).getNotification("matrix-invite:$id", 0)
	private fun intent(id: String = room) =
		Intent(shadowOf(alert(id)!!.actions.single().actionIntent).savedIntent)

	private fun deliver(i: Intent) = MatrixNotificationActionReceiver().onReceive(app, i)
	private fun runWrites() = generateSequence { writes.removeFirstOrNull() }.forEach(Runnable::run)
	private fun tap(i: Intent) = deliver(i).also { runWrites() }

	@Test fun successDeclinesOnlyTargetRoomWithAuthenticatedPrivateAction() {
		post(room, "!keep:example.org")
		val notification = alert()!!
		assertEquals(listOf("Decline"), notification.actions.map { it.title.toString() })
		assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
		val extras = notification.extras.toString()
		assertFalse(extras.contains("Secret"))
		assertFalse(extras.contains("Alice"))
		assertFalse(extras.contains(room))
		val compat = createMatrixDeclineInviteAction(app, MATRIX_DECLINE_INVITE_ACTION_PREFIX, room)
		assertTrue(compat.isAuthenticationRequired)
		val pending = shadowOf(notification.actions.single().actionIntent)
		assertTrue(pending.isBroadcastIntent)
		assertTrue(pending.flags and FLAG_IMMUTABLE != 0)
		val receiver = android.content.ComponentName(app, MatrixNotificationActionReceiver::class.java)
		assertEquals(receiver, pending.savedIntent.component)
		assertFalse(app.packageManager.getReceiverInfo(receiver, 0).exported)
		notifier.close()
		deliver(intent())
		assertEquals(2, shadowOf(manager).allNotifications.size)
		runWrites()
		assertEquals(1, rooms.calls)
		assertFalse(room in rooms.invited)
		assertNull(alert())
		assertNotNull(alert("!keep:example.org"))
	}

	@Test fun failureAndExceptionKeepAlertAndAllowRetry() {
		post(room)
		val i = intent()
		rooms.onDecline = { false }
		tap(i)
		assertNotNull(alert())
		assertTrue(room in rooms.invited)
		rooms.onDecline = { throw IllegalStateException("decline failed") }
		tap(i)
		assertNotNull(alert())
		rooms.onDecline = { rooms.invited.remove(it) }
		tap(i)
		assertEquals(3, rooms.calls)
		assertNull(alert())
	}

	@Test fun lockedOrSignedOutAppBlocksDeclineUntilUnlocked() {
		post(room)
		val i = intent()
		setAppAuth(locked = true)
		tap(i)
		assertEquals(0, rooms.calls)
		assertNotNull(alert())
		setAppAuth(signedIn = false)
		tap(i)
		assertEquals(0, rooms.calls)
		assertNotNull(alert())
		setAppAuth()
		tap(i)
		assertEquals(1, rooms.calls)
		assertNull(alert())
	}

	@Test fun staleSessionDoesNotDeclineOrDismissNewSessionAlert() {
		post(room)
		val old = intent()
		setAuth(MatrixAuthState.RECOVERABLE_ERROR, RecoverableErrorDetail.SESSION_EXPIRED)
		tap(old)
		assertEquals(0, rooms.calls)
		assertNotNull(alert())
		setAuth(MatrixAuthState.READY)
		rooms.onDecline = {
			rooms.session = Any()
			true
		}
		tap(old)
		assertEquals(1, rooms.calls)
		assertNotNull(alert())
		rooms.onDecline = { rooms.invited.remove(it) }
		startSession(rooms.session)
		post(room)
		tap(old)
		assertEquals(1, rooms.calls)
		assertNotNull(alert())
	}

	@Test fun logoutCancelsAlertAndIgnoresQueuedAndLateBroadcasts() {
		post(room)
		val i = intent()
		deliver(i)
		rooms.session = null
		setAuth(MatrixAuthState.CREDENTIAL_ENTRY)
		MatrixPostedNotifications.cancelAll()
		assertEquals(0, shadowOf(manager).allNotifications.size)
		startSession(Any())
		post(room)
		runWrites()
		tap(i)
		assertEquals(0, rooms.calls)
		assertNotNull(alert())
	}

	@Test fun alreadyJoinedRoomNeverLeavesAndCancelsOnRefresh() {
		post(room)
		val i = intent()
		rooms.invited.remove(room)
		rooms.joined.add(room)
		tap(i)
		assertTrue(room in rooms.joined)
		assertNotNull(alert())
		notifier.update(connector, rooms.session, listOf(thread(room, invited = false))) { true }
		assertNull(alert())
		tap(i)
		assertEquals(1, rooms.calls)
	}

	@Test fun duplicateBroadcastDeclinesOnce() {
		post(room)
		val i = intent()
		deliver(i)
		deliver(i)
		runWrites()
		tap(i)
		assertEquals(1, rooms.calls)
		assertNull(alert())
	}

	@Test
	@Config(sdk = [21], application = LifecycleApplication::class)
	fun api21PostsAuthenticatedDeclineAndRespectsAppLock() {
		post(room)
		val notification = alert()!!
		assertEquals(listOf("Decline"), notification.actions.map { it.title.toString() })
		assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
		assertEquals(0, shadowOf(notification.actions.single().actionIntent).flags and FLAG_IMMUTABLE)
		val i = intent()
		setAppAuth(locked = true)
		tap(i)
		assertEquals(0, rooms.calls)
		assertEquals(1, shadowOf(manager).allNotifications.size)
		setAppAuth()
		tap(i)
		assertEquals(1, rooms.calls)
		assertEquals(0, shadowOf(manager).allNotifications.size)
	}
}
