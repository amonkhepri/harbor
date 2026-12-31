package org.briarproject.briar.matrix

import android.app.Application
import android.view.LayoutInflater
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import java.util.concurrent.Executor
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorConversationActivity
import org.briarproject.briar.android.connector.ConnectorConversationAdapter
import org.briarproject.briar.android.connector.ConnectorConversationMessageItem
import org.briarproject.briar.android.connector.ConnectorConversationMessageListState
import org.briarproject.briar.android.connector.ConnectorLocalEchoStatus
import org.briarproject.briar.android.connector.ConnectorReplyTarget
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorEmoteSender
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorReplySender
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.MessageType
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixEmoteSendTest {
	@After
	fun tearDown() {
		FakeMatrixSdkState.reset()
	}

	private class Connector :
		ReadOnlyConnector,
		ConnectorEmoteSender,
		ConnectorReplySender {
		override val source = ConnectorSources.MATRIX
		val calls = mutableListOf<String>()
		var result = false
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(emptyList())
		override fun sendText(threadId: String, text: String) = result.also { calls.add("text:$text") }
		override fun sendReply(threadId: String, replyToMessageId: String, text: String) =
			result.also { calls.add("reply:$replyToMessageId:$text") }
		override fun sendEmote(threadId: String, replyToMessageId: String?, text: String) =
			result.also { calls.add("emote:$replyToMessageId:$text") }
	}

	private class Screen(val connector: Connector) {
		val activity: ConnectorConversationActivity
		val compose: EditText
		val work = mutableListOf<Runnable>()

		init {
			Localizer.initialize(
				RuntimeEnvironment.getApplication().getSharedPreferences("test", 0),
			)
			activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
			activity.setTheme(R.style.BriarTheme)
			compose = EditText(activity)
			val root = FrameLayout(activity).apply { id = android.R.id.content }
			val list = BriarRecyclerView(activity)
			root.addView(list)
			val manager = LinearLayoutManager(activity)
			list.setLayoutManager(manager)
			list.setAdapter(get("adapter") as ConnectorConversationAdapter)
			set("list", list)
			set("layoutManager", manager)
			set("composeText", compose)
			set("composeBar", root)
			set("sendButton", Button(activity))
			set("attachButton", ImageButton(activity))
			set("fileButton", ImageButton(activity))
			set("findBar", FrameLayout(activity))
			set("findQuery", EditText(activity))
			set("findCount", TextView(activity))
			set("findPrevious", ImageButton(activity))
			set("findNext", ImageButton(activity))
			set("connector", connector)
			set("textSender", connector)
			set("replySender", connector)
			set("threadId", "room")
			activity.ioExecutor = Executor { work.add(it) }
		}

		fun set(name: String, value: Any) = field(name).set(activity, value)

		private fun get(name: String): Any? = field(name).get(activity)

		private fun field(name: String) = ConnectorConversationActivity::class.java.getDeclaredField(name)
			.apply { isAccessible = true }

		fun send(text: String): ConnectorConversationMessageItem {
			compose.setText(text)
			ConnectorConversationActivity::class.java.getDeclaredMethod("onSendClicked")
				.apply { isAccessible = true }
				.invoke(activity)
			work.removeAt(0).run()
			return row()
		}

		fun retry(item: ConnectorConversationMessageItem) {
			ConnectorConversationActivity::class.java
				.declaredMethods.single {
					it.name.startsWith("onRetrySendClicked") && it.parameterTypes.size == 1
				}
				.apply { isAccessible = true }
				.invoke(activity, item)
			work.removeAt(0).run()
		}

		fun row() = (get("messageState") as ConnectorConversationMessageListState).messages.last()
	}

	private fun rendered(item: ConnectorConversationMessageItem): String {
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_message, null)
		ConnectorConversationAdapter.MessageViewHolder(view).bind(item)
		return view.findViewById<TextView>(R.id.connectorMessageText).text.toString()
	}

	@Test
	fun failedEmoteKeepsDraftAndRetriesAsAction() {
		val screen = Screen(Connector())

		val failed = screen.send("/me waves ")

		assertEquals(ConnectorLocalEchoStatus.FAILED, failed.localEchoStatus)
		assertTrue(failed.isEmote)
		assertEquals("waves", failed.text)
		assertEquals("* waves", rendered(failed))
		assertEquals("/me waves ", screen.compose.text.toString())
		screen.connector.result = true
		screen.retry(failed)
		assertEquals(listOf("emote:null:waves", "emote:null:waves"), screen.connector.calls)
		assertTrue(screen.row().isEmote)
		assertEquals(ConnectorLocalEchoStatus.SENT, screen.row().localEchoStatus)
	}

	@Test
	fun emoteReplyRetriesAsEmoteReply() {
		val screen = Screen(Connector())
		screen.set("replyTarget", ConnectorReplyTarget("\$parent", "hi"))

		val failed = screen.send("/me nods")
		screen.connector.result = true
		screen.retry(failed)

		assertTrue(failed.isReply)
		assertEquals(listOf("emote:\$parent:nods", "emote:\$parent:nods"), screen.connector.calls)
	}

	@Test
	fun onlyLeadingSlashMeWithBodyIsAnEmote() {
		val literal = mapOf(
			" /me waves" to "/me waves",
			"/me" to "/me",
			"/me  " to "/me",
			"/meow" to "/meow",
			"//me waves" to "/me waves",
			"//me" to "/me",
			" //me waves" to "//me waves",
			"//meow" to "//meow",
			"hello /me " to "hello /me",
		)
		for ((composed, sent) in literal) {
			val screen = Screen(Connector())
			val row = screen.send(composed)
			assertFalse(composed, row.isEmote)
			assertEquals(composed, sent, row.text)
			assertEquals(composed, listOf("text:$sent"), screen.connector.calls)
		}
	}

	@Test
	fun emoteEchoIsConsumedOnlyByAnEmoteRow() {
		val source = ConnectorSources.MATRIX
		var state = ConnectorConversationMessageListState()
			.beginTextSend(source, "room", "waves", 2_000, isEmote = true)
		state = state.completeSend(state.messages.single().stableId, true)
		val plain = ConnectorConversationMessageItem(
			source,
			"room",
			"\$event",
			3_000,
			true,
			"waves",
			ConnectorMessageType.TEXT,
		)

		assertEquals(1, state.reconcile(listOf(plain)).localEchoes.size)
		assertTrue(state.reconcile(listOf(plain.copy(isEmote = true))).localEchoes.isEmpty())
	}

	@Test
	fun connectorClientSendsEmoteContentWithAndWithoutReply() {
		val client = ReflectiveMatrixHomeserverDiscoveryClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))

		assertTrue(client.sendEmoteMessage("!room:example.org", null, "waves"))
		val sent = FakeMatrixSdkState.lastSentContent?.messageType as MessageType.Emote
		assertEquals("waves", sent.content?.body)
		assertTrue(client.sendEmoteMessage("!room:example.org", "\$parent", "nods"))
		assertEquals("\$parent", FakeMatrixSdkState.lastReplyToEventId)
		val reply = FakeMatrixSdkState.lastSentContent?.messageType as MessageType.Emote
		assertEquals("nods", reply.content?.body)
		assertFalse(client.sendEmoteMessage("!room:example.org", " ", "nods"))
		assertEquals(2, FakeMatrixSdkState.sendCallCount)
	}
}
