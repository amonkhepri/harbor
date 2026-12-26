package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.snackbar.Snackbar
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorOlderMessageLoader
import org.briarproject.briar.api.connector.ConnectorOlderMessageReadResult
import org.briarproject.briar.api.connector.ConnectorReplyReference
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.spy
import org.robolectric.Robolectric.buildActivity
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorReplyJumpTest {
	private val target = ConnectorConversationMessageItem(
		ConnectorSources.MATRIX,
		"room",
		"target",
		1,
		false,
		"original",
		ConnectorMessageType.TEXT,
	)
	private val reply = target.copy(connectorMessageId = "reply")

	@Test fun findsCurrentPositionAfterTimelineInsertion() {
		val rows = listOf(ConnectorConversationRow.NewMessages, ConnectorConversationRow.Message(target))
		assertEquals(1, replyTargetRowIndex(rows, reply, "target"))
		val refreshed = listOf(ConnectorConversationRow.Message(reply)) + rows
		assertEquals(2, replyTargetRowIndex(refreshed, reply, "target"))
	}

	@Test fun missingRedactedAndOtherRoomTargetsAreUnavailable() {
		assertEquals(-1, replyTargetRowIndex(emptyList(), reply, "target"))
		val redacted = target.copy(type = ConnectorMessageType.DELETED)
		assertEquals(
			-1,
			replyTargetRowIndex(listOf(ConnectorConversationRow.Message(redacted)), reply, "target"),
		)
		val otherRoom = target.copy(connectorThreadId = "other")
		assertEquals(
			-1,
			replyTargetRowIndex(listOf(ConnectorConversationRow.Message(otherRoom)), reply, "target"),
		)
	}

	private var page: ConnectorOlderMessageReadResult = ConnectorOlderMessageReadResult.LoadFailed
	private var calls = 0
	private val work = ArrayDeque<Runnable>()
	private val connector = object :
		ReadOnlyConnector by org.mockito.Mockito.mock(ReadOnlyConnector::class.java),
		ConnectorOlderMessageLoader {
		override val source = ConnectorSources.MATRIX
		override fun loadOlderMessages(threadId: String, beforeMessageId: String, limit: Int) =
			page.also { calls++ }
	}
	private val child = reply.copy(replyReference = ConnectorReplyReference("target", null))

	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }

	private fun activity(): ConnectorConversationActivity {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = buildActivity(ConnectorConversationActivity::class.java, Intent()).get()
		activity.setTheme(R.style.BriarTheme)
		val list = BriarRecyclerView(activity)
		FrameLayout(activity).apply { id = android.R.id.content }.addView(list)
		val manager = spy(LinearLayoutManager(activity)).also(list::setLayoutManager)
		list.setAdapter(field("adapter").get(activity) as ConnectorConversationAdapter)
		mapOf(
			"list" to list, "layoutManager" to manager, "composeBar" to list,
			"composeText" to ConnectorComposeText(activity), "findBar" to FrameLayout(activity),
			"sendButton" to Button(activity), "attachButton" to ImageButton(activity),
			"fileButton" to ImageButton(activity), "findQuery" to EditText(activity),
			"findCount" to TextView(activity), "findPrevious" to ImageButton(activity),
			"findNext" to ImageButton(activity), "connector" to connector,
			"sourceName" to "Matrix", "threadId" to "room",
			"messageState" to ConnectorConversationMessageListState(listOf(child)),
		).forEach { (name, value) -> field(name).set(activity, value) }
		activity.ioExecutor = Executor { work.add(it) }
		return activity
	}

	private fun tapPreview(activity: ConnectorConversationActivity) {
		ConnectorConversationActivity::class.java.getDeclaredMethod(
			"onReplyPreviewClicked",
			ConnectorConversationMessageItem::class.java,
		).apply { isAccessible = true }.invoke(activity, child)
	}

	private fun action(activity: ConnectorConversationActivity) =
		(field("replyParentNotice").get(activity) as Snackbar).view
			.findViewById<TextView>(com.google.android.material.R.id.snackbar_action)

	private fun offersLoad(activity: ConnectorConversationActivity) =
		action(activity).visibility == android.view.View.VISIBLE

	private fun finishPage(activity: ConnectorConversationActivity) {
		work.removeFirst().run()
		for (attempt in 1..200) {
			if (field("pendingReplyJump").get(activity) == null) break
			Thread.sleep(10)
			ShadowLooper.idleMainLooper()
		}
		assertEquals(null, field("pendingReplyJump").get(activity))
	}

	private fun older(id: String, type: ConnectorMessageType = ConnectorMessageType.TEXT) =
		ConnectorOlderMessageReadResult.Success(
			listOf(ConnectorMessage(ConnectorSources.MATRIX, "room", id, 1, false, id, 1L, type)),
			true,
		)

	@Test fun loadsOnePageAfterAFailureAndFindsParent() {
		val activity = activity()
		tapPreview(activity)
		action(activity).performClick()
		finishPage(activity)
		page = older("target")
		tapPreview(activity)
		assertEquals(true, offersLoad(activity))
		action(activity).apply { performClick() }.performClick()
		tapPreview(activity)
		assertEquals(false, offersLoad(activity))
		val before = field("replyParentNotice").get(activity)
		assertEquals(1, work.size)
		finishPage(activity)
		assertEquals(2, calls)
		assertEquals(before, field("replyParentNotice").get(activity))
		val rows = (field("adapter").get(activity) as ConnectorConversationAdapter).currentList
		val parent = replyTargetRowIndex(rows, child, "target")
		assertEquals(true, parent in 0 until rows.lastIndex)
		val scrolls = mockingDetails(field("layoutManager").get(activity)).invocations
			.filter { it.method.name == "scrollToPosition" }
		assertEquals(parent, scrolls.last().arguments[0])
	}

	@Test fun stillMissingOrDeletedParentRepeatsNoticeWithoutAnotherAction() {
		for (result in listOf(older("other"), older("target", ConnectorMessageType.DELETED))) {
			val activity = activity()
			page = result
			tapPreview(activity)
			val first = field("replyParentNotice").get(activity)
			action(activity).performClick()
			finishPage(activity)
			assertEquals(false, first === field("replyParentNotice").get(activity))
			assertEquals(false, offersLoad(activity))
		}
		assertEquals(2, calls)
		val activity = activity()
		val deleted = listOf(target.copy(type = ConnectorMessageType.DELETED), child)
		field("messageState").set(activity, ConnectorConversationMessageListState(deleted))
		tapPreview(activity)
		assertEquals(false, offersLoad(activity))
	}

	@Test fun roomSwitchDropsTheActionAndThePendingPage() {
		val activity = activity()
		tapPreview(activity)
		field("threadId").set(activity, "other")
		action(activity).performClick()
		assertEquals(0, work.size)
		field("threadId").set(activity, "room")
		page = older("target")
		tapPreview(activity)
		action(activity).performClick()
		field("olderGeneration").set(activity, 100)
		finishPage(activity)
		val state = field("messageState").get(activity) as ConnectorConversationMessageListState
		assertEquals(listOf(child), state.messages)
	}
}
