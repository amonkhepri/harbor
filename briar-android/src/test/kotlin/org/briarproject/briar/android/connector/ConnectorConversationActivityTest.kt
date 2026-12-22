package org.briarproject.briar.android.connector

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.ActionBar
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentController
import androidx.savedstate.SavedStateRegistryController
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessageEditor
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership.JOINED
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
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
import org.mockito.Mockito.`when`
import org.mockito.Mockito.withSettings
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField
import java.util.Calendar
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorConversationActivityTest {

	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
	}

	private fun attachActivityForDialogs(): ConnectorConversationActivity {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		getField<SavedStateRegistryController>(activity, "mSavedStateRegistryController")
			.performRestore(null)
		val fragments = getField<FragmentController>(activity, "mFragments")
		fragments.attachHost(null)
		fragments.dispatchCreate()
		fragments.dispatchActivityCreated()
		fragments.dispatchStart()
		fragments.dispatchResume()
		return activity
	}

	@Test
	fun editDialogShowsOriginalAndBlocksSubmissionUntilTextDiffers() {
		val activity = attachActivityForDialogs()
		val edits = mutableListOf<Triple<String, String, String>>()
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorMessageEditor::class.java),
		)
		val editor = connector as ConnectorMessageEditor
		`when`(
			editor.editTextMessage(
				org.mockito.ArgumentMatchers.anyString(),
				org.mockito.ArgumentMatchers.anyString(),
				org.mockito.ArgumentMatchers.anyString(),
			),
		).thenAnswer { invocation ->
			edits.add(
				Triple(
					invocation.getArgument(0),
					invocation.getArgument(1),
					invocation.getArgument(2),
				),
			)
			true
		}
		setField(activity, "connector", connector)
		val original = "Original Matrix message"
		val message = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$edit1",
			1000L,
			true,
			original,
			ConnectorMessageType.TEXT,
		)
		setField(
			activity,
			"messageState",
			ConnectorConversationMessageListState(messages = listOf(message)),
		)
		val pending = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { pending.add(it) }

		val fragment = ConnectorEditMessageDialogFragment.newInstance(
			message.connectorThreadId,
			message.connectorMessageId,
			message.text,
		)
		fragment.showNow(activity.supportFragmentManager, ConnectorEditMessageDialogFragment.TAG)
		ShadowLooper.idleMainLooper()

		val dialog = fragment.requireDialog() as AlertDialog
		val originalView = dialog.findViewById<TextView>(android.R.id.text1)!!
		val input = dialog.findViewById<EditText>(android.R.id.edit)!!
		val save = dialog.getButton(DialogInterface.BUTTON_POSITIVE)

		assertEquals(original, originalView.text.toString())
		assertEquals(original, input.text.toString())
		assertFalse(save.isEnabled)
		save.performClick()
		ShadowLooper.idleMainLooper()
		assertTrue(dialog.isShowing)
		assertTrue(pending.isEmpty())

		input.setText("Proposed Matrix edit")
		assertEquals(original, originalView.text.toString())
		assertTrue(save.isEnabled)

		input.setText("   ")
		assertFalse(save.isEnabled)
		save.performClick()
		assertTrue(dialog.isShowing)
		assertTrue(pending.isEmpty())

		input.setText(original)
		assertFalse(save.isEnabled)
		save.performClick()
		ShadowLooper.idleMainLooper()
		assertTrue(dialog.isShowing)
		assertTrue(pending.isEmpty())

		// Direct confirmation also rejects unchanged text.
		activity.confirmEditMessage(message.connectorThreadId, message.connectorMessageId, original)
		activity.confirmEditMessage(
			message.connectorThreadId,
			message.connectorMessageId,
			original,
			original,
		)
		assertTrue(pending.isEmpty())

		input.setText("Updated Matrix message")
		assertTrue(save.isEnabled)
		save.performClick()
		save.performClick()
		ShadowLooper.idleMainLooper()
		assertFalse(dialog.isShowing)
		assertEquals(1, pending.size)

		activity.finish()
		pending.single().run()
		assertEquals(
			listOf(Triple("!room:example.org", "\$edit1", "Updated Matrix message")),
			edits,
		)
	}

	@Test
	fun editDialogRestoresModifiedDraftAndReEnablesSave() {
		val first = attachActivityForDialogs()
		val original = "Original Matrix text"
		val initial = ConnectorEditMessageDialogFragment.newInstance(
			"!room:example.org",
			"\$edit2",
			original,
		)
		initial.showNow(first.supportFragmentManager, ConnectorEditMessageDialogFragment.TAG)
		ShadowLooper.idleMainLooper()
		val firstDialog = initial.requireDialog() as AlertDialog
		firstDialog.findViewById<EditText>(android.R.id.edit)!!.setText("Restored draft")
		val savedDialogState = firstDialog.onSaveInstanceState()

		val recreated = attachActivityForDialogs()
		val restored = ConnectorEditMessageDialogFragment.newInstance(
			"!room:example.org",
			"\$edit2",
			original,
		)
		restored.showNow(recreated.supportFragmentManager, ConnectorEditMessageDialogFragment.TAG)
		val restoredDialog = restored.requireDialog() as AlertDialog
		restoredDialog.onRestoreInstanceState(savedDialogState)
		restored.onStart()
		ShadowLooper.idleMainLooper()

		assertEquals(
			original,
			restoredDialog.findViewById<TextView>(android.R.id.text1)!!.text.toString(),
		)
		assertEquals(
			"Restored draft",
			restoredDialog.findViewById<EditText>(android.R.id.edit)!!.text.toString(),
		)
		assertTrue(restoredDialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled)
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
		val wholeWord = CheckBox(context)
		var searches = 0
		ConnectorConversationActivity.bindFindInputs(bar, query, sender, wholeWord) { searches++ }
		query.setText("hello")
		sender.setText("Alice")
		wholeWord.isChecked = true
		assertEquals(3, searches)

		bar.visibility = View.GONE
		query.setText("")
		sender.setText("")
		wholeWord.isChecked = false
		assertEquals(3, searches)

		bar.visibility = View.VISIBLE
		sender.setText("Bob")
		wholeWord.isChecked = true
		assertEquals(5, searches)
	}

	@Test
	fun roomHeaderShowsFullPlainTopicAndClearsDetailsBetweenRooms() {
		val activity = attachActivityForDialogs()
		activity.supportActionBar
		val header = activity.findViewById<View>(androidx.appcompat.R.id.action_bar)
		val topic = "Room guidelines\n".repeat(40) + "<b>Final line</b>"
		val alias = "#first:example.org"
		activity.bindRoomDetails(topic, alias)
		assertTrue(header.performClick())
		val dialog = getField<AlertDialog>(activity, "roomDetailsDialog")
		val text = dialog.findViewById<TextView>(android.R.id.message)!!
		assertEquals("Canonical alias: $alias\n\n$topic", text.text.toString())
		assertTrue(text.maxLines == -1 || text.maxLines == Int.MAX_VALUE)

		activity.bindRoomDetails(null, null)
		assertFalse(dialog.isShowing)
		assertFalse(header.performClick())
		activity.bindRoomDetails("Second room", null)
		assertTrue(header.performClick())
		val second = getField<AlertDialog>(activity, "roomDetailsDialog")
		assertEquals("Second room", second.findViewById<TextView>(android.R.id.message)!!.text)
		activity.bindRoomDetails(null, "#second:example.org")
		assertEquals(
			"Canonical alias: #second:example.org",
			second.findViewById<TextView>(android.R.id.message)!!.text,
		)
		second.dismiss()
	}

	@Test
	fun roomDetailsNormalizeAliasWithoutTruncatingIt() {
		val activity = attachActivityForDialogs()
		activity.supportActionBar
		val header = activity.findViewById<View>(androidx.appcompat.R.id.action_bar)
		activity.bindRoomDetails(null, "\u200b\u0000\ud800\n")
		assertFalse(header.isClickable)

		val name = "a".repeat(130)
		activity.bindRoomDetails(null, "#$name\u202e\u0000\ud800\n\t room:example.org")
		assertTrue(header.performClick())
		val dialog = getField<AlertDialog>(activity, "roomDetailsDialog")
		assertEquals(
			"Canonical alias: #$name room:example.org",
			dialog.findViewById<TextView>(android.R.id.message)!!.text,
		)
		dialog.dismiss()
	}

	@Test
	fun finishingActivityIgnoresRoomHeaderClick() {
		val activity = attachActivityForDialogs()
		activity.supportActionBar
		val header = activity.findViewById<View>(androidx.appcompat.R.id.action_bar)
		activity.bindRoomDetails("Room topic", null)
		activity.finish()
		assertTrue(header.performClick())
		assertNull(getField<AlertDialog?>(activity, "roomDetailsDialog"))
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
