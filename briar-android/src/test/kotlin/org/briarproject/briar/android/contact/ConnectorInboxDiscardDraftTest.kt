package org.briarproject.briar.android.contact

import android.app.Activity
import android.app.Application
import android.content.DialogInterface.BUTTON_NEGATIVE
import android.content.DialogInterface.BUTTON_POSITIVE
import android.os.Looper.getMainLooper
import android.view.LayoutInflater
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.vanniktech.emoji.EmojiManager
import com.vanniktech.emoji.google.GoogleEmojiProvider
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.briarproject.briar.android.connector.ConnectorReplyTarget
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources.MATRIX
import org.briarproject.briar.api.connector.ConnectorSources.MATRIX_ID
import org.briarproject.briar.api.connector.ConnectorSources.TELEGRAM
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 28], application = Application::class)
class ConnectorInboxDiscardDraftTest {
	@After fun clearDrafts() = ConnectorDraftStore.clearAll()

	@Test fun discardDraftHandlesCancelConfirmReplyTargetNoDraftAndRebind() {
		val controller = Robolectric.buildActivity(Activity::class.java)
		val activity = controller.get().apply { setTheme(R.style.BriarTheme) }
		EmojiManager.install(GoogleEmojiProvider())
		controller.setup()
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_thread, null)
		activity.setContentView(view)
		shadowOf(getMainLooper()).idle()
		val holder = ConnectorInboxThreadViewHolder(view)
		val preview = view.findViewById<TextView>(R.id.connectorThreadPreview)
		val discardId = R.string.connector_discard_draft
		val roomA = FakeConnectorInboxThreadItem(MATRIX, "!a:example.org", previewText = "Last A")
		val roomB = FakeConnectorInboxThreadItem(MATRIX, "!b:example.org", previewText = "Last B")
		val replyA = ConnectorReplyTarget("\$eventA", "Quoted A")
		val replyB = ConnectorReplyTarget("\$eventB", "Quoted B")
		fun assertState(row: ConnectorInboxThreadItem, text: String?, reply: ConnectorReplyTarget?) {
			assertEquals(text, ConnectorDraftStore.getDraft(MATRIX_ID, row.connectorThreadId))
			assertEquals(reply, ConnectorDraftStore.getReply(MATRIX_ID, row.connectorThreadId))
		}
		fun assertMenuOmitsDiscard() {
			assertTrue(view.performLongClick())
			assertNull(holder.copyMenu!!.menu.findItem(discardId))
		}
		fun openDialog(): AlertDialog {
			assertTrue(view.performLongClick())
			assertEquals("Discard draft", holder.copyMenu!!.menu.findItem(discardId).title.toString())
			assertTrue(holder.copyMenu!!.menu.performIdentifierAction(discardId, 0))
			return holder.discardDraftDialog!!.also { assertTrue(it.isShowing) }
		}
		fun clickAndAssertClosed(dialog: AlertDialog, button: Int) {
			dialog.getButton(button).performClick()
			shadowOf(getMainLooper()).idle()
			assertFalse(dialog.isShowing)
			assertNull(holder.discardDraftDialog)
		}

		for (draft in listOf(null, " \n\u200B")) {
			ConnectorDraftStore.setDraft(MATRIX_ID, roomA.connectorThreadId, draft)
			holder.bind(roomA) { _, _ -> }
			assertMenuOmitsDiscard()
		}
		ConnectorDraftStore.setDraft(MATRIX_ID, roomA.connectorThreadId, "Unsent A")
		ConnectorDraftStore.setReply(MATRIX_ID, roomA.connectorThreadId, replyA)
		ConnectorDraftStore.setDraft(MATRIX_ID, roomB.connectorThreadId, "Unsent B")
		ConnectorDraftStore.setReply(MATRIX_ID, roomB.connectorThreadId, replyB)
		holder.bind(roomA.copy(isInvited = true)) { _, _ -> }
		assertMenuOmitsDiscard()
		for (source in listOf(TELEGRAM, ConnectorSource("other", "Other"))) {
			ConnectorDraftStore.setDraft(source.id, "t1", "Draft")
			holder.bind(roomA.copy(connectorSource = source, connectorThreadId = "t1")) { _, _ -> }
			assertFalse(view.isLongClickable)
			assertFalse(view.performLongClick())
		}

		holder.bind(roomA) { _, _ -> }
		assertEquals("Draft: Unsent A", preview.text.toString())
		clickAndAssertClosed(openDialog(), BUTTON_NEGATIVE)
		assertState(roomA, "Unsent A", replyA)
		assertEquals("Draft: Unsent A", preview.text.toString())

		for (rebound in listOf(
			roomB,
			roomA.copy(isInvited = true),
			roomA.copy(connectorSource = TELEGRAM),
		)) {
			holder.bind(roomA) { _, _ -> }
			val dialog = openDialog()
			holder.bind(rebound) { _, _ -> }
			assertFalse(dialog.isShowing)
			assertNull(holder.discardDraftDialog)
			clickAndAssertClosed(dialog, BUTTON_POSITIVE)
			assertState(roomA, "Unsent A", replyA)
			assertState(roomB, "Unsent B", replyB)
			if (rebound == roomB) assertEquals("Draft: Unsent B", preview.text.toString())
		}

		holder.bind(roomA) { _, _ -> }
		val confirmDialog = openDialog()
		holder.bind(roomA.copy(previewText = "Newer A")) { _, _ -> }
		assertTrue(confirmDialog.isShowing)
		clickAndAssertClosed(confirmDialog, BUTTON_POSITIVE)
		assertState(roomA, null, null)
		assertEquals("Newer A", preview.text.toString())
		assertState(roomB, "Unsent B", replyB)
		assertMenuOmitsDiscard()
	}
}
