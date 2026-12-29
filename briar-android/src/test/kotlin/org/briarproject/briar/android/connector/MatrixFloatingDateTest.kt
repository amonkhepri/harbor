package org.briarproject.briar.android.connector

import android.content.Intent
import android.content.res.Configuration
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class MatrixFloatingDateTest {
	@Test
	fun dateFollowsVisibleMessagesAndResetsOnRecreation() {
		val roomSource = ConnectorSources.MATRIX
		val yesterday = Calendar.getInstance().apply { add(Calendar.DATE, -1) }
		val today = System.currentTimeMillis()
		val messages = (1..60).map { order ->
			val timestamp = if (order <= 30) yesterday.timeInMillis else today
			ConnectorMessage(
				source = roomSource,
				threadId = "!room:example.org",
				messageId = "\$$order",
				dateSeconds = (timestamp / 1000).toInt(),
				isOutgoing = false,
				text = "synthetic $order",
				sourceMessageOrder = order.toLong(),
				type = ConnectorMessageType.TEXT,
			)
		}
		val app = RuntimeEnvironment.getApplication()
			as ConnectorConversationActivityTest.LifecycleApplication
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val connector = object : ReadOnlyConnector {
			override val source = roomSource
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getThreadUnreadCount(threadId: String) = 0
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
		val label = activity.findViewById<TextView>(R.id.connectorFloatingDate)
		val find = activity.findViewById<View>(R.id.connectorConversationFindBar)
		find.visibility = View.VISIBLE
		val recycler = list.recyclerView
		layOut(activity)
		recycler.scrollBy(0, -100000)
		assertEquals(View.GONE, label.visibility)
		dispatchState(recycler, RecyclerView.SCROLL_STATE_DRAGGING)
		assertEquals(View.VISIBLE, label.visibility)
		assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, label.importantForAccessibility)
		assertEquals(
			activity.getString(R.string.connector_day_yesterday),
			label.text,
		)
		assertTrue(find.isShown)
		dispatchState(recycler, RecyclerView.SCROLL_STATE_SETTLING)
		recycler.scrollBy(0, 100000)
		assertEquals(activity.getString(R.string.connector_day_today), label.text)
		dispatchState(recycler, RecyclerView.SCROLL_STATE_IDLE)
		assertEquals(View.GONE, label.visibility)
		dispatchState(recycler, RecyclerView.SCROLL_STATE_DRAGGING)
		controller.configurationChange(
			Configuration(activity.resources.configuration).apply {
				orientation = Configuration.ORIENTATION_LANDSCAPE
			},
		)
		assertEquals(
			View.GONE,
			controller.get().findViewById<View>(R.id.connectorFloatingDate).visibility,
		)
	}

	@Test
	fun unknownTopDateDoesNotBorrowFromNextMessage() {
		val item = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"room",
			"id",
			0L,
			false,
			"synthetic",
			ConnectorMessageType.TEXT,
		)
		val rows = listOf(
			ConnectorConversationRow.NewMessages,
			ConnectorConversationRow.Message(item),
			ConnectorConversationRow.Message(item.copy(dateMillis = 123L)),
		)
		assertEquals(null, topMessageDate(rows, 0, 2))
		assertEquals(null, topMessageDate(rows, 0, 0))
		assertEquals(123L, topMessageDate(rows, 2, 2))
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
