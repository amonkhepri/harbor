package org.briarproject.briar.android.connector

import android.content.DialogInterface
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorPinnedMessages
import org.briarproject.briar.api.connector.ConnectorPinnedMessages.PinResult
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.matrix.DisabledMatrixConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = LifecycleApplication::class)
class MatrixPinMessageTest {
	private val connector = PinConnector()

	@Test
	fun offersPinOrUnpinByPinnedState() {
		connector.pins = listOf("\$b", "\$gone")
		val activity = open()
		assertEquals(true, choice(activity, message("\$a")))
		assertEquals(false, choice(activity, message("\$b")))
		assertEquals(false, choice(activity, message("\$gone", ConnectorMessageType.DELETED)))
		assertNull(choice(activity, message("\$x", ConnectorMessageType.DELETED)))
		assertNull(choice(activity, message("\$a", echo = ConnectorLocalEchoStatus.PENDING)))
		assertNull(choice(activity, message("txn-1")))
		connector.canPin = false
		assertNull(choice(open(), message("\$a")))
	}

	@Test
	fun onlyAnAcceptedRequestIsSentAndEveryResultSaysSo() {
		val activity = open()
		ask(activity, DialogInterface.BUTTON_NEGATIVE)
		assertEquals(emptyList<Pair<String, Boolean>>(), connector.writes)
		val expected = mapOf(
			PinResult.FAILED to "Couldn't change the pinned message",
			PinResult.FORBIDDEN to "You don't have permission to change pinned messages",
			PinResult.UNCHANGED to "Nothing to change in pinned messages",
			PinResult.SESSION_LOST to "Session ended. Reconnect and try again",
			PinResult.CHANGED to "Pinned messages updated",
		)
		for ((result, text) in expected) {
			connector.result = result
			ask(activity)
			assertEquals(text, ShadowToast.getTextOfLatestToast())
		}
		assertEquals(List(expected.size) { "\$a" to true }, connector.writes)
		assertEquals(false, choice(activity, message("\$a")))
	}

	@Test
	fun sessionLossBeforeConfirmingSendsNothing() {
		val activity = open()
		ask(activity) { connector.current = false }
		assertEquals(emptyList<Pair<String, Boolean>>(), connector.writes)
		assertEquals("Session ended. Reconnect and try again", ShadowToast.getTextOfLatestToast())
		assertNull(choice(activity, message("\$a")))
	}

	private fun ask(
		activity: ConnectorConversationActivity,
		button: Int = DialogInterface.BUTTON_POSITIVE,
		beforeAnswer: () -> Unit = {},
	) {
		activity.adapterForTest().onPinClicked!!(message("\$a"), true)
		beforeAnswer()
		activity.activePinMessageDialog!!.getButton(button).performClick()
		shadowOf(activity.mainLooper).idle()
	}

	private fun choice(
		activity: ConnectorConversationActivity,
		item: ConnectorConversationMessageItem,
	) = activity.adapterForTest().pinChoice!!(item)

	private fun ConnectorConversationActivity.adapterForTest() =
		findViewById<BriarRecyclerView>(R.id.connectorConversationList).recyclerView.adapter
			as ConnectorConversationAdapter

	private fun message(
		id: String,
		type: ConnectorMessageType = ConnectorMessageType.TEXT,
		echo: ConnectorLocalEchoStatus? = null,
	) = ConnectorConversationMessageItem(
		sender = "Alice",
		text = "hello",
		dateMillis = 1_700_000_000_000,
		isOutgoing = false,
		type = type,
		connectorSource = ConnectorSources.MATRIX,
		connectorThreadId = ROOM,
		connectorMessageId = id,
		localEchoStatus = echo,
	)

	private fun open(): ConnectorConversationActivity {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		Localizer.initialize(app.getSharedPreferences("test", 0))
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { r -> r.run() })
		val intent = ConnectorConversationActivity.intent(app, ConnectorSources.MATRIX_ID, ROOM)
		val controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		controller.get().setTheme(R.style.BriarTheme)
		controller.setup()
		shadowOf(controller.get().mainLooper).idle()
		return controller.get()
	}

	private inner class PinConnector :
		ReadOnlyConnector by DisabledMatrixConnector(),
		ConnectorPinnedMessages {
		var pins = emptyList<String>()
		var canPin = true
		var current = true
		var result = PinResult.CHANGED
		val writes = mutableListOf<Pair<String, Boolean>>()
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = true

		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(emptyList<ConnectorMessage>())

		override fun preparePinnedMessages(threadId: String) =
			object : ConnectorPinnedMessages.PreparedPinned {
				override fun isCurrent() = current
				override fun pinnedMessageIds() = pins
				override fun pinState() = ConnectorPinnedMessages.PinState(canPin, pins)
				override fun setPinned(messageId: String, pinned: Boolean): PinResult {
					writes.add(messageId to pinned)
					if (result == PinResult.CHANGED) pins += messageId
					return result
				}
			}
	}

	private companion object {
		const val ROOM = "!room:example.org"
	}
}
