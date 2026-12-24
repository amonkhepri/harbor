package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Context
import android.content.Intent
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.InputMethodManager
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

	private fun openWithUnread(
		roomSource: ConnectorSource,
		unread: Int,
	): Pair<ConnectorConversationActivity, MenuItem> {
		val app = RuntimeEnvironment.getApplication()
			as ConnectorConversationActivityTest.LifecycleApplication
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val messages = (1..60).map {
			ConnectorMessage(
				source = roomSource,
				threadId = "!room:example.org",
				messageId = "\$$it",
				dateSeconds = 1_700_000_000 + it,
				isOutgoing = false,
				text = "synthetic $it",
				sourceMessageOrder = it.toLong(),
				type = ConnectorMessageType.TEXT,
			)
		}
		val connector = object : ReadOnlyConnector {
			override val source = roomSource
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getThreadUnreadCount(threadId: String) = unread
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(messages)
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
