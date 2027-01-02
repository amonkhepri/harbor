package org.briarproject.briar.android.connector

import android.view.Menu
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.menu.MenuItemImpl
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorPinnedMessages
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorUserIgnorer
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.matrix.DisabledMatrixConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = LifecycleApplication::class)
class MatrixPinnedMessagesTest {
	private val connector = PinnedConnector()

	@Test
	fun noPinsSaysSo() {
		val dialog = list(open().get())!!
		val message = dialog.findViewById<TextView>(android.R.id.message)!!
		assertEquals("No pinned messages", message.text.toString())
	}

	@Test
	fun listsLoadedPinsAndCountsTheRestWithoutIgnoredSenders() {
		connector.messages = listOf(
			message("\$text", "hello"),
			message("\$gone", "", ConnectorMessageType.DELETED),
			message("\$locked", "", ConnectorMessageType.UNDECRYPTABLE),
			message("\$hidden", "secret", sender = "@bad:example.org"),
		)
		connector.ignored = setOf("@bad:example.org")
		connector.pins = listOf("\$locked", "\$hidden", "\$text", "\$old", "\$gone", "\$older")
		val labels = labels(list(open().get())!!)
		assertEquals(4, labels.size)
		assertEquals("Alice", labels[0].substringBefore('\n').trim('\u200E', '\u200F'))
		assertTrue("decrypt" in labels[0])
		assertTrue("hello" in labels[1])
		assertTrue("deleted" in labels[2])
		assertEquals("2 pinned messages not loaded", labels[3])
	}

	@Test
	fun listIsBoundedAndChosenRowIsShown() {
		connector.messages = (0..59).map { message("\$$it", "body $it") }
		connector.pins = connector.messages.map { it.messageId }
		val activity = open().get()
		val dialog = list(activity)!!
		val labels = labels(dialog)
		assertEquals(ConnectorConversationActivity.MAX_PINNED_ROWS + 1, labels.size)
		assertEquals("10 more loaded pinned messages not listed", labels.last())
		assertEquals(false, dialog.listView.adapter.isEnabled(labels.lastIndex))
		shadowOf(dialog.listView).performItemClick(3)
		shadowOf(activity.mainLooper).idle()
		assertNull(activity.activePinnedDialog)
	}

	@Test
	fun rotationReopensTheList() {
		connector.messages = listOf(message("\$a", "hello"))
		connector.pins = listOf("\$a")
		val controller = open()
		list(controller.get())!!
		controller.recreate()
		shadowOf(controller.get().mainLooper).idle()
		assertEquals(1, labels(controller.get().activePinnedDialog!!).size)
	}

	@Test
	fun sessionLossAndUnreadablePinsShowNothing() {
		val activity = open().get()
		connector.pins = null
		assertNull(list(activity))
		connector.pins = emptyList()
		connector.current = false
		assertNull(list(activity))
		connector.current = true
		assertNotNull(list(activity))
		connector.expired = true
		activity.retryRefresh()
		shadowOf(activity.mainLooper).idle()
		assertNull(activity.activePinnedDialog)
	}

	@Test
	fun ignoreChangeDropsTheOpenList() {
		val activity = open().get()
		list(activity)!!
		activity.applyIgnoreChange()
		assertNull(activity.activePinnedDialog)
	}

	private fun message(
		id: String,
		text: String,
		type: ConnectorMessageType = ConnectorMessageType.TEXT,
		sender: String = "@alice:example.org",
	) = ConnectorMessage(
		source = ConnectorSources.MATRIX,
		threadId = ROOM,
		messageId = id,
		dateSeconds = 1_700_000_000,
		isOutgoing = false,
		text = text,
		sourceMessageOrder = 0,
		type = type,
		sender = "Alice",
		senderId = sender,
	)

	private fun open(): ActivityController<ConnectorConversationActivity> {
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
		return controller
	}

	private fun list(activity: ConnectorConversationActivity): AlertDialog? {
		activity.activePinnedDialog?.dismiss()
		shadowOf(activity.mainLooper).idle()
		val menu: Menu = shadowOf(activity).optionsMenu
		val item = (0 until menu.size()).map(menu::getItem)
			.single { it.title.toString() == "Pinned messages" }
		// Items added in code have no ID of their own, so invoke the listener by title.
		(item as MenuItemImpl).invoke()
		shadowOf(activity.mainLooper).idle()
		return activity.activePinnedDialog
	}

	private fun labels(dialog: AlertDialog) = dialog.listView.adapter.let { adapter ->
		(0 until adapter.count).map { adapter.getItem(it).toString() }
	}

	private inner class PinnedConnector :
		ReadOnlyConnector by DisabledMatrixConnector(),
		ConnectorPinnedMessages,
		ConnectorUserIgnorer {
		var messages = emptyList<ConnectorMessage>()
		var pins: List<String>? = emptyList()
		var ignored = emptySet<String>()
		var current = true
		var expired = false
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = !expired
		override fun isSessionExpired() = expired

		override fun getRecentMessageReadResult(threadId: String, limit: Int) = if (expired) {
			ConnectorMessageReadResult.SessionExpired
		} else {
			ConnectorMessageReadResult.Success(messages)
		}

		override fun preparePinnedMessages(threadId: String) =
			object : ConnectorPinnedMessages.PreparedPinned {
				override fun isCurrent() = current
				override fun pinnedMessageIds() = pins
			}

		override fun confirmedIgnored() = ignored
		override fun observeIgnored(listener: () -> Unit) = AutoCloseable {}
		override fun prepareUserIgnore(): ConnectorUserIgnorer.PreparedUserIgnore? = null
	}

	private companion object {
		const val ROOM = "!room:example.org"
	}
}
