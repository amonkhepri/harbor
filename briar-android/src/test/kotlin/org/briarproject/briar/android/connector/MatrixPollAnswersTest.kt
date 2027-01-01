package org.briarproject.briar.android.connector

import android.app.Application
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil.ItemCallback
import org.briarproject.bramble.test.SettableClock
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorPoll
import org.briarproject.briar.api.connector.ConnectorPollAnswer
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.matrix.MatrixMessageSendClient
import org.briarproject.briar.matrix.MatrixRoomConnector
import org.briarproject.briar.matrix.MatrixRoomSnapshotClient
import org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.FakeTimelineEventSpec
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.PollAnswer
import org.matrix.rustcomponents.sdk.PollKind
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
class MatrixPollAnswersTest {

	private val answers = listOf(PollAnswer("a", "Pizza"), PollAnswer("b", "Sushi"))
	private val votes = mapOf("a" to listOf("@bob:example.org", "@carol:example.org"))

	@After
	fun tearDown() = FakeMatrixSdkState.reset()

	@Test
	fun `answers show counts only when disclosed or ended`() {
		val rows = loadRows(
			MsgLikeKind.Poll("Open?", answers = answers, votes = votes),
			poll(PollKind.UNDISCLOSED),
			poll(PollKind.UNDISCLOSED, endTime = 9_000uL),
			MsgLikeKind.Poll(
				"Edited?",
				hasBeenEdited = true,
				answers = answers,
				votes = mapOf("b" to listOf("@bob:example.org", "@bob:example.org")),
			),
		)

		assertEquals(
			ConnectorPoll(
				listOf(
					ConnectorPollAnswer("Pizza", null, "a"),
					ConnectorPollAnswer("Sushi", null, "b"),
				),
				isEnded = false,
				isSingleChoice = true,
			),
			rows[1].poll,
		)
		assertEquals(
			listOf(
				"Poll\nOpen?\n1. Pizza: 2 votes\n2. Sushi: 0 votes",
				"Poll\nLunch?\n1. Pizza\n2. Sushi\nResults are hidden until the poll ends",
				"Poll\nLunch?\n1. Pizza: 2 votes\n2. Sushi: 0 votes\nPoll ended",
				"Poll\nEdited? (edited)\n1. Pizza: 0 votes\n2. Sushi: 1 vote",
			),
			shown(rows),
		)
	}

	@Test
	fun `long and empty answers stay on their own bounded line`() {
		val rows = loadRows(
			MsgLikeKind.Poll(
				"Odd?",
				answers = listOf(
					PollAnswer("a", "  "),
					PollAnswer("b", "x".repeat(299) + "\uD83C\uDF55"),
					PollAnswer("c", "one\n2. forged\u2028line"),
				),
			),
		)

		assertEquals(
			"Poll\nOdd?\n1. (empty answer): 0 votes\n2. ${"x".repeat(299)}\u2026: 0 votes\n" +
				"3. one 2. forged line: 0 votes",
			shown(rows).single(),
		)
	}

	@Test
	fun `answers cannot reorder or hide behind their vote count`() {
		val family = "\uD83D\uDC68\u200D\uD83D\uDC69"
		val rows = loadRows(
			MsgLikeKind.Poll(
				"Safe?",
				answers = listOf(
					PollAnswer("a", "Piz\u2066za\u202E"),
					PollAnswer("b", "\u200B"),
					PollAnswer("c", "\u200D\uFE0F\u3164 \u2800"),
					PollAnswer("d", family),
				),
			),
		)
		val context = RuntimeEnvironment.getApplication()
		val adapter = ConnectorConversationAdapter()
		adapter.submitList(rows.map { ConnectorConversationRow.Message(it) })
		val holder = adapter.onCreateViewHolder(FrameLayout(context), adapter.getItemViewType(0))
		adapter.onBindViewHolder(holder, 0)
		val text = holder.itemView.findViewById<TextView>(R.id.connectorMessageText).text

		// Checked unstripped: no override or isolate from an answer may survive.
		assertEquals(emptyList<Char>(), text.filter { it in "\u202E\u2066\u200B" }.toList())
		assertEquals(
			"Poll\nSafe?\n1. Pizza: 0 votes\n2. (empty answer): 0 votes\n" +
				"3. (empty answer): 0 votes\n4. $family: 0 votes",
			shown(rows).single(),
		)
	}

