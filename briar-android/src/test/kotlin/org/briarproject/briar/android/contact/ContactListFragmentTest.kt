package org.briarproject.briar.android.contact

import android.content.Intent
import android.view.MenuInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.PopupMenu
import androidx.fragment.app.FragmentActivity
import androidx.appcompat.app.AlertDialog
import org.briarproject.briar.R
import org.briarproject.briar.android.activity.ActivityComponent
import org.briarproject.briar.android.connector.ConnectorConversationActivity
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.ACCOUNT_UNAVAILABLE
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.EMPTY
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.LOAD_FAILED
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.LOADING
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.NONE
import org.briarproject.briar.android.fragment.BaseFragment
import org.briarproject.briar.android.fragment.BaseFragment.BaseFragmentListener
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = android.app.Application::class)
class ContactListFragmentTest {

	@Test
	fun testManualRefreshActionIsRecognized() {
		listOf(
			R.id.action_refresh_connector_threads to true,
			android.R.id.home to false,
			R.id.action_add_contact_remotely to false,
		).forEach { (actionId, expected) ->
			assertEquals(expected, ContactListFragment.isManualRefreshAction(actionId))
		}
	}

	@Test
	fun testManualRefreshVisibilityHidesWhileLoading() {
		listOf(
			LOADING to false,
			NONE to true,
			EMPTY to true,
			ACCOUNT_UNAVAILABLE to true,
			LOAD_FAILED to true,
		).forEach { (state, expected) ->
			assertEquals(
				expected,
				ContactListFragment.shouldShowManualRefreshAction(
					true,
					state,
				),
			)
		}
		assertEquals(
			false,
			ContactListFragment.shouldShowManualRefreshAction(
				false,
				NONE,
			),
		)
	}

	@Test
	fun testTelegramAvailabilityUsesSanitizedEmptyText() {
		mapOf(
			NONE to R.string.no_contacts,
			LOADING to R.string.connector_inbox_loading,
			ConnectorInboxAvailabilityState.SESSION_EXPIRED to R.string.connector_inbox_session_expired,
			ACCOUNT_UNAVAILABLE to R.string.connector_inbox_account_unavailable,
			EMPTY to R.string.connector_inbox_empty,
			LOAD_FAILED to R.string.connector_inbox_load_failed,
		).forEach { (state, emptyText) ->
			assertEquals(emptyText, ContactListFragment.emptyTextForState(state))
		}
	}

	@Test
	fun testTelegramAvailabilityDoesNotAddEmptyAction() {
		ConnectorInboxAvailabilityState.values().forEach { state ->
			val expected = when (state) {
				NONE -> R.string.no_contacts_action
				ConnectorInboxAvailabilityState.SESSION_EXPIRED -> R.string.connector_reconnect
				else -> 0
			}
			assertEquals(expected, ContactListFragment.emptyActionTextForState(state))
		}
	}

	@Test
	fun testAggregateAvailabilityStatePrioritizesMostUrgentConnector() {
		// A Matrix-only problem must not be masked by an unrelated Telegram
		// state, in either priority direction.
		assertEquals(
			LOADING,
			ContactListFragment.aggregateAvailabilityState(
				mapOf(ConnectorSources.TELEGRAM to EMPTY, ConnectorSources.MATRIX to LOADING),
			),
		)
		assertEquals(
			ConnectorInboxAvailabilityState.SESSION_EXPIRED,
			ContactListFragment.aggregateAvailabilityState(
				mapOf(
					ConnectorSources.TELEGRAM to ACCOUNT_UNAVAILABLE,
					ConnectorSources.MATRIX to ConnectorInboxAvailabilityState.SESSION_EXPIRED,
				),
			),
		)
		assertEquals(
			ACCOUNT_UNAVAILABLE,
			ContactListFragment.aggregateAvailabilityState(
				mapOf(ConnectorSources.TELEGRAM to NONE, ConnectorSources.MATRIX to ACCOUNT_UNAVAILABLE),
			),
		)
		assertEquals(
			LOAD_FAILED,
			ContactListFragment.aggregateAvailabilityState(
				mapOf(
					ConnectorSources.TELEGRAM to ACCOUNT_UNAVAILABLE,
					ConnectorSources.MATRIX to LOAD_FAILED,
				),
			),
		)
		assertEquals(
			EMPTY,
			ContactListFragment.aggregateAvailabilityState(mapOf(ConnectorSources.MATRIX to EMPTY)),
		)
		assertEquals(
			NONE,
			ContactListFragment.aggregateAvailabilityState(emptyMap()),
		)
	}

