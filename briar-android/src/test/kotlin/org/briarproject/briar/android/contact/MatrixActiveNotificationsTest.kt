package org.briarproject.briar.android.contact

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import org.briarproject.bramble.api.connection.ConnectionRegistry
import org.briarproject.bramble.api.contact.ContactManager
import org.briarproject.bramble.api.db.TransactionManager
import org.briarproject.bramble.api.event.EventBus
import org.briarproject.bramble.api.lifecycle.LifecycleManager
import org.briarproject.bramble.test.ImmediateExecutor
import org.briarproject.briar.R
import org.briarproject.briar.android.AndroidExecutorTestImpl
import org.briarproject.briar.android.connector.ConnectorConversationActivity
import org.briarproject.briar.android.navdrawer.NavDrawerActivity
import org.briarproject.briar.api.android.AndroidNotificationManager
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.LoadFailed
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.Success
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorRoomInvitationAccepter
import org.briarproject.briar.api.connector.ConnectorRoomInvitationDecliner
import org.briarproject.briar.api.connector.ConnectorRoomNotifications
import org.briarproject.briar.api.connector.ConnectorRoomNotifications.PreparedNotifications
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.api.conversation.ConversationManager
import org.briarproject.briar.api.identity.AuthorManager
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixActiveNotificationsTest {
	@Test fun nonMatrixRefreshDoesNotCheckSession() {
		val notifier =
			MatrixActiveNotifications(RuntimeEnvironment.getApplication(), ImmediateExecutor()) { it() }
		val connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.TELEGRAM)
		try {
			notifier.update(connector, Any(), emptyList()) { error("Unexpected session check") }
		} finally {
			notifier.close()
		}
	}

	private fun message(id: String, outgoing: Boolean = false) = ConnectorMessage(
		ConnectorSources.MATRIX,
		"room",
		id,
		1,
		outgoing,
		"",
		1,
		ConnectorMessageType.TEXT,
	)

	@Test fun baselineAndRepeatedEventsDoNotNotify() {
		val baseline = MatrixNotificationBaseline()
		val session = Any()
		val old = message("old")
		val incoming = message("new")
		assertTrue(baseline.update("room", session, listOf(old)).isEmpty())
		assertEquals(listOf(incoming), baseline.update("room", session, listOf(old, incoming)))
		assertTrue(baseline.update("room", session, listOf(old, incoming)).isEmpty())
		assertTrue(baseline.update("room", session, listOf(message("sent", true))).isEmpty())
		assertTrue(
			baseline.update(
				"room",
				session,
				listOf(
					message("older history").copy(sourceMessageOrder = 0),
				),
			).isEmpty(),
		)
		assertTrue(baseline.update("room", Any(), listOf(message("other account"))).isEmpty())
	}

	@Test fun sameTimestampReplayDoesNotNotifyAfterMoreThanTwoHundredEvents() {
		val baseline = MatrixNotificationBaseline()
		val session = Any()
		val initial = message("initial")
		assertTrue(baseline.update("room", session, listOf(initial)).isEmpty())
		val batch = (1..250).map { message("event-$it") }
		batch.chunked(50).forEach {
			assertEquals(it, baseline.update("room", session, it))
		}
		assertTrue(baseline.update("room", session, listOf(initial)).isEmpty())
		assertTrue(baseline.update("room", session, batch.take(50)).isEmpty())
		val newer = message("newer").copy(sourceMessageOrder = 2)
		assertEquals(listOf(newer), baseline.update("room", session, listOf(newer)))
		assertTrue(baseline.update("room", session, batch).isEmpty())
		assertTrue(baseline.update("room", session, listOf(newer)).isEmpty())
	}

	@Test fun openRoomAndPermissionSuppressNotifications() {
		assertTrue(shouldNotifyMatrixRoom("room", "other", true))
		assertFalse(shouldNotifyMatrixRoom("room", "room", true))
		assertFalse(shouldNotifyMatrixRoom("room", null, false))
	}

	@Test fun remoteEventPostsOnceAndMuteAndPermissionSuppress() {
		val app = RuntimeEnvironment.getApplication()
		val manager = app.getSystemService(NotificationManager::class.java)
		manager.createNotificationChannel(
			NotificationChannel(
				"contacts",
				"Messages",
				NotificationManager.IMPORTANCE_DEFAULT,
			),
		)
		val notifier = MatrixActiveNotifications(app, ImmediateExecutor()) { it() }
		val activity = Robolectric.buildActivity(Activity::class.java)
			.setup().get()
		notifier.onActivityResumed(activity)
		val connector = Mockito.mock(
			ReadOnlyConnector::class.java,
			Mockito.withSettings().extraInterfaces(
				ConnectorRoomNotifications::class.java,
			),
		)
		val prefs = Mockito.mock(
			PreparedNotifications::class.java,
		)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(
			(connector as ConnectorRoomNotifications)
				.prepareRoomNotifications("room"),
		).thenReturn(prefs)
		Mockito.`when`(prefs.isCurrent()).thenReturn(true)
		Mockito.`when`(prefs.readMuted()).thenReturn(false)
		val room = ConnectorThread(
			ConnectorSources.MATRIX,
			"room",
			"Room",
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
		)
		val session = Any()
		fun update(id: String) {
			Mockito.`when`(connector.getRecentMessageReadResult("room", 50))
				.thenReturn(
					Success(
						listOf(message(id)),
					),
				)
			notifier.update(connector, session, listOf(room)) { true }
		}
		try {
			update("baseline")
			assertEquals(0, manager.activeNotifications.size)
			update("remote")
			assertEquals(1, manager.activeNotifications.size)
			update("remote")
			assertEquals(1, manager.activeNotifications.size)
			Mockito.`when`(prefs.readMuted()).thenReturn(true)
			update("muted")
			assertEquals(1, manager.activeNotifications.size)
			Mockito.`when`(prefs.readMuted()).thenReturn(false)
			val conversation = Mockito.mock(
				org.briarproject.briar.android.connector.ConnectorConversationActivity::class.java,
			)
			Mockito.`when`(conversation.intent).thenReturn(
				android.content.Intent()
					.putExtra("connector.SOURCE_ID", ConnectorSources.MATRIX_ID)
					.putExtra("connector.THREAD_ID", "room"),
			)
			notifier.onActivityResumed(conversation)
			update("open-room")
			assertEquals(1, manager.activeNotifications.size)
			notifier.onActivityPaused(conversation)
			update("inactive")
			assertEquals(1, manager.activeNotifications.size)
			notifier.onActivityResumed(activity)
			Shadows.shadowOf(manager).setNotificationsEnabled(false)
			update("denied")
			assertEquals(1, manager.activeNotifications.size)
		} finally {
			notifier.close()
		}
	}

	@Test fun burstsCoalesceIntoOneCountedNotificationPerRoom() {
		val app = RuntimeEnvironment.getApplication()
		val manager = app.getSystemService(NotificationManager::class.java)
		manager.createNotificationChannel(
			NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_DEFAULT),
		)
		val notifier = MatrixActiveNotifications(app, ImmediateExecutor()) { it() }
		notifier.onActivityResumed(Robolectric.buildActivity(Activity::class.java).setup().get())
		val connector = Mockito.mock(
			ReadOnlyConnector::class.java,
			Mockito.withSettings().extraInterfaces(ConnectorRoomNotifications::class.java),
		)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		val rooms = listOf("room-a", "room-b", "room-c").map {
			ConnectorThread(
				ConnectorSources.MATRIX,
				it,
				"Secret title $it",
				0,
				"",
				false,
				ConnectorMessageType.TEXT,
			)
		}
		val muted = rooms[2].threadId
		rooms.forEach { room ->
			val prefs = Mockito.mock(PreparedNotifications::class.java)
			Mockito.`when`((connector as ConnectorRoomNotifications).prepareRoomNotifications(room.threadId))
				.thenReturn(prefs)
			Mockito.`when`(prefs.isCurrent()).thenReturn(true)
			Mockito.`when`(prefs.readMuted()).thenReturn(room.threadId == muted)
		}
		fun read(room: String, count: Int) {
			val events = (0..count).map {
				message("$room-$it").copy(text = "Secret body", sender = "Secret sender")
			}
			Mockito.`when`(connector.getRecentMessageReadResult(room, 50)).thenReturn(Success(events))
		}
		val session = Any()
		try {
			rooms.forEach { read(it.threadId, 0) }
			notifier.update(connector, session, rooms) { true }
			assertEquals(0, manager.activeNotifications.size)
			read("room-a", 3)
			read("room-b", 1)
			read("room-c", 2)
			notifier.update(connector, session, rooms) { true }

			val active = manager.activeNotifications.associateBy { it.tag }
			assertEquals(setOf("matrix:room-a", "matrix:room-b"), active.keys)
			assertEquals(
				"3 new Matrix messages.",
				active.getValue("matrix:room-a").notification.extras.getCharSequence("android.text").toString(),
			)
			assertEquals(
				"New Matrix message.",
				active.getValue("matrix:room-b").notification.extras.getCharSequence("android.text").toString(),
			)
			active.values.forEach {
				val text = it.notification.extras.toString()
				assertFalse(text.contains("Secret"))
				assertEquals(Notification.CATEGORY_MESSAGE, it.notification.category)
				assertFalse(text.contains("-1"))
			}
			listOf("room-a", "room-b").forEach { id ->
				active.getValue("matrix:$id").notification.contentIntent.send()
				val started = Shadows.shadowOf(app).nextStartedActivity
				assertEquals(id, started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
				assertEquals("matrix-room:$id", started.action)
			}
		} finally {
			notifier.close()
		}
	}

	@Test fun staleAndClosedRefreshesLeaveCurrentBaselineIntact() {
		val app = RuntimeEnvironment.getApplication()
		val manager = app.getSystemService(NotificationManager::class.java)
		manager.createNotificationChannel(
			NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_DEFAULT),
		)
		var scheduled = 0
		val notifier = MatrixActiveNotifications(app, ImmediateExecutor()) {
			scheduled++
			it()
		}
		notifier.onActivityResumed(Robolectric.buildActivity(Activity::class.java).setup().get())
		val connector = Mockito.mock(
			ReadOnlyConnector::class.java,
			Mockito.withSettings().extraInterfaces(ConnectorRoomNotifications::class.java),
		)
		val prefs = Mockito.mock(PreparedNotifications::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`((connector as ConnectorRoomNotifications).prepareRoomNotifications("room"))
			.thenReturn(prefs)
		Mockito.`when`(prefs.isCurrent()).thenReturn(true)
		Mockito.`when`(prefs.readMuted()).thenReturn(false)
		val room = ConnectorThread(
			ConnectorSources.MATRIX,
			"room",
			"Room",
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
		)
		val session1 = Any()
		val session2 = Any()
		Mockito.`when`(connector.getRecentMessageReadResult("room", 50))
			.thenReturn(Success(listOf(message("baseline"))))
		try {
			notifier.update(connector, session2, listOf(room)) { true }
			Mockito.clearInvocations(connector)
			notifier.update(connector, session1, listOf(room)) { false }
			Mockito.verify(connector, Mockito.never()).getRecentMessageReadResult("room", 50)

			var current = true
			Mockito.`when`(connector.getRecentMessageReadResult("room", 50)).thenAnswer {
				current = false
				Success(listOf(message("stale")))
			}
			notifier.update(connector, session1, listOf(room)) { current }
			assertEquals(0, scheduled)
			Mockito.`when`(connector.getRecentMessageReadResult("room", 50))
				.thenReturn(Success(listOf(message("baseline"), message("incoming"))))
			notifier.update(connector, session2, listOf(room)) { true }
			assertEquals(1, manager.activeNotifications.size)
			assertEquals(1, scheduled)
		} finally {
			notifier.close()
		}
		Mockito.clearInvocations(connector)
		notifier.update(connector, session2, listOf(room)) { true }
		Mockito.verify(connector, Mockito.never()).getRecentMessageReadResult("room", 50)
		assertEquals(1, scheduled)
	}

	@Test fun resumingARoomCancelsOnlyItsPostedAlert() {
		val app = RuntimeEnvironment.getApplication()
		val manager = app.getSystemService(NotificationManager::class.java)
		manager.createNotificationChannel(
			NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_DEFAULT),
		)
		val alert = Notification.Builder(app, "contacts")
			.setSmallIcon(R.drawable.notification_private_message)
			.build()
		listOf("room-a", "room-b").forEach { MatrixPostedNotifications.post(app, it, alert) }
		// Neither a Briar alert nor a Matrix tag from an earlier process is tracked.
		manager.notify(7, alert)
		manager.notify("matrix:room-earlier", 0, alert)
		fun tags() = manager.activeNotifications.map { it.tag }.toSet()
		val conversation = Mockito.mock(ConnectorConversationActivity::class.java)
		fun resume(source: String, room: String) {
			Mockito.`when`(conversation.intent).thenReturn(
				Intent()
					.putExtra(ConnectorConversationActivity.SOURCE_ID, source)
					.putExtra(ConnectorConversationActivity.THREAD_ID, room),
			)
			MatrixPostedNotifications.onActivityResumed(conversation)
		}

		resume(ConnectorSources.TELEGRAM.id, "room-a")
		resume(ConnectorSources.MATRIX_ID, "room-earlier")
		assertEquals(setOf(null, "matrix:room-a", "matrix:room-b", "matrix:room-earlier"), tags())
		resume(ConnectorSources.MATRIX_ID, "room-a")
		assertEquals(setOf(null, "matrix:room-b", "matrix:room-earlier"), tags())
		// onNewIntent replaces the intent before the activity resumes again.
		resume(ConnectorSources.MATRIX_ID, "room-b")
		assertEquals(setOf(null, "matrix:room-earlier"), tags())
	}

	@Test fun refreshCancelsAPostedAlertOnlyForAKnownZeroUnreadCount() {
		val app = RuntimeEnvironment.getApplication()
		val manager = app.getSystemService(NotificationManager::class.java)
		manager.createNotificationChannel(
			NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_DEFAULT),
		)
		val alert = Notification.Builder(app, "contacts")
			.setSmallIcon(R.drawable.notification_private_message)
			.build()
		MatrixPostedNotifications.post(app, "room", alert)
		// A room this process never alerted for is left alone.
		manager.notify("matrix:silent", 0, alert)
		val notifier = MatrixActiveNotifications(app, ImmediateExecutor()) { it() }
		val connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		val read = Success(listOf(message("seen")))
		Mockito.`when`(connector.getRecentMessageReadResult("room", 50)).thenReturn(read)
		Mockito.`when`(connector.getRecentMessageReadResult("silent", 50)).thenReturn(read)
		val session = Any()
		fun refresh(unread: Int?, isCurrent: () -> Boolean = { true }) {
			val threads = listOf("room", "silent").map {
				ConnectorThread(
					ConnectorSources.MATRIX,
					it,
					"Room",
					0,
					"",
					false,
					ConnectorMessageType.TEXT,
					unreadCount = unread,
				)
			}
			notifier.update(connector, session, threads, isCurrent)
		}
		fun tags() = manager.activeNotifications.map { it.tag }.toSet()
		val both = setOf("matrix:room", "matrix:silent")

		try {
			refresh(2)
			refresh(null)
			assertEquals(both, tags())
			Mockito.`when`(connector.getRecentMessageReadResult("room", 50)).thenReturn(LoadFailed)
			refresh(0)
			assertEquals(both, tags())
			// The session is replaced while the messages are being read.
			var current = true
			Mockito.`when`(connector.getRecentMessageReadResult("room", 50)).thenAnswer {
				current = false
				read
			}
			refresh(0) { current }
			assertEquals(both, tags())
			Mockito.`when`(connector.getRecentMessageReadResult("room", 50)).thenReturn(read)
			refresh(0)
			assertEquals(setOf("matrix:silent"), tags())
		} finally {
			notifier.close()
		}
	}

	@Test fun sourceQualifiedNotificationIntentStructureAndNoContentExposure() {
		val app = RuntimeEnvironment.getApplication()
		val intent = createMatrixRoomNotificationIntent(app, "!room1:example.org", "Room One")

		assertEquals(ConnectorConversationActivity::class.java.name, intent.component?.className)
		assertEquals("matrix-room:!room1:example.org", intent.action)
		assertEquals(Intent.FLAG_ACTIVITY_CLEAR_TOP, intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP)
		assertEquals(
			ConnectorSources.MATRIX_ID,
			intent.getStringExtra(ConnectorConversationActivity.SOURCE_ID),
		)
		assertEquals("!room1:example.org", intent.getStringExtra(ConnectorConversationActivity.THREAD_ID))
		assertEquals("Room One", intent.getStringExtra(ConnectorConversationActivity.THREAD_TITLE))

		// Privacy: Event content/text must not be exposed in intent extras
		assertFalse(intent.hasExtra(Intent.EXTRA_TEXT))
		assertFalse(intent.hasExtra("text"))
		assertFalse(intent.hasExtra("message"))
	}

	@Test fun matrixRoomPendingIntentConfiguresTaskStackAndDistinctRequestCode() {
		val app = RuntimeEnvironment.getApplication()
		val pending1 = createMatrixRoomPendingIntent(app, "!roomA:example.org", "Room A")
		val pending2 = createMatrixRoomPendingIntent(app, "!roomB:example.org", "Room B")

		assertNotNull(pending1)
		assertNotNull(pending2)
	}

	@Test fun tapNotificationFromActiveAppOpensCorrectRoom() {
		val app = RuntimeEnvironment.getApplication()
		val manager = app.getSystemService(NotificationManager::class.java)
		manager.createNotificationChannel(
			NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_DEFAULT),
		)
		val notifier = MatrixActiveNotifications(app, ImmediateExecutor()) { it() }
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		notifier.onActivityResumed(activity)

		val connector = Mockito.mock(
			ReadOnlyConnector::class.java,
			Mockito.withSettings().extraInterfaces(ConnectorRoomNotifications::class.java),
		)
		val prefs = Mockito.mock(PreparedNotifications::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`((connector as ConnectorRoomNotifications).prepareRoomNotifications("room"))
			.thenReturn(prefs)
		Mockito.`when`(prefs.isCurrent()).thenReturn(true)
		Mockito.`when`(prefs.readMuted()).thenReturn(false)
		val room = ConnectorThread(
			ConnectorSources.MATRIX,
			"room",
			"Alpha Room",
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
		)
		val session = Any()
		Mockito.`when`(connector.getRecentMessageReadResult("room", 50))
			.thenReturn(Success(listOf(message("msg-1"))))

		try {
			// Baseline then incoming
			notifier.update(connector, session, listOf(room)) { true }
			Mockito.`when`(connector.getRecentMessageReadResult("room", 50))
				.thenReturn(Success(listOf(message("msg-1"), message("msg-2"))))
			notifier.update(connector, session, listOf(room)) { true }

			assertEquals(1, manager.activeNotifications.size)
			val notification = manager.activeNotifications.first().notification
			assertNotNull(notification.contentIntent)

			// Tap while app is active
			notification.contentIntent.send()

			val started = Shadows.shadowOf(app).nextStartedActivity
			assertNotNull(started)
			assertEquals(ConnectorConversationActivity::class.java.name, started.component?.className)
			assertEquals("matrix", started.getStringExtra(ConnectorConversationActivity.SOURCE_ID))
			assertEquals("room", started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
			assertEquals("Alpha Room", started.getStringExtra(ConnectorConversationActivity.THREAD_TITLE))
			assertEquals("matrix-room:room", started.action)

			// Privacy check: message body is not in notification extras or intent
			assertFalse(started.hasExtra("text"))
			assertFalse(started.hasExtra(Intent.EXTRA_TEXT))
		} finally {
			notifier.close()
		}
	}

	@Test fun tapNotificationFromStoppedActivityOpensCorrectRoom() {
		val app = RuntimeEnvironment.getApplication()
		val manager = app.getSystemService(NotificationManager::class.java)
		manager.createNotificationChannel(
			NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_DEFAULT),
		)
		val notifier = MatrixActiveNotifications(app, ImmediateExecutor()) { it() }
		val activityController = Robolectric.buildActivity(Activity::class.java).setup()
		notifier.onActivityResumed(activityController.get())

		val connector = Mockito.mock(
			ReadOnlyConnector::class.java,
			Mockito.withSettings().extraInterfaces(ConnectorRoomNotifications::class.java),
		)
		val prefs = Mockito.mock(PreparedNotifications::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`((connector as ConnectorRoomNotifications).prepareRoomNotifications("room"))
			.thenReturn(prefs)
		Mockito.`when`(prefs.isCurrent()).thenReturn(true)
		Mockito.`when`(prefs.readMuted()).thenReturn(false)
		val room = ConnectorThread(
			ConnectorSources.MATRIX,
			"room",
			"Beta Room",
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
		)
		val session = Any()
		Mockito.`when`(connector.getRecentMessageReadResult("room", 50))
			.thenReturn(Success(listOf(message("msg-init"))))

		try {
			notifier.update(connector, session, listOf(room)) { true }
			Mockito.`when`(connector.getRecentMessageReadResult("room", 50))
				.thenReturn(Success(listOf(message("msg-init"), message("msg-new"))))
			notifier.update(connector, session, listOf(room)) { true }

			assertEquals(1, manager.activeNotifications.size)
			val notification = manager.activeNotifications.first().notification

			// Activity transitions to STOPPED state
			activityController.stop()

			// Tap from stopped activity
			notification.contentIntent.send()

			val started = Shadows.shadowOf(app).nextStartedActivity
			assertNotNull(started)
			assertEquals(ConnectorConversationActivity::class.java.name, started.component?.className)
			assertEquals("matrix", started.getStringExtra(ConnectorConversationActivity.SOURCE_ID))
			assertEquals("room", started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
			assertEquals("Beta Room", started.getStringExtra(ConnectorConversationActivity.THREAD_TITLE))
			assertEquals("matrix-room:room", started.action)
		} finally {
			notifier.close()
		}
	}

	private fun contactsNotificationManager(app: Application): NotificationManager =
		app.getSystemService(NotificationManager::class.java).apply {
			createNotificationChannel(
				NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_DEFAULT),
			)
		}

	private fun invitation(
		id: String,
		title: String = "Secret Room $id",
		preview: String = "Alice invited you",
	) = ConnectorThread(
		ConnectorSources.MATRIX,
		id,
		title,
		0,
		preview,
		false,
		ConnectorMessageType.TEXT,
		isInvited = true,
	)

	private fun invitations(vararg ids: String) = ids.map { invitation(it) }

	@Test fun newInvitationAlertsOnceWithoutRoomOrSenderNamesAndTapOpensHarbor() {
		val app = RuntimeEnvironment.getApplication()
		val manager = contactsNotificationManager(app)
		var scheduled = 0
		val notifier = MatrixActiveNotifications(app, ImmediateExecutor()) {
			scheduled++
			it()
		}
		val activityController = Robolectric.buildActivity(Activity::class.java).setup()
		notifier.onActivityResumed(activityController.get())
		val connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		val session = Any()
		val initial = invitation("!inv-initial:example.org", "Existing Secret", "Bob invited you")
		val incoming = invitation("!inv-new:example.org", "Secret Board Room", "Alice invited you")
		try {
			notifier.update(connector, session, listOf(initial)) { true }
			assertEquals(0, manager.activeNotifications.size)
			assertEquals(0, scheduled)

			notifier.update(connector, session, listOf(initial, incoming)) { true }
			assertEquals(1, scheduled)
			val active = manager.activeNotifications
			assertEquals(1, active.size)
			assertEquals("matrix-invite:!inv-new:example.org", active.single().tag)
			val notification = active.single().notification
			assertEquals(
				app.getString(R.string.app_name),
				notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString(),
			)
			assertEquals(
				"New Matrix room invitation.",
				notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
			)
			val serializedExtras = notification.extras.toString()
			assertFalse(serializedExtras.contains("Secret Board Room"))
			assertFalse(serializedExtras.contains("Alice"))
			assertFalse(serializedExtras.contains("!inv-new:example.org"))

			// Repeat refresh must not re-alert.
			notifier.update(connector, session, listOf(initial, incoming)) { true }
			assertEquals(1, scheduled)
			assertEquals(1, manager.activeNotifications.size)

			// Tapping opens Harbor's inbox without exposing room or sender details.
			activityController.stop()
			notification.contentIntent.send()
			val started = Shadows.shadowOf(app).nextStartedActivity
			assertNotNull(started)
			assertEquals(NavDrawerActivity::class.java.name, started.component?.className)
			assertEquals(MATRIX_INVITATION_ACTION, started.action)
			assertEquals(NavDrawerActivity.CONTACT_URI, started.data)
			assertEquals(
				Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
				started.flags and (Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
			)
			assertEquals(null, started.extras)
		} finally {
			notifier.close()
			MatrixPostedNotifications.cancelAll()
		}
	}

	@Test fun acceptedInvitationCancelsItsAlertWhileOmittedInvitationsDoNotReAlertOnReturn() {
		val app = RuntimeEnvironment.getApplication()
		val manager = contactsNotificationManager(app)
		var scheduled = 0
		val notifier = MatrixActiveNotifications(app, ImmediateExecutor()) {
			scheduled++
			it()
		}
		notifier.onActivityResumed(Robolectric.buildActivity(Activity::class.java).setup().get())
		val connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(connector.getRecentMessageReadResult("inv-accept", 50))
			.thenReturn(Success(listOf(message("initial"))))
		val unrelated = Notification.Builder(app, "contacts")
			.setSmallIcon(R.drawable.notification_private_message)
			.build()
		manager.notify(7, unrelated)
		manager.notify("matrix-invite:earlier", 0, unrelated)
		val session = Any()
		fun tags() = manager.activeNotifications.map { it.tag }.toSet()
		try {
			notifier.update(connector, session, invitations("inv-initial")) { true }
			notifier.update(
				connector,
				session,
				invitations("inv-initial", "inv-accept", "inv-omitted", "inv-keep"),
			) { true }
			assertEquals(1, scheduled)
			assertEquals(
				setOf(
					null,
					"matrix-invite:earlier",
					"matrix-invite:inv-accept",
					"matrix-invite:inv-omitted",
					"matrix-invite:inv-keep",
				),
				tags(),
			)

			// Joining cancels its invite alert; omitting an invitation from a partial or empty
			// snapshot neither cancels its posted alert nor forgets it from the session baseline.
			val acceptedRoom = invitation("inv-accept").copy(isInvited = false)
			notifier.update(connector, session, listOf(acceptedRoom, invitation("inv-keep"))) { true }
			assertEquals(
				setOf(null, "matrix-invite:earlier", "matrix-invite:inv-omitted", "matrix-invite:inv-keep"),
				tags(),
			)

			notifier.update(connector, session, emptyList()) { true }
			assertEquals(
				setOf(null, "matrix-invite:earlier", "matrix-invite:inv-omitted", "matrix-invite:inv-keep"),
				tags(),
			)

			// Returning seen invitations stay silent; only a genuinely unseen invitation alerts.
			notifier.update(
				connector,
				session,
				invitations("inv-initial", "inv-omitted", "inv-keep"),
			) { true }
			assertEquals(1, scheduled)
			assertEquals(
				setOf(null, "matrix-invite:earlier", "matrix-invite:inv-omitted", "matrix-invite:inv-keep"),
				tags(),
			)

			notifier.update(
				connector,
				session,
				invitations("inv-initial", "inv-omitted", "inv-keep", "inv-fresh"),
			) { true }
			assertEquals(2, scheduled)
			assertEquals(
				setOf(
					null,
					"matrix-invite:earlier",
					"matrix-invite:inv-omitted",
					"matrix-invite:inv-keep",
					"matrix-invite:inv-fresh",
				),
				tags(),
			)
		} finally {
			notifier.close()
			MatrixPostedNotifications.cancelAll()
		}
	}

	@Test fun confirmedAcceptOrDeclineCancelsOnlyItsPostedInviteAlert() {
		val app = RuntimeEnvironment.getApplication()
		val manager = contactsNotificationManager(app)
		val alert = Notification.Builder(app, "contacts")
			.setSmallIcon(R.drawable.notification_private_message)
			.build()
		listOf("inv-accept", "inv-decline", "inv-keep").forEach {
			MatrixPostedNotifications.postInvite(app, it, alert)
		}
		manager.notify(7, alert)
		manager.notify("matrix-invite:earlier", 0, alert)
		val connector = Mockito.mock(
			ReadOnlyConnector::class.java,
			Mockito.withSettings().extraInterfaces(
				ConnectorRoomInvitationAccepter::class.java,
				ConnectorRoomInvitationDecliner::class.java,
			),
		)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(connector.isEnabled()).thenReturn(true)
		Mockito.`when`(connector.isAuthorized()).thenReturn(true)
		Mockito.`when`(connector.getRecentThreads(20)).thenReturn(emptyList())
		val vm = ContactListViewModel(
			app,
			ImmediateExecutor(),
			Mockito.mock(LifecycleManager::class.java),
			Mockito.mock(TransactionManager::class.java),
			AndroidExecutorTestImpl(ImmediateExecutor()),
			Mockito.mock(ContactManager::class.java),
			Mockito.mock(AuthorManager::class.java),
			Mockito.mock(ConversationManager::class.java),
			Mockito.mock(ConnectionRegistry::class.java),
			Mockito.mock(EventBus::class.java),
			Mockito.mock(AndroidNotificationManager::class.java),
			object : ConnectorRegistry {
				override val connectors = listOf(connector)
			},
			ImmediateExecutor(),
			Mockito.mock(MatrixAuthSession::class.java),
			Mockito.mock(android.content.SharedPreferences::class.java),
		)
		val declineItem = GenericConnectorInboxThreadItem(invitation("inv-decline"))
		val acceptItem = GenericConnectorInboxThreadItem(invitation("inv-accept"))
		fun tags() = manager.activeNotifications.map { it.tag }.toSet()
		val all = setOf(
			null,
			"matrix-invite:earlier",
			"matrix-invite:inv-accept",
			"matrix-invite:inv-decline",
			"matrix-invite:inv-keep",
		)
		try {
			val failedDecline = Mockito.mock(ConnectorRoomInvitationDecliner.PreparedDecline::class.java)
			Mockito.`when`(failedDecline.isCurrent()).thenReturn(true)
			Mockito.`when`(failedDecline.decline()).thenReturn(false)
			Mockito.`when`(
				(connector as ConnectorRoomInvitationDecliner).prepareDeclineInvitation("inv-decline"),
			).thenReturn(failedDecline)
			val results = mutableListOf<Boolean>()
			vm.declineInvitation(vm.prepareDeclineInvitation(declineItem)!!) { results.add(it) }
			assertEquals(listOf(false), results)
			assertEquals(all, tags())

			val confirmedDecline =
				Mockito.mock(ConnectorRoomInvitationDecliner.PreparedDecline::class.java)
			Mockito.`when`(confirmedDecline.isCurrent()).thenReturn(true)
			Mockito.`when`(confirmedDecline.decline()).thenReturn(true)
			Mockito.`when`(connector.prepareDeclineInvitation("inv-decline"))
				.thenReturn(confirmedDecline)
			vm.declineInvitation(vm.prepareDeclineInvitation(declineItem)!!) { results.add(it) }
			assertEquals(listOf(false, true), results)
			assertEquals(
				setOf(null, "matrix-invite:earlier", "matrix-invite:inv-accept", "matrix-invite:inv-keep"),
				tags(),
			)

			val confirmedAccept =
				Mockito.mock(ConnectorRoomInvitationAccepter.PreparedAccept::class.java)
			Mockito.`when`(confirmedAccept.isCurrent()).thenReturn(true)
			Mockito.`when`(confirmedAccept.accept()).thenReturn(true)
			Mockito.`when`(
				(connector as ConnectorRoomInvitationAccepter).prepareAcceptInvitation("inv-accept"),
			).thenReturn(confirmedAccept)
			vm.acceptInvitation(vm.prepareAcceptInvitation(acceptItem)!!) { results.add(it) }
			assertEquals(listOf(false, true, true), results)
			assertEquals(setOf(null, "matrix-invite:earlier", "matrix-invite:inv-keep"), tags())
		} finally {
			MatrixPostedNotifications.cancelAll()
		}
	}

	@Test fun invitationAlertsRespectSessionChangeSignOutAndDeniedPermission() {
		val app = RuntimeEnvironment.getApplication()
		val manager = contactsNotificationManager(app)
		val notifier = MatrixActiveNotifications(app, ImmediateExecutor()) { it() }
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		notifier.onActivityResumed(activity)
		val connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		val session1 = Any()
		val session2 = Any()
		fun tags() = manager.activeNotifications.map { it.tag }.toSet()
		try {
			notifier.update(connector, session1, emptyList()) { true }
			notifier.update(connector, session1, invitations("inv-a")) { true }
			assertEquals(setOf("matrix-invite:inv-a"), tags())

			// Sign-out cancels posted invite alerts.
			MatrixPostedNotifications.cancelAll()
			assertEquals(emptySet<String?>(), tags())

			notifier.update(connector, session1, invitations("inv-a", "inv-b")) { true }
			assertEquals(setOf("matrix-invite:inv-b"), tags())

			// Stale refresh must not clear or mutate the active session's state.
			notifier.update(connector, session2, emptyList()) { false }
			assertEquals(setOf("matrix-invite:inv-b"), tags())

			// Session change cancels prior invite alerts and keeps the first snapshot silent.
			notifier.update(connector, session2, invitations("inv-b", "inv-c")) { true }
			assertEquals(emptySet<String?>(), tags())

			// Inactive app and denied permission suppress alerts without retroactive spam.
			notifier.onActivityPaused(activity)
			notifier.update(connector, session2, invitations("inv-b", "inv-c", "inv-inactive")) { true }
			assertEquals(emptySet<String?>(), tags())

			notifier.onActivityResumed(activity)
			Shadows.shadowOf(manager).setNotificationsEnabled(false)
			notifier.update(connector, session2, invitations("inv-b", "inv-c", "inv-denied")) { true }
			assertEquals(emptySet<String?>(), tags())

			Shadows.shadowOf(manager).setNotificationsEnabled(true)
			notifier.update(connector, session2, invitations("inv-b", "inv-c", "inv-denied")) { true }
			assertEquals(emptySet<String?>(), tags())

			notifier.update(
				connector,
				session2,
				invitations("inv-b", "inv-c", "inv-denied", "inv-ok"),
			) { true }
			assertEquals(setOf("matrix-invite:inv-ok"), tags())
		} finally {
			notifier.close()
			MatrixPostedNotifications.cancelAll()
		}
	}

	@Test fun conversationActivityFallbackToInboxSafelyNavigates() {
		val app = RuntimeEnvironment.getApplication()
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		val intent = createMatrixRoomNotificationIntent(app, "!room:example.org", "Test Room")
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent).get()

		activity.fallbackToInbox()

		assertTrue(activity.isFinishing)
		val started = Shadows.shadowOf(activity).nextStartedActivity
		assertNotNull(started)
		assertEquals(NavDrawerActivity::class.java.name, started.component?.className)
		assertEquals(
			Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
			started.flags and (Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
		)
	}
}
