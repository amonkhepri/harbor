package org.briarproject.briar.android.contact

import android.app.Activity
import android.app.Application
import android.content.ClipboardManager
import android.content.Context.CLIPBOARD_SERVICE
import android.content.Intent
import android.os.Looper.getMainLooper
import android.view.LayoutInflater
import com.vanniktech.emoji.EmojiManager
import com.vanniktech.emoji.google.GoogleEmojiProvider
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 28], application = Application::class)
class MatrixInboxShareLinkTest {
	private val room = FakeConnectorInboxThreadItem(ConnectorSources.MATRIX, "!room:example.org")
	private val link = "https://matrix.to/#/!room%3Aexample.org"
	private val shareId = R.string.matrix_inbox_share_room_link
	private val controller = Robolectric.buildActivity(Activity::class.java)
	private val activity = controller.get().apply { setTheme(R.style.BriarTheme) }
	private val holder = run {
		EmojiManager.install(GoogleEmojiProvider())
		controller.setup()
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_thread, null)
		activity.setContentView(view)
		shadowOf(getMainLooper()).idle()
		ConnectorInboxThreadViewHolder(view)
	}

	@After fun tearDown() {
		controller.pause().stop().destroy()
	}

	private fun bind(item: ConnectorInboxThreadItem) = holder.bind(item) { _, _ -> }

	private fun shareAction() = holder.itemView.createAccessibilityNodeInfo().actionList
		.singleOrNull { it.label == activity.getString(shareId) }

	private fun sharedText(): String {
		val chooser = shadowOf(activity).nextStartedActivity
		assertEquals(Intent.ACTION_CHOOSER, chooser.action)
		val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
		assertEquals(Intent.ACTION_SEND, send.action)
		assertEquals("text/plain", send.type)
		assertEquals(setOf(Intent.EXTRA_TEXT), send.extras!!.keySet())
		return send.getStringExtra(Intent.EXTRA_TEXT)!!
	}

	@Test fun menuSharesOnlyTheLinkAndLeavesTheClipboardAlone() {
		bind(room)
		assertTrue(holder.itemView.performLongClick())
		val menu = holder.copyMenu!!.menu
		assertEquals("Share room link", menu.findItem(shareId).title.toString())
		assertTrue(menu.performIdentifierAction(shareId, 0))

		assertEquals(link, sharedText())
		val clipboard = activity.getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
		assertNull(clipboard.primaryClip)
	}

	@Test fun accessibilityActionSharesTheReboundRoom() {
		bind(room)
		val action = shareAction()!!
		bind(room.copy(connectorThreadId = "!other:example.org"))

		assertTrue(holder.itemView.performAccessibilityAction(action.id, null))
		assertEquals("https://matrix.to/#/!other%3Aexample.org", sharedText())
	}

	@Test fun unshareableRowsOfferNoShareAndStaleActionsDoNothing() {
		for (other in listOf(
			room.copy(isInvited = true),
			room.copy(connectorThreadId = ""),
			room.copy(connectorThreadId = "#alias:example.org"),
			room.copy(connectorSource = ConnectorSources.TELEGRAM),
		)) {
			bind(room)
			val action = shareAction()!!
			assertTrue(holder.itemView.performLongClick())
			var dismissed = false
			holder.copyMenu!!.setOnDismissListener { dismissed = true }
			bind(other)

			assertTrue(dismissed)
			assertNull(shareAction())
			assertFalse(holder.itemView.performAccessibilityAction(action.id, null))
			if (holder.itemView.performLongClick()) {
				assertNull(holder.copyMenu!!.menu.findItem(shareId))
				holder.copyMenu!!.dismiss()
			}
			assertNull(shadowOf(activity).nextStartedActivity)
		}
	}

	@Test fun missingChooserShowsAnErrorInsteadOfCrashing() {
		bind(room)
		shadowOf(RuntimeEnvironment.getApplication()).checkActivities(true)

		assertTrue(holder.itemView.performAccessibilityAction(shareAction()!!.id, null))

		assertNull(shadowOf(activity).nextStartedActivity)
		assertEquals(
			activity.getString(R.string.error_start_activity),
			ShadowToast.getTextOfLatestToast(),
		)
	}
}
