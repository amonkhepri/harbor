package org.briarproject.briar.android.connector

import android.widget.FrameLayout
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorConversationActivity.MemberListView
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.matrix.DisabledMatrixConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = LifecycleApplication::class)
class MatrixSenderMemberTest {
	private val connector = RosterConnector()
	private val incoming = messageForConfirmation("latest").copy(
		connectorThreadId = ROOM,
		isOutgoing = false,
		connectorSource = ConnectorSources.MATRIX,
		senderId = "@alice:example.org",
	)

	@Test
	fun entryOpensMemberListFilteredToSenderId() {
		val activity = open()
		val holder = longPress(activity, incoming)
		assertEquals("Show in member list", holder.entry()?.title.toString())
		holder.choose()
		val dialog = activity.activeMembersDialog!!
		val content = MemberListView.findIn(dialog)!!
		assertEquals("@alice:example.org", content.filter.text.toString())

		// A dialog that is already open is kept as it is.
		longPress(activity, incoming.copy(senderId = "@bob:example.org")).choose()
		assertSame(dialog, activity.activeMembersDialog)
		assertEquals("@alice:example.org", content.filter.text.toString())

		// A sender no longer in the page still gets the filtered list, without another fetch size.
		dialog.dismiss()
		longPress(activity, incoming.copy(senderId = "@gone:example.org")).choose()
		val reopened = MemberListView.findIn(activity.activeMembersDialog!!)!!
		assertEquals("@gone:example.org", reopened.filter.text.toString())
		assertNull(reopened.selectedMember)
		assertEquals(List(2) { ConnectorConversationActivity.ROOM_MEMBERS_PAGE_SIZE }, connector.limits)
	}

	@Test
	fun ownDeletedAndInvalidSendersHaveNoEntry() {
		val activity = open()
		listOf(
			incoming.copy(isOutgoing = true),
			incoming.copy(type = ConnectorMessageType.DELETED),
			incoming.copy(senderId = null),
			incoming.copy(senderId = "alice"),
			incoming.copy(senderId = "@al ice:example.org"),
		).forEach { assertNull(it.toString(), longPress(activity, it).entry()) }
	}

	@Test
	fun unsupportedRoomAndRoomSwitchOpenNothing() {
		val activity = open()
		val holder = longPress(activity, incoming)
		connector.supported = false
		holder.choose()
		assertNull(activity.activeMembersDialog)

		connector.supported = true
		val stale = longPress(activity, incoming)
		setField(activity, "threadId", "!other:example.org")
		stale.choose()
		assertNull(activity.activeMembersDialog)
	}

	private fun open(): ConnectorConversationActivity {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		Localizer.initialize(app.getSharedPreferences("test", 0))
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { r -> r.run() })
		val intent = ConnectorConversationActivity.intent(app, ConnectorSources.MATRIX_ID, ROOM)
		val controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		controller.get().setTheme(R.style.BriarTheme)
		return controller.setup().get().also { shadowOf(it.mainLooper).idle() }
	}

	private fun longPress(
		activity: ConnectorConversationActivity,
		item: ConnectorConversationMessageItem,
	): ConnectorConversationAdapter.MessageViewHolder {
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		adapter.submitList(null)
		adapter.submitList(listOf(ConnectorConversationRow.Message(item)))
		shadowOf(activity.mainLooper).idle()
		val parent = FrameLayout(activity)
		val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
			as ConnectorConversationAdapter.MessageViewHolder
		parent.addView(holder.itemView)
		adapter.onBindViewHolder(holder, 0)
		holder.itemView.performLongClick()
		return holder
	}

	private fun ConnectorConversationAdapter.MessageViewHolder.entry() =
		latestPopupMenu?.menu?.findItem(
			ConnectorConversationAdapter.MessageViewHolder.ACTION_SHOW_SENDER_MEMBER,
		)

	private fun ConnectorConversationAdapter.MessageViewHolder.choose() {
		latestPopupMenu!!.menu.performIdentifierAction(entry()!!.itemId, 0)
		shadowOf(itemView.context.mainLooper).idle()
	}

	private class RosterConnector :
		ReadOnlyConnector by DisabledMatrixConnector(),
		ConnectorRoomMembers {
		var supported = true
		val limits = mutableListOf<Int>()
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun prepareRoomMembers(threadId: String) =
			object : ConnectorRoomMembers.PreparedMembers {
				override fun isCurrent() = true
				override fun loadMembers(limit: Int): MemberPage {
					limits.add(limit)
					return MemberPage(listOf(Member("@alice:example.org", "Alice", Membership.JOINED)))
				}
			}.takeIf { supported }
	}

	private companion object {
		const val ROOM = "!sender-member:example.org"
	}
}
