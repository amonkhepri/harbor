package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import org.briarproject.bramble.test.SettableClock
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorUserIgnorer
import org.briarproject.briar.api.connector.ReadOnlyConnector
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
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.spy
import org.mockito.Mockito.`when`
import org.mockito.Mockito.withSettings
import org.robolectric.Robolectric.buildActivity
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixThreadLabelTest {

	private val root = ConnectorConversationMessageItem(
		ConnectorSources.MATRIX,
		"room",
		"root",
		1,
		false,
		"start",
		ConnectorMessageType.TEXT,
	)
	private val threaded = root.copy(connectorMessageId = "child", threadRootId = "root")

	@After
	fun tearDown() = FakeMatrixSdkState.reset()

	@Test
	fun `thread root is read for replies with and without quotes`() {
		val client = ReflectiveMatrixHomeserverDiscoveryClient(discoveryTimeoutMs = 1_000L)
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					event("\$root", null),
					event("\$plain", "\$root"),
					event("\$quoted", "\$root", isReply = true),
					event("\$reply", null, isReply = true),
				),
			),
		)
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
		val rows = ConnectorConversationMessageItem.fromMessages(
			(result as ConnectorMessageReadResult.Success).messages,
		)

		assertEquals(listOf(null, "\$root", "\$root", null), rows.map { it.threadRootId })
		assertEquals(listOf(false, false, true, true), rows.map { it.replyReference != null })
	}

	@Test
	fun `only thread rows are labelled and recycling clears the label`() {
		val context = RuntimeEnvironment.getApplication()
		context.setTheme(R.style.BriarTheme)
		val adapter = ConnectorConversationAdapter()
		var tapped: ConnectorConversationMessageItem? = null
		adapter.onThreadLabelClicked = { tapped = it }
		adapter.submitList(listOf(threaded, root).map { ConnectorConversationRow.Message(it) })
		val holder = adapter.onCreateViewHolder(FrameLayout(context), adapter.getItemViewType(0))
		val label = holder.itemView.findViewById<TextView>(R.id.connectorThreadLabel)

		adapter.onBindViewHolder(holder, 0)
		assertEquals(View.VISIBLE, label.visibility)
		label.performClick()
		assertEquals(threaded, tapped)

		adapter.onViewRecycled(holder)
		assertEquals(View.GONE, label.visibility)
		assertEquals(false, label.hasOnClickListeners())

		adapter.onBindViewHolder(holder, 0)
		adapter.onBindViewHolder(holder, 1)
		assertEquals(View.GONE, label.visibility)
		assertEquals(false, label.isClickable)
	}

	@Test
	fun `label jumps to a loaded root`() {
		val (activity, manager) = activity(listOf(root, threaded))

		tapLabel(activity)

		val scrolls = mockingDetails(manager).invocations
			.filter { it.method.name == "scrollToPosition" }
		assertEquals(0, scrolls.single().arguments[0])
		assertEquals(null, ShadowToast.getTextOfLatestToast())
	}

	@Test
	fun `label explains an unloaded or deleted root`() {
		// An ignored sender's root is dropped from the rows, so it reads as unloaded.
		val deleted = root.copy(type = ConnectorMessageType.DELETED)
		for (rows in listOf(listOf(threaded), listOf(deleted, threaded))) {
			ShadowToast.reset()
			val (activity, manager) = activity(rows)

			tapLabel(activity)

			assertEquals(
				activity.getString(R.string.connector_thread_root_unavailable),
				ShadowToast.getTextOfLatestToast(),
			)
			assertEquals(
				0,
				mockingDetails(manager).invocations.count { it.method.name == "scrollToPosition" },
			)
		}
	}

	@Test
	@Suppress("UNCHECKED_CAST")
	fun `an ignored sender's root is not a jump target`() {
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorUserIgnorer::class.java),
		)
		`when`((connector as ConnectorUserIgnorer).confirmedIgnored())
			.thenReturn(setOf("@eve:example.org"))
		val rows = listOf(root.copy(senderId = "@eve:example.org"), threaded)
		val (activity, _) = activity(rows)
		field("connector").set(activity, connector)

		val kept = ConnectorConversationActivity::class.java
			.getDeclaredMethod("visible", List::class.java)
			.apply { isAccessible = true }
			.invoke(activity, rows) as List<ConnectorConversationMessageItem>

		assertEquals(listOf(threaded), kept)
	}

	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }

	private fun activity(
		items: List<ConnectorConversationMessageItem>,
	): Pair<ConnectorConversationActivity, LinearLayoutManager> {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = buildActivity(ConnectorConversationActivity::class.java, Intent()).get()
		activity.setTheme(R.style.BriarTheme)
		val list = BriarRecyclerView(activity)
		val manager = spy(LinearLayoutManager(activity)).also(list::setLayoutManager)
		val adapter = field("adapter").get(activity) as ConnectorConversationAdapter
		list.setAdapter(adapter)
		adapter.submitList(items.map { ConnectorConversationRow.Message(it) })
		field("list").set(activity, list)
		return activity to manager
	}

	private fun tapLabel(activity: ConnectorConversationActivity) {
		val adapter = field("adapter").get(activity) as ConnectorConversationAdapter
		adapter.onThreadLabelClicked!!.invoke(threaded)
	}

	private fun event(id: String, threadRoot: String?, isReply: Boolean = false) = TimelineItem(
		FakeTimelineEventSpec(
			EventOrTransactionId.EventId(id),
			"@alice:example.org",
			"hello",
			1_000uL,
			isReply = isReply,
			threadRoot = threadRoot,
		),
	)
}
