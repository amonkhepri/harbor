package org.briarproject.briar.android.contact

import android.app.Application
import android.content.SharedPreferences
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import org.briarproject.bramble.api.connection.ConnectionRegistry
import org.briarproject.bramble.api.contact.ContactManager
import org.briarproject.bramble.api.db.TransactionManager
import org.briarproject.bramble.api.event.EventBus
import org.briarproject.bramble.api.lifecycle.LifecycleManager
import org.briarproject.bramble.api.system.AndroidExecutor
import org.briarproject.bramble.test.ImmediateExecutor
import org.briarproject.bramble.test.SettableClock
import org.briarproject.briar.android.viewmodel.LiveDataTestUtil.getOrAwaitValue
import org.briarproject.briar.api.android.AndroidNotificationManager
import org.briarproject.briar.api.conversation.ConversationManager
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.api.identity.AuthorManager
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.ACCOUNT_UNAVAILABLE
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.LOAD_FAILED
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.NONE
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.matrix.MatrixAuthSessionImpl
import org.briarproject.briar.matrix.MatrixRoomConnector
import org.briarproject.briar.matrix.MatrixStoreConfiguration
import org.briarproject.briar.matrix.MatrixStoreConfigurationProvider
import org.briarproject.briar.matrix.DirectMatrixClientSessionDelegateFactory
import org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient
import org.briarproject.briar.R
import org.briarproject.briar.android.AndroidExecutorTestImpl
import org.briarproject.briar.api.connector.ConnectorRoomNotifications
import org.briarproject.briar.api.connector.ConnectorRoomNotifications.PreparedNotifications
import org.briarproject.briar.api.connector.ConnectorRoomObserver
import org.briarproject.briar.api.connector.ConnectorRoomObserver.RoomSubscription
import org.briarproject.briar.api.connector.ConnectorUnreadMarker
import org.briarproject.briar.api.connector.ConnectorUnreadMarker.PreparedMarkUnread
import org.briarproject.briar.api.connector.ConnectorReadMarker
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixAuthSession.Snapshot
import org.junit.After
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.FakeTimelineEventSpec
import org.matrix.rustcomponents.sdk.NotificationSettings
import org.matrix.rustcomponents.sdk.RoomNotificationMode
import org.matrix.rustcomponents.sdk.RoomNotificationMode.ALL_MESSAGES
import org.matrix.rustcomponents.sdk.RoomNotificationMode.MUTE
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.withSettings
import org.junit.rules.TemporaryFolder
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class ContactListViewModelTest {

	@get:Rule
	val testRule = InstantTaskExecutorRule()

	@get:Rule
	val testFolder = TemporaryFolder()

	@After
	fun resetSdk() {
		FakeMatrixSdkState.reset()
		NotificationSettings.modes.clear()
	}

	@Test
	fun `each chosen source filter is restored before the first load`() {
		val matrix = connector(ConnectorSources.MATRIX, connectorThread(ConnectorSources.MATRIX))
		val telegram = connector(ConnectorSources.TELEGRAM, connectorThread())
		val preferences = fakePreferences()
		for (filter in listOf(
			InboxSourceFilter.Matrix,
			InboxSourceFilter.Telegram,
			InboxSourceFilter.Briar,
			InboxSourceFilter.All,
		)) {
			createViewModel(matrix, telegram, preferences = preferences).setSourceFilter(filter)
			val restarted = createViewModel(matrix, telegram, preferences = preferences)
			assertEquals(filter, restarted.sourceFilter.value)
		}
		verify(matrix, never()).getRecentThreads(20)
	}

	@Test
	fun `unknown or disabled stored source filter falls back to all`() {
		val matrix = connector(ConnectorSources.MATRIX, connectorThread(ConnectorSources.MATRIX))
		val telegram = connector(ConnectorSources.TELEGRAM, connectorThread())
		fun restored(id: String) =
			createViewModel(matrix, telegram, preferences = fakePreferences(id)).sourceFilter.value
		assertEquals(InboxSourceFilter.All, restored("unknown"))
		`when`(matrix.isEnabled()).thenReturn(false)
		assertEquals(InboxSourceFilter.All, restored(ConnectorSources.MATRIX_ID))
		assertEquals(InboxSourceFilter.Telegram, restored(ConnectorSources.TELEGRAM_ID))
		`when`(telegram.isEnabled()).thenReturn(false)
		assertEquals(InboxSourceFilter.All, restored(ConnectorSources.TELEGRAM_ID))
	}

	@Test
	fun `rejected invitation actions report failure and permit retry`() {
		var rejecting = true
		val io = Executor { task ->
			if (rejecting) throw java.util.concurrent.RejectedExecutionException()
			task.run()
		}
		val vm = createViewModel(ioExecutor = io, androidExecutor = immediateUi())
		val accept = mock(
			org.briarproject.briar.api.connector.ConnectorRoomInvitationAccepter.PreparedAccept::class.java,
		)
		val decline = mock(
			org.briarproject.briar.api.connector.ConnectorRoomInvitationDecliner.PreparedDecline::class.java,
		)
		`when`(accept.isCurrent()).thenReturn(true)
		`when`(accept.accept()).thenReturn(true)
		`when`(decline.isCurrent()).thenReturn(true)
		`when`(decline.decline()).thenReturn(true)
		val results = mutableListOf<Boolean>()
		vm.acceptInvitation(accept) { results.add(it) }
		vm.declineInvitation(decline) { results.add(it) }
		assertEquals(listOf(false, false), results)
		rejecting = false
		vm.acceptInvitation(accept) { results.add(it) }
		vm.declineInvitation(decline) { results.add(it) }
		assertEquals(listOf(false, false, true, true), results)
	}

	@Test
	fun `rejected inbox load preserves threads and permits retry`() {
		val connector = connector(ConnectorSources.TELEGRAM, connectorThread())
		var rejecting = false
		val io = Executor { task ->
			if (rejecting) throw java.util.concurrent.RejectedExecutionException()
			task.run()
		}
		val vm = createViewModel(connector, ioExecutor = io, androidExecutor = immediateUi())
		vm.loadConnectorThreads()
		val previous = vm.connectorThreadItems.value
		rejecting = true
		vm.loadConnectorThreads()
		assertEquals(LOAD_FAILED, vm.connectorAvailabilityStates.value?.get(ConnectorSources.TELEGRAM))
		assertEquals(previous, vm.connectorThreadItems.value)
		`when`(connector.getRecentThreads(20)).thenReturn(listOf(connectorThread(threadId = "8")))
		rejecting = false
		vm.loadConnectorThreads()
		assertEquals(NONE, vm.connectorAvailabilityStates.value?.get(ConnectorSources.TELEGRAM))
		assertEquals("telegram:8", vm.connectorThreadItems.value?.single()?.stableId)
	}

	@Test
	fun `acceptance during inbox load queues a fresh snapshot after that load`() {
		val connector = connector(ConnectorSources.MATRIX, connectorThread(ConnectorSources.MATRIX))
		val io = QueuedIoExecutor()
		val ui = QueuedIoExecutor()
		val vm = createViewModel(
			connector,
			ioExecutor = io,
			androidExecutor = AndroidExecutorTestImpl(ui),
		)
		val prepared = mock(
			org.briarproject.briar.api.connector.ConnectorRoomInvitationAccepter.PreparedAccept::class.java,
		)
		`when`(prepared.isCurrent()).thenReturn(true)
		`when`(prepared.accept()).thenReturn(true)
		val results = mutableListOf<Boolean>()
		vm.acceptInvitation(prepared) { results.add(it) }
		io.runNext() // Join finishes, but its UI completion is still queued.
		vm.loadConnectorThreads()
		ui.runNext() // Acceptance must not lose its refresh to the LOADING guard.
		assertEquals(listOf(true), results)
		io.runNext() // Finish the already running inbox load.
		ui.runNext() // Drain the pending refresh after LOADING clears.
		assertEquals(1, io.size)
		io.runNext()
		verify(connector, times(2)).getRecentThreads(20)
	}

	@Test fun `accept ignores repeat taps retries failures and reloads joined inbox`() {
		val fixture = MatrixInboxFixture()
		val session = fixture.session()
		session.start()
		session.submitHomeserver("matrix.invalid")
		session.submitCredentials("fixture-user", "fixture-password")
		val connector = fixture.connector(session)
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec("!room:example", membership = org.matrix.rustcomponents.sdk.Membership.INVITED),
		)
		val io = QueuedIoExecutor()
		val vm = createViewModel(
			connector,
			matrixAuthSession = session,
			ioExecutor = io,
			androidExecutor = immediateUi(),
		)
		vm.loadConnectorThreads()
		io.runNext()
		val item = vm.connectorThreadItems.value!!.single()
		val prepared = vm.prepareAcceptInvitation(item)!!
		val results = mutableListOf<Boolean>()
		FakeMatrixSdkState.joinFails = true
		vm.acceptInvitation(prepared) { results.add(it) }
		vm.acceptInvitation(prepared) { results.add(it) }
		assertEquals(1, io.size)
		io.runNext()
		assertEquals(listOf(false), results)
		assertEquals(true, vm.connectorThreadItems.value!!.single().isInvited)
		FakeMatrixSdkState.joinFails = false
		vm.acceptInvitation(vm.prepareAcceptInvitation(item)!!) { results.add(it) }
		io.runNext()
		assertEquals(listOf(false, true), results)
		io.runNext() // Successful acceptance queues a fresh joined-room snapshot.
		assertEquals(false, vm.connectorThreadItems.value!!.single().isInvited)
		assertEquals(2, FakeMatrixSdkState.joinCalls)
		session.close()
	}

	@Test fun `decline ignores repeat taps retries failures and removes invitation from inbox`() {
		val fixture = MatrixInboxFixture()
		val session = fixture.session()
		session.start()
		session.submitHomeserver("matrix.invalid")
		session.submitCredentials("fixture-user", "fixture-password")
		val connector = fixture.connector(session)
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec("!room:example", membership = org.matrix.rustcomponents.sdk.Membership.INVITED),
		)
		val io = QueuedIoExecutor()
		val vm = createViewModel(
			connector,
			matrixAuthSession = session,
			ioExecutor = io,
			androidExecutor = immediateUi(),
		)
		vm.loadConnectorThreads()
		io.runNext()
		val item = vm.connectorThreadItems.value!!.single()
		val prepared = vm.prepareDeclineInvitation(item)!!
		val results = mutableListOf<Boolean>()
		FakeMatrixSdkState.leaveFails = true
		vm.declineInvitation(prepared) { results.add(it) }
		vm.declineInvitation(prepared) { results.add(it) }
		assertEquals(1, io.size)
		io.runNext()
		assertEquals(listOf(false), results)
		assertEquals(true, vm.connectorThreadItems.value!!.single().isInvited)
		FakeMatrixSdkState.leaveFails = false
		vm.declineInvitation(vm.prepareDeclineInvitation(item)!!) { results.add(it) }
		io.runNext()
		assertEquals(listOf(false, true), results)
		io.runNext() // Successful decline queues a fresh inbox snapshot.
		assertEquals(true, vm.connectorThreadItems.value!!.isEmpty())
		assertEquals(2, FakeMatrixSdkState.leaveCalls)
		session.close()
	}

	@Test
	fun `mark unread refreshes inbox ignores invalid rows and fences session change`() {
		val fixture = MatrixInboxFixture()
		val session = fixture.session().apply { start() }
		fun signIn() {
			session.submitHomeserver("matrix.invalid")
			session.submitCredentials("fixture-user", "fixture-password")
		}
		signIn()
		val connector = fixture.connector(session)
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec("!room:example", "Room", unreadMessagesCount = 0uL),
			FakeRoomSpec("!invite:example", membership = org.matrix.rustcomponents.sdk.Membership.INVITED),
		)
		val io = QueuedIoExecutor()
		val vm =
			createViewModel(
				connector,
				matrixAuthSession = session,
				ioExecutor = io,
				androidExecutor = immediateUi(),
			)
		vm.loadConnectorThreads()
		io.runNext()
		val items = vm.connectorThreadItems.value!!
		val joined = items.first { !it.isInvited }
		val results = mutableListOf<Boolean>()
		assertEquals(true, vm.canMarkUnread(joined))
		val telegram = GenericConnectorInboxThreadItem(connectorThread())
		for (invalid in listOf(items.first { it.isInvited }, telegram)) {
			assertEquals(false, vm.canMarkUnread(invalid))
			vm.markThreadUnread(invalid) { results.add(it) }
		}
		assertEquals(0, io.size)
		vm.markThreadUnread(joined) { results.add(it) }
		assertEquals(false, vm.canMarkUnread(joined))
		vm.markThreadUnread(joined) { results.add(it) }
		assertEquals(1, io.size)
		io.runNext()
		assertEquals(listOf(true), results)
		io.runNext()
		assertEquals(true, vm.connectorThreadItems.value!!.first { !it.isInvited }.isMarkedUnread)
		FakeMatrixSdkState.markedUnreadRooms.clear()
		vm.markThreadUnread(joined) { results.add(it) }
		session.logout()
		clearOpenedStoresGuard()
		signIn()
		assertEquals(true, vm.canMarkUnread(joined))
		io.runNext()
		assertEquals(emptyMap<String, Boolean>(), FakeMatrixSdkState.markedUnreadRooms)
		assertEquals(listOf(true), results)
		session.close()
	}

	@Test
	fun `mark unread handles failure executor rejection and stale completion then retries`() {
		var rejecting = true
		var outcome: () -> Boolean = { true }
		var current = true
		val io = QueuedIoExecutor()
		val ui = QueuedIoExecutor()
		val exec = Executor {
			if (rejecting) throw java.util.concurrent.RejectedExecutionException() else io.execute(it)
		}
		val room = connectorThread(ConnectorSources.MATRIX, "!room:example")
		val c = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorUnreadMarker::class.java),
		)
		`when`(c.source).thenReturn(ConnectorSources.MATRIX)
		`when`(c.isEnabled()).thenReturn(true)
		`when`(c.isAuthorized()).thenReturn(true)
		`when`(c.getRecentThreads(20)).thenReturn(listOf(room))
		`when`((c as ConnectorUnreadMarker).prepareMarkUnread("!room:example")).thenReturn(
			object : PreparedMarkUnread {
				override fun isCurrent() = current
				override fun markUnread() = outcome()
			},
		)
		val vm = createViewModel(c, ioExecutor = exec, androidExecutor = AndroidExecutorTestImpl(ui))
		val item = GenericConnectorInboxThreadItem(room)
		val results = mutableListOf<Boolean>()
		vm.markThreadUnread(item) { results.add(it) }
		assertEquals(listOf(false), results)
		rejecting = false
		for (fail in listOf<() -> Boolean>({ false }, { error("boom") })) {
			outcome = fail
			vm.markThreadUnread(item) { results.add(it) }
			io.runNext()
			ui.runNext()
		}
		assertEquals(listOf(false, false, false), results)
		outcome = { true }
		vm.markThreadUnread(item) { results.add(it) }
		io.runNext()
		current = false
		ui.runNext()
		assertEquals(listOf(false, false, false), results)
		current = true
		vm.markThreadUnread(item) { results.add(it) }
		io.runNext()
		vm.loadConnectorThreads()
		ui.runNext()
		assertEquals(listOf(false, false, false, true), results)
		io.runNext()
		ui.runNext()
		io.runNext()
		verify(c, times(2)).getRecentThreads(20)
	}

	@Test
	fun `mark read clears unread rows, skips others and fences session change`() {
		val fixture = MatrixInboxFixture()
		val session = fixture.session().apply { start() }
		fun signIn() {
			session.submitHomeserver("matrix.invalid")
			session.submitCredentials("fixture-user", "fixture-password")
		}
		signIn()
		val connector = fixture.connector(session)
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec("!room:example", "Room", unreadMessagesCount = 2uL),
			FakeRoomSpec("!invite:example", membership = org.matrix.rustcomponents.sdk.Membership.INVITED),
		)
		val io = QueuedIoExecutor()
		val vm = createViewModel(
			connector,
			matrixAuthSession = session,
			ioExecutor = io,
			androidExecutor = immediateUi(),
		)
		val fails = mutableListOf<Int>().also { vm.connectorMuteFeedback.observeEventForever(it::add) }
		vm.loadConnectorThreads()
		io.runNext()
		val items = vm.connectorThreadItems.value!!
		val joined = items.first { !it.isInvited } as GenericConnectorInboxThreadItem
		val read = joined.copy(unreadCount = 0, isMarkedUnread = false)
		assertEquals(true, vm.canMarkRead(joined))
		assertEquals(true, vm.canMarkRead(read.copy(isMarkedUnread = true)))
		for (bad in listOf(read, items.first { it.isInvited })) {
			assertEquals(false, vm.canMarkRead(bad))
		}
		while (io.size > 0) io.runNext()
		vm.markThreadRead(joined)
		assertEquals(false, vm.canMarkRead(joined))
		assertEquals(false, vm.canMarkUnread(joined))
		vm.markThreadRead(joined)
		assertEquals(1, io.size)
		io.runNext()
		assertEquals(1, io.size) // Success queues an inbox refresh.
		io.runNext()
		while (io.size > 0) io.runNext()
		assertEquals(emptyList<Int>(), fails)
		assertEquals(1, FakeMatrixSdkState.markAsReadCallCount)
		vm.markThreadRead(joined)
		session.logout()
		clearOpenedStoresGuard()
		signIn()
		io.runNext()
		assertEquals(0, io.size)
		assertEquals(1, FakeMatrixSdkState.markAsReadCallCount)
		assertEquals(emptyList<Int>(), fails)
		session.close()
	}

	@Test
	fun `mark read reports failure and executor rejection then retries`() {
		var rejecting = true
		var outcome: () -> Boolean = { false }
		val io = QueuedIoExecutor()
		val exec = Executor { if (rejecting) throw RuntimeException() else io.execute(it) }
		val room = connectorThread(ConnectorSources.MATRIX, "!room:example")
		val c = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorReadMarker::class.java),
		)
		`when`(c.source).thenReturn(ConnectorSources.MATRIX)
		`when`(c.isEnabled()).thenReturn(true)
		`when`(c.isAuthorized()).thenReturn(true)
		`when`((c as ConnectorReadMarker).markThreadRead("!room:example")).thenAnswer { outcome() }
		val vm = createViewModel(c, ioExecutor = exec, androidExecutor = immediateUi())
		val item = GenericConnectorInboxThreadItem(room.copy(unreadCount = 1))
		val fails = mutableListOf<Int>().also { vm.connectorMuteFeedback.observeEventForever(it::add) }
		vm.markThreadRead(item)
		rejecting = false
		for (result in listOf<() -> Boolean>({ false }, { error("boom") })) {
			outcome = result
			vm.markThreadRead(item)
			io.runNext()
		}
		assertEquals(List(3) { R.string.connector_mark_read_failed }, fails)
		assertEquals(true, vm.canMarkRead(item))
	}

	@Test
	fun `leave room waits for confirm refreshes rows and fences session change`() {
		val fixture = MatrixInboxFixture()
		val session = fixture.session().apply { start() }
		fun signIn() {
			session.submitHomeserver("matrix.invalid")
			session.submitCredentials("fixture-user", "fixture-password")
		}
		signIn()
		val connector = fixture.connector(session)
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec("!room:example", "Room"),
			FakeRoomSpec("!invite:example", membership = org.matrix.rustcomponents.sdk.Membership.INVITED),
		)
		val io = QueuedIoExecutor()
		val vm = createViewModel(
			connector,
			matrixAuthSession = session,
			ioExecutor = io,
			androidExecutor = immediateUi(),
		)
		val fails = mutableListOf<Int>().also { vm.connectorMuteFeedback.observeEventForever(it::add) }
		fun drain() {
			while (io.size > 0) io.runNext()
		}
		fun joined() = vm.connectorThreadItems.value!!.firstOrNull { !it.isInvited }
		vm.loadConnectorThreads()
		drain()
		val item = joined()!!
		val invite = vm.connectorThreadItems.value!!.first { it.isInvited }
		assertEquals(false, vm.canLeaveRoom(invite))
		assertNull(vm.prepareLeaveRoom(invite))
		assertEquals(true, vm.canLeaveRoom(item))

		// Cancelling the dialog never runs the request.
		assertEquals("Room", vm.prepareLeaveRoom(item)!!.roomName)
		assertEquals(0, io.size)

		FakeMatrixSdkState.leaveFails = true
		val request = vm.prepareLeaveRoom(item)!!
		request.confirm.run()
		request.confirm.run()
		assertEquals(false, vm.canLeaveRoom(item))
		assertEquals(1, io.size)
		drain()
		assertEquals(listOf(R.string.connector_leave_room_failed), fails)
		assertEquals(true, vm.canLeaveRoom(item))

		val stale = vm.prepareLeaveRoom(item)!!
		session.logout()
		clearOpenedStoresGuard()
		signIn()
		stale.confirm.run()
		assertEquals(0, io.size)
		assertEquals(1, FakeMatrixSdkState.leaveCalls)

		FakeMatrixSdkState.leaveFails = false
		vm.prepareLeaveRoom(item)!!.confirm.run()
		drain()
		assertEquals(2, FakeMatrixSdkState.leaveCalls)
		assertNull(joined())
		assertEquals(1, fails.size)
		session.close()
	}

	@Test
	fun `mute toggle updates both directions hides unknown and fences session`() {
		val fixture = MatrixInboxFixture()
		val s = fixture.session().apply { start() }
		fun signIn() {
			s.submitHomeserver("matrix.invalid")
			s.submitCredentials("fixture-user", "fixture-password")
		}
		signIn()
		val c = fixture.connector(s)
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec("!r:e", "Room", unreadMessagesCount = 2uL, isDirect = false),
			FakeRoomSpec("!i:e", membership = org.matrix.rustcomponents.sdk.Membership.INVITED),
		)
		NotificationSettings.modes["!r:e"] = ALL_MESSAGES
		val io = QueuedIoExecutor()
		val vm =
			createViewModel(c, matrixAuthSession = s, ioExecutor = io, androidExecutor = immediateUi())
		val fails = mutableListOf<Int>().also { vm.connectorMuteFeedback.observeEventForever(it::add) }
		vm.loadConnectorThreads()
		io.runNext()
		fun row() = vm.connectorThreadItems.value!!.first { !it.isInvited }
		val joined = row() as GenericConnectorInboxThreadItem
		val invite = vm.connectorThreadItems.value!!.first { it.isInvited }
		val tg = GenericConnectorInboxThreadItem(connectorThread())
		for (bad in listOf(joined.copy(isMuted = null), invite, tg)) {
			assertEquals(false, vm.canToggleMute(bad))
			vm.toggleThreadMute(bad)
		}
		assertEquals(0, io.size)
		assertEquals(true, vm.canToggleMute(joined))
		vm.toggleThreadMute(joined)
		assertEquals(false, vm.canToggleMute(joined))
		vm.toggleThreadMute(joined)
		assertEquals(1, io.size)
		for ((muted, mode) in listOf(true to MUTE, false to ALL_MESSAGES)) {
			if (!muted) vm.toggleThreadMute(row())
			io.runNext()
			assertEquals(mode, NotificationSettings.modes["!r:e"])
			assertEquals(muted, row().isMuted)
			assertEquals(2, row().unreadCount)
			io.runNext()
		}
		vm.toggleThreadMute(row())
		s.logout()
		clearOpenedStoresGuard()
		signIn()
		assertEquals(true, vm.canToggleMute(row()))
		io.runNext()
		assertEquals(ALL_MESSAGES, NotificationSettings.modes["!r:e"])
		assertEquals(emptyList<Int>(), fails)
		s.close()
	}

	@Test
	fun `mute toggle reports failures default-off and ignores stale completion`() {
		var reject = true
		var prepNull = true
		var cur = true
		var out: () -> Boolean? = { null }
		val io = QueuedIoExecutor()
		val ui = QueuedIoExecutor()
		val exec = Executor { if (reject) throw RuntimeException() else io.execute(it) }
		val room = connectorThread(ConnectorSources.MATRIX, "!r:e")
		val c = notificationsConnector(listOf(room)) {
			if (prepNull) null else preparedMuted({ cur }, { out() }) { false }
		}
		val ae = AndroidExecutorTestImpl(ui)
		val s = readyMatrixSession()
		val vm = createViewModel(c, matrixAuthSession = s, ioExecutor = exec, androidExecutor = ae)
		val fails = mutableListOf<Int>().also { vm.connectorMuteFeedback.observeEventForever(it::add) }
		val item = GenericConnectorInboxThreadItem(room, isMuted = false)
		`when`(c.isEnabled()).thenReturn(false)
		assertEquals(false, vm.canToggleMute(item))
		vm.toggleThreadMute(item)
		`when`(c.isEnabled()).thenReturn(true)
		vm.toggleThreadMute(item)
		prepNull = false
		vm.toggleThreadMute(item)
		reject = false
		for (fail in listOf<() -> Boolean?>({ null }, { error("boom") }, { false })) {
			out = fail
			vm.toggleThreadMute(item)
			io.runNext()
			ui.runNext()
		}
		assertEquals(List(5) { R.string.connector_room_notifications_failed }, fails)
		out = { true }
		vm.toggleThreadMute(item)
		io.runNext()
		cur = false
		ui.runNext()
		assertEquals(5, fails.size)
		cur = true
		assertEquals(true, vm.canToggleMute(item))
	}

	@Test
	fun `inbox restores saved session on IO and refresh preserves READY and sign-out`() {
		val fixture = MatrixInboxFixture()
		fixture.saveSession()
		// saveSession()'s login() quarantines the store directory in the discovery
		// client's process-lifetime openedStores guard (real double-open protection).
		// A fresh app process would start with an empty guard; this in-process test
		// simulates that restart boundary by resetting it before the restore below.
		clearOpenedStoresGuard()
		val session = fixture.session()
		val io = QueuedIoExecutor()
		val viewModel = createViewModel(
			fixture.connector(session),
			matrixAuthSession = session,
			ioExecutor = io,
		)
		val caller = Thread.currentThread()
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)

		viewModel.loadConnectorThreads()
		assertEquals(0, fixture.storeReads)
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)
		assertEquals(
			ConnectorInboxAvailabilityState.LOADING,
			viewModel.connectorAvailabilityStates.value?.get(ConnectorSources.MATRIX),
		)
		io.runNext()

		assertNotEquals(caller, fixture.storeThread)
		assertEquals(MatrixAuthState.READY, session.getSnapshot().authState)
		assertEquals("matrix:!room:example", viewModel.connectorThreadItems.value?.single()?.stableId)
		assertEquals(NONE, viewModel.connectorAvailabilityStates.value?.get(ConnectorSources.MATRIX))
		viewModel.loadConnectorThreads()
		io.runNext()
		assertEquals(1, fixture.storeReads)
		assertEquals(1, FakeMatrixSdkState.restoreSessionCallCount)

		// Sign-out wins even when an inbox refresh was queued while READY.
		viewModel.loadConnectorThreads()
		session.logout()
		val readsAfterLogout = fixture.storeReads
		io.runNext()
		viewModel.loadConnectorThreads()
		io.runNext()
		assertEquals(readsAfterLogout, fixture.storeReads)
		assertEquals(1, FakeMatrixSdkState.restoreSessionCallCount)
		assertEquals(MatrixAuthState.HOMESERVER_ENTRY, session.getSnapshot().authState)
		assertEquals(emptyList<ConnectorInboxThreadItem>(), viewModel.connectorThreadItems.value)
		assertEquals(
			ACCOUNT_UNAVAILABLE,
			viewModel.connectorAvailabilityStates.value?.get(ConnectorSources.MATRIX),
		)
	}

	@Test
	fun `disabled Matrix never reads store or restores`() {
		val fixture = MatrixInboxFixture()
		val session = fixture.session()
		val matrix = connector(ConnectorSources.MATRIX, connectorThread(ConnectorSources.MATRIX))
		`when`(matrix.isEnabled()).thenReturn(false)
		val telegram = connector(ConnectorSources.TELEGRAM, connectorThread())
		val viewModel = createViewModel(matrix, telegram, matrixAuthSession = session)

		viewModel.loadConnectorThreads()

		assertEquals(0, fixture.storeReads)
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)
		assertEquals("telegram:7", viewModel.connectorThreadItems.value?.single()?.stableId)
		assertEquals(
			mapOf(ConnectorSources.TELEGRAM to NONE),
			viewModel.connectorAvailabilityStates.value,
		)
	}

	@Test
	fun `missing saved session leaves setup available and refresh preserves credential entry`() {
		val fixture = MatrixInboxFixture()
		val session = fixture.session()
		val viewModel = createViewModel(fixture.connector(session), matrixAuthSession = session)

		viewModel.loadConnectorThreads()
		assertEquals(MatrixAuthState.HOMESERVER_ENTRY, session.getSnapshot().authState)
		session.submitHomeserver("matrix.invalid")
		viewModel.loadConnectorThreads()

		assertEquals(MatrixAuthState.CREDENTIAL_ENTRY, session.getSnapshot().authState)
		assertEquals(1, fixture.storeReads)
		assertEquals(emptyList<ConnectorInboxThreadItem>(), viewModel.connectorThreadItems.value)
		assertEquals(
			ACCOUNT_UNAVAILABLE,
			viewModel.connectorAvailabilityStates.value?.get(ConnectorSources.MATRIX),
		)
	}

	@Test
	fun `invalid saved session reports unavailable and still loads Telegram`() {
		val fixture = MatrixInboxFixture()
		fixture.saveSession()
		// A different protected-store key cannot decrypt the saved credentials.
		fixture.configuration = MatrixStoreConfiguration(
			fixture.configuration.directory,
			"matrix-sdk",
			ByteArray(32) { 42 },
		)
		val session = fixture.session()
		val telegram = connector(ConnectorSources.TELEGRAM, connectorThread())
		val viewModel = createViewModel(fixture.connector(session), telegram, matrixAuthSession = session)

		viewModel.loadConnectorThreads()

		assertEquals(MatrixAuthState.HOMESERVER_ENTRY, session.getSnapshot().authState)
		assertEquals("telegram:7", viewModel.connectorThreadItems.value?.single()?.stableId)
		assertEquals(
			mapOf(ConnectorSources.MATRIX to ACCOUNT_UNAVAILABLE, ConnectorSources.TELEGRAM to NONE),
			viewModel.connectorAvailabilityStates.value,
		)
	}

	@Test
	fun `store exception stays inside Matrix failure boundary and finishes other source loading`() {
		val fixture = MatrixInboxFixture()
		fixture.failStoreRead = true
		val session = fixture.session()
		val telegram = connector(ConnectorSources.TELEGRAM, connectorThread())
		val io = QueuedIoExecutor()
		val viewModel = createViewModel(
			fixture.connector(session),
			telegram,
			matrixAuthSession = session,
			ioExecutor = io,
		)

		viewModel.loadConnectorThreads()
		io.runNext()

		assertEquals("telegram:7", viewModel.connectorThreadItems.value?.single()?.stableId)
		assertEquals(
			mapOf(ConnectorSources.MATRIX to LOAD_FAILED, ConnectorSources.TELEGRAM to NONE),
			viewModel.connectorAvailabilityStates.value,
		)
	}

	private inner class MatrixInboxFixture : MatrixStoreConfigurationProvider {
		var configuration = MatrixStoreConfiguration(
			testFolder.newFolder(),
			"matrix-sdk",
			ByteArray(32) { it.toByte() },
		)
		var storeReads = 0
		var storeThread: Thread? = null
		var failStoreRead = false
		private var client = newClient()

		override fun getStoreConfiguration(): MatrixStoreConfiguration {
			storeReads++
			storeThread = Thread.currentThread()
			check(!failStoreRead)
			return configuration
		}

		fun saveSession() {
			val saved = session()
			saved.start()
			saved.submitHomeserver("matrix.invalid")
			saved.submitCredentials("fixture-user", "fixture-password")
			assertEquals(MatrixAuthState.READY, saved.getSnapshot().authState)
			saved.close()
			storeReads = 0
		}

		fun session(): MatrixAuthSessionImpl {
			client = newClient()
			return MatrixAuthSessionImpl(client, client, this)
		}

		fun connector(session: MatrixAuthSession): MatrixRoomConnector {
			FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example", "Room"))
			return MatrixRoomConnector(client, session, client, client, SettableClock(AtomicLong(0L)))
		}

		private fun newClient() = ReflectiveMatrixHomeserverDiscoveryClient(
			sessionDelegateFactory = DirectMatrixClientSessionDelegateFactory(),
		)
	}

	private class QueuedIoExecutor : Executor {
		private val tasks = ArrayDeque<Runnable>()
		override fun execute(command: Runnable) {
			tasks.addLast(command)
		}
		val size get() = tasks.size
		fun runNext() {
			val task = FutureTask(tasks.removeFirst(), Unit)
			Thread(task, "inbox-test-io").start()
			task.get(10, TimeUnit.SECONDS)
		}
	}

	@Test
	fun testTransientFailurePreservesLoadedConnectorThreads() {
		val connector = mock(ReadOnlyConnector::class.java)
		`when`(connector.source).thenReturn(ConnectorSources.TELEGRAM)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		`when`(connector.getRecentThreads(20)).thenReturn(listOf(connectorThread()))
			.thenThrow(IllegalStateException())
		val viewModel = createViewModel(connector)

		viewModel.loadConnectorThreads()
		val loaded = getOrAwaitValue(viewModel.connectorThreadItems)
		viewModel.loadConnectorThreads()

		assertEquals(loaded, getOrAwaitValue(viewModel.connectorThreadItems))
		assertEquals(
			LOAD_FAILED,
			getOrAwaitValue(viewModel.connectorAvailabilityStates)[ConnectorSources.TELEGRAM],
		)
	}

	@Test
	fun testTransientFailurePreservesLoadedThreadsWithUnreadCount() {
		val connector = mock(ReadOnlyConnector::class.java)
		val thread = connectorThread(ConnectorSources.MATRIX, "!room:example").copy(unreadCount = 5)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		`when`(connector.getRecentThreads(20))
			.thenReturn(listOf(thread))
			.thenThrow(IllegalStateException())
			.thenReturn(listOf(thread.copy(unreadCount = 0)))
		val viewModel = createViewModel(connector)

		viewModel.loadConnectorThreads()
		val initialItems = getOrAwaitValue(viewModel.connectorThreadItems)
		assertEquals(1, initialItems.size)
		assertEquals(5, initialItems.single().unreadCount)

		viewModel.loadConnectorThreads()
		val preservedItems = getOrAwaitValue(viewModel.connectorThreadItems)
		assertEquals(1, preservedItems.size)
		assertEquals(5, preservedItems.single().unreadCount)
		assertEquals(
			LOAD_FAILED,
			getOrAwaitValue(viewModel.connectorAvailabilityStates)[ConnectorSources.MATRIX],
		)

		viewModel.loadConnectorThreads()
		val updatedItems = getOrAwaitValue(viewModel.connectorThreadItems)
		assertEquals(1, updatedItems.size)
		assertEquals(0, updatedItems.single().unreadCount)
		assertEquals(
			NONE,
			getOrAwaitValue(viewModel.connectorAvailabilityStates)[ConnectorSources.MATRIX],
		)
	}

	@Test
	fun testDeauthorizationClearsLoadedTelegramThreads() {
		val connector = mock(ReadOnlyConnector::class.java)
		`when`(connector.source).thenReturn(ConnectorSources.TELEGRAM)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true, false)
		`when`(connector.getRecentThreads(20)).thenReturn(listOf(connectorThread()))
		val viewModel = createViewModel(connector)

		viewModel.loadConnectorThreads()
		assertEquals(1, getOrAwaitValue(viewModel.connectorThreadItems).size)
		viewModel.loadConnectorThreads()

		assertEquals(emptyList<ConnectorInboxThreadItem>(), viewModel.connectorThreadItems.value)
		assertEquals(
			ACCOUNT_UNAVAILABLE,
			viewModel.connectorAvailabilityStates.value?.get(ConnectorSources.TELEGRAM),
		)
	}

	@Test
	fun testExpiredSessionExposesSessionExpiredState() {
		val connector = mock(ReadOnlyConnector::class.java)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(false)
		`when`(connector.isSessionExpired()).thenReturn(true)
		val viewModel = createViewModel(connector)

		viewModel.loadConnectorThreads()

		assertEquals(
			ConnectorInboxAvailabilityState.SESSION_EXPIRED,
			getOrAwaitValue(viewModel.connectorAvailabilityStates)[ConnectorSources.MATRIX],
		)
	}

	@Test
	fun testLoadsRegisteredConnectorsIntoSourceQualifiedRows() {
		val telegram = connector(ConnectorSources.TELEGRAM, connectorThread())
		val matrixThread = connectorThread(ConnectorSources.MATRIX, "!room:example")
		val matrix = connector(ConnectorSources.MATRIX, matrixThread)
		val viewModel = createViewModel(telegram, matrix)

		viewModel.loadConnectorThreads()

		val items = getOrAwaitValue(viewModel.connectorThreadItems)
		assertEquals(
			setOf("telegram:7", "matrix:!room:example"),
			items.map { it.stableId }.toSet(),
		)
		assertEquals(
			mapOf(ConnectorSources.TELEGRAM to NONE, ConnectorSources.MATRIX to NONE),
			getOrAwaitValue(viewModel.connectorAvailabilityStates),
		)
	}

	/**
	 * Resets [ReflectiveMatrixHomeserverDiscoveryClient]'s private, process-lifetime
	 * `openedStores` double-open guard. The guard has no in-module test seam since it
	 * lives in a different Gradle module; reflection is the only way to simulate the
	 * fresh-process boundary this in-process test otherwise can't cross.
	 */
	private fun clearOpenedStoresGuard() {
		try {
			val field = ReflectiveMatrixHomeserverDiscoveryClient::class.java.getDeclaredField(
				"openedStores",
			)
			field.isAccessible = true
			(field.get(null) as java.util.HashSet<*>).clear()
		} catch (e: ReflectiveOperationException) {
			// Best-effort: if the guard's storage shape changes, the affected test fails
			// loudly on its own assertions instead of here.
		}
	}

	@Test
	fun testSourceFilterDefaultsToAllAndUpdatesOnSet() {
		val viewModel = createViewModel()
		assertEquals(InboxSourceFilter.All, getOrAwaitValue(viewModel.sourceFilter))

		viewModel.setSourceFilter(InboxSourceFilter.Matrix)
		assertEquals(InboxSourceFilter.Matrix, getOrAwaitValue(viewModel.sourceFilter))

		viewModel.setSourceFilter(InboxSourceFilter.Briar)
		assertEquals(InboxSourceFilter.Briar, getOrAwaitValue(viewModel.sourceFilter))

		viewModel.setSourceFilter(InboxSourceFilter.All)
		assertEquals(InboxSourceFilter.All, getOrAwaitValue(viewModel.sourceFilter))
	}

	@Test
	fun testLoadConnectorThreadsResetsFilterToAllWhenNoConnectorsEnabled() {
		val viewModel = createViewModel()
		viewModel.setSourceFilter(InboxSourceFilter.Matrix)
		assertEquals(InboxSourceFilter.Matrix, getOrAwaitValue(viewModel.sourceFilter))

		viewModel.loadConnectorThreads()
		assertEquals(InboxSourceFilter.All, getOrAwaitValue(viewModel.sourceFilter))
	}

	@Test
	fun testLoadConnectorThreadsResetsFilterWhenConnectorBecomesDisabled() {
		val matrixConnector = connector(ConnectorSources.MATRIX, mock(ConnectorThread::class.java))
		`when`(matrixConnector.isEnabled()).thenReturn(true)
		`when`(matrixConnector.isAuthorized()).thenReturn(true)
		val viewModel = createViewModel(matrixConnector)

		viewModel.setSourceFilter(InboxSourceFilter.Matrix)
		assertEquals(InboxSourceFilter.Matrix, getOrAwaitValue(viewModel.sourceFilter))

		`when`(matrixConnector.isEnabled()).thenReturn(false)
		viewModel.loadConnectorThreads()

		assertEquals(InboxSourceFilter.All, getOrAwaitValue(viewModel.sourceFilter))
	}

	@Test
	fun testLoadConnectorThreadsPreservesFilterWhenConnectorsEnabled() {
		val matrixConnector = connector(ConnectorSources.MATRIX, mock(ConnectorThread::class.java))
		`when`(matrixConnector.isEnabled()).thenReturn(true)
		`when`(matrixConnector.isAuthorized()).thenReturn(true)
		val viewModel = createViewModel(matrixConnector)

		viewModel.setSourceFilter(InboxSourceFilter.Matrix)
		assertEquals(InboxSourceFilter.Matrix, getOrAwaitValue(viewModel.sourceFilter))

		viewModel.loadConnectorThreads()
		assertEquals(InboxSourceFilter.Matrix, getOrAwaitValue(viewModel.sourceFilter))
	}

	/** Records observeRoom calls so tests can fire or inspect individual subscriptions. */
	private class ObservedRooms {
		val callbacks = ArrayList<Pair<String, () -> Unit>>()
		val cancelled = ArrayList<String>()

		fun fire(threadId: String) = callbacks.last { it.first == threadId }.second()

		fun observe(threadId: String, onUpdate: () -> Unit): RoomSubscription {
			callbacks.add(threadId to onUpdate)
			return object : RoomSubscription {
				override fun cancel() {
					cancelled.add(threadId)
				}

				override fun close() = cancel()
			}
		}
	}

	private fun observableConnector(source: ConnectorSource, rooms: ObservedRooms) = mock(
		ReadOnlyConnector::class.java,
		withSettings().extraInterfaces(ConnectorRoomObserver::class.java).defaultAnswer {
			if (it.method.name == "observeRoom") {
				@Suppress("UNCHECKED_CAST")
				rooms.observe(it.getArgument(0), it.getArgument(1) as () -> Unit)
			} else {
				RETURNS_DEFAULTS.answer(it)
			}
		},
	).also { connector ->
		`when`(connector.source).thenReturn(source)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
	}

	private fun immediateUi() = AndroidExecutorTestImpl(ImmediateExecutor())

	@Test
	fun `remote room activity refreshes inbox order and preview once`() {
		val rooms = ObservedRooms()
		val connector = observableConnector(ConnectorSources.MATRIX, rooms)
		val a = connectorThread(ConnectorSources.MATRIX, "!a:example").copy(latestMessageText = "old")
		val b = connectorThread(ConnectorSources.MATRIX, "!b:example")
		val newer = a.copy(latestActivityDateSeconds = 99, latestMessageText = "new")
		`when`(connector.getRecentThreads(20)).thenReturn(listOf(b, a), listOf(newer, b))
		val viewModel = createViewModel(connector, androidExecutor = immediateUi())

		viewModel.loadConnectorThreads()
		assertEquals(listOf("!b:example", "!a:example"), rooms.callbacks.map { it.first })
		rooms.fire("!a:example")

		val items = getOrAwaitValue(viewModel.connectorThreadItems)
		assertEquals(listOf("matrix:!a:example", "matrix:!b:example"), items.map { it.stableId })
		assertEquals("new", items.first().previewText)
		verify(connector, times(2)).getRecentThreads(20)
		// Rows still present keep their subscription instead of re-subscribing.
		assertEquals(2, rooms.callbacks.size)
		assertEquals(emptyList<String>(), rooms.cancelled)
	}

	@Test
	fun `failed remote refresh preserves prior rows and keeps observing`() {
		val rooms = ObservedRooms()
		val connector = observableConnector(ConnectorSources.MATRIX, rooms)
		val thread = connectorThread(ConnectorSources.MATRIX, "!a:example")
		`when`(connector.getRecentThreads(20)).thenReturn(listOf(thread))
			.thenThrow(IllegalStateException())
		val viewModel = createViewModel(connector, androidExecutor = immediateUi())

		viewModel.loadConnectorThreads()
		val loaded = getOrAwaitValue(viewModel.connectorThreadItems)
		rooms.fire("!a:example")

		assertEquals(loaded, getOrAwaitValue(viewModel.connectorThreadItems))
		assertEquals(
			LOAD_FAILED,
			getOrAwaitValue(viewModel.connectorAvailabilityStates)[ConnectorSources.MATRIX],
		)
		assertEquals(emptyList<String>(), rooms.cancelled)
	}

	@Test
	fun `remote activity during a load coalesces into one follow-up refresh`() {
		val rooms = ObservedRooms()
		val connector = observableConnector(ConnectorSources.MATRIX, rooms)
		`when`(connector.getRecentThreads(20))
			.thenReturn(listOf(connectorThread(ConnectorSources.MATRIX, "!a:example")))
		val io = QueuedIoExecutor()
		val viewModel = createViewModel(connector, ioExecutor = io, androidExecutor = immediateUi())

		viewModel.loadConnectorThreads()
		io.runNext()
		rooms.fire("!a:example")
		assertEquals(1, io.size)
		rooms.fire("!a:example")
		rooms.fire("!a:example")
		assertEquals(1, io.size)
		io.runNext()
		assertEquals(1, io.size)
		io.runNext()

		assertEquals(0, io.size)
		verify(connector, times(3)).getRecentThreads(20)
	}

	@Test
	fun `event burst during a load yields one follow-up and the refresh never re-triggers itself`() {
		val rooms = ObservedRooms()
		val connector = observableConnector(ConnectorSources.MATRIX, rooms)
		`when`(connector.getRecentThreads(20))
			.thenReturn(listOf(connectorThread(ConnectorSources.MATRIX, "!a:example")))
		val io = QueuedIoExecutor()
		val viewModel = createViewModel(connector, ioExecutor = io, androidExecutor = immediateUi())

		viewModel.loadConnectorThreads()
		io.runNext()
		// An own send produces a burst of timeline updates (local echo, send ack, remote echo).
		rooms.fire("!a:example")
		assertEquals(1, io.size)
		repeat(50) { rooms.fire("!a:example") }
		assertEquals(1, io.size)
		io.runNext()
		assertEquals(1, io.size)
		io.runNext()

		// Reloading the same rooms keeps the existing subscriptions: no re-subscribe, which
		// is the only path that could feed the refresh back into itself.
		assertEquals(0, io.size)
		verify(connector, times(3)).getRecentThreads(20)
		assertEquals(1, rooms.callbacks.size)
		assertEquals(emptyList<String>(), rooms.cancelled)
	}

	@Test
	fun `default-off connectors load without observers or queued UI refreshes`() {
		val rooms = ObservedRooms()
		val matrix = observableConnector(ConnectorSources.MATRIX, rooms)
		`when`(matrix.isEnabled()).thenReturn(false)
		val androidExecutor = mock(AndroidExecutor::class.java)
		val viewModel = createViewModel(matrix, androidExecutor = androidExecutor)

		viewModel.loadConnectorThreads()
		viewModel.loadConnectorThreads()

		assertEquals(emptyList<Pair<String, () -> Unit>>(), rooms.callbacks)
		assertEquals(
			emptyMap<ConnectorSource, ConnectorInboxAvailabilityState>(),
			viewModel.connectorAvailabilityStates.value,
		)
		verify(matrix, never()).getRecentThreads(20)
		verify(androidExecutor, never()).runOnUiThread(any(Runnable::class.java))
	}

	@Test
	fun `stale session subscriptions are replaced and their callbacks ignored`() {
		val rooms = ObservedRooms()
		val connector = observableConnector(ConnectorSources.MATRIX, rooms)
		`when`(connector.getRecentThreads(20))
			.thenReturn(listOf(connectorThread(ConnectorSources.MATRIX, "!a:example")))
		val session = mock(MatrixAuthSession::class.java)
		`when`(session.getSnapshot()).thenReturn(
			Snapshot(MatrixAuthState.READY, RecoverableErrorDetail.NONE, "https://a"),
			Snapshot(MatrixAuthState.READY, RecoverableErrorDetail.NONE, "https://a"),
		)
		val viewModel = createViewModel(
			connector,
			matrixAuthSession = session,
			androidExecutor = immediateUi(),
		)

		viewModel.loadConnectorThreads()
		val staleCallback = rooms.callbacks.single().second
		// Same room, new session snapshot instance (e.g. sign-out then sign-in again).
		viewModel.loadConnectorThreads()
		assertEquals(listOf("!a:example"), rooms.cancelled)
		assertEquals(2, rooms.callbacks.size)

		staleCallback()
		verify(connector, times(2)).getRecentThreads(20)
		rooms.fire("!a:example")
		verify(connector, times(3)).getRecentThreads(20)

		// Deauthorization cancels observation and later callbacks do not refresh.
		`when`(connector.isAuthorized()).thenReturn(false)
		viewModel.loadConnectorThreads()
		assertEquals(listOf("!a:example", "!a:example"), rooms.cancelled)
		rooms.fire("!a:example")
		verify(connector, times(3)).getRecentThreads(20)
	}

	@Test
	fun `simulated Matrix remote event refreshes inbox through the room observer seam`() {
		val fixture = MatrixInboxFixture()
		fixture.saveSession()
		clearOpenedStoresGuard()
		val session = fixture.session()
		val viewModel = createViewModel(
			fixture.connector(session),
			matrixAuthSession = session,
			androidExecutor = immediateUi(),
		)

		viewModel.loadConnectorThreads()
		assertEquals("matrix:!room:example", viewModel.connectorThreadItems.value?.single()?.stableId)
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec("!new:example", "New"),
			FakeRoomSpec("!room:example", "Room"),
		)
		FakeMatrixSdkState.simulateRemoteEvent(
			listOf(
				TimelineDiff.PushBack(
					TimelineItem(
						FakeTimelineEventSpec(
							EventOrTransactionId.EventId("\$remote:example"),
							"@bob:example",
							"hello",
							1_700_000_000_000uL,
						),
					),
				),
			),
		)

		assertEquals(
			setOf("matrix:!new:example", "matrix:!room:example"),
			viewModel.connectorThreadItems.value?.map { it.stableId }?.toSet(),
		)
	}

	@Test
	fun `matrix inbox reads mute state for joined rooms only and isolates unknown or failed reads`() {
		val queried = mutableListOf<String>()
		var returnUnknown = false
		val responses = mapOf<String, () -> PreparedNotifications?>(
			"!muted:example" to { preparedMuted { true } },
			"!unmuted:example" to { preparedMuted { false } },
			"!unknown:example" to { preparedMuted { null } },
			"!unprepared:example" to { null },
			"!failed:example" to { preparedMuted { error("read failed") } },
		)
		val threads = (responses.keys + "!invited:example").map { id ->
			connectorThread(ConnectorSources.MATRIX, id).copy(isInvited = id == "!invited:example")
		}
		val matrix = notificationsConnector(threads) { id ->
			queried.add(id)
			if (returnUnknown) preparedMuted { null } else responses[id]?.invoke()
		}
		val telegram = notificationsConnector(
			listOf(connectorThread(ConnectorSources.TELEGRAM, "7")),
			ConnectorSources.TELEGRAM,
		) { id ->
			queried.add(id)
			preparedMuted { true }
		}
		val vm = createViewModel(matrix, telegram, matrixAuthSession = readyMatrixSession())

		vm.loadConnectorThreads()
		assertEquals(
			mapOf(
				"matrix:!muted:example" to true,
				"matrix:!unmuted:example" to false,
				"matrix:!unknown:example" to null,
				"matrix:!unprepared:example" to null,
				"matrix:!failed:example" to null,
				"matrix:!invited:example" to null,
				"telegram:7" to null,
			),
			mutedById(vm),
		)
		assertEquals(
			mapOf(ConnectorSources.MATRIX to NONE, ConnectorSources.TELEGRAM to NONE),
			vm.connectorAvailabilityStates.value,
		)
		assertEquals(false, "!invited:example" in queried)
		assertEquals(false, "7" in queried)

		returnUnknown = true
		vm.loadConnectorThreads()
		assertEquals(null, mutedById(vm)["matrix:!muted:example"])
	}

	@Test
	fun `matrix room connector populates muted state and sign-out clears it across sessions`() {
		val fixture = MatrixInboxFixture()
		val session = fixture.session()
		fun signIn() {
			session.submitHomeserver("matrix.invalid")
			session.submitCredentials("fixture-user", "fixture-password")
		}
		session.start()
		signIn()
		val connector = fixture.connector(session)
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec("!muted:example", "Muted", isDirect = false),
			FakeRoomSpec("!open:example", "Open", isDirect = true),
		)
		NotificationSettings.modes["!muted:example"] = RoomNotificationMode.MUTE
		NotificationSettings.modes["!open:example"] = RoomNotificationMode.ALL_MESSAGES
		val vm = createViewModel(connector, matrixAuthSession = session)

		vm.loadConnectorThreads()
		assertEquals(
			mapOf("matrix:!muted:example" to true, "matrix:!open:example" to false),
			mutedById(vm),
		)
		session.logout()
		vm.loadConnectorThreads()
		assertEquals(emptyList<ConnectorInboxThreadItem>(), vm.connectorThreadItems.value)
		assertEquals(
			ACCOUNT_UNAVAILABLE,
			vm.connectorAvailabilityStates.value?.get(ConnectorSources.MATRIX),
		)

		NotificationSettings.modes["!muted:example"] = RoomNotificationMode.ALL_MESSAGES
		clearOpenedStoresGuard()
		signIn()
		vm.loadConnectorThreads()
		assertEquals(false, mutedById(vm)["matrix:!muted:example"])
		session.close()
	}

	@Test
	fun `slow mute read does not hold inbox in loading and ignores results after sign-out`() {
		val executor = Executors.newCachedThreadPool()
		try {
			var started = CountDownLatch(1)
			var release = CountDownLatch(1)
			val matrix =
				notificationsConnector(listOf(connectorThread(ConnectorSources.MATRIX, "!slow:example"))) {
					preparedMuted {
						started.countDown()
						assertTrue(release.await(5, TimeUnit.SECONDS))
						true
					}
				}
			val session = readyMatrixSession()
			val vm = createViewModel(matrix, matrixAuthSession = session, ioExecutor = executor)
			val mutedPublished = CountDownLatch(1)
			vm.connectorThreadItems.observeForever {
				if (it.singleOrNull()?.isMuted == true) mutedPublished.countDown()
			}
			vm.loadConnectorThreads()
			assertTrue(started.await(5, TimeUnit.SECONDS))
			assertEquals(NONE, vm.connectorAvailabilityStates.value?.get(ConnectorSources.MATRIX))
			assertEquals(null, vm.connectorThreadItems.value?.single()?.isMuted)

			release.countDown()
			assertTrue(mutedPublished.await(5, TimeUnit.SECONDS))
			assertEquals(true, vm.connectorThreadItems.value?.single()?.isMuted)

			started = CountDownLatch(1)
			release = CountDownLatch(1)
			val cleared = CountDownLatch(1)
			vm.connectorAvailabilityStates.observeForever {
				if (it[ConnectorSources.MATRIX] == ACCOUNT_UNAVAILABLE) cleared.countDown()
			}
			vm.loadConnectorThreads()
			assertTrue(started.await(5, TimeUnit.SECONDS))
			`when`(matrix.isAuthorized()).thenReturn(false)
			`when`(session.getSnapshot()).thenReturn(
				Snapshot(MatrixAuthState.HOMESERVER_ENTRY, RecoverableErrorDetail.NONE, null),
			)
			vm.loadConnectorThreads()
			assertTrue(cleared.await(5, TimeUnit.SECONDS))
			release.countDown()
			executor.shutdown()
			assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
			assertEquals(emptyList<ConnectorInboxThreadItem>(), vm.connectorThreadItems.value)
		} finally {
			executor.shutdownNow()
		}
	}

	@Test
	fun `notification reconciliation finishes before slow mute reads and ignores superseded loads`() {
		val executor = Executors.newCachedThreadPool()
		try {
			val slowRoom = connectorThread(ConnectorSources.MATRIX, "!slow:example").copy(unreadCount = 0)
			val invite = connectorThread(ConnectorSources.MATRIX, "!invite:example").copy(isInvited = true)
			val threads = AtomicReference(listOf(slowRoom))
			val messageReads = AtomicInteger(0)
			val blockRead = AtomicBoolean(false)
			val started = CountDownLatch(1)
			val release = CountDownLatch(1)
			val matrix = notificationsConnector(threads.get()) {
				preparedMuted {
					if (blockRead.compareAndSet(true, false)) {
						started.countDown()
						assertTrue(release.await(5, TimeUnit.SECONDS))
						true
					} else {
						false
					}
				}
			}
			`when`(matrix.getRecentThreads(20)).thenAnswer { threads.get() }
			`when`(matrix.getRecentMessageReadResult("!slow:example", 50)).thenAnswer {
				messageReads.incrementAndGet()
				ConnectorMessageReadResult.Success(emptyList())
			}
			val uiTasks = CopyOnWriteArrayList<Runnable>()
			val vm = createViewModel(
				matrix,
				matrixAuthSession = readyMatrixSession(),
				ioExecutor = executor,
				androidExecutor = AndroidExecutorTestImpl { uiTasks.add(it) },
			)
			val seedDone = CountDownLatch(1)
			val newerPublished = CountDownLatch(1)
			vm.connectorThreadItems.observeForever { items ->
				if (items.singleOrNull()?.isMuted == false) seedDone.countDown()
				if (items.firstOrNull()?.unreadCount == 1) newerPublished.countDown()
			}

			vm.loadConnectorThreads()
			assertTrue(seedDone.await(5, TimeUnit.SECONDS))
			uiTasks.clear()
			messageReads.set(0)

			threads.set(listOf(slowRoom, invite))
			blockRead.set(true)
			vm.loadConnectorThreads()
			assertTrue(started.await(5, TimeUnit.SECONDS))
			assertEquals(NONE, vm.connectorAvailabilityStates.value?.get(ConnectorSources.MATRIX))
			assertEquals(1, messageReads.get())
			assertEquals(2, uiTasks.size)

			threads.set(listOf(slowRoom.copy(unreadCount = 1), invite))
			vm.loadConnectorThreads()
			assertTrue(newerPublished.await(5, TimeUnit.SECONDS))
			assertEquals(2, messageReads.get())

			release.countDown()
			executor.shutdown()
			assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
			assertEquals(2, messageReads.get())
			assertEquals(1, vm.connectorThreadItems.value?.first()?.unreadCount)
			assertEquals(false, vm.connectorThreadItems.value?.first()?.isMuted)
		} finally {
			executor.shutdownNow()
		}
	}

	private fun mutedById(vm: ContactListViewModel) =
		vm.connectorThreadItems.value!!.associate { it.stableId to it.isMuted }

	private fun readyMatrixSession() = mock(MatrixAuthSession::class.java).also { session ->
		`when`(session.getSnapshot()).thenReturn(
			Snapshot(MatrixAuthState.READY, RecoverableErrorDetail.NONE, "https://a"),
		)
	}

	private fun notificationsConnector(
		threads: List<ConnectorThread>,
		source: ConnectorSource = ConnectorSources.MATRIX,
		prepare: (String) -> PreparedNotifications?,
	) = mock(
		ReadOnlyConnector::class.java,
		withSettings().extraInterfaces(ConnectorRoomNotifications::class.java).defaultAnswer {
			if (it.method.name == "prepareRoomNotifications") {
				prepare(it.getArgument(0))
			} else {
				RETURNS_DEFAULTS.answer(it)
			}
		},
	).also { c ->
		`when`(c.source).thenReturn(source)
		`when`(c.isEnabled()).thenReturn(true)
		`when`(c.isAuthorized()).thenReturn(true)
		`when`(c.getRecentThreads(20)).thenReturn(threads)
	}

	private fun preparedMuted(
		current: () -> Boolean = { true },
		write: (Boolean) -> Boolean? = { null },
		read: () -> Boolean?,
	) = object : PreparedNotifications {
		override fun isCurrent() = current()
		override fun readMuted() = read()
		override fun setMuted(muted: Boolean): Boolean? = write(muted)
	}

	private fun connector(source: ConnectorSource, thread: ConnectorThread) =
		mock(ReadOnlyConnector::class.java).also { connector ->
			`when`(connector.source).thenReturn(source)
			`when`(connector.isEnabled()).thenReturn(true)
			`when`(connector.isAuthorized()).thenReturn(true)
			`when`(connector.getRecentThreads(20)).thenReturn(listOf(thread))
		}

	private fun connectorThread(
		source: ConnectorSource = ConnectorSources.TELEGRAM,
		threadId: String = "7",
	) = ConnectorThread(
		source,
		threadId,
		"",
		11,
		"",
		false,
		ConnectorMessageType.TEXT,
	)

	private fun fakePreferences(initial: String? = null): SharedPreferences {
		var stored = initial
		val preferences = mock(SharedPreferences::class.java)
		val editor = mock(SharedPreferences.Editor::class.java)
		`when`(preferences.getString(anyString(), any())).thenAnswer { stored }
		`when`(preferences.edit()).thenReturn(editor)
		`when`(editor.putString(anyString(), anyString())).thenAnswer {
			stored = it.getArgument(1)
			editor
		}
		return preferences
	}

	private fun createViewModel(
		vararg registeredConnectors: ReadOnlyConnector,
		matrixAuthSession: MatrixAuthSession = mock(MatrixAuthSession::class.java),
		ioExecutor: Executor = ImmediateExecutor(),
		androidExecutor: AndroidExecutor = mock(AndroidExecutor::class.java),
		preferences: SharedPreferences = fakePreferences(),
	) = ContactListViewModel(
		mock(Application::class.java),
		ImmediateExecutor(),
		mock(LifecycleManager::class.java),
		mock(TransactionManager::class.java),
		androidExecutor,
		mock(ContactManager::class.java),
		mock(AuthorManager::class.java),
		mock(ConversationManager::class.java),
		mock(ConnectionRegistry::class.java),
		mock(EventBus::class.java),
		mock(AndroidNotificationManager::class.java),
		object : ConnectorRegistry {
			override val connectors = registeredConnectors.toList()
		},
		ioExecutor,
		matrixAuthSession,
		preferences,
	)
}
