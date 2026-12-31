package org.briarproject.briar.matrix

import android.app.Application
import android.widget.FrameLayout
import android.widget.TextView
import org.briarproject.bramble.test.SettableClock
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationAdapter
import org.briarproject.briar.android.connector.ConnectorConversationMessageItem
import org.briarproject.briar.android.connector.ConnectorConversationRow
import org.briarproject.briar.android.connector.ConnectorReplyTarget
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.FakeTimelineEventSpec
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixPollPlaceholderTest {

	@After
	fun tearDown() = FakeMatrixSdkState.reset()

	@Test
	fun `polls show their question without disturbing other messages`() {
		val long = "Where shall we meet? ".repeat(60).trim()
		val bidi = "מתי ניפגש? Friday at 5 אחר הצהריים"
		val rows = loadRows(
			event("\$text", 1_000uL, body = "hello"),
			event("\$normal", 2_000uL, MsgLikeKind.Poll("Lunch?")),
			event("\$empty", 3_000uL, MsgLikeKind.Poll("  ")),
			event("\$long", 4_000uL, MsgLikeKind.Poll(long)),
			event("\$bidi", 5_000uL, MsgLikeKind.Poll(bidi), own = true),
			event("\$ended", 6_000uL, MsgLikeKind.Poll("Done?", endTime = 6_500uL)),
			event("\$edited", 7_000uL, MsgLikeKind.Poll("New?", hasBeenEdited = true)),
		)

		assertEquals(
			listOf(ConnectorMessageType.TEXT) + List(6) { ConnectorMessageType.POLL },
			rows.map { it.type },
		)
		assertEquals("@alice:example.org", rows[1].sender)
		assertEquals(true, rows[4].isOutgoing)

		val context = RuntimeEnvironment.getApplication()
		val adapter = ConnectorConversationAdapter()
		adapter.submitList(rows.map { ConnectorConversationRow.Message(it) })
		val shown = rows.indices.map { index ->
			val holder = adapter.onCreateViewHolder(FrameLayout(context), adapter.getItemViewType(index))
			adapter.onBindViewHolder(holder, index)
			holder.itemView.findViewById<TextView>(R.id.connectorMessageText).text.toString()
		}
		assertEquals(
			listOf(
				"hello",
				"Poll\nLunch?",
				"Poll",
				"Poll\n$long",
				"Poll\n$bidi",
				"Poll\nDone?\nPoll ended",
				context.getString(R.string.connector_message_edited, "Poll\nNew?"),
			),
			shown,
		)
		assertEquals("Poll: Lunch?", ConnectorReplyTarget.from(rows[1], context.resources).preview)
		assertEquals("Poll", ConnectorReplyTarget.from(rows[2], context.resources).preview)
	}

	private fun event(
		id: String,
		timestamp: ULong,
		poll: MsgLikeKind.Poll? = null,
		body: String? = null,
		own: Boolean = false,
	) = TimelineItem(
		FakeTimelineEventSpec(
			EventOrTransactionId.EventId(id),
			if (own) "@me:example.org" else "@alice:example.org",
			body,
			timestamp,
			own,
			poll = poll,
		),
	)

	private fun loadRows(vararg events: TimelineItem): List<ConnectorConversationMessageItem> {
		val client = ReflectiveMatrixHomeserverDiscoveryClient(discoveryTimeoutMs = 1_000L)
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(TimelineDiff.Reset(events.toList()))
		val auth = mock(MatrixAuthSession::class.java)
		`when`(auth.getSnapshot()).thenReturn(
			MatrixAuthSession.Snapshot(
				MatrixAuthState.READY,
				MatrixAuthSession.RecoverableErrorDetail.NONE,
			),
		)
		val connector = MatrixRoomConnector(
			mock(MatrixRoomSnapshotClient::class.java),
			auth,
			client,
			mock(MatrixMessageSendClient::class.java),
			SettableClock(AtomicLong(0L)),
		)
		val result = connector.getRecentMessageReadResult("!room:example.org", 10)
		return ConnectorConversationMessageItem.fromMessages(
			(result as ConnectorMessageReadResult.Success).messages,
		)
	}
}
