package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Context
import android.content.Intent
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.fakes.RoboMenu
import org.robolectric.fakes.RoboMenuItem
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorConversationActivityScrollTest {
	@Test
	fun draggingDismissesKeyboardButProgrammaticScrollingDoesNot() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val compose = ConnectorComposeText(activity)
		ConnectorConversationActivity::class.java.getDeclaredField("composeText").apply {
			isAccessible = true
			set(activity, compose)
		}
		val recyclerView = RecyclerView(activity)
		activity.registerTimelineScrollListener(recyclerView)
		val input = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
		val shadowInput = shadowOf(input)
		input.showSoftInput(compose, 0)
		assertTrue(shadowInput.isSoftInputVisible)

		recyclerView.scrollToPosition(0)
		dispatchState(recyclerView, RecyclerView.SCROLL_STATE_SETTLING)
		dispatchState(recyclerView, RecyclerView.SCROLL_STATE_IDLE)
		assertTrue(shadowInput.isSoftInputVisible)

		dispatchState(recyclerView, RecyclerView.SCROLL_STATE_DRAGGING)
		assertFalse(shadowInput.isSoftInputVisible)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun jumpToFirstUnreadScrollsToDivider() {
		val (activity, item) = openWithUnread(ConnectorSources.MATRIX, unread = 40)
		assertTrue(item.isVisible)
		val rows = activity.findViewById<View>(R.id.connectorConversationList)
			.let { (it as BriarRecyclerView).recyclerView }
		layOut(activity)
		val layout = rows.layoutManager as LinearLayoutManager
		val divider = (rows.adapter as ConnectorConversationAdapter).currentList
			.indexOf(ConnectorConversationRow.NewMessages)
		assertTrue(layout.findFirstVisibleItemPosition() > divider)

		(item as RoboMenuItem).click()
		layOut(activity)

		assertEquals(divider, layout.findFirstVisibleItemPosition())
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun jumpToFirstUnreadIsHiddenWithoutUnreadAnchor() {
		assertFalse(openWithUnread(ConnectorSources.MATRIX, unread = 0).second.isVisible)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun jumpToFirstUnreadIsHiddenInNonMatrixRoom() {
		val source = ConnectorSource("synthetic", "Synthetic")
		assertFalse(openWithUnread(source, unread = 40).second.isVisible)
	}

	@Test
	fun countsOnlyIncomingMessagesAppendedAfterKnownOnes() {
		val old = listOf(item(10), item(11))
		val echo = item(20, outgoing = true).copy(localEchoStatus = ConnectorLocalEchoStatus.PENDING)
		fun ids(vararg next: ConnectorConversationMessageItem) =
			newIncomingMessageIds(old + echo, next.toList())

		assertEquals(listOf(item(12).stableId), ids(item(10), item(11), item(12), echo))
		assertEquals(emptyList<String>(), ids(item(10), item(11), item(12, outgoing = true)))
		assertEquals(emptyList<String>(), ids(item(8), item(9), item(10), item(11)))
		assertEquals(emptyList<String>(), ids(item(10), item(11).copy(text = "x", isEdited = true)))
		assertEquals(listOf(item(30).stableId), ids(item(30)))
		assertEquals(emptyList<String>(), newIncomingMessageIds(emptyList(), old))
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun jumpToLatestCountsArrivalsUntilLatestIsReachedOrRoomChanges() {
		val messages = (1..60).map { message(it) }.toMutableList()
		val (activity, _) = openWithUnread(ConnectorSources.MATRIX, unread = 0, messages)
		val list = activity.findViewById<BriarRecyclerView>(R.id.connectorConversationList)
		val button = activity.findViewById<View>(R.id.connectorConversationJumpToLatest)
		val badge = activity.findViewById<TextView>(R.id.connectorConversationJumpToLatestCount)
		fun scrollUp() {
			list.recyclerView.scrollToPosition(0)
			layOut(activity)
		}
		fun arrive(count: Int) {
			repeat(count) { messages.add(message(messages.size + 1)) }
			refresh(activity)
		}
		scrollUp()
		assertEquals(View.VISIBLE, button.visibility)
		assertEquals(View.GONE, badge.visibility)

		arrive(1)
		assertEquals("1", badge.text.toString())
		assertEquals("Jump to latest, 1 new message", button.contentDescription)
		arrive(100)
		assertEquals("99+", badge.text.toString())
		assertEquals("Jump to latest, more than 99 new messages", button.contentDescription)

		button.performClick()
		layOut(activity)
		scrollUp()
		assertEquals(View.GONE, badge.visibility)
		assertEquals("Jump to latest", button.contentDescription)

		arrive(2)
		assertEquals(View.VISIBLE, badge.visibility)
		val intent = Intent(activity.intent)
			.putExtra(ConnectorConversationActivity.THREAD_ID, "!other:example.org")
		ConnectorConversationActivity::class.java
			.getDeclaredMethod("onNewIntent", Intent::class.java)
			.apply { isAccessible = true }
			.invoke(activity, intent)
		layOut(activity)
		assertEquals(View.GONE, badge.visibility)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun jumpToLatestKeepsCountWhenAFullWindowSlides() {
		val messages = (1..50).map { message(it) }.toMutableList()
		val (activity, _) = openWithUnread(ConnectorSources.MATRIX, unread = 0, messages)
		val list = activity.findViewById<BriarRecyclerView>(R.id.connectorConversationList)
		val badge = activity.findViewById<TextView>(R.id.connectorConversationJumpToLatestCount)
		layOut(activity)
		// Leave the latest row only partly visible.
		list.recyclerView.scrollBy(0, -5)
		assertTrue(list.recyclerView.canScrollVertically(1))

		messages.removeAt(0)
		messages.add(message(51))
		refresh(activity)

		assertEquals(View.VISIBLE, badge.visibility)
		assertEquals("1", badge.text.toString())
	}

	private fun refresh(activity: ConnectorConversationActivity) {
		val adapter = activity.findViewById<BriarRecyclerView>(R.id.connectorConversationList)
			.recyclerView.adapter as ConnectorConversationAdapter
		val before = adapter.currentList
		ConnectorConversationActivity::class.java
			.getDeclaredMethod(
				"loadMessages",
				Boolean::class.javaPrimitiveType,
				Boolean::class.javaPrimitiveType,
			)
			.apply { isAccessible = true }
			.invoke(activity, false, false)
		val deadline = System.currentTimeMillis() + 5_000L
		while (adapter.currentList === before && System.currentTimeMillis() < deadline) {
			shadowOf(activity.mainLooper).idle()
			Thread.sleep(10)
		}
		layOut(activity)
	}

	private fun message(order: Int, roomSource: ConnectorSource = ConnectorSources.MATRIX) =
		ConnectorMessage(
			source = roomSource,
			threadId = "!room:example.org",
			messageId = "\$$order",
			dateSeconds = 1_700_000_000 + order,
			isOutgoing = false,
			text = "synthetic $order",
			sourceMessageOrder = order.toLong(),
			type = ConnectorMessageType.TEXT,
		)

	private fun item(order: Int, outgoing: Boolean = false) =
		ConnectorConversationMessageItem.fromMessages(listOf(message(order)))
			.single()
			.copy(isOutgoing = outgoing)

	private fun openWithUnread(
		roomSource: ConnectorSource,
		unread: Int,
		messages: List<ConnectorMessage> = (1..60).map { message(it, roomSource) },
	): Pair<ConnectorConversationActivity, MenuItem> {
		val app = RuntimeEnvironment.getApplication()
			as ConnectorConversationActivityTest.LifecycleApplication
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val connector = object : ReadOnlyConnector {
			override val source = roomSource
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getThreadUnreadCount(threadId: String) = unread
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(messages.toList())
		}
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, roomSource.id)
			.putExtra(ConnectorConversationActivity.THREAD_ID, "!room:example.org")
		val controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		val activity = controller.get()
		activity.setTheme(R.style.BriarTheme)
		controller.create().start().resume().visible()
		val list = activity.findViewById<BriarRecyclerView>(R.id.connectorConversationList)
		val adapter = list.recyclerView.adapter as ConnectorConversationAdapter
		val deadline = System.currentTimeMillis() + 5_000L
		// The diff runs off the main thread, so wait for the rows to be committed.
		while (adapter.currentList.size <= messages.size && System.currentTimeMillis() < deadline) {
			shadowOf(activity.mainLooper).idle()
			Thread.sleep(10)
		}
		assertTrue(adapter.currentList.size > messages.size)
		val menu = RoboMenu(activity)
		activity.onCreateOptionsMenu(menu)
		activity.onPrepareOptionsMenu(menu)
		val title = activity.getString(R.string.connector_jump_to_first_unread)
		val item = (0 until menu.size()).map(menu::getItem).single { it.title == title }
		return activity to item
	}

	private fun layOut(activity: ConnectorConversationActivity) {
		shadowOf(activity.mainLooper).idle()
		val root = activity.window.decorView
		root.measure(
			View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
		)
		root.layout(0, 0, 480, 800)
		shadowOf(activity.mainLooper).idle()
	}

	private fun dispatchState(recyclerView: RecyclerView, state: Int) {
		RecyclerView::class.java.getDeclaredMethod(
			"dispatchOnScrollStateChanged",
			Int::class.javaPrimitiveType,
		)
			.apply { isAccessible = true }
			.invoke(recyclerView, state)
	}
}
