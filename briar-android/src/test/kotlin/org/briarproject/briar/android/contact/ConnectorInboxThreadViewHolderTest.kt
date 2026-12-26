package org.briarproject.briar.android.contact

import android.app.Application
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper.getMainLooper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.junit.After
import org.robolectric.Robolectric
import android.view.LayoutInflater
import android.widget.TextView
import android.widget.ImageView
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast
import org.briarproject.briar.api.connector.ConnectorMediaKind
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ConnectorMessageType
import com.vanniktech.emoji.EmojiManager
import com.vanniktech.emoji.google.GoogleEmojiProvider
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorInboxThreadViewHolderTest {

	@Test
	fun testInvisibleUnicodeOnlyTitleFallsBackToPlaceholder() {
		RuntimeEnvironment.getApplication().setTheme(R.style.BriarTheme)
		EmojiManager.install(GoogleEmojiProvider())
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_thread, null)
		val holder = ConnectorInboxThreadViewHolder(view)
		val titleView = view.findViewById<TextView>(R.id.connectorThreadTitle)

		val invisibleTitles = listOf(
			"​",
			"\uFEFF",
			"‎‏",
			"⁠",
			"​\uFEFF‎‏⁠",
		)
		for (invisibleTitle in invisibleTitles) {
			holder.bind(FakeConnectorInboxThreadItem(title = invisibleTitle)) { _, _ -> }
			assertEquals("Chat", titleView.text.toString())
		}

		holder.bind(FakeConnectorInboxThreadItem(title = "​Custom Room")) { _, _ -> }
		assertEquals("​Custom Room", titleView.text.toString())
	}

	@Test
	fun testNonBreakingSpaceOnlyTitleFallsBackToPlaceholder() {
		RuntimeEnvironment.getApplication().setTheme(R.style.BriarTheme)
		EmojiManager.install(GoogleEmojiProvider())
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_thread, null)
		val holder = ConnectorInboxThreadViewHolder(view)
		val titleView = view.findViewById<TextView>(R.id.connectorThreadTitle)

		// U+00A0 NBSP, U+2007 FIGURE SPACE, and U+202F NARROW NO-BREAK SPACE are
		// Character.isSpaceChar (category Zs) but not Character.isWhitespace, so
		// they previously fell through title.trim().isEmpty() too.
		val nonBreakingSpaceTitles = listOf(" ", " ", " ", "   ")
		for (nonBreakingSpaceTitle in nonBreakingSpaceTitles) {
			holder.bind(FakeConnectorInboxThreadItem(title = nonBreakingSpaceTitle)) { _, _ -> }
			assertEquals("Chat", titleView.text.toString())
		}
	}

	@Test
	fun testSurrogatePairEmojiOnlyTitleIsNotTreatedAsInvisible() {
		RuntimeEnvironment.getApplication().setTheme(R.style.BriarTheme)
		EmojiManager.install(GoogleEmojiProvider())
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_thread, null)
		val holder = ConnectorInboxThreadViewHolder(view)
		val titleView = view.findViewById<TextView>(R.id.connectorThreadTitle)

		// U+1F600 GRINNING FACE is encoded as a UTF-16 surrogate pair; each half
		// is individually classified as Character.SURROGATE, so a code-unit-wise
		// blank check would wrongly treat this visible title as invisible-only.
		holder.bind(FakeConnectorInboxThreadItem(title = "😀")) { _, _ -> }
		assertEquals("😀", titleView.text.toString())
	}

	@Test
	fun testMatrixPositiveUnreadRendersLocalizedBadgeAndAccessibility() {
		val holder = createHolder()

		holder.bind(matrixItem(3)) { _, _ -> }
		assertBadgeVisible(holder, "3", "3 unread messages")

		holder.bind(matrixItem(1)) { _, _ -> }
		assertBadgeVisible(holder, "1", "1 unread message")
	}

	@Test
	fun matrixUnreadBadgeCapsVisibleTextButNotAccessibility() {
		val holder = createHolder()
		for ((count, text) in listOf(1 to "1", 99 to "99", 100 to "99+", 1234 to "99+", 1 to "1")) {
			holder.bind(matrixItem(count)) { _, _ -> }
			val noun = if (count == 1) "message" else "messages"
			assertBadgeVisible(holder, text, "$count unread $noun")
		}
		holder.bind(telegramItem(1234)) { _, _ -> }
		assertBadgeHidden(holder)
	}

	@Test
	fun manualUnreadUsesDotUnlessCountPositiveAndRecyclingClearsIt() {
		val holder = createHolder()
		for (count in listOf(0, null)) {
			holder.bind(matrixItem(count).copy(isMarkedUnread = true)) { _, _ -> }
			assertBadgeVisible(holder, "•", "Marked unread")
		}
		holder.bind(matrixItem(3).copy(isMarkedUnread = true)) { _, _ -> }
		assertBadgeVisible(holder, "3", "3 unread messages")
		holder.bind(telegramItem(0).copy(isMarkedUnread = true)) { _, _ -> }
		assertBadgeHidden(holder)
		holder.bind(matrixItem(null)) { _, _ -> }
		assertBadgeHidden(holder)
	}

	@Test
	fun testMatrixZeroAndUnavailableUnreadHidesBadgeAndResetsAccessibility() {
		val holder = createHolder()

		holder.bind(matrixItem(0)) { _, _ -> }
		assertBadgeHidden(holder)

		holder.bind(matrixItem(null)) { _, _ -> }
		assertBadgeHidden(holder)
	}

	@Test
	fun testNonMatrixPositiveUnreadRetainsExistingPresentationWithoutBadge() {
		val holder = createHolder()

		holder.bind(telegramItem(5)) { _, _ -> }
		assertBadgeHidden(holder)
	}

	@Test
	fun testRecycledRowHasNoStaleBadgeOrAccessibilitySuffix() {
		val holder = createHolder()

		holder.bind(matrixItem(7)) { _, _ -> }
		assertBadgeVisible(holder, "7", "7 unread messages")

		holder.bind(telegramItem(null)) { _, _ -> }
		assertBadgeHidden(holder)

		holder.bind(matrixItem(0)) { _, _ -> }
		assertBadgeHidden(holder)
	}

	@Test
	fun testInvitedItemRendersInvitationPreview() {
		val holder = createHolder()
		val previewView = holder.itemView.findViewById<TextView>(R.id.connectorThreadPreview)
		val dateView = holder.itemView.findViewById<TextView>(R.id.connectorThreadDate)

		holder.bind(FakeConnectorInboxThreadItem(isInvited = true, previewText = "")) { _, _ -> }
		assertEquals("Invitation", previewView.text.toString())
		assertEquals(android.view.View.GONE, dateView.visibility)
		assertBadgeHidden(holder)

		holder.bind(FakeConnectorInboxThreadItem(isInvited = true, previewText = "General Discussion")) {
				_,
				_,
			->
		}
		assertEquals("Invitation: General Discussion", previewView.text.toString())
		assertEquals(android.view.View.GONE, dateView.visibility)
		assertBadgeHidden(holder)
	}

	@Test
	fun testRecycledRowClearsInvitationPreview() {
		val holder = createHolder()
		val previewView = holder.itemView.findViewById<TextView>(R.id.connectorThreadPreview)
		val dateView = holder.itemView.findViewById<TextView>(R.id.connectorThreadDate)

		holder.bind(FakeConnectorInboxThreadItem(isInvited = true)) { _, _ -> }
		assertEquals("Invitation", previewView.text.toString())
		assertEquals(android.view.View.GONE, dateView.visibility)

		holder.bind(FakeConnectorInboxThreadItem(isInvited = false, previewText = "Regular message")) {
				_,
				_,
			->
		}
		assertEquals("Regular message", previewView.text.toString())
		assertEquals(android.view.View.VISIBLE, dateView.visibility)
	}

	@Test
	fun matrixGroupsAreDistinctAndRecyclingRestoresOtherIcons() {
		val holder = createHolder()
		val icon = holder.itemView.findViewById<ImageView>(R.id.connectorThreadIcon)
		val initials = holder.itemView.findViewById<TextView>(R.id.connectorThreadInitials)
		val group = ConnectorThread(
			ConnectorSources.MATRIX,
			"!room",
			"Room",
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
			isDirect = false,
		)
		for (direct in listOf(false, true, false, null)) {
			holder.bind(GenericConnectorInboxThreadItem(group.copy(isDirect = direct))) { _, _ -> }
			assertEquals("R", initials.text.toString())
			assertEquals(android.view.View.VISIBLE, initials.visibility)
			assertEquals(ConnectorAvatarBadgeHelper.color("Room"), icon.backgroundTintList!!.defaultColor)
			assertNull(icon.drawable)
			val description = if (direct == false) "Matrix group room" else "Matrix source"
			assertEquals(description, icon.contentDescription.toString())
		}
		holder.bind(GenericConnectorInboxThreadItem(group)) { _, _ -> }
		holder.bind(GenericConnectorInboxThreadItem(group.copy(source = ConnectorSources.TELEGRAM))) {
				_,
				_,
			->
		}
		assertEquals(R.drawable.ic_telegram, shadowOf(icon.drawable).createdFromResId)
		assertEquals("Telegram source", icon.contentDescription.toString())
		assertNull(icon.imageTintList)
		assertNull(icon.backgroundTintList)
		assertEquals(android.view.View.GONE, initials.visibility)
		assertEquals("", initials.text.toString())
	}

	@Test
	fun photoPreviewsShowOnlyTelegramCaptionsAndRecyclingUpdatesText() {
		val holder = createHolder()
		val preview = holder.itemView.findViewById<TextView>(R.id.connectorThreadPreview)
		val photo = FakeConnectorInboxThreadItem(
			connectorSource = ConnectorSources.TELEGRAM,
			previewType = ConnectorMessageType.PHOTO,
			previewText = "A caption",
		)
		for (outgoing in listOf(false, true)) {
			fun assertPreview(item: FakeConnectorInboxThreadItem, expected: String) {
				holder.bind(item.copy(isLastMessageOutgoing = outgoing)) { _, _ -> }
				val label = if (outgoing) {
					holder.itemView.context.getString(R.string.connector_thread_preview_outgoing, expected)
				} else {
					expected
				}
				assertEquals(label, preview.text.toString())
			}
			assertPreview(photo, "Photo • A caption")
			assertPreview(photo.copy(previewText = ""), "Photo")
			assertPreview(photo.copy(previewText = "   "), "Photo")
			assertPreview(photo.copy(connectorSource = ConnectorSources.MATRIX), "Photo")
			assertPreview(photo.copy(previewType = ConnectorMessageType.TEXT), "A caption")
			assertPreview(photo, "Photo • A caption")
		}
	}

	@Test
	fun audioPreviewAndRecycledRowsRenderTheirOwnLabels() {
		val holder = createHolder()
		val preview = holder.itemView.findViewById<TextView>(R.id.connectorThreadPreview)
		val audio = ConnectorThread(
			ConnectorSources.MATRIX,
			"!room",
			"Room",
			0,
			"voice.ogg",
			false,
			ConnectorMessageType.FILE,
			latestMediaKind = ConnectorMediaKind.AUDIO,
		)
		fun bind(thread: ConnectorThread) {
			holder.bind(GenericConnectorInboxThreadItem(thread)) { _, _ -> }
		}
		bind(audio)
		assertEquals("Audio", preview.text.toString())
		bind(audio.copy(latestMediaKind = null))
		assertEquals(
			holder.itemView.context.getString(R.string.connector_message_file),
			preview.text.toString(),
		)
		bind(
			audio.copy(
				source = ConnectorSources.TELEGRAM,
				latestMediaKind = null,
				latestMessageText = "hello",
				latestMessageType = ConnectorMessageType.TEXT,
			),
		)
		assertEquals("hello", preview.text.toString())
		bind(audio.copy(isLatestMessageOutgoing = true))
		assertEquals(
			holder.itemView.context.getString(R.string.connector_thread_preview_outgoing, "Audio"),
			preview.text.toString(),
		)
	}

	@Test
	fun videoPreviewKeepsOutgoingPrefixAndRebindsRecycledRows() {
		val holder = createHolder()
		val context = holder.itemView.context
		val preview = holder.itemView.findViewById<TextView>(R.id.connectorThreadPreview)
		val video = FakeConnectorInboxThreadItem(
			connectorSource = ConnectorSources.MATRIX,
			previewType = ConnectorMessageType.FILE,
			previewText = "clip.mp4",
			previewMediaKind = ConnectorMediaKind.VIDEO,
		)
		for (outgoing in listOf(false, true)) {
			fun assertPreview(kind: ConnectorMediaKind?, expected: String) {
				val item = video.copy(previewMediaKind = kind, isLastMessageOutgoing = outgoing)
				holder.bind(item) { _, _ -> }
				val label = if (outgoing) {
					context.getString(R.string.connector_thread_preview_outgoing, expected)
				} else {
					expected
				}
				assertEquals(label, preview.text.toString())
			}
			assertPreview(ConnectorMediaKind.VIDEO, "Video")
			assertPreview(ConnectorMediaKind.AUDIO, "Audio")
			assertPreview(null, "File")
			assertPreview(ConnectorMediaKind.VIDEO, "Video")
		}
	}

	@Test
	fun longPressCopiesRoomIdOfMatrixRowsOnlyAcrossRecycling() {
		val controller = Robolectric.buildActivity(Activity::class.java)
		val activity = controller.get()
		activity.setTheme(R.style.BriarTheme)
		EmojiManager.install(GoogleEmojiProvider())
		controller.setup()
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_thread, null)
		activity.setContentView(view)
		shadowOf(getMainLooper()).idle()
		val holder = ConnectorInboxThreadViewHolder(view)
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		clipboard.setPrimaryClip(ClipData.newPlainText(null, "untouched"))
		var clicks = 0
		fun bind(item: ConnectorInboxThreadItem) = holder.bind(item) { _, _ -> clicks++ }
		fun clip() = clipboard.primaryClip!!.getItemAt(0).text.toString()
		val room = matrixItem(null).copy(connectorThreadId = "!first:example.org")
		val others = listOf(
			room.copy(connectorSource = ConnectorSources.TELEGRAM),
			room.copy(connectorSource = ConnectorSource("messenger", "Messenger")),
		)

		for (other in others) {
			bind(room)
			bind(other)
			assertFalse(view.isLongClickable)
			assertFalse(view.performLongClick())
			assertNull(holder.copyMenu)
		}

		bind(room)
		view.performClick()
		assertEquals(1, clicks)
		assertNull(holder.copyMenu)
		assertTrue(view.performLongClick())
		assertEquals(1, clicks)
		assertEquals("untouched", clip())
		val menu = holder.copyMenu!!.menu
		assertEquals(2, menu.size())
		assertEquals("Copy room ID", menu.getItem(0).title.toString())
		assertTrue(menu.performIdentifierAction(menu.getItem(0).itemId, 0))
		assertEquals("!first:example.org", clip())
		assertEquals("Room ID copied", ShadowToast.getTextOfLatestToast())

		bind(room.copy(connectorThreadId = "!second:example.org"))
		assertTrue(view.performLongClick())
		val second = holder.copyMenu!!.menu
		second.performIdentifierAction(second.getItem(0).itemId, 0)
		assertEquals("!second:example.org", clip())

		val marked = mutableListOf<String>()
		var allowed = true
		fun bindMark(item: ConnectorInboxThreadItem) =
			holder.bind(item, { _, _ -> clicks++ }, { marked.add(it.connectorThreadId) }) { allowed }
		bindMark(room)
		assertTrue(view.performLongClick())
		val unreadMenu = holder.copyMenu!!.menu
		assertEquals("Copy room ID", unreadMenu.getItem(0).title.toString())
		assertEquals("Mark unread", unreadMenu.getItem(2).title.toString())
		assertTrue(unreadMenu.performIdentifierAction(unreadMenu.getItem(2).itemId, 0))
		assertEquals(listOf("!first:example.org"), marked)
		assertEquals(1, clicks)
		allowed = false
		assertTrue(view.performLongClick())
		assertEquals(2, holder.copyMenu!!.menu.size())
		allowed = true
		for (other in others) {
			bindMark(room)
			bindMark(other)
			assertFalse(view.isLongClickable)
			assertFalse(view.performLongClick())
		}

		val readRooms = mutableListOf<String>()
		var unread = true
		fun bindRead() = holder.bind(room, { _, _ -> }, null, { false }, null, { false }, {
			readRooms.add(it.connectorThreadId)
		}) { unread }
		bindRead()
		assertTrue(view.performLongClick())
		val readMenu = holder.copyMenu!!.menu
		assertEquals("Mark read", readMenu.getItem(2).title.toString())
		assertTrue(readMenu.performIdentifierAction(readMenu.getItem(2).itemId, 0))
		assertEquals(listOf("!first:example.org"), readRooms)
		unread = false
		bindRead()
		assertTrue(view.performLongClick())
		assertEquals(2, holder.copyMenu!!.menu.size())
		// A request that fails after this bind restores the action without a rebind.
		unread = true
		assertTrue(view.performLongClick())
		assertEquals(3, holder.copyMenu!!.menu.size())

		val leftRooms = mutableListOf<String>()
		fun bindLeave(item: ConnectorInboxThreadItem) =
			holder.bind(item, { _, _ -> }, null, { false }, null, { false }, null, { false }, {
				leftRooms.add(it.connectorThreadId)
			})
		bindLeave(room)
		assertTrue(view.performLongClick())
		val leaveMenu = holder.copyMenu!!.menu
		assertEquals("Leave room", leaveMenu.getItem(2).title.toString())
		assertTrue(leaveMenu.performIdentifierAction(leaveMenu.getItem(2).itemId, 0))
		assertEquals(listOf("!first:example.org"), leftRooms)
		bindLeave(FakeConnectorInboxThreadItem(ConnectorSources.MATRIX, "!i:e", isInvited = true))
		assertTrue(view.performLongClick())
		assertNull(holder.copyMenu!!.menu.findItem(R.string.connector_leave_room))

		val toggled = mutableListOf<Boolean?>()
		var canMute = true
		fun bindMute(item: ConnectorInboxThreadItem) =
			holder.bind(item, { _, _ -> clicks++ }, null, { false }, { toggled.add(it.isMuted) }) {
				canMute
			}
		bindMute(room.copy(isMuted = null))
		assertTrue(view.performLongClick())
		assertEquals(2, holder.copyMenu!!.menu.size())
		for ((muted, label) in listOf(false to "Mute", true to "Unmute")) {
			bindMute(room.copy(isMuted = muted))
			assertTrue(view.performLongClick())
			val muteMenu = holder.copyMenu!!.menu
			assertEquals(3, muteMenu.size())
			assertEquals(label, muteMenu.getItem(2).title.toString())
			assertTrue(muteMenu.performIdentifierAction(muteMenu.getItem(2).itemId, 0))
		}
		assertEquals(listOf(false, true), toggled)
		canMute = false
		assertTrue(view.performLongClick())
		assertEquals(2, holder.copyMenu!!.menu.size())
		canMute = true
		var dismissed = false
		bindMute(room.copy(isMuted = false))
		assertTrue(view.performLongClick())
		holder.copyMenu!!.setOnDismissListener { dismissed = true }
		bindMute(room.copy(isMuted = true))
		assertTrue(dismissed)

		val invitation = room.copy(isInvited = true, isMuted = true)
		dismissed = false
		assertTrue(view.performLongClick())
		holder.copyMenu!!.setOnDismissListener { dismissed = true }
		fun bindInvitation(item: ConnectorInboxThreadItem) {
			val unexpected: (ConnectorInboxThreadItem) -> Unit = { error("Unexpected action") }
			holder.bind(
				item, { _, _ -> clicks++ }, unexpected, { true }, unexpected, { true },
				unexpected, { true }, unexpected, { true },
			)
		}
		bindInvitation(invitation)
		assertTrue(dismissed)
		assertTrue(view.performLongClick())
		val inviteMenu = holder.copyMenu!!.menu
		assertEquals(1, inviteMenu.size())
		assertTrue(inviteMenu.performIdentifierAction(R.string.matrix_inbox_copy_room_id, 0))
		assertEquals(invitation.connectorThreadId, clip())

		assertTrue(view.performLongClick())
		dismissed = false
		holder.copyMenu!!.setOnDismissListener { dismissed = true }
		bindInvitation(invitation.copy(connectorThreadId = "!other:example.org"))
		assertTrue(dismissed)
		assertTrue(view.performLongClick())
		bind(room.copy(connectorSource = ConnectorSources.TELEGRAM))
		assertFalse(view.isLongClickable)
		assertFalse(view.performLongClick())
	}

	@After
	fun clearDrafts() = ConnectorDraftStore.clearAll()

	@Test
	fun returningToInboxRebindsAddedChangedAndClearedDrafts() {
		val room = matrixItem(null).copy(previewText = "last message")
		val controller = Robolectric.buildActivity(Activity::class.java)
		val activity = controller.get()
		activity.setTheme(R.style.BriarTheme)
		EmojiManager.install(GoogleEmojiProvider())
		controller.setup()
		val list = RecyclerView(activity)
		list.layoutManager = LinearLayoutManager(activity)
		val adapter = InboxThreadAdapter(object : OnInboxThreadClickListener {
			override fun onBriarItemClick(view: android.view.View, item: ContactListItem) = Unit
			override fun onConnectorItemClick(view: android.view.View, item: ConnectorInboxThreadItem) = Unit
		})
		list.adapter = adapter
		activity.setContentView(list)
		adapter.submitList(listOf(room))

		fun returnAndRead(): String {
			controller.windowFocusChanged(false).windowFocusChanged(true)
			shadowOf(getMainLooper()).idle()
			val row = list.findViewHolderForAdapterPosition(0)!!.itemView
			return row.findViewById<TextView>(R.id.connectorThreadPreview).text.toString()
		}

		assertEquals("last message", returnAndRead())
		setDraft("first")
		assertEquals("Draft: first", returnAndRead())
		setDraft(" second\n\n line\u2028end ")
		assertEquals("Draft: second line end", returnAndRead())
		setDraft(" \n\u200B\u00A0")
		assertEquals("last message", returnAndRead())
		setDraft("third")
		assertEquals("Draft: third", returnAndRead())
		ConnectorDraftStore.clearSource(ConnectorSources.MATRIX_ID)
		assertEquals("last message", returnAndRead())
	}

	@Test
	fun draftPreviewIsBoundedAndLimitedToJoinedMatrixRooms() {
		val room = matrixItem(null)
		setDraft("a".repeat(119) + "\uD83D\uDE00tail")
		assertEquals(
			"a".repeat(119) + "\uD83D\uDE00",
			matrixDraftPreview(room),
		)
		ConnectorDraftStore.setDraft(ConnectorSources.TELEGRAM_ID, "123", "synthetic")
		val others = listOf(
			room.copy(isInvited = true),
			room.copy(connectorSource = ConnectorSources.TELEGRAM),
			room.copy(connectorThreadId = "456"),
		)
		val holder = createHolder()
		val preview = holder.itemView.findViewById<TextView>(R.id.connectorThreadPreview)
		for (other in others) {
			assertEquals(null, matrixDraftPreview(other))
			holder.bind(room) { _, _ -> }
			holder.bind(other) { _, _ -> }
			val expected = if (other.isInvited) "Invitation" else "No recent text"
			assertEquals(expected, preview.text.toString())
		}
	}

	@Test
	fun mutedLabelShowsOnlyOnJoinedMatrixRowsWithAccessibleTextAndResetsOnRecycle() {
		val holder = createHolder()
		val badge = holder.itemView.findViewById<TextView>(R.id.connectorThreadBadge)

		holder.bind(matrixItem(null).copy(isMuted = true)) { _, _ -> }
		assertEquals("Matrix · Muted", badge.text.toString())
		assertEquals("Matrix, muted", badge.contentDescription.toString())

		val unmutedRows = listOf(
			matrixItem(null).copy(isMuted = false) to "Matrix",
			matrixItem(null).copy(isMuted = null) to "Matrix",
			matrixItem(null).copy(isInvited = true, isMuted = true) to "Matrix",
			telegramItem(null).copy(isMuted = true) to "Telegram",
			FakeConnectorInboxThreadItem(isMuted = true) to "Messenger",
		)
		for ((item, expectedLabel) in unmutedRows) {
			holder.bind(matrixItem(null).copy(isMuted = true)) { _, _ -> }
			holder.bind(item) { _, _ -> }
			assertEquals(expectedLabel, badge.text.toString())
			assertNull(badge.contentDescription)
		}
	}

	private fun setDraft(draft: String) =
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "123", draft)

	private fun createHolder(): ConnectorInboxThreadViewHolder {
		RuntimeEnvironment.getApplication().setTheme(R.style.BriarTheme)
		EmojiManager.install(GoogleEmojiProvider())
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_thread, null)
		return ConnectorInboxThreadViewHolder(view)
	}

	private fun matrixItem(unreadCount: Int?) = FakeConnectorInboxThreadItem(
		connectorSource = ConnectorSources.MATRIX,
		unreadCount = unreadCount,
	)

	private fun telegramItem(unreadCount: Int?) = FakeConnectorInboxThreadItem(
		connectorSource = ConnectorSources.TELEGRAM,
		unreadCount = unreadCount,
	)

	private fun assertBadgeHidden(holder: ConnectorInboxThreadViewHolder) {
		assertEquals(android.view.View.GONE, holder.unreadBadge.visibility)
		assertEquals("", holder.unreadBadge.text.toString())
		assertNull(holder.unreadBadge.contentDescription)
	}

	private fun assertBadgeVisible(
		holder: ConnectorInboxThreadViewHolder,
		text: String,
		contentDescription: String,
	) {
		assertEquals(android.view.View.VISIBLE, holder.unreadBadge.visibility)
		assertEquals(text, holder.unreadBadge.text.toString())
		assertEquals(contentDescription, holder.unreadBadge.contentDescription.toString())
	}
}
