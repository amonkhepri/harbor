package org.briarproject.briar.android.contact

import android.app.Application
import android.view.LayoutInflater
import android.widget.TextView
import android.widget.ImageView
import org.robolectric.Shadows.shadowOf
import org.briarproject.briar.api.connector.ConnectorMediaKind
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ConnectorMessageType
import com.vanniktech.emoji.EmojiManager
import com.vanniktech.emoji.google.GoogleEmojiProvider
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
