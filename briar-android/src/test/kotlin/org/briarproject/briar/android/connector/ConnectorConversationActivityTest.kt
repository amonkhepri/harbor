package org.briarproject.briar.android.connector

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.ActionBar
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership.JOINED
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ConnectorThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import java.util.Calendar
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorConversationActivityTest {

	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
	}

	@Test
	fun loadedDayPickerUsesLocalMidnightAndCurrentMessagePositions() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		fun midnight(day: Int) = Calendar.getInstance().apply {
			clear()
			set(2025, Calendar.MARCH, day)
		}.timeInMillis
		fun message(id: String, time: Long) = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			id,
			time,
			false,
			"text",
			ConnectorMessageType.TEXT,
		)
		val first = message("first", midnight(10))
		val messages = listOf(
			message("before", midnight(10) - 1),
			first,
			message("second", midnight(10) + 1),
			message("last", midnight(12)),
		)
		var rows = listOf(message("unknown", 0)).toTimelineRows()
		val jumps = mutableListOf<Int>()
		fun picker() = loadedDayPicker(activity, { rows }) { jumps.add(it) }
		assertNull(picker())
		rows = messages.toTimelineRows()
		val dialog = picker()!!
		assertEquals(midnight(9), dialog.datePicker.minDate)
		assertEquals(midnight(12), dialog.datePicker.maxDate)
		rows = (listOf(message("older", midnight(8))) + messages)
			.toTimelineRows(unreadAnchorId = first.stableId)
		dialog.show()
		dialog.updateDate(2025, Calendar.MARCH, 10)
		dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		ShadowLooper.idleMainLooper()
		assertEquals(ConnectorConversationRow.Message(first), rows[jumps.single()])

		val gap = picker()!!
		gap.show()
		gap.updateDate(2025, Calendar.MARCH, 11)
		gap.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		ShadowLooper.idleMainLooper()
		assertEquals(1, jumps.size)
		assertEquals(
			activity.getString(R.string.connector_no_loaded_messages_on_day),
			ShadowToast.getTextOfLatestToast(),
		)
	}

	@Test
	fun forwardPreviewCanBeCancelledAndRepeatedConfirmationSendsOriginalOnce() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		activity.ioExecutor = Executor { it.run() }
		val sent = mutableListOf<Pair<String, String>>()
		val sender = object : ConnectorTextSender {
			override fun sendText(threadId: String, text: String): Boolean {
				sent.add(threadId to text)
				return true
			}
		}
		val target = ConnectorThread(
			ConnectorSources.MATRIX,
			"!selected:example.org",
			"Team",
			1000,
			"latest",
			false,
			ConnectorMessageType.TEXT,
		)
		val prefix = "<b>" + "x".repeat(156) + "🌊"
		val item = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!source:example.org",
			"$1",
			1000L,
			false,
			prefix + "hidden tail",
			ConnectorMessageType.TEXT,
		)

		activity.showForwardConfirm(item, sender, target)
		val dialog = activity.getActiveForwardDialog()!!
		val message = dialog.findViewById<TextView>(android.R.id.message)!!.text.toString()
		assertTrue(message.contains(target.threadId))
		assertTrue(message.endsWith("$prefix…"))
		assertTrue(sent.isEmpty())
		dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		ShadowLooper.idleMainLooper()
		assertTrue(sent.isEmpty())

		activity.showForwardConfirm(item, sender, target)
		val confirm = activity.getActiveForwardDialog()!!.getButton(DialogInterface.BUTTON_POSITIVE)
		confirm.performClick()
		confirm.performClick()
		ShadowLooper.idleMainLooper()
		assertEquals(listOf(target.threadId to item.text), sent)
	}

	@Test
	fun fullRosterScrollsBelowFilterWhenHeightIsLimited() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val content = ConnectorConversationActivity.MemberListView(RuntimeEnvironment.getApplication())
		val page = MemberPage(
			List(50) { Member("@member$it:example.org", null, JOINED) },
			hasMore = true,
		)
		activity.bindMemberFilter(content.filter, page) { content.results.text = it }
		val density = content.resources.displayMetrics.density
		content.measure(
			View.MeasureSpec.makeMeasureSpec((320 * density).toInt(), View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec((160 * density).toInt(), View.MeasureSpec.AT_MOST),
		)
		content.layout(0, 0, content.measuredWidth, content.measuredHeight)
		assertTrue(content.filter.height > 0)
		assertTrue(content.filter.bottom <= content.scroll.top)
		assertTrue(content.scroll.height > 0)
		assertTrue(content.scroll.bottom <= content.height)
		assertTrue(content.scroll.canScrollVertically(1))
	}

	@Test
	fun filtersLoadedMembersByNameAndFullIdAndClearsEmptyResult() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val input = EditText(RuntimeEnvironment.getApplication())
		val page = MemberPage(
			listOf(
				Member("@a:one.example", "Alex", JOINED),
				Member("@b:two.example", "Alex", JOINED),
				Member("@bob:one.example", null, JOINED),
			),
			hasMore = true,
		)
		var result = ""
		activity.bindMemberFilter(input, page) { result = it }
		val original = result
		assertTrue(original.contains("Alex (@a:one.example)"))
		assertTrue(original.contains("Alex (@b:two.example)"))

		input.setText(" aLeX ")
		assertEquals(
			"Loaded members only\nAlex (@a:one.example)\nAlex (@b:two.example)",
			result,
		)
		input.setText("@b:two.example")
		assertEquals("Loaded members only\nAlex (@b:two.example)", result)
		input.setText("nobody")
		assertEquals("No matching loaded members.", result)
		input.text.clear()
		assertEquals(original, result)
	}

	@Test
	fun clearingHiddenFindInputsDoesNotTriggerIntermediateSearch() {
		val context = RuntimeEnvironment.getApplication()
		val bar = View(context)
		val query = EditText(context)
		val sender = EditText(context)
		var searches = 0
		ConnectorConversationActivity.bindFindInputs(bar, query, sender) { searches++ }
		query.setText("hello")
		sender.setText("Alice")
		assertEquals(2, searches)

		bar.visibility = View.GONE
		query.setText("")
		sender.setText("")
		assertEquals(2, searches)

		bar.visibility = View.VISIBLE
		sender.setText("Bob")
		assertEquals(3, searches)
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

	private fun zipFile(name: String, vararg entries: String): java.io.File {
		val f = java.io.File.createTempFile("test", name)
		f.deleteOnExit()
		java.util.zip.ZipOutputStream(f.outputStream()).use { z ->
			for (e in entries) {
				z.putNextEntry(java.util.zip.ZipEntry(e))
				z.write(1)
				z.closeEntry()
			}
		}
		return f
	}

	@Test
	fun corruptZipIsTreatedAsExecutable() {
		val f = java.io.File.createTempFile("test", ".zip")
		f.deleteOnExit()
		f.writeBytes(byteArrayOf(0x50, 0x4b, 0x03, 0x04, 1, 2, 3, 4, 5, 6))
		assertTrue(ConnectorConversationActivity.isExecutable(f, "application/zip", "zip"))
	}

	@Test
	fun validPlainZipIsNotExecutableButApkLikeZipIs() {
		assertFalse(
			ConnectorConversationActivity.isExecutable(
				zipFile(".zip", "a.txt"),
				"application/zip",
				"zip",
			),
		)
		assertTrue(
			ConnectorConversationActivity.isExecutable(
				zipFile(".zip", "classes.dex"),
				"application/zip",
				"zip",
			),
		)
	}
}
