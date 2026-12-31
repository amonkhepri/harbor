package org.briarproject.briar.android.connector

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.view.menu.MenuItemImpl
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorMessageType.DELETED
import org.briarproject.briar.api.connector.ConnectorMessageType.TEXT
import org.briarproject.briar.api.connector.ConnectorMessageType.UNDECRYPTABLE
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class MatrixCopyMessagesTest {
	private val room = "!room:example.org"
	private var history = listOf(
		message(1, "first", sender = "Sam"),
		message(2, "", DELETED),
		message(3, "cannot decrypt", UNDECRYPTABLE),
		message(4, "second\nline", sender = "Alex"),
		message(5, "third", sender = null),
	)
	private lateinit var controller: ActivityController<ConnectorConversationActivity>
	private val activity get() = controller.get()
	private val clipboard get() = activity.getSystemService(
		Context.CLIPBOARD_SERVICE,
	) as ClipboardManager

	@Before fun openRoom() {
		val app = RuntimeEnvironment.getApplication()
			as ConnectorConversationActivityTest.LifecycleApplication
		Localizer.initialize(app.getSharedPreferences("test", 0))
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.ioExecutor()).thenReturn(Executor(Runnable::run))
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(FakeConnector()))
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, room)
		controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		controller.setup()
	}

	@After fun tearDown() {
		controller.pause().stop().destroy()
	}

	@Test fun cancelThenCopyInConversationOrderAsASensitiveClip() {
		val cancelled = openPicker()
		assertFalse(cancelled.copyButton().isEnabled)
		cancelled.toggle(1)
		cancelled.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		idle()
		controller.recreate()
		assertNull(activity.activeCopyDialog)
		assertNull(clipboard.primaryClip)
		val dialog = openPicker()
		assertEquals(3, dialog.listView.count) // No deleted or undecryptable rows.
		dialog.toggle(2)
		dialog.toggle(0)
		dialog.toggle(1)
		dialog.copyButton().performClick()
		idle()
		assertEquals(
			"[${time(1)}] Sam: first\n[${time(4)}] Alex: second\nline\n" +
				"[${time(5)}] @5:example.org: third",
			clipText(),
		)
		val extras = clipboard.primaryClip!!.description.extras
		assertTrue(extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
	}

	@Test fun rotationKeepsTheSelectionAndRowsDeletedMeanwhileAreNotCopied() {
		openPicker().apply { toggle(0) }.toggle(1)
		repeat(2) { controller.recreate() }
		val dialog = activity.activeCopyDialog!!
		assertTrue(dialog.listView.isItemChecked(0))
		assertTrue(dialog.listView.isItemChecked(1))
		activity.messageState = activity.messageState.copy(
			messages = activity.messageState.messages.filterNot { it.text == "first" },
		)
		dialog.copyButton().performClick()
		idle()
		assertEquals("[${time(4)}] Alex: second\nline", clipText())
	}

	@Test fun selectionStopsAtTheCountAndSizeLimits() {
		history = (1..COPY_SEVERAL_MAX_MESSAGES + 1).map { message(it, "m$it") }
		controller.recreate()
		val many = openPicker()
		(0..COPY_SEVERAL_MAX_MESSAGES).forEach { many.toggle(it) }
		assertFalse(many.listView.isItemChecked(COPY_SEVERAL_MAX_MESSAGES))
		val half = "x".repeat(COPY_SEVERAL_MAX_CHARS / 2)
		history = listOf(message(1, half), message(2, half))
		controller.recreate()
		val large = openPicker()
		large.toggle(0)
		large.toggle(1)
		assertFalse(large.listView.isItemChecked(1))
		assertTrue(large.copyButton().isEnabled)
	}

	private fun openPicker(): AlertDialog {
		val menu = MenuBuilder(activity)
		activity.onCreateOptionsMenu(menu)
		activity.onPrepareOptionsMenu(menu)
		val title = activity.getString(R.string.matrix_copy_several)
		val item = (0 until menu.size()).map(menu::getItem).single { it.title == title }
		assertTrue(item.isVisible)
		(item as MenuItemImpl).invoke()
		idle()
		return activity.activeCopyDialog!!
	}

	private fun idle() = shadowOf(activity.mainLooper).idle()

	private fun AlertDialog.copyButton() = getButton(DialogInterface.BUTTON_POSITIVE)

	private fun AlertDialog.toggle(index: Int) {
		listView.performItemClick(listView.adapter.getView(index, null, listView), index, index.toLong())
	}

	private fun clipText() = clipboard.primaryClip!!.getItemAt(0).text.toString()

	private fun time(second: Int) =
		ConnectorTimestampFormatter.format(second * 1000L, Locale.getDefault())

	private fun message(
		second: Int,
		text: String,
		type: ConnectorMessageType = TEXT,
		sender: String? = "Sam",
	) = ConnectorMessage(
		ConnectorSources.MATRIX, room, "\$$second", second, false, text,
		second.toLong(), type, sender = sender, senderId = "@$second:example.org",
	)

	private inner class FakeConnector : ReadOnlyConnector {
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int): List<Nothing> = emptyList()

		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(history)
	}
}
