package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.recyclerview.widget.LinearLayoutManager
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorReplySender
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorRoomObserver
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ConnectorTypingObserver
import org.briarproject.briar.api.connector.ConnectorTypingObserver.TypingSubscription
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ConnectorIncomingTypingTest {

	@get:Rule val rule = InstantTaskExecutorRule()

	private class FakeTypingConnector :
		ReadOnlyConnector,
		ConnectorTextSender,
		ConnectorReplySender,
		ConnectorRoomObserver,
		ConnectorTypingObserver {
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()

		val loadedRooms = mutableListOf<String>()
		var failLoads = false

		override fun getRecentMessageReadResult(
			threadId: String,
			limit: Int,
		): ConnectorMessageReadResult {
			loadedRooms.add(threadId)
			return if (failLoads) {
				ConnectorMessageReadResult.LoadFailed
			} else {
				ConnectorMessageReadResult.Success(emptyList())
			}
		}

		var sendResult = true
		val sentTexts = mutableListOf<Pair<String, String>>()
		val sentReplies = mutableListOf<Triple<String, String, String>>()
		override fun sendText(threadId: String, text: String) = sendResult.also {
			sentTexts.add(threadId to text)
		}
		override fun sendReply(threadId: String, replyToMessageId: String, text: String) =
			sendResult.also { sentReplies.add(Triple(threadId, replyToMessageId, text)) }

		val subscriptions = mutableListOf<FakeSubscription>()
		val rooms = mutableListOf<RoomSub>()
		var activeSubscription: FakeSubscription? = null

		override fun observeRoom(threadId: String, onUpdate: () -> Unit): RoomSub =
			RoomSub(threadId, onUpdate).also { rooms.add(it) }

		class RoomSub(val room: String, val update: () -> Unit) : ConnectorRoomObserver.RoomSubscription {
			var cancelled = false
			override fun cancel() {
				cancelled = true
			}
			override fun close() = cancel()
		}

		override fun observeTyping(
			threadId: String,
			onTypingChanged: (Boolean) -> Unit,
		): TypingSubscription {
			val sub = FakeSubscription(threadId, onTypingChanged)
			subscriptions.add(sub)
			activeSubscription = sub
			return sub
		}

		class FakeSubscription(val room: String, val onTypingChanged: (Boolean) -> Unit) :
			TypingSubscription {
			var cancelled = false
			override fun cancel() {
				cancelled = true
			}
			override fun close() = cancel()
		}
	}

	private val fakeConnector = FakeTypingConnector()
	private val work = ArrayDeque<Runnable>()

	private fun drainWork() {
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
		root.addView(list)
		val manager = LinearLayoutManager(activity)
		list.setLayoutManager(manager)

		val adapter = ConnectorConversationActivity::class.java.getDeclaredField("adapter").apply {
			isAccessible = true
		}.get(activity) as ConnectorConversationAdapter
		list.setAdapter(adapter)

		val composeText = ConnectorComposeText(activity)
		val typingIndicator = TextView(activity).apply {
			visibility = View.GONE
			text = activity.getString(R.string.connector_typing_indicator)
		}
		setField(activity, "list", list)
		setField(activity, "layoutManager", manager)
		setField(activity, "composeText", composeText)
		setField(activity, "composeBar", root)
		setField(activity, "typingIndicator", typingIndicator)
		setField(activity, "sendButton", Button(activity))
		setField(activity, "attachButton", ImageButton(activity))
		setField(activity, "fileButton", ImageButton(activity))
		setField(activity, "fileUpload", ConnectorFileUploadState())
		setField(activity, "imageUpload", ConnectorImageUploadState())
		setField(activity, "findBar", FrameLayout(activity))
		setField(activity, "findQuery", android.widget.EditText(activity))
		setField(activity, "findCount", android.widget.TextView(activity))
		setField(activity, "findPrevious", ImageButton(activity))
		setField(activity, "findNext", ImageButton(activity))
		setField(activity, "connector", fakeConnector)
		setField(activity, "textSender", fakeConnector)
		setField(activity, "replySender", fakeConnector)
		setField(activity, "sourceName", fakeConnector.source.displayName)
		setField(activity, "threadId", threadId)
		activity.connectorRegistry = object : ConnectorRegistry {
			override val connectors = listOf(fakeConnector)
		}
		activity.ioExecutor = Executor { work.add(it) }
		return activity
	}

	private fun navigate(activity: ConnectorConversationActivity, room: String) {
		ConnectorConversationActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java)
			.apply { isAccessible = true }.invoke(
				activity,
				Intent().apply {
					putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
					putExtra(ConnectorConversationActivity.THREAD_ID, room)
				},
			)
	}

	@Test
	fun rejectedRoomObserverClearsCoalescerAndCanRestart() {
		val activity = createActivity()
		val executor = activity.ioExecutor
		activity.ioExecutor = Executor { throw RejectedExecutionException() }
		activity.startRoomObserver()
		assertTrue(fakeConnector.rooms.isEmpty())
		assertNull(
			activity.javaClass.getDeclaredField("roomUpdateCoalescer")
				.apply { isAccessible = true }.get(activity),
		)

		activity.ioExecutor = executor
		activity.startRoomObserver()
		drainWork()
		fakeConnector.rooms.single().update()
		drainWork()
		assertEquals(listOf("!room1:matrix.org"), fakeConnector.loadedRooms)
	}

	@Test
	fun rejectedTypingObserverClearsGenerationAndCanRestart() {
		val activity = createActivity()
		val executor = activity.ioExecutor
		activity.ioExecutor = Executor { throw RejectedExecutionException() }
		activity.startTypingObserver()
		assertTrue(fakeConnector.subscriptions.isEmpty())
		assertNull(
			activity.javaClass.getDeclaredField("typingGeneration")
				.apply { isAccessible = true }.get(activity),
		)

		activity.ioExecutor = executor
		activity.startTypingObserver()
		drainWork()
		fakeConnector.subscriptions.single().onTypingChanged(true)
		drainWork()
		assertEquals(View.VISIBLE, activity.getTypingIndicator().visibility)
	}

	@Test fun navigationClearsTimelineAndRejectsStaleRetries() {
		val activity = createActivity()
		var state = ConnectorConversationMessageListState()
			.beginTextSend(ConnectorSources.MATRIX, "!room1:matrix.org", "private")
		val id = state.messages.single().stableId
		state = state.completeSend(id, false)
		val stale = state.messages.single()
		setField(activity, "messageState", state)
		fakeConnector.failLoads = true
		navigate(activity, "!room2:matrix.org")
		activity.onRetrySendClicked(stale)
		activity.onRetrySendClicked(
			stale.copy(
				connectorThreadId = "!room2:matrix.org",
				connectorSource = ConnectorSources.TELEGRAM,
			),
		)
		drainWork()
		val current = ConnectorConversationActivity::class.java.getDeclaredField("messageState")
			.apply { isAccessible = true }.get(activity) as ConnectorConversationMessageListState
		assertTrue(current.messages.isEmpty())
		assertTrue(current.localEchoes.isEmpty())
		assertTrue(fakeConnector.sentTexts.isEmpty())
	}

	@Test fun navigationClearsUnsupportedCallbacks() {
		val activity = createActivity()
		val adapter = ConnectorConversationActivity::class.java.getDeclaredField("adapter")
			.apply { isAccessible = true }.get(activity) as ConnectorConversationAdapter
		adapter.onReplyClicked = {}
		adapter.onReactClicked = {}
		ConnectorConversationActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java)
			.apply { isAccessible = true }.invoke(
				activity,
				Intent().apply {
					putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.TELEGRAM_ID)
					putExtra(ConnectorConversationActivity.THREAD_ID, "other")
				},
			)
		assertNull(adapter.onReplyClicked)
		assertNull(adapter.onReactClicked)
	}

	@Test fun navigationKeepsDraftsSeparateAcrossRooms() {
		val source = ConnectorSources.MATRIX_ID
		val activity = createActivity("first")
		val compose = ConnectorConversationActivity::class.java.getDeclaredField("composeText")
			.apply { isAccessible = true }.get(activity) as ConnectorComposeText
		ConnectorDraftStore.setDraft(source, "second", "second draft")
		try {
			compose.setText("first draft")
			navigate(activity, "second")
			assertEquals("first draft", ConnectorDraftStore.getDraft(source, "first"))
			assertEquals("second draft", compose.text.toString())
			navigate(activity, "empty")
			assertEquals("", compose.text.toString())
			activity.saveDraft()
			assertNull(ConnectorDraftStore.getDraft(source, "empty"))
			navigate(activity, "first")
			assertEquals("first draft", compose.text.toString())
		} finally {
			for (room in listOf("first", "second", "empty")) {
				ConnectorDraftStore.clearDraft(source, room)
			}
		}
	}

	@Test fun failedInFlightTextSendAfterRoomSwitchKeepsDraftForOriginalRoom() {
		val source = ConnectorSources.MATRIX_ID
		val room1 = "!room1:matrix.org"
		val room2 = "!room2:matrix.org"
		val activity = createActivity(room1)
		val compose = ConnectorConversationActivity::class.java.getDeclaredField("composeText")
			.apply { isAccessible = true }.get(activity) as ConnectorComposeText
		val sendButton = ConnectorConversationActivity::class.java.getDeclaredField("sendButton")
			.apply { isAccessible = true }.get(activity) as Button
		val onSend = ConnectorConversationActivity::class.java.getDeclaredMethod("onSendClicked")
			.apply { isAccessible = true }
		val target = ConnectorReplyTarget("event-1", "preview")
		setField(activity, "replyBar", FrameLayout(activity))
		setField(activity, "replyPreview", TextView(activity))
		try {
			fakeConnector.sendResult = false
			activity.setReplyTarget(target)
			compose.setText("unsent room1")
			onSend.invoke(activity)
			assertNull(ConnectorDraftStore.getDraft(source, room1))

			navigate(activity, room2)
			assertEquals("", compose.text.toString())
			assertTrue(compose.isEnabled)
			assertTrue(sendButton.isEnabled)

			drainWork()

			assertEquals("unsent room1", ConnectorDraftStore.getDraft(source, room1))
			assertEquals(target, ConnectorDraftStore.getReply(source, room1))
			assertNull(ConnectorDraftStore.getDraft(source, room2))
			assertEquals("", compose.text.toString())
			assertNull(replyTarget(activity))

			fakeConnector.sendResult = true
			onSend.invoke(activity)
			drainWork()
			assertTrue(fakeConnector.sentTexts.none { it.first == room2 })
			assertTrue(fakeConnector.sentReplies.none { it.first == room2 })

			navigate(activity, room1)
			assertEquals("unsent room1", compose.text.toString())
			assertEquals(target, replyTarget(activity))
		} finally {
			ConnectorDraftStore.clearDraft(source, room1)
			ConnectorDraftStore.clearDraft(source, room2)
		}
	}

	@Test fun navigationClearsReplyOnlyForAnotherRoom() {
		val activity = createActivity()
		val preview = TextView(activity)
		val bar = FrameLayout(activity)
		setField(activity, "replyPreview", preview)
		setField(activity, "replyBar", bar)
		val target = ConnectorReplyTarget("event-a", "message")
		activity.setReplyTarget(target)
		navigate(activity, "!room1:matrix.org")
		assertEquals(target, replyTarget(activity))
		assertEquals(View.VISIBLE, bar.visibility)
		assertTrue(preview.text.isNotEmpty())
		navigate(activity, "!room2:matrix.org")
		assertNull(replyTarget(activity))
		assertEquals(View.GONE, bar.visibility)
		assertEquals("", preview.text.toString())
		val compose = ConnectorConversationActivity::class.java.getDeclaredField("composeText")
			.apply { isAccessible = true }.get(activity) as ConnectorComposeText
		compose.setText("plain text")
		ConnectorConversationActivity::class.java.getDeclaredMethod("onSendClicked")
			.apply { isAccessible = true }.invoke(activity)
		drainWork()
		assertEquals(listOf("!room2:matrix.org" to "plain text"), fakeConnector.sentTexts)
		assertTrue(fakeConnector.sentReplies.isEmpty())
	}

	@Test
	fun navigationRebindsOnlyWhileStartedAndFencesOldCallbacks() {
		val activity = createActivity()
		setField(activity, "observersStarted", true)
		activity.startRoomObserver()
		activity.startTypingObserver()
		drainWork()
		val oldRoom = fakeConnector.rooms.single()
		val oldTyping = fakeConnector.subscriptions.single()
		navigate(activity, "!room1:matrix.org")
		assertFalse(oldRoom.cancelled)
		assertFalse(oldTyping.cancelled)
		// Queue a room A callback on the UI thread, then navigate before it runs.
		Thread { oldRoom.update() }.apply {
			start()
			join()
		}
		navigate(activity, "!room2:matrix.org")
		assertTrue(oldRoom.cancelled)
		assertTrue(oldTyping.cancelled)
		drainWork()
		assertEquals("!room2:matrix.org", fakeConnector.rooms.last().room)
		assertEquals("!room2:matrix.org", fakeConnector.subscriptions.last().room)
		assertEquals(listOf("!room2:matrix.org"), fakeConnector.loadedRooms)
		oldRoom.update()
		oldTyping.onTypingChanged(true)
		drainWork()
		assertEquals(View.GONE, activity.getTypingIndicator().visibility)
		assertEquals(listOf("!room2:matrix.org"), fakeConnector.loadedRooms)
		fakeConnector.rooms.last().update()
		drainWork()
		assertEquals(listOf("!room2:matrix.org", "!room2:matrix.org"), fakeConnector.loadedRooms)
		fakeConnector.subscriptions.last().onTypingChanged(true)
		drainWork()
		assertEquals(View.VISIBLE, activity.getTypingIndicator().visibility)
		setField(activity, "observersStarted", false)
		activity.stopRoomObserver()
		activity.stopTypingObserver()
		navigate(activity, "!room3:matrix.org")
		drainWork()
		assertEquals(2, fakeConnector.rooms.size)
		assertEquals(2, fakeConnector.subscriptions.size)
	}

	@Test
	fun delayedSubscriptionsAreCancelledAfterNavigation() {
		val activity = createActivity()
		setField(activity, "observersStarted", true)
		activity.startRoomObserver()
		activity.startTypingObserver()
		navigate(activity, "!room2:matrix.org")
		drainWork()
		assertTrue(fakeConnector.rooms.first().cancelled)
		assertTrue(fakeConnector.subscriptions.first().cancelled)
		assertFalse(fakeConnector.rooms.last().cancelled)
		assertFalse(fakeConnector.subscriptions.last().cancelled)
	}

	private fun replyTarget(activity: ConnectorConversationActivity): Any? =
		ConnectorConversationActivity::class.java.getDeclaredField("replyTarget")
			.apply { isAccessible = true }.get(activity)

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

	@Test
	fun peerStartsAndStopsTypingControlsIndicatorVisibility() {
		val activity = createActivity()
		activity.startTypingObserver()
		drainWork()

		val sub = fakeConnector.activeSubscription
		assertNotNull(sub)
		assertFalse(sub!!.cancelled)

		val indicator = activity.getTypingIndicator()
		assertEquals(View.GONE, indicator.visibility)

		// Peer starts typing -> indicator becomes visible
		sub.onTypingChanged(true)
		drainWork()
		assertEquals(View.VISIBLE, indicator.visibility)
		assertEquals("Typing…", indicator.text.toString())

		// Peer stops typing -> indicator becomes gone
		sub.onTypingChanged(false)
		drainWork()
		assertEquals(View.GONE, indicator.visibility)
	}

	@Test
	fun typingIndicatorExpiresAfterTimeout() {
		val activity = createActivity()
		activity.startTypingObserver()
		drainWork()

		val sub = fakeConnector.activeSubscription!!
		val indicator = activity.getTypingIndicator()

		// Peer starts typing
		sub.onTypingChanged(true)
		drainWork()
		assertEquals(View.VISIBLE, indicator.visibility)

		// Before expiry (4000ms), indicator is still visible
		ShadowLooper.idleMainLooper(4000, TimeUnit.MILLISECONDS)
		assertEquals(View.VISIBLE, indicator.visibility)

		// After reaching expiry timeout (5000ms), indicator clears
		ShadowLooper.idleMainLooper(1500, TimeUnit.MILLISECONDS)
		assertEquals(View.GONE, indicator.visibility)
	}

	@Test
	fun leavingScreenCancelsObserverAndClearsIndicator() {
		val activity = createActivity()
		activity.startTypingObserver()
		drainWork()

		val sub = fakeConnector.activeSubscription!!
		val indicator = activity.getTypingIndicator()

		// Peer starts typing
		sub.onTypingChanged(true)
		drainWork()
		assertEquals(View.VISIBLE, indicator.visibility)

		// Leaving screen (stopTypingObserver) cancels subscription and clears indicator immediately
		activity.stopTypingObserver()
		assertTrue(sub.cancelled)
		assertEquals(View.GONE, indicator.visibility)

		// Further updates after leaving screen do not show indicator
		sub.onTypingChanged(true)
		drainWork()
		assertEquals(View.GONE, indicator.visibility)
	}

	@Test
	fun delayedSetupAcrossStopAndStartRejectsOldSubscriptionAndCallbacks() {
		val activity = createActivity()

		// Start A begins and queues asynchronous setup
		activity.startTypingObserver()
		assertEquals(1, work.size)
		val setupA = work.removeFirst()

		// Before setup A finishes, stop observer (e.g. onStop) and start B (e.g. onStart)
		activity.stopTypingObserver()
		activity.startTypingObserver()
		assertEquals(1, work.size)
		val setupB = work.removeFirst()

		// Setup A completes delayed
		setupA.run()
		ShadowLooper.idleMainLooper()
		val subA = fakeConnector.subscriptions[0]
		// Subscription A should have been immediately cancelled rather than retained
		assertTrue(subA.cancelled)

		// Stale callback from A cannot show typing on restarted screen
		val indicator = activity.getTypingIndicator()
		subA.onTypingChanged(true)
		ShadowLooper.idleMainLooper()
		assertEquals(View.GONE, indicator.visibility)

		// Setup B completes
		setupB.run()
		ShadowLooper.idleMainLooper()
		val subB = fakeConnector.subscriptions[1]
		assertFalse(subB.cancelled)

		// Callback from B updates typing indicator
		subB.onTypingChanged(true)
		ShadowLooper.idleMainLooper()
		assertEquals(View.VISIBLE, indicator.visibility)

		// Subsequent stop cancels subB and hides indicator
		activity.stopTypingObserver()
		assertTrue(subB.cancelled)
		assertEquals(View.GONE, indicator.visibility)
	}
}
