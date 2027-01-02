package org.briarproject.briar.android.contact

import android.app.Application
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import com.vanniktech.emoji.EmojiManager
import com.vanniktech.emoji.google.GoogleEmojiProvider
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.matrix.DirectMatrixClientSessionDelegateFactory
import org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixInboxMentionMarkerTest {

	@Before
	@After
	fun resetSdk() = FakeMatrixSdkState.reset()

	@Test
	fun snapshotReadsTheMentionCountFromRoomInfo() {
		val client = ReflectiveMatrixHomeserverDiscoveryClient(
			sessionDelegateFactory = DirectMatrixClientSessionDelegateFactory(),
		)
		client.login("https://matrix.example.org", "alice", "synthetic")
		val expected = mapOf("!some:e" to 2, "!none:e" to 0, "!overflow:e" to null)
		FakeMatrixSdkState.roomsToReturn = expected.keys.map {
			FakeRoomSpec(roomId = it, unreadMessagesCount = 5uL)
		}
		FakeMatrixSdkState.unreadMentions["!some:e"] = 2uL
		FakeMatrixSdkState.unreadMentions["!overflow:e"] = ULong.MAX_VALUE

		val rooms = client.getJoinedRooms(10)

		assertEquals(expected, rooms.associate { it.roomId to it.unreadMentionCount })
		assertEquals(listOf(5, 5, 5), rooms.map { it.unreadCount })
	}

	@Test
	fun markerFollowsTheMentionCountAcrossRecycledRows() {
		val holder = createHolder()
		val marker = holder.itemView.findViewById<TextView>(R.id.connectorThreadMentionMarker)
		val room = FakeConnectorInboxThreadItem(
			connectorSource = ConnectorSources.MATRIX,
			unreadCount = 4,
			unreadMentionCount = 2,
		)
		val marked = listOf(
			room to "2 unread mentions",
			room.copy(unreadMentionCount = 1) to "1 unread mention",
			room.copy(isMuted = true) to "2 unread mentions",
			room.copy(unreadCount = 0, isMarkedUnread = true) to "2 unread mentions",
		)
		val unmarked = listOf(
			room.copy(unreadMentionCount = 0),
			room.copy(unreadMentionCount = null),
			room.copy(unreadCount = 0, unreadMentionCount = 0, isMarkedUnread = true),
			room.copy(isInvited = true),
			room.copy(connectorSource = ConnectorSources.TELEGRAM),
		)

		for ((item, description) in marked) {
			holder.bind(item) { _, _ -> }
			assertEquals(View.VISIBLE, marker.visibility)
			assertEquals("@", marker.text.toString())
			assertEquals(description, marker.contentDescription.toString())
		}
		for (item in unmarked) {
			holder.bind(room) { _, _ -> }
			holder.bind(item) { _, _ -> }
			assertEquals(View.GONE, marker.visibility)
			assertNull(marker.contentDescription)
		}
	}

	@Test
	fun rowModelCarriesTheCountAndAChangeRedrawsTheRow() {
		val thread = ConnectorThread(
			ConnectorSources.MATRIX,
			"!room:e",
			"Room",
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
			unreadMentionCount = 3,
		)
		val item = GenericConnectorInboxThreadItem(thread)
		val callback = InboxThreadAdapter.InboxThreadCallback()

		assertEquals(3, item.unreadMentionCount)
		assertFalse(callback.areContentsTheSame(item, item.copy(unreadMentionCount = 0)))
	}

	private fun createHolder(): ConnectorInboxThreadViewHolder {
		RuntimeEnvironment.getApplication().setTheme(R.style.BriarTheme)
		EmojiManager.install(GoogleEmojiProvider())
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_thread, null)
		return ConnectorInboxThreadViewHolder(view)
	}
}
