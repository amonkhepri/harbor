package org.briarproject.briar.android.connector

import android.app.Application
import android.widget.FrameLayout
import android.widget.TextView
import org.briarproject.bramble.test.SettableClock
import org.briarproject.briar.R
import org.briarproject.briar.android.contact.MatrixNotificationBaseline
import org.briarproject.briar.android.util.UiUtils.formatDate
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.matrix.MatrixRoomConnector
import org.briarproject.briar.matrix.MatrixRoomSnapshot
import org.briarproject.briar.matrix.MatrixRoomSnapshotClient
import org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.FakeTimelineEventSpec
import org.matrix.rustcomponents.sdk.ProfileDetails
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
class MatrixCallPlaceholderTest {

	private val room = "!room:example.org"

	@After
	fun tearDown() = FakeMatrixSdkState.reset()

	@Test
	fun `both call kinds show a row with sender and time, unknown content does not`() {
		val rows = items(
			read(
				listOf(
					call("\$invite", 1, TimelineItemContent.CallInvite),
					call("\$rtc", 2, TimelineItemContent.RtcNotification(), own = true),
					call("\$unknown", 3, TimelineItemContent.Other),
				),
			),
		)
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
				"Call · Bob · ${formatDate(context, 1_000L)}",
				"Call · You · ${formatDate(context, 2_000L)}",
			),
			shown,
		)
		// Ignored senders are filtered by this ID, which only incoming rows carry.
		assertEquals(listOf("@bob:example.org", null), rows.map { it.senderId })
	}

	@Test
	fun `call rows are not found, forwarded, copied, replied to or alerted`() {
		val text = text("\$a", 1)
		val events = listOf(
			text,
			call("\$invite", 2, TimelineItemContent.CallInvite),
			call("\$rtc", 3, TimelineItemContent.RtcNotification()),
		)
		val messages = read(events)
		val rows = items(messages)

		rows.drop(1).forEach {
			assertFalse(ConnectorReplyTarget.canReplyTo(it))
			assertFalse(canForwardAttachment(it))
			assertFalse(canShareText(it))
		}
		listOf("", "Call", "Bob").forEach { query ->
			val found = ConnectorConversationSearchState.findMatches(rows, query)
			assertFalse(rows[1].stableId in found || rows[2].stableId in found)
		}
		val baseline = MatrixNotificationBaseline()
		baseline.update(room, this, read(listOf(text)))
		assertEquals(emptyList<ConnectorMessage>(), baseline.update(room, this, messages))
		assertEquals(emptyList<String>(), newIncomingMessageIds(rows.take(1), rows))
		assertEquals(rows[0].stableId, unreadAnchor(rows, 1))
	}

	@Test
	fun `call rows use no message slots and never become the room preview`() {
		val events = listOf(
			text("\$a", 1),
			text("\$b", 2),
			call("\$invite", 3, TimelineItemContent.CallInvite),
		)

		assertEquals(listOf("\$b", "\$invite"), read(events, limit = 1).map { it.messageId })
		val thread = connector(events, limit = 1).getRecentThreads(10).single()
		assertEquals("hello", thread.latestMessageText)
		assertEquals(ConnectorMessageType.TEXT, thread.latestMessageType)
	}

	private fun items(messages: List<ConnectorMessage>) =
		ConnectorConversationMessageItem.fromMessages(messages)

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
		return MatrixRoomConnector(rooms, auth, client, client, SettableClock(AtomicLong(0L)))
	}

	private fun text(id: String, seconds: Int) = TimelineItem(
		FakeTimelineEventSpec(
			EventOrTransactionId.EventId(id),
			"@bob:example.org",
			"hello",
			(seconds * 1_000).toULong(),
		),
	)

	private fun call(id: String, seconds: Int, content: TimelineItemContent, own: Boolean = false) =
		TimelineItem(
			FakeTimelineEventSpec(
				EventOrTransactionId.EventId(id),
				if (own) "@alice:example.org" else "@bob:example.org",
				null,
				(seconds * 1_000).toULong(),
				own = own,
				senderProfile = ProfileDetails.Ready("Bob"),
				contentOverride = content,
			),
		)
}