	@Test
	fun testAggregateAvailabilityStateEmptyWinsOverNoneWithoutConsensus() {
		// This is a priority scan, not a consensus check: a single EMPTY
		// connector wins even though another enabled connector is NONE.
		assertEquals(
			EMPTY,
			ContactListFragment.aggregateAvailabilityState(
				mapOf(ConnectorSources.TELEGRAM to NONE, ConnectorSources.MATRIX to EMPTY),
			),
		)
	}

	@Test
	fun routesMatrixInboxClickToConnectorConversationActivityWithRoomExtras() {
		val item = FakeConnectorInboxThreadItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			title = "Room title",
		)

		val intent = ContactListFragment.createConnectorConversationIntent(
			RuntimeEnvironment.getApplication(),
			item,
		)

		assertNotNull(intent)
		assertEquals(
			ConnectorConversationActivity::class.java.name,
			intent!!.component?.className,
		)
		assertEquals("matrix", intent.getStringExtra(ConnectorConversationActivity.SOURCE_ID))
		assertEquals(
			"!room:example.org",
			intent.getStringExtra(ConnectorConversationActivity.THREAD_ID),
		)
		assertEquals("Room title", intent.getStringExtra(ConnectorConversationActivity.THREAD_TITLE))
	}

	@Test
	fun testInvitedMatrixInboxItemReturnsNullConversationIntent() {
		val item = FakeConnectorInboxThreadItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			title = "Room title",
			isInvited = true,
		)

		val intent = ContactListFragment.createConnectorConversationIntent(
			RuntimeEnvironment.getApplication(),
			item,
		)

		assertNull(intent)
	}

	@Test
	fun testInvitedTelegramInboxItemReturnsNullConversationIntent() {
		val item = FakeConnectorInboxThreadItem(
			connectorSource = ConnectorSources.TELEGRAM,
			connectorThreadId = "555",
			title = "Telegram Chat",
			isInvited = true,
		)

		val intent = ContactListFragment.createConnectorConversationIntent(
			RuntimeEnvironment.getApplication(),
			item,
		)

		assertNull(intent)
	}

	@Test
	fun testInvitationRequiresExplicitAcceptanceBeforeOpeningConversation() {
		val activity = Robolectric.buildActivity(TestActivity::class.java).setup().get()
		val fragment = TestContactListFragment()
		activity.supportFragmentManager.beginTransaction().add(fragment, "tag").commitNow()

		val invitedItem = FakeConnectorInboxThreadItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!invited:example.org",
			title = "Invited Room",
			isInvited = true,
		)
		activity.setTheme(R.style.BriarTheme)
		val vm = mock(ContactListViewModel::class.java)
		ContactListFragment::class.java.getDeclaredField("viewModel").apply {
			isAccessible = true
			set(fragment, vm)
		}
		val prepared = mock(
			org.briarproject.briar.api.connector.ConnectorRoomInvitationAccepter
				.PreparedAccept::class.java,
		)
		org.mockito.Mockito.`when`(vm.prepareAcceptInvitation(invitedItem)).thenReturn(prepared)
		fragment.onConnectorItemClick(View(activity), invitedItem)
		assertNull(fragment.startedIntent)
		assertEquals(
			0,
			org.mockito.Mockito.mockingDetails(vm).invocations.count {
				it.method.name == "acceptInvitation"
			},
		)
		val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
			as androidx.appcompat.app.AlertDialog
		dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
		org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
		val acceptCall = org.mockito.Mockito.mockingDetails(vm).invocations.single {
			it.method.name == "acceptInvitation"
		}
		assertEquals(prepared, acceptCall.arguments[0])

		val joinedItem = FakeConnectorInboxThreadItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!joined:example.org",
			title = "Joined Room",
			isInvited = false,
		)
		fragment.onConnectorItemClick(View(activity), joinedItem)
		assertNotNull(fragment.startedIntent)
		assertEquals(
			"!joined:example.org",
			fragment.startedIntent?.getStringExtra(ConnectorConversationActivity.THREAD_ID),
		)
	}

	@Test
	fun testDeclineRequiresConfirmationWithoutOpeningConversation() {
		val activity = Robolectric.buildActivity(TestActivity::class.java).setup().get()
		val fragment = TestContactListFragment()
		activity.supportFragmentManager.beginTransaction().add(fragment, "tag").commitNow()

		val invitedItem = FakeConnectorInboxThreadItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!invited:example.org",
			title = "Invited Room",
			isInvited = true,
		)
		activity.setTheme(R.style.BriarTheme)
		val vm = mock(ContactListViewModel::class.java)
		ContactListFragment::class.java.getDeclaredField("viewModel").apply {
			isAccessible = true
			set(fragment, vm)
		}
		val prepared = mock(
			org.briarproject.briar.api.connector.ConnectorRoomInvitationAccepter
				.PreparedAccept::class.java,
		)
		org.mockito.Mockito.`when`(vm.prepareAcceptInvitation(invitedItem)).thenReturn(prepared)
		val decline = mock(
			org.briarproject.briar.api.connector.ConnectorRoomInvitationDecliner.PreparedDecline::class.java,
		)
		org.mockito.Mockito.`when`(vm.prepareDeclineInvitation(invitedItem)).thenReturn(decline)
		fragment.onConnectorItemClick(View(activity), invitedItem)
		assertNull(fragment.startedIntent)
		assertEquals(
			0,
			org.mockito.Mockito.mockingDetails(vm).invocations.count {
				it.method.name == "declineInvitation"
			},
		)
		val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
			as androidx.appcompat.app.AlertDialog
		dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).performClick()
		org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
		val confirmation = org.robolectric.shadows.ShadowDialog.getLatestDialog()
			as androidx.appcompat.app.AlertDialog
		assertEquals(
			0,
			org.mockito.Mockito.mockingDetails(vm).invocations.count {
				it.method.name == "declineInvitation"
			},
		)
		confirmation.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
		org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
		val declineCall = org.mockito.Mockito.mockingDetails(vm).invocations.single {
			it.method.name == "declineInvitation"
		}
		assertEquals(decline, declineCall.arguments[0])

		assertNull(fragment.startedIntent)
	}

	class TestContactListFragment : ContactListFragment() {
		var startedIntent: Intent? = null
		override fun injectFragment(component: ActivityComponent) {}
		override fun onCreateView(
			inflater: android.view.LayoutInflater,
			container: android.view.ViewGroup?,
			savedInstanceState: android.os.Bundle?,
		): View = View(inflater.context)
		override fun startActivity(intent: Intent) {
			startedIntent = intent
		}
	}

	class TestActivity :
		FragmentActivity(),
		BaseFragmentListener {
		override fun getActivityComponent(): ActivityComponent = mock(ActivityComponent::class.java)
		override fun showNextFragment(f: BaseFragment) {}
		override fun handleException(e: java.lang.Exception) {}
		override fun runOnDbThread(runnable: Runnable) {
			runnable.run()
		}
	}

	@Test
	fun routesTelegramInboxClickToConnectorConversationActivityWithChatExtras() {
		val item = FakeConnectorInboxThreadItem(
			connectorSource = ConnectorSources.TELEGRAM,
			connectorThreadId = "555",
			title = "Chat title",
		)

		val intent = ContactListFragment.createConnectorConversationIntent(
			RuntimeEnvironment.getApplication(),
			item,
		)

		assertNotNull(intent)
		assertEquals(
			ConnectorConversationActivity::class.java.name,
			intent!!.component?.className,
		)
		assertEquals("telegram", intent.getStringExtra(ConnectorConversationActivity.SOURCE_ID))
		assertEquals("555", intent.getStringExtra(ConnectorConversationActivity.THREAD_ID))
		assertEquals("Chat title", intent.getStringExtra(ConnectorConversationActivity.THREAD_TITLE))
	}

	@Test
	fun testFilterActionRecognizedAndMapped() {
		assertEquals(InboxSourceFilter.All, ContactListFragment.filterForAction(R.id.action_filter_all))
		assertEquals(
			InboxSourceFilter.Matrix,
			ContactListFragment.filterForAction(R.id.action_filter_matrix),
		)
		assertEquals(
			InboxSourceFilter.Briar,
			ContactListFragment.filterForAction(R.id.action_filter_briar),
		)
		assertEquals(null, ContactListFragment.filterForAction(android.R.id.home))
		assertEquals(null, ContactListFragment.filterForAction(R.id.action_refresh_connector_threads))
	}

	@Test
	fun testFilterVisibilityRequiresEnabledConnector() {
		assertEquals(false, ContactListFragment.shouldShowFilterAction(false))
		assertEquals(true, ContactListFragment.shouldShowFilterAction(true))
	}

	@Test
	fun testOptionsMenuContainsFilterAndRefreshWithoutFabActions() {
		val context = RuntimeEnvironment.getApplication()
		val menu = PopupMenu(context, FrameLayout(context)).menu
		MenuInflater(context).inflate(R.menu.telegram_inbox_actions, menu)

		assertNotNull(menu.findItem(R.id.action_filter_inbox))
		assertNotNull(menu.findItem(R.id.action_refresh_connector_threads))
		assertNull(menu.findItem(R.id.action_add_contact_nearby))
		assertNull(menu.findItem(R.id.action_add_contact_remotely))

		val filterItem = menu.findItem(R.id.action_filter_inbox)
		val subMenu = filterItem.subMenu
		assertNotNull(subMenu)
		assertNotNull(subMenu!!.findItem(R.id.action_filter_all))
		assertNotNull(subMenu.findItem(R.id.action_filter_matrix))
		assertNotNull(subMenu.findItem(R.id.action_filter_briar))
	}

	@Test
	fun testFabSpeedDialMenuContainsOnlyAddContactActions() {
		val context = RuntimeEnvironment.getApplication()
		val menu = PopupMenu(context, FrameLayout(context)).menu
		MenuInflater(context).inflate(R.menu.contact_list_actions, menu)

		assertNull(menu.findItem(R.id.action_filter_inbox))
		assertNull(menu.findItem(R.id.action_refresh_connector_threads))
		assertNotNull(menu.findItem(R.id.action_add_contact_nearby))
		assertNotNull(menu.findItem(R.id.action_add_contact_remotely))
		assertEquals(2, menu.size())
	}

	@Test
	fun testFragmentOnCreateOptionsMenuInflatesOnlyFilterAndRefresh() {
		val context = RuntimeEnvironment.getApplication()
		val fragment = ContactListFragment()
		val menu = PopupMenu(context, FrameLayout(context)).menu
		fragment.onCreateOptionsMenu(menu, MenuInflater(context))

		assertNotNull(menu.findItem(R.id.action_filter_inbox))
		assertNotNull(menu.findItem(R.id.action_refresh_connector_threads))
		assertNull(menu.findItem(R.id.action_add_contact_nearby))
		assertNull(menu.findItem(R.id.action_add_contact_remotely))
	}

	@Test
	fun testCheckedIdForFilter() {
		assertEquals(
			R.id.action_filter_all,
			ContactListFragment.checkedIdForFilter(InboxSourceFilter.All),
		)
		assertEquals(
			R.id.action_filter_matrix,
			ContactListFragment.checkedIdForFilter(InboxSourceFilter.Matrix),
		)
		assertEquals(
			R.id.action_filter_briar,
			ContactListFragment.checkedIdForFilter(InboxSourceFilter.Briar),
		)
		assertEquals(
			R.id.action_filter_all,
			ContactListFragment.checkedIdForFilter(InboxSourceFilter.Telegram),
		)
	}

	@Test
	fun testEffectiveFilterResetsToAllWhenConnectorsDisabled() {
		assertEquals(
			InboxSourceFilter.All,
			ContactListFragment.effectiveFilter(false, InboxSourceFilter.Matrix),
		)
		assertEquals(
			InboxSourceFilter.All,
			ContactListFragment.effectiveFilter(false, InboxSourceFilter.Briar),
		)
		assertEquals(
			InboxSourceFilter.All,
			ContactListFragment.effectiveFilter(false, InboxSourceFilter.All),
		)
		assertEquals(
			InboxSourceFilter.Matrix,
			ContactListFragment.effectiveFilter(true, InboxSourceFilter.Matrix),
		)
		assertEquals(
			InboxSourceFilter.Briar,
			ContactListFragment.effectiveFilter(true, InboxSourceFilter.Briar),
		)
		assertEquals(
			InboxSourceFilter.All,
			ContactListFragment.effectiveFilter(true, InboxSourceFilter.All),
		)
	}

	@Test
	fun testMarkUnreadFailureShowsSnackbarAndSuccessDoesNot() {
		val controller = Robolectric.buildActivity(TestActivity::class.java)
		val host = controller.get().apply { setTheme(R.style.BriarTheme) }
		controller.setup()
		val fragment = TestContactListFragment()
		host.supportFragmentManager.beginTransaction()
			.add(android.R.id.content, fragment, "tag").commitNow()
		val vm = mock(ContactListViewModel::class.java)
		ContactListFragment::class.java.getDeclaredField("viewModel")
			.apply { isAccessible = true }.set(fragment, vm)
		val item = FakeConnectorInboxThreadItem(ConnectorSources.MATRIX, "!room:example.org")
		org.mockito.Mockito.`when`(vm.canMarkUnread(item)).thenReturn(true, false)
		assertEquals(true, fragment.canMarkConnectorThreadUnread(item))
		assertEquals(false, fragment.canMarkConnectorThreadUnread(item))
		for (success in listOf(true, false)) {
			fragment.onMarkConnectorThreadUnread(item)
			val call = org.mockito.Mockito.mockingDetails(vm).invocations
				.last { it.method.name == "markThreadUnread" }
			@Suppress("UNCHECKED_CAST")
			(call.arguments[1] as androidx.core.util.Consumer<Boolean>).accept(success)
			org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
			val textView = host.findViewById<android.widget.TextView>(
				com.google.android.material.R.id.snackbar_text,
			)
			val expected = if (success) null else host.getString(R.string.connector_mark_unread_failed)
			assertEquals(expected, textView?.text?.toString())
		}
	}

	@Test
	fun testLeaveRoomNamesRoomAndOnlyLeavesOnConfirm() {
		val controller = Robolectric.buildActivity(TestActivity::class.java)
		val host = controller.get().apply { setTheme(R.style.BriarTheme) }
		controller.setup()
		val fragment = TestContactListFragment()
		host.supportFragmentManager.beginTransaction()
			.add(android.R.id.content, fragment, "tag").commitNow()
		val vm = mock(ContactListViewModel::class.java)
		ContactListFragment::class.java.getDeclaredField("viewModel")
			.apply { isAccessible = true }.set(fragment, vm)
		val item = FakeConnectorInboxThreadItem(ConnectorSources.MATRIX, "!room:example.org")
		var leaves = 0
		org.mockito.Mockito.`when`(vm.prepareLeaveRoom(item))
			.thenReturn(ContactListViewModel.LeaveRoomRequest("Room") { leaves++ })
		for (button in listOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE)) {
			fragment.onLeaveConnectorThread(item)
			val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog() as AlertDialog
			assertEquals(
				host.getString(R.string.connector_leave_room_confirm_named, "Room"),
				dialog.findViewById<android.widget.TextView>(android.R.id.message)!!.text.toString(),
			)
			assertEquals(0, leaves)
			dialog.getButton(button).performClick()
			org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
		}
		assertEquals(1, leaves)
	}

	@Test
	fun testMuteToggleActionAndFeedbackSurviveRotationWithoutReplaying() {
		val feedback = org.briarproject.briar.android.viewmodel.MutableLiveEvent<Int>()
		val vm = mock(ContactListViewModel::class.java)
		org.mockito.Mockito.`when`(vm.connectorMuteFeedback).thenReturn(feedback)
		val item = FakeConnectorInboxThreadItem(ConnectorSources.MATRIX, "!r:e", isMuted = false)
		org.mockito.Mockito.`when`(vm.canToggleMute(item)).thenReturn(true, false)
		fun mount(): Pair<TestActivity, TestContactListFragment> {
			val host = Robolectric.buildActivity(TestActivity::class.java).setup().get()
			host.setTheme(R.style.BriarTheme)
			val f = TestContactListFragment()
			host.supportFragmentManager.beginTransaction().add(android.R.id.content, f, "t").commitNow()
			ContactListFragment::class.java.getDeclaredField("viewModel")
				.apply { isAccessible = true }.set(f, vm)
			f.observeConnectorMuteFeedback(f.viewLifecycleOwner)
			return host to f
		}
		fun snackbar(h: TestActivity): String? {
			org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
			val id = com.google.android.material.R.id.snackbar_text
			return h.findViewById<android.widget.TextView>(id)?.text?.toString()
		}
		val (h1, f1) = mount()
		assertEquals(true, f1.canToggleConnectorThreadMute(item))
		f1.onToggleConnectorThreadMute(item)
		org.mockito.Mockito.verify(vm).toggleThreadMute(item)
		h1.supportFragmentManager.beginTransaction().remove(f1).commitNow()
		feedback.setEvent(R.string.connector_room_notifications_failed)
		assertNull(snackbar(h1))
		val (h2, f2) = mount()
		assertEquals(false, f2.canToggleConnectorThreadMute(item))
		assertEquals(h2.getString(R.string.connector_room_notifications_failed), snackbar(h2))
		assertNull(snackbar(mount().first))
	}
}
