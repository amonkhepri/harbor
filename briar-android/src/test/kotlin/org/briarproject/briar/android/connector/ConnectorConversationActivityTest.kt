package org.briarproject.briar.android.connector

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.appcompat.app.ActionBar
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorConversationActivityTest {

	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
	}

	@Test
	fun topicSubtitleNormalizesWhitespaceAndRemovesControls() {
		assertEquals(
			"Room purpose here",
			ConnectorConversationActivity.topicSubtitle(
				"  Room\n\tpurpose\u00a0here \r\n",
			),
		)
		assertEquals("Room", ConnectorConversationActivity.topicSubtitle("\u0000Ro\u0007om\u202e"))
		for (topic in listOf(null, "", " \n\t", "\u0000\u200b")) {
			assertNull(ConnectorConversationActivity.topicSubtitle(topic))
		}
	}

	@Test
	fun topicSubtitleTruncatesWithoutSplittingEmoji() {
		assertEquals(
			"😀".repeat(119) + "…",
			ConnectorConversationActivity.topicSubtitle("😀".repeat(121)),
		)
		assertEquals("a".repeat(120), ConnectorConversationActivity.topicSubtitle("a".repeat(120)))
	}

	@Test
	fun topicSubtitleTracksRoomChangesAndClearsMissingTopics() {
		val bar = mock(ActionBar::class.java)
		for (topic in listOf("First room", "Second\nroom", null, "")) {
			ConnectorConversationActivity.bindTopic(bar, topic)
		}
		val ordered = inOrder(bar)
		ordered.verify(bar).setSubtitle("First room")
		ordered.verify(bar).setSubtitle("Second room")
		ordered.verify(bar, org.mockito.Mockito.times(2)).setSubtitle(null as CharSequence?)
	}

	@Test
	fun copyMessagePlacesExactPlainBodyOnClipboardWithoutLogging() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		ShadowLog.clear()
		val secretBody = "Exact plain message body for privacy test\nwith multiline content"
		val item = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$1",
			dateMillis = 1000L,
			isOutgoing = false,
			text = secretBody,
			type = ConnectorMessageType.TEXT,
		)
		activity.onCopyMessageClicked(item)

		val clip = clipboard.primaryClip
		assertNotNull(clip)
		assertEquals(1, clip!!.itemCount)
		assertEquals(secretBody, clip.getItemAt(0).text.toString())

		val loggedSecret = ShadowLog.getLogs().any {
			it.msg.contains(secretBody) || it.tag.contains(secretBody)
		}
		assertFalse("Message body must not be logged", loggedSecret)
	}

	@Test
	fun copyMessageShowsConfirmationOnlyWhereOsDoesNot() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val item = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$1",
			dateMillis = 1000L,
			isOutgoing = false,
			text = "confirmation test",
			type = ConnectorMessageType.TEXT,
		)
		ShadowToast.reset()
		activity.onCopyMessageClicked(item, sdkInt = 32)
		assertEquals(
			activity.getString(R.string.connector_conversation_text_copied_toast),
			ShadowToast.getTextOfLatestToast(),
		)

		ShadowToast.reset()
		activity.onCopyMessageClicked(item, sdkInt = 33)
		assertNull(ShadowToast.getLatestToast())
	}

	@Test
	fun copyMessageOmitsNonTextTypes() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		clipboard.setPrimaryClip(ClipData.newPlainText(null, "sentinel"))
		val base = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$1",
			dateMillis = 1000L,
			isOutgoing = false,
			text = "non-text text",
			type = ConnectorMessageType.TEXT,
		)

		for (nonText in listOf(
			base.copy(type = ConnectorMessageType.DELETED),
			base.copy(type = ConnectorMessageType.PHOTO),
			base.copy(type = ConnectorMessageType.FILE),
		)) {
			ShadowToast.reset()
			activity.onCopyMessageClicked(nonText)
			assertEquals("sentinel", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
			assertNull(ShadowToast.getLatestToast())
		}
	}
}
