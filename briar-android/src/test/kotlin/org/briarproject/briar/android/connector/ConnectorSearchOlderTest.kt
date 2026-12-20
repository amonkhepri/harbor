package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.recyclerview.widget.LinearLayoutManager
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorOlderMessageLoader
import org.briarproject.briar.api.connector.ConnectorOlderMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorSearchOlderTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private class FakeConnector :
		ReadOnlyConnector,
		ConnectorOlderMessageLoader {
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(emptyList())
		var result: ConnectorOlderMessageReadResult = ConnectorOlderMessageReadResult.LoadFailed
		var calls = 0
		override fun loadOlderMessages(
			threadId: String,
			beforeMessageId: String,
			limit: Int,
		): ConnectorOlderMessageReadResult {
			calls++
			return result
		}
	}
	private val fakeConnector = FakeConnector()
	private val work = ArrayDeque<Runnable>()

	private fun drainWork() {
		ShadowLooper.idleMainLooper()
		while (work.isNotEmpty()) {
			work.removeFirst().run()
			ShadowLooper.idleMainLooper()
		}
	}

	private fun createActivity(
		threadId: String = "!room1:matrix.org",
	): ConnectorConversationActivity {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val intent = Intent().apply {
			putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			putExtra(ConnectorConversationActivity.THREAD_ID, threadId)
		}
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent).get()
		activity.setTheme(R.style.BriarTheme)

		val root = FrameLayout(activity).apply { id = android.R.id.content }
		val list = BriarRecyclerView(activity)
		root.addView(
			list,
			FrameLayout.LayoutParams(
				FrameLayout.LayoutParams.MATCH_PARENT,
				FrameLayout.LayoutParams.MATCH_PARENT,
			),
		)
		val manager = LinearLayoutManager(activity).apply { stackFromEnd = true }
		list.setLayoutManager(manager)

		val adapter = ConnectorConversationActivity::class.java.getDeclaredField("adapter").apply {
			isAccessible = true
		}.get(activity) as ConnectorConversationAdapter
		list.setAdapter(adapter)

		val composeText = ConnectorComposeText(activity)
		setField(activity, "list", list)
		setField(activity, "layoutManager", manager)
		setField(activity, "composeText", composeText)
		setField(activity, "composeBar", root)
		setField(activity, "sendButton", Button(activity))
		setField(activity, "attachButton", ImageButton(activity))
		setField(activity, "fileButton", ImageButton(activity))
		setField(activity, "findBar", FrameLayout(activity))
		setField(activity, "findQuery", android.widget.EditText(activity))
		setField(activity, "findCount", android.widget.TextView(activity))
		setField(activity, "findPrevious", ImageButton(activity))
		setField(activity, "findNext", ImageButton(activity))
		setField(activity, "connector", fakeConnector)

		setField(activity, "sourceName", fakeConnector.source.displayName)
		setField(activity, "threadId", threadId)
		activity.ioExecutor = Executor { work.add(it) }
		return activity
	}

	private fun setField(target: Any, name: String, value: Any?) {
		var current: Class<*>? = target.javaClass
		while (current != null) {
			try {
				val field = current.getDeclaredField(name)
				field.isAccessible = true
				field.set(target, value)
				return
			} catch (ignored: NoSuchFieldException) {
				current = current.superclass
			}
		}
		error("Field $name not found on ${target.javaClass}")
	}

	private fun messageState(
		activity: ConnectorConversationActivity,
	): ConnectorConversationMessageListState =
		ConnectorConversationActivity::class.java.getDeclaredField("messageState").apply {
			isAccessible = true
		}.get(activity) as ConnectorConversationMessageListState

	private fun invoke(activity: ConnectorConversationActivity, name: String) {
		ConnectorConversationActivity::class.java.getDeclaredMethod(name).apply {
			isAccessible = true
		}.invoke(activity)
	}
	private fun message(id: String, text: String) = ConnectorMessage(
		source = ConnectorSources.MATRIX,
		threadId = "!room1:matrix.org",
		messageId = id,
		dateSeconds = 1,
		sourceMessageOrder = 1L,
		isOutgoing = false,
		text = text,
		type = ConnectorMessageType.TEXT,
	)

	@Test fun oneRequestLoadsOnePageAndSuppressesDuplicates() {
		val activity = createActivity()
		val current = ConnectorConversationMessageItem.fromMessages(listOf(message("2", "current")))
		setField(activity, "messageState", ConnectorConversationMessageListState(messages = current))
		setField(activity, "searchState", ConnectorConversationSearchState().withQuery("hit", current))
		fakeConnector.result =
			ConnectorOlderMessageReadResult.Success(
				listOf(message("1", "hit"), message("2", "current")),
				true,
			)
		invoke(activity, "searchOlder")
		invoke(activity, "searchOlder")
		drainWork()
		assertEquals(1, fakeConnector.calls)
		assertEquals(listOf("1", "2"), messageState(activity).messages.map { it.connectorMessageId })
		val search = ConnectorConversationActivity::class.java.getDeclaredField("searchState").apply {
			isAccessible =
				true
		}.get(activity) as ConnectorConversationSearchState
		assertEquals(messageState(activity).messages[0].stableId, search.selectedId)
		invoke(activity, "searchOlder")
		drainWork()
		assertEquals(1, fakeConnector.calls)
	}

	@Test fun refreshRetainsRowsThatLeaveRecentWindowAfterOlderSearch() {
		val activity = createActivity()
		val current = ConnectorConversationMessageItem.fromMessages(
			listOf(message("2", "hit"), message("3", "recent")),
		)
		setField(activity, "messageState", ConnectorConversationMessageListState(messages = current))
		setField(activity, "searchState", ConnectorConversationSearchState().withQuery("hit", current))
		fakeConnector.result =
			ConnectorOlderMessageReadResult.Success(listOf(message("1", "older")), false)
		invoke(activity, "searchOlder")
		drainWork()
		val owner = ConnectorConversationActivity::class.java.getDeclaredField("loadOwner").apply {
			isAccessible = true
		}.get(activity) as ConnectorConversationLoadOwner
		val show = ConnectorConversationActivity::class.java.getDeclaredMethod(
			"showMessages",
			Long::class.javaPrimitiveType,
			ConnectorConversationMessageListState::class.java,
			ConnectorConversationAvailabilityState::class.java,
			String::class.java,
			java.lang.Boolean::class.java,
			Integer::class.java,
			String::class.java,
		).apply { isAccessible = true }
		for (window in listOf(
			listOf(message("3", "updated"), message("4", "new")),
			listOf(message("4", "new"), message("5", "newer")),
		)) {
			show.invoke(
				activity,
				owner.begin(),
				ConnectorConversationMessageListState(
					messages = ConnectorConversationMessageItem.fromMessages(window),
				),
				ConnectorConversationAvailabilityState.EMPTY,
				null,
				null,
				null,
				null,
			)
			drainWork()
		}
		assertEquals(
			listOf("1", "2", "3", "4", "5"),
			messageState(activity).messages.map {
				it.connectorMessageId
			},
		)
		assertEquals("updated", messageState(activity).messages[2].text)
		val search = ConnectorConversationActivity::class.java.getDeclaredField("searchState").apply {
			isAccessible = true
		}.get(activity) as ConnectorConversationSearchState
		assertEquals(messageState(activity).messages[1].stableId, search.selectedId)
	}

	@Test fun rejectedSearchReEnablesOlderButtonAndAllowsRetry() {
		val activity = createActivity()
		val findOlder = Button(activity)
		setField(activity, "findOlder", findOlder)
		val current = ConnectorConversationMessageItem.fromMessages(listOf(message("2", "current")))
		setField(activity, "messageState", ConnectorConversationMessageListState(messages = current))
		setField(activity, "searchState", ConnectorConversationSearchState().withQuery("hit", current))
		val executor = activity.ioExecutor
		activity.ioExecutor = Executor { throw RejectedExecutionException() }

		invoke(activity, "searchOlder")
		assertEquals(0, fakeConnector.calls)
		assertEquals(true, findOlder.isEnabled)

		activity.ioExecutor = executor
		fakeConnector.result =
			ConnectorOlderMessageReadResult.Success(listOf(message("1", "hit")), false)
		invoke(activity, "searchOlder")
		assertEquals(false, findOlder.isEnabled)
		drainWork()
		assertEquals(1, fakeConnector.calls)
		assertEquals(listOf("1", "2"), messageState(activity).messages.map { it.connectorMessageId })
	}

	@Test fun failedAndExpiredRequestsCanBeRetried() {
		val activity = createActivity()
		val current = ConnectorConversationMessageItem.fromMessages(listOf(message("2", "current")))
		setField(activity, "messageState", ConnectorConversationMessageListState(messages = current))
		setField(activity, "searchState", ConnectorConversationSearchState().withQuery("hit", current))
		for (result in listOf(
			ConnectorOlderMessageReadResult.LoadFailed,
			ConnectorOlderMessageReadResult.SessionExpired,
		)) {
			fakeConnector.result = result
			invoke(activity, "searchOlder")
			drainWork()
			assertEquals(current, messageState(activity).messages)
		}
		assertEquals(2, fakeConnector.calls)
	}
}