	@Test
	fun `answers keep non-joiners and flag tags`() {
		val persian = "\u0645\u06CC\u200C\u0631\u0648\u0645"
		// Black flag, the tags for "gbsct", then the cancel tag.
		val scotland = "\uD83C\uDFF4" +
			"\uDB40\uDC67\uDB40\uDC62\uDB40\uDC73\uDB40\uDC63\uDB40\uDC74\uDB40\uDC7F"
		val strayTag = "\uDB40\uDC67"
		val rows = loadRows(
			MsgLikeKind.Poll(
				"Spelt?",
				answers = listOf(
					PollAnswer("a", persian),
					PollAnswer("b", scotland),
					PollAnswer("c", "Tea$strayTag"),
					PollAnswer("d", "\u200C$strayTag"),
				),
			),
		)

		assertEquals(
			"Poll\nSpelt?\n1. $persian: 0 votes\n2. $scotland: 0 votes\n" +
				"3. Tea: 0 votes\n4. (empty answer): 0 votes",
			shown(rows).single(),
		)
	}

	@Test
	fun `find matches questions and answers but not counts or labels`() {
		val rows = loadRows(MsgLikeKind.Poll("Lunch?", answers = answers, votes = votes))
		val id = rows.single().stableId
		fun find(query: String) = ConnectorConversationSearchState.findMatches(rows, query)

		assertEquals(listOf(id), find("lunch"))
		assertEquals(listOf(id), find("sushi"))
		assertEquals(emptyList<String>(), find("votes"))
		assertEquals("Lunch?", rows.single().text)
	}

	@Test
	fun `a new vote rebinds the row`() {
		val before = loadRows(MsgLikeKind.Poll("Lunch?", answers = answers)).single()
		val after = before.copy(
			poll = ConnectorPoll(listOf(ConnectorPollAnswer("Pizza", 1)), isEnded = false),
		)

		val callbackClass =
			Class.forName("${ConnectorConversationAdapter::class.java.name}\$RowCallback")

		@Suppress("UNCHECKED_CAST")
		val callback = callbackClass.getDeclaredConstructor()
			.apply { isAccessible = true }
			.newInstance() as ItemCallback<ConnectorConversationRow>

		assertEquals(
			false,
			callback.areContentsTheSame(
				ConnectorConversationRow.Message(before),
				ConnectorConversationRow.Message(after),
			),
		)
	}

	private fun poll(kind: PollKind, endTime: ULong? = null) = MsgLikeKind.Poll(
		"Lunch?",
		endTime = endTime,
		kind = kind,
		answers = answers,
		votes = votes,
	)

	private fun shown(rows: List<ConnectorConversationMessageItem>): List<String> {
		val context = RuntimeEnvironment.getApplication()
		val adapter = ConnectorConversationAdapter()
		adapter.submitList(rows.map { ConnectorConversationRow.Message(it) })
		return rows.indices.map { index ->
			val type = adapter.getItemViewType(index)
			val holder = adapter.onCreateViewHolder(FrameLayout(context), type)
			adapter.onBindViewHolder(holder, index)
			val view = holder.itemView.findViewById<TextView>(R.id.connectorMessageText)
			// Screen readers get the visible text: nothing may replace it.
			assertEquals(null, view.contentDescription)
			assertEquals(ConnectorMessageType.POLL, rows[index].type)
			// Strip the invisible direction marks added around answers.
			view.text.toString().replace(Regex("[\\u200E\\u200F\\u202A-\\u202E]"), "")
		}
	}

	private fun loadRows(vararg polls: MsgLikeKind.Poll): List<ConnectorConversationMessageItem> {
		val events = polls.mapIndexed { index, poll ->
			TimelineItem(
				FakeTimelineEventSpec(
					EventOrTransactionId.EventId("\$$index"),
					"@alice:example.org",
					null,
					(index + 1).toULong() * 1_000uL,
					poll = poll,
				),
			)
		}
		val client = ReflectiveMatrixHomeserverDiscoveryClient(discoveryTimeoutMs = 1_000L)
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(TimelineDiff.Reset(events))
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
