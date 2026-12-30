package org.briarproject.briar.android.contact

import android.app.Activity
import android.app.Application
import android.view.LayoutInflater
import com.vanniktech.emoji.EmojiManager
import com.vanniktech.emoji.google.GoogleEmojiProvider
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 28], application = Application::class)
class ConnectorInboxRowAccessibilityTest {
	private val room = FakeConnectorInboxThreadItem(
		ConnectorSources.MATRIX,
		"!room:example.org",
		isMuted = false,
	)
	private val controller = Robolectric.buildActivity(Activity::class.java)
	private val activity = controller.get().apply { setTheme(R.style.BriarTheme) }
	private val holder = run {
		EmojiManager.install(GoogleEmojiProvider())
		controller.setup()
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_thread, null)
		activity.setContentView(view)
		ConnectorInboxThreadViewHolder(view)
	}
	private var eligible = true
	private val calls = mutableListOf<String>()

	@After fun tearDown() {
		ConnectorDraftStore.clearAll()
		controller.pause().stop().destroy()
	}

	private fun bind(item: ConnectorInboxThreadItem) {
		holder.bind(
			item, { _, _ -> },
			{ calls.add("unread") }, { !eligible },
			{ calls.add("mute") }, { eligible },
			{ calls.add("read") }, { eligible },
			{ calls.add("leave") }, { eligible },
		)
	}

	private fun actions() = holder.itemView.createAccessibilityNodeInfo().actionList
		.filter { it.label != null }

	@Test fun repeatedBindPublishesEachMenuLabelOnceAndRechecksEligibility() {
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, room.connectorThreadId, "Draft")
		repeat(2) { bind(room) }
		val expected = listOf(
			R.string.matrix_inbox_copy_room_id,
			R.string.matrix_inbox_copy_room_link,
			R.string.matrix_inbox_share_room_link,
			R.string.matrix_inbox_mark_read,
			R.string.matrix_inbox_mute,
			R.string.connector_discard_draft,
			R.string.connector_leave_room,
		)
		val advertised = actions()
		assertEquals(expected.map { activity.getString(it) }, advertised.map { it.label.toString() })
		val read = advertised.single { it.label == activity.getString(R.string.matrix_inbox_mark_read) }
		assertTrue(holder.itemView.performAccessibilityAction(read.id, null))
		assertEquals(listOf("read"), calls)
		eligible = false
		assertFalse(holder.itemView.performAccessibilityAction(read.id, null))
		assertEquals(listOf("read"), calls)
		assertTrue(actions().any { it.label == activity.getString(R.string.matrix_inbox_mark_unread) })
	}

	@Test fun rebindRemovesStaleActions() {
		bind(room)
		val mute = actions().single { it.label == activity.getString(R.string.matrix_inbox_mute) }
		bind(room.copy(isMuted = true))
		assertTrue(actions().any { it.label == activity.getString(R.string.matrix_inbox_unmute) })
		assertFalse(holder.itemView.performAccessibilityAction(mute.id, null))
		for (other in listOf(
			room.copy(isInvited = true),
			room.copy(connectorSource = ConnectorSources.TELEGRAM),
		)) {
			bind(room)
			bind(other)
			assertTrue(actions().isEmpty())
			assertFalse(holder.itemView.performAccessibilityAction(mute.id, null))
		}
		assertTrue(calls.isEmpty())
	}
}
