package org.briarproject.briar.matrix

import android.app.Application
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import org.briarproject.bramble.test.SettableClock
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationAdapter
import org.briarproject.briar.android.connector.ConnectorConversationMessageItem
import org.briarproject.briar.android.connector.ConnectorConversationRow
import org.briarproject.briar.android.connector.ConnectorReplyTarget
import org.briarproject.briar.android.connector.toTimelineRows
import org.briarproject.briar.android.connector.unreadAnchor
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.FakeTimelineEventSpec
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixStickerPlaceholderTest {

	@After
	fun tearDown() = FakeMatrixSdkState.reset()

	@Test
	fun `stickers become labelled rows without disturbing other messages`() {
		val rows = loadRows(
			event("\$text", "hello", 1_000uL),
			event("\$in", "alt text", 90_000_000uL, sticker = true),
			event("\$own", "alt text", 90_001_000uL, own = true, sticker = true),
		)

		assertEquals(
			listOf(
				ConnectorMessageType.TEXT,
				ConnectorMessageType.STICKER,
				ConnectorMessageType.STICKER,
			),
			rows.map { it.type },
		)
		assertEquals(listOf("hello", "", ""), rows.map { it.text })
		assertEquals(listOf(false, false, true), rows.map { it.isOutgoing })
		assertEquals(listOf("@alice:example.org", "@alice:example.org", null), rows.map { it.sender })
		assertEquals(90_000_000L, rows[1].dateMillis)
		assertNull(rows[1].attachment)

		val anchor = unreadAnchor(rows, 2)
		assertEquals(rows[1].stableId, anchor)
		val timeline = rows.toTimelineRows(TimeZone.getTimeZone("UTC"), anchor)
		assertEquals(
			listOf("DaySeparator", "Message", "DaySeparator", "NewMessages", "Message", "Message"),
			timeline.map { it.javaClass.simpleName },
		)

		val context = RuntimeEnvironment.getApplication()
		val adapter = ConnectorConversationAdapter()
		adapter.submitList(rows.map { ConnectorConversationRow.Message(it) })
		rows.forEachIndexed { index, item ->
			val holder = adapter.onCreateViewHolder(FrameLayout(context), adapter.getItemViewType(index))
			adapter.onBindViewHolder(holder, index)
			val body = holder.itemView.findViewById<TextView>(R.id.connectorMessageText)
			val expected = if (item.type == ConnectorMessageType.STICKER) "Sticker" else "hello"
			assertEquals(expected, body.text.toString())
			val sender = holder.itemView.findViewById<TextView>(R.id.connectorMessageSender)
			assertEquals(if (item.isOutgoing) View.GONE else View.VISIBLE, sender.visibility)
			val time = holder.itemView.findViewById<View>(R.id.connectorMessageDate)
			assertEquals(View.VISIBLE, time.visibility)
		}
		assertEquals("Sticker", ConnectorReplyTarget.from(rows[1], context.resources).preview)
	}

	private fun event(
		id: String,
		body: String,
		timestamp: ULong,
		own: Boolean = false,
		sticker: Boolean = false,
	) = TimelineItem(
		FakeTimelineEventSpec(
			EventOrTransactionId.EventId(id),
			if (own) "@me:example.org" else "@alice:example.org",
			body,
			timestamp,
			own,
			sticker = sticker,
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
