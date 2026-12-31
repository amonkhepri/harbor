package org.briarproject.briar.android.matrix

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import org.briarproject.bramble.api.system.Clock
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.contact.MatrixPostedNotifications
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient
import org.briarproject.briar.matrix.MatrixAuthSessionImpl
import org.briarproject.briar.matrix.MatrixRoomConnector
import org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.Membership
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import org.robolectric.util.ReflectionHelpers.callInstanceMethod

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixMarkAllReadTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()
	private val session = MatrixAuthSessionImpl(
		object : MatrixHomeserverDiscoveryClient {
			override fun discover(serverName: String) =
				MatrixHomeserverDiscoveryClient.DiscoveryResult.Resolved("https://matrix.example.org")
		},
		client,
	)
	private val connector =
		MatrixRoomConnector(client, session, client, client, mock(Clock::class.java))

	@Before fun rooms() {
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec("!a:example.org", unreadMessagesCount = 2uL),
			FakeRoomSpec("!b:example.org", unreadMessagesCount = 1uL),
			FakeRoomSpec("!c:example.org"), // unread state unknown
			FakeRoomSpec("!read:example.org", unreadMessagesCount = 0uL),
			FakeRoomSpec("!marked:example.org", unreadMessagesCount = 0uL),
			FakeRoomSpec("!space:example.org", isSpace = true, unreadMessagesCount = 1uL),
			FakeRoomSpec("!invite:example.org", membership = Membership.INVITED),
		)
		FakeMatrixSdkState.markedUnreadRooms["!marked:example.org"] = true
	}

	@After fun reset() {
		MatrixPostedNotifications.cancelAll()
		client.close()
		FakeMatrixSdkState.reset()
	}

	private fun signIn() {
		session.start()
		session.submitHomeserver("example.org")
		session.submitCredentials("alice", "password")
	}

	@Test fun `marks only unread joined rooms and carries on past a failure`() {
		assertNull(connector.prepareMarkAllRead())
		signIn()
		FakeMatrixSdkState.markAsReadFailingRooms.add("!a:example.org")
		val read = mutableListOf<String>()
		assertFalse(connector.prepareMarkAllRead()!!.markAllRead { read.add(it) })
		assertEquals(4, FakeMatrixSdkState.markAsReadCallCount)
		assertEquals(
			listOf("!b:example.org", "!c:example.org", "!read:example.org", "!marked:example.org"),
			read,
		)
		assertEquals(false, FakeMatrixSdkState.markedUnreadRooms["!marked:example.org"])
	}

	@Test fun `work queued before sign out writes nothing`() {
		signIn()
		val queued = connector.prepareMarkAllRead()!!
		session.logout()
		signIn()
		assertFalse(queued.markAllRead { error("nothing was read") })
		assertEquals(0, FakeMatrixSdkState.markAsReadCallCount)
		assertTrue(connector.prepareMarkAllRead()!!.markAllRead {})
	}

	@Test fun `confirmation survives rotation, ignores repeat taps and clears read alerts`() {
		signIn()
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val queue = ArrayDeque<Runnable>()
		val model = MatrixSetupViewModel(
			session,
			{ queue.add(it) },
			enabled = true,
			prepareMarkAllRead = connector::prepareMarkAllRead,
		)
		fun runQueued() {
			while (queue.isNotEmpty()) queue.removeFirst().run()
			shadowOf(Looper.getMainLooper()).idle()
		}
		fun show(): MatrixSetupActivity {
			val activity = Robolectric.buildActivity(MatrixSetupActivity::class.java).get()
			activity.setTheme(R.style.BriarTheme)
			activity.bindSetupUi(model)
			model.state.observeForever {
				callInstanceMethod<Unit>(activity, "render", from(MatrixSetupState::class.java, it))
			}
			return activity
		}
		val manager = app.getSystemService(NotificationManager::class.java)!!
		manager.createNotificationChannel(
			NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_DEFAULT),
		)
		val alert = Notification.Builder(app, "contacts")
			.setSmallIcon(R.drawable.notification_private_message)
			.build()
		listOf("!a:example.org", "!b:example.org").forEach {
			MatrixPostedNotifications.post(app, it, alert)
		}
		manager.notify("briar-or-telegram", 0, alert)
		model.start()
		runQueued()
		FakeMatrixSdkState.markAsReadFailingRooms.add("!a:example.org")

		model.markAllRead()
		val activity = show()
		val button = activity.findViewById<Button>(R.id.matrixMarkAllRead)
		val status = activity.findViewById<TextView>(R.id.matrixStatus)
		assertEquals(app.getString(R.string.matrix_marking_all_read), status.text.toString())
		assertFalse(button.isEnabled)
		model.markAllRead()
		assertEquals(1, queue.size)
		runQueued()
		val failed = app.getString(R.string.matrix_mark_all_read_failed)
		assertEquals(failed, status.text.toString())
		assertEquals(
			setOf("matrix:!a:example.org", "briar-or-telegram"),
			manager.activeNotifications.map { it.tag }.toSet(),
		)

		// A recreated screen keeps the outcome, and a retry finishes the job.
		val rotated = show()
		val rotatedStatus = rotated.findViewById<TextView>(R.id.matrixStatus)
		assertEquals(failed, rotatedStatus.text.toString())
		FakeMatrixSdkState.markAsReadFailingRooms.clear()
		model.markAllRead()
		runQueued()
		assertEquals(app.getString(R.string.matrix_all_read), rotatedStatus.text.toString())
		assertEquals(
			listOf("briar-or-telegram"),
			manager.activeNotifications.map { it.tag },
		)
		model.logout(true)
		runQueued()
		assertEquals(Button.GONE, rotated.findViewById<Button>(R.id.matrixMarkAllRead).visibility)
	}
}
