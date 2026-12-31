package org.briarproject.briar.matrix

import android.app.Activity
import android.app.Application
import android.content.SharedPreferences
import android.view.LayoutInflater
import android.widget.TextView
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import com.vanniktech.emoji.EmojiManager
import com.vanniktech.emoji.google.GoogleEmojiProvider
import org.briarproject.bramble.api.connection.ConnectionRegistry
import org.briarproject.bramble.api.contact.ContactManager
import org.briarproject.bramble.api.db.TransactionManager
import org.briarproject.bramble.api.event.EventBus
import org.briarproject.bramble.api.lifecycle.LifecycleManager
import org.briarproject.bramble.test.ImmediateExecutor
import org.briarproject.bramble.system.SystemClock
import org.briarproject.briar.R
import org.briarproject.briar.android.AndroidExecutorTestImpl
import org.briarproject.briar.android.contact.ConnectorInboxThreadItem
import org.briarproject.briar.android.contact.ConnectorInboxThreadViewHolder
import org.briarproject.briar.android.contact.ContactListViewModel
import org.briarproject.briar.android.contact.GenericConnectorInboxThreadItem
import org.briarproject.briar.api.android.AndroidNotificationManager
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.conversation.ConversationManager
import org.briarproject.briar.api.identity.AuthorManager
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.NONE
import org.briarproject.briar.api.matrix.MatrixAuthSession.Snapshot
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.Membership
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixRoomFavouriteTest {

	@get:Rule
	val testRule = InstantTaskExecutorRule()

	private val client = ReflectiveMatrixHomeserverDiscoveryClient()
	private val first = "!first:example.org"
	private val second = "!second:example.org"
	private val invite = "!invite:example.org"

	@After fun reset() {
		client.close()
		FakeMatrixSdkState.reset()
	}

	private fun viewModel(): ContactListViewModel {
		assertEquals(NONE, client.login("https://matrix.example.org", "alice", "password"))
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec(first, "First", unreadMessagesCount = 0uL),
			FakeRoomSpec(second, "Second", unreadMessagesCount = 0uL),
			FakeRoomSpec(invite, "Invite", membership = Membership.INVITED),
		)
		FakeMatrixSdkState.favouriteRooms.add(second)
		val session = mock(MatrixAuthSession::class.java)
		`when`(session.getSnapshot()).thenReturn(Snapshot(MatrixAuthState.READY, NONE, null, null))
		val connector = MatrixRoomConnector(client, session, client, client, SystemClock())
		return ContactListViewModel(
			ApplicationProvider.getApplicationContext(),
			ImmediateExecutor(),
			mock(LifecycleManager::class.java),
			mock(TransactionManager::class.java),
			AndroidExecutorTestImpl(ImmediateExecutor()),
			mock(ContactManager::class.java),
			mock(AuthorManager::class.java),
			mock(ConversationManager::class.java),
			mock(ConnectionRegistry::class.java),
			mock(EventBus::class.java),
			mock(AndroidNotificationManager::class.java),
			object : ConnectorRegistry {
				override val connectors = listOf(connector)
			},
			ImmediateExecutor(),
			session,
			mock(SharedPreferences::class.java),
		).apply { loadConnectorThreads() }
	}

	private fun ContactListViewModel.row(roomId: String) =
		connectorThreadItems.value!!.first { it.connectorThreadId == roomId }

	@Test fun `shows favourites and writes both ways without reordering`() {
		val vm = viewModel()
		val order = vm.connectorThreadItems.value!!.map { it.connectorThreadId }
		assertEquals(false, vm.row(first).isFavourite)
		assertEquals(true, vm.row(second).isFavourite)

		vm.toggleThreadFavourite(vm.row(first))
		assertEquals(true, vm.row(first).isFavourite)
		vm.toggleThreadFavourite(vm.row(second))
		assertEquals(false, vm.row(second).isFavourite)

		assertEquals(
			listOf(Triple(first, true, null), Triple(second, false, null)),
			FakeMatrixSdkState.favouriteWrites,
		)
		assertEquals(order, vm.connectorThreadItems.value!!.map { it.connectorThreadId })
		val joined = vm.row(first) as GenericConnectorInboxThreadItem
		val other = joined.copy(connectorSource = ConnectorSources.TELEGRAM)
		listOf(vm.row(invite), other).forEach(vm::toggleThreadFavourite)
		assertNull(vm.row(invite).isFavourite)
		assertEquals(2, FakeMatrixSdkState.favouriteWrites.size)
		vm.loadConnectorThreads()
		assertEquals(true, vm.row(first).isFavourite)
		assertEquals(false, vm.row(second).isFavourite)
	}

	private fun ContactListViewModel.reloaded(roomId: String): Boolean? {
		loadConnectorThreads()
		return row(roomId).isFavourite
	}

	@Test fun `confirmed value survives reloads until sync, then other clients win`() {
		val vm = viewModel()
		FakeMatrixSdkState.favouriteSyncDelayed = true
		vm.toggleThreadFavourite(vm.row(first))
		assertEquals(true, vm.reloaded(first))

		FakeMatrixSdkState.favouriteRooms.add(first)
		assertEquals(true, vm.reloaded(first))
		FakeMatrixSdkState.favouriteRooms.remove(first)
		assertEquals(false, vm.reloaded(first))
	}

	@Test fun `late sync of an older write does not undo a newer one`() {
		val vm = viewModel()
		FakeMatrixSdkState.favouriteSyncDelayed = true
		vm.toggleThreadFavourite(vm.row(first))
		vm.toggleThreadFavourite(vm.row(first))
		assertEquals(false, vm.reloaded(first))

		FakeMatrixSdkState.favouriteRooms.add(first)
		assertEquals(false, vm.reloaded(first))
	}

	@Test fun `unsynced value expires`() {
		val vm = viewModel()
		FakeMatrixSdkState.favouriteSyncDelayed = true
		vm.toggleThreadFavourite(vm.row(first))
		ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
		assertEquals(false, vm.reloaded(first))
	}

	@Test fun `failed write keeps the state and reports it`() {
		val vm = viewModel()
		FakeMatrixSdkState.favouriteFailureToThrow = ClientException.Generic("failed", "failed")
		vm.toggleThreadFavourite(vm.row(first))
		assertEquals(false, vm.row(first).isFavourite)
		assertEquals(R.string.connector_favourite_failed, vm.connectorMuteFeedback.lastValue)
		assertEquals(true, vm.canToggleFavourite(vm.row(first)))
	}

	@Test fun `row is marked and offers the matching action`() {
		val vm = viewModel()
		val controller = Robolectric.buildActivity(Activity::class.java)
		val context = controller.get().apply { setTheme(R.style.BriarTheme) }
		EmojiManager.install(GoogleEmojiProvider())
		controller.setup()
		val view = LayoutInflater.from(context).inflate(R.layout.list_item_connector_thread, null)
		context.setContentView(view)
		val holder = ConnectorInboxThreadViewHolder(view)
		fun show(item: ConnectorInboxThreadItem): Pair<String, List<String>> {
			holder.bind(
				item, { _, _ -> }, null, { false }, null, { false }, null, { false },
				null, { false }, {}, { true },
			)
			view.performLongClick()
			val menu = holder.copyMenu!!.menu
			val titles = (0 until menu.size()).map { menu.getItem(it).title.toString() }
			return view.findViewById<TextView>(R.id.connectorThreadBadge).text.toString() to titles
		}
		val add = context.getString(R.string.matrix_inbox_favourite)
		val remove = context.getString(R.string.matrix_inbox_remove_favourite)
		val (plainBadge, plainMenu) = show(vm.row(first))
		assertEquals(false, plainBadge.contains("Favourite"))
		assertEquals(listOf(add), plainMenu.filter { it == add || it == remove })
		val (badge, menu) = show(vm.row(second))
		assertEquals(true, badge.endsWith("Favourite"))
		assertEquals(listOf(remove), menu.filter { it == add || it == remove })
		controller.pause().stop().destroy()
	}
}
