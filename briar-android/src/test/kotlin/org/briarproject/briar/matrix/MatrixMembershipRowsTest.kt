package org.briarproject.briar.matrix

import android.app.Application
import android.widget.FrameLayout
import android.widget.TextView
import org.briarproject.bramble.test.SettableClock
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationAdapter
import org.briarproject.briar.android.connector.ConnectorConversationMessageItem
import org.briarproject.briar.android.connector.ConnectorConversationRow
import org.briarproject.briar.android.connector.ConnectorConversationSearchState
import org.briarproject.briar.android.connector.ConnectorReplyTarget
import org.briarproject.briar.android.connector.newIncomingMessageIds
import org.briarproject.briar.android.connector.unreadAnchor
import org.briarproject.briar.android.contact.MatrixNotificationBaseline
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.FakeTimelineEventSpec
import org.matrix.rustcomponents.sdk.MembershipChange
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.matrix.rustcomponents.sdk.TimelineItemContent
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixMembershipRowsTest {

	private val room = "!room:example.org"

	@After
	fun tearDown() = FakeMatrixSdkState.reset()

	@Test
	fun `each membership change shows a row naming the member`() {
		val changes = listOf(
			MembershipChange.JOINED,
			MembershipChange.INVITATION_ACCEPTED,
			MembershipChange.LEFT,
			MembershipChange.INVITED,
			MembershipChange.KNOCK_ACCEPTED,
			MembershipChange.KICKED,
			MembershipChange.KICKED_AND_BANNED,
		)
		val rows = read(changes.mapIndexed { i, change -> member("\$m$i", i, change, "Bob") })
			.let(ConnectorConversationMessageItem::fromMessages)
		val context = RuntimeEnvironment.getApplication()
		val adapter = ConnectorConversationAdapter()
		adapter.submitList(rows.map { ConnectorConversationRow.Message(it) })

		val shown = rows.indices.map { index ->
			val holder = adapter.onCreateViewHolder(FrameLayout(context), adapter.getItemViewType(index))
			adapter.onBindViewHolder(holder, index)
			holder.itemView.findViewById<TextView>(R.id.connectorDaySeparatorText).text.toString()
		}

		assertEquals(
			listOf(
				"Bob joined",
				"Bob joined",
				"Bob left",
				"Bob was invited",
				"Bob was invited",
				"Bob was removed",
				"Bob was removed",
			),
			shown,
		)
	}

	@Test
	fun `other changes are ignored and missing names fall back to the user id`() {
		val handled = setOf(
			"JOINED",
			"INVITATION_ACCEPTED",
			"LEFT",
			"INVITED",
			"KNOCK_ACCEPTED",
			"KICKED",
			"KICKED_AND_BANNED",
		)
		val ignored = MembershipChange.values().filter { it.name !in handled } + null
		val events = ignored.mapIndexed { i, change -> member("\$i$i", i, change, "Bob") } +
			member("\$none", 50, MembershipChange.JOINED, null) +
			member("\$blank", 51, MembershipChange.JOINED, " \u202e ")

		val messages = read(events)

		assertEquals(listOf("\$none", "\$blank"), messages.map { it.messageId })
		assertEquals(List(2) { "@bob:example.org" }, messages.map { it.text })
	}

	@Test
	fun `membership rows do not alert, count as unread, take replies or match search`() {
		val before = read(listOf(text("\$a", 1)))
		val after = read(listOf(text("\$a", 1), member("\$join", 9, MembershipChange.JOINED, "Bob")))
		val items = ConnectorConversationMessageItem.fromMessages(after)

		val baseline = MatrixNotificationBaseline()
		baseline.update(room, this, before)
		assertEquals(emptyList<ConnectorMessage>(), baseline.update(room, this, after))
		// A message older than the join, delivered late, still alerts.
		val late = read(listOf(text("\$a", 1), text("\$b", 5)))
		assertEquals(listOf("\$b"), baseline.update(room, this, late).map { it.messageId })
		assertEquals(emptyList<String>(), newIncomingMessageIds(items.take(1), items))
		assertEquals(items[0].stableId, unreadAnchor(items, 1))
		assertFalse(ConnectorReplyTarget.canReplyTo(items[1]))
		assertEquals(emptyList<String>(), ConnectorConversationSearchState.findMatches(items, "Bob"))
		assertEquals(
			listOf(items[0].stableId),
			ConnectorConversationSearchState.findMatches(items, ""),
		)
	}

	@Test
	fun `membership rows use no message slots and never become the room preview`() {
		val events = listOf(
			text("\$a", 1),
			text("\$b", 2),
			member("\$join", 3, MembershipChange.JOINED, "Bob"),
		)

		assertEquals(listOf("\$b", "\$join"), read(events, limit = 1).map { it.messageId })
		val thread = connector(events, limit = 1).getRecentThreads(10).single()
		assertEquals("hello", thread.latestMessageText)
		assertEquals(ConnectorMessageType.TEXT, thread.latestMessageType)
		assertEquals(2, thread.latestActivityDateSeconds)
	}

	private fun read(events: List<TimelineItem>, limit: Int = 50): List<ConnectorMessage> {
		val result = connector(events, limit).getRecentMessageReadResult(room, limit)
		return (result as ConnectorMessageReadResult.Success).messages
	}

	private fun connector(events: List<TimelineItem>, limit: Int): MatrixRoomConnector {
		FakeMatrixSdkState.reset()
		val client = ReflectiveMatrixHomeserverDiscoveryClient(discoveryTimeoutMs = 1_000L)
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec(room))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(TimelineDiff.Reset(events))
		val auth = mock(MatrixAuthSession::class.java)
		`when`(auth.getSnapshot()).thenReturn(
			MatrixAuthSession.Snapshot(
				MatrixAuthState.READY,
				MatrixAuthSession.RecoverableErrorDetail.NONE,
			),
		)
		val rooms = mock(MatrixRoomSnapshotClient::class.java)
		`when`(rooms.getJoinedRooms(10)).thenReturn(listOf(MatrixRoomSnapshot(room, "Room")))
		return MatrixRoomConnector(
			rooms,
			auth,
			client,
			client,
			SettableClock(AtomicLong(0L)),
		)
	}

	private fun text(id: String, seconds: Int) = event(id, seconds, body = "hello")

	private fun member(id: String, seconds: Int, change: MembershipChange?, name: String?) = event(
		id,
		seconds,
		membership = TimelineItemContent.RoomMembership("@bob:example.org", name, change),
	)

	private fun event(
		id: String,
		seconds: Int,
		body: String? = null,
		membership: TimelineItemContent.RoomMembership? = null,
	) = TimelineItem(
		FakeTimelineEventSpec(
			EventOrTransactionId.EventId(id),
			"@alice:example.org",
			body,
			(seconds * 1_000).toULong(),
			membership = membership,
		),
	)
}
