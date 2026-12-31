package org.briarproject.briar.android.connector

import android.app.Application
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSource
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
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorForwardTargetPickerTest {

	private val sourceRoomId = "!source:example.org"
	private val targetRoomId = "!target:example.org"

	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
	}

	@Test
	fun testFilterTargetsExcludesSourceRoom() {
		val source = createThread(sourceRoomId, "Source Room")
		val t1 = createThread("!room1:example.org", "Target 1")
		val t2 = createThread("!room2:example.org", "Target 2")
		val result = ConnectorForwardTargetPicker.filterTargets(listOf(source, t1, t2), sourceRoomId)
		assertEquals(listOf(t1, t2), result)
		assertFalse(result.any { it.threadId == sourceRoomId })
	}

	@Test
	fun testFilterTargetsExcludesInvitationsAndNonMatrixRooms() {
		val valid = createThread(targetRoomId, "Target")
		val invited = createThread("!invited:example.org", "Invited", isInvited = true)
		val telegram = createThread("123", "TG", source = ConnectorSources.TELEGRAM)
		val result = ConnectorForwardTargetPicker.filterTargets(
			listOf(valid, invited, telegram),
			sourceRoomId,
		)
		assertEquals(listOf(valid), result)
	}

	@Test
	fun testTargetPickerDialogSelectionAndConfirm() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val targets = listOf(createThread("!r1:example.org", "R1"), createThread(targetRoomId, "R2"))
		var selected: ConnectorThread? = null
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			targets,
			{ selected = it },
		)
		assertNotNull(picker)
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		list.performItemClick(list.adapter.getView(1, null, null), 1, 1L)
		assertEquals(targets[1], selected)

		var confirmed = false
		val confirm = ConnectorForwardTargetPicker.showConfirmDialog(
			activity,
			targets[1],
			{ confirmed = true },
		)
		assertNotNull(confirm)
		confirm.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		ShadowLooper.idleMainLooper()
		assertTrue(confirmed)
	}

	@Test
	fun testFilterUsesSnapshotAndSelectsRoomId() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val targets = mutableListOf(
			createThread("!first:example.org", "General"),
			createThread(targetRoomId, "Café 東京"),
		)
		var selected: ConnectorThread? = null
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			targets,
			{ selected = it },
		)
		val search = picker.findViewById<EditText>(android.R.id.input)!!
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		search.setText("東京")
		assertEquals(1, list.adapter.count)
		assertEquals("Café 東京", list.adapter.getItem(0))
		search.setText("missing")
		assertFalse(list.adapter.isEnabled(0))
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		assertNull(selected)
		assertTrue(picker.isShowing)
		search.setText("")
		assertEquals(2, list.adapter.count)
		targets.clear()
		search.setText("!TARGET:example.org")
		assertEquals(1, list.adapter.count)
		assertEquals("Café 東京", list.adapter.getItem(0))
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		assertEquals(targetRoomId, selected?.threadId)
	}

	@Test
	fun testFilterFindsUntitledRoomByDisplayedId() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val untitled = createThread("!Untitled:example.org", "")
		val targets = listOf(untitled, createThread("!other:example.org", "General"))
		var selected: ConnectorThread? = null
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			targets,
			{ selected = it },
		)
		val search = picker.findViewById<EditText>(android.R.id.input)!!
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		search.setText("!untitled:EXAMPLE")
		assertEquals(1, list.adapter.count)
		assertEquals("!Untitled:example.org", list.adapter.getItem(0))
		search.setText("general")
		assertEquals(1, list.adapter.count)
		assertEquals("General", list.adapter.getItem(0))
		search.setText("nomatch")
		assertFalse(list.adapter.isEnabled(0))
		search.setText("untitled")
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		assertEquals(untitled, selected)
	}

	@Test
	fun testDuplicateTitlesAreDisambiguatedByRoomId() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val a = createThread("!a:example.org", "Team")
		val b = createThread("!b:example.org", "Team")
		val untitled = createThread("!u:example.org", "")
		val other = createThread("!o:example.org", "Solo")
		var selected: ConnectorThread? = null
		var cancelled = false
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			listOf(a, b, untitled, other),
			{ selected = it },
			{ cancelled = true },
		)
		val search = picker.findViewById<EditText>(android.R.id.input)!!
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		assertEquals("Team (!a:example.org)", list.adapter.getItem(0))
		assertEquals("Team (!b:example.org)", list.adapter.getItem(1))
		assertEquals("!u:example.org", list.adapter.getItem(2))
		assertEquals("Solo", list.adapter.getItem(3))
		search.setText("!b:")
		assertEquals(1, list.adapter.count)
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		assertEquals(b, selected)
		assertFalse(cancelled)
		val confirm = ConnectorForwardTargetPicker.showConfirmDialog(activity, b, {})
		val message = confirm.findViewById<android.widget.TextView>(android.R.id.message)!!
		assertTrue(message.text.contains("Team (!b:example.org)"))
		confirm.dismiss()
		val untitledConfirm = ConnectorForwardTargetPicker.showConfirmDialog(activity, untitled, {})
		val untitledMessage =
			untitledConfirm.findViewById<android.widget.TextView>(android.R.id.message)!!
		assertTrue(untitledMessage.text.contains("!u:example.org"))
		assertFalse(untitledMessage.text.contains("(!u:example.org)"))
	}

	@Test
	fun rowsMarkKnownRoomKindsWithoutChangingFilteringOrSelection() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val targets = listOf(
			createThread("!a:example.org", "General", isDirect = true),
			createThread("!b:example.org", "General", isDirect = false),
			createThread("!c:example.org", "Unsorted"),
		)
		var selected: ConnectorThread? = null
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(activity, targets, {
			selected =
				it
		})
		val search = picker.findViewById<EditText>(android.R.id.input)!!
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		fun shown() = (0 until list.adapter.count).map { list.adapter.getItem(it) }
		val direct = "General (!a:example.org) · Direct"
		val group = "General (!b:example.org) · Group"
		assertEquals(listOf(direct, group, "Unsorted"), shown())

		for (suffix in listOf("Direct", "Group", "·")) {
			search.setText(suffix)
			assertFalse(suffix, list.adapter.isEnabled(0))
		}
		search.setText("general (!a:example.org)")
		assertEquals(listOf(direct), shown())
		search.setText("!b:")
		assertEquals(listOf(group), shown())
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		assertEquals("!b:example.org", selected?.threadId)
	}

	@Test
	fun testServerFilterNarrowsDuplicateTitlesAndCombinesWithText() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val alpha = createThread("!a:Alpha.example", "Team")
		val beta = createThread("!b:beta.example:8448", "Team")
		val other = createThread("!c:alpha.example", "Other")
		val malformed = createThread("!broken", "Team")
		var selected: ConnectorThread? = null
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			listOf(beta, alpha, other, malformed),
			{ selected = it },
		)
		val server = picker.findViewById<Spinner>(R.id.connectorForwardServerFilter)!!
		val search = picker.findViewById<EditText>(android.R.id.input)!!
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		assertEquals(
			listOf(
				activity.getString(R.string.matrix_share_all_servers),
				"alpha.example",
				"beta.example:8448",
			),
			(0 until server.adapter.count).map { server.adapter.getItem(it) },
		)
		fun choose(position: Int) {
			server.setSelection(position)
			ShadowLooper.idleMainLooper()
		}

		fun shown() = (0 until list.adapter.count).map { list.adapter.getItem(it) }

		choose(1)
		assertEquals(listOf("Team (!a:Alpha.example)", "Other"), shown())
		search.setText("team")
		assertEquals(listOf("Team (!a:Alpha.example)"), shown())
		choose(2)
		assertEquals(listOf("Team (!b:beta.example:8448)"), shown())
		search.setText("other")
		assertFalse(list.adapter.isEnabled(0))
		search.setText("")
		choose(0)
		assertEquals(4, list.adapter.count)
		choose(2)
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		assertEquals(beta, selected)
	}

	@Test
	fun testSingleServerPickerHasNoServerFilter() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			listOf(
				createThread("!a:example.org", "Team"),
				createThread("!b:EXAMPLE.org", "Team"),
				createThread("!broken", "Broken"),
			),
			{},
		)
		assertNull(picker.findViewById<Spinner>(R.id.connectorForwardServerFilter))
		assertEquals(3, picker.findViewById<ListView>(android.R.id.list)!!.adapter.count)
	}

	@Test
	fun kindFilterCombinesWithServerAndTextFilters() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		var selected: ConnectorThread? = null
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			listOf(
				createThread("!a:alpha.example", "Team", isDirect = true),
				createThread("!b:alpha.example", "Club", isDirect = false),
				createThread("!c:beta.example", "Team", isDirect = false),
				createThread("!d:alpha.example", "Unsorted"),
			),
			{ selected = it },
		)
		val kind = picker.findViewById<Spinner>(R.id.connectorForwardKindFilter)!!
		val server = picker.findViewById<Spinner>(R.id.connectorForwardServerFilter)!!
		val search = picker.findViewById<EditText>(android.R.id.input)!!
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		assertEquals(
			listOf("All rooms", "Direct chats", "Group rooms"),
			(0 until kind.adapter.count).map { kind.adapter.getItem(it) },
		)
		fun choose(spinner: Spinner, position: Int) {
			spinner.setSelection(position)
			ShadowLooper.idleMainLooper()
		}

		fun shown() = (0 until list.adapter.count).map { list.adapter.getItem(it) }
		val direct = "Team (!a:alpha.example) · Direct"
		val alphaGroup = "Club · Group"
		val betaGroup = "Team (!c:beta.example) · Group"

		assertEquals(listOf(direct, alphaGroup, betaGroup, "Unsorted"), shown())
		choose(kind, 1)
		assertEquals(listOf(direct), shown())
		choose(kind, 2)
		assertEquals(listOf(alphaGroup, betaGroup), shown())
		search.setText("team")
		assertEquals(listOf(betaGroup), shown())
		choose(server, 1)
		assertFalse(list.adapter.isEnabled(0))
		choose(kind, 1)
		assertEquals(listOf(direct), shown())
		search.setText("")
		choose(kind, 0)
		assertEquals(listOf(direct, alphaGroup, "Unsorted"), shown())
		choose(kind, 2)
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		assertEquals("!b:alpha.example", selected?.threadId)
	}

	@Test
	fun singleKnownKindHasNoKindFilter() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		for (isDirect in listOf(true, false, null)) {
			val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
				activity,
				listOf(
					createThread("!a:example.org", "Known", isDirect = isDirect),
					createThread("!b:example.org", "Unknown"),
				),
				{},
			)
			assertNull(picker.findViewById<Spinner>(R.id.connectorForwardKindFilter))
			assertEquals(2, picker.findViewById<ListView>(android.R.id.list)!!.adapter.count)
			picker.dismiss()
		}
	}

	@Test
	fun testBlankAndInvisibleTitlesFallBackToRoomId() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val spacesA = createThread("!spaces1:example.org", "   ")
		val spacesB = createThread("!spaces2:example.org", "   ")
		val nbsp = createThread("!nbsp:example.org", "\u00A0")
		val formatOnly = createThread("!zw:example.org", "\u200B\uFEFF")
		val controlAndSurrogate = createThread("!ctrl:example.org", "\u0007\uD83D")
		val blankTargets = listOf(spacesA, spacesB, nbsp, formatOnly, controlAndSurrogate)
		var selected: ConnectorThread? = null
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			blankTargets,
			{ selected = it },
		)
		val search = picker.findViewById<EditText>(android.R.id.input)!!
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		blankTargets.forEachIndexed { index, target ->
			assertEquals(target.threadId, list.adapter.getItem(index))
		}
		search.setText("!zw:")
		assertEquals(1, list.adapter.count)
		assertEquals("!zw:example.org", list.adapter.getItem(0))
		search.setText("!spaces2")
		assertEquals(1, list.adapter.count)
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		assertEquals(spacesB, selected)
		for (target in listOf(spacesA, nbsp, formatOnly, controlAndSurrogate)) {
			val confirm = ConnectorForwardTargetPicker.showConfirmDialog(
				activity,
				target.copy(
					isEncrypted = true,
				),
				{
				},
			)
			val message = confirm.findViewById<android.widget.TextView>(android.R.id.message)!!
			assertEquals(
				activity.getString(R.string.connector_forward_confirm_message, target.threadId),
				message.text.toString(),
			)
			confirm.dismiss()
		}
	}

	@Test
	fun testVisibleAndEmojiTitlesRemainUnchanged() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val emoji = createThread("!emoji:example.org", "\uD83D\uDE00")
		val prefixed = createThread("!cafe:example.org", "\u200BCafé 東京")
		val dupA = createThread("!fire1:example.org", "\uD83D\uDD25")
		val dupB = createThread("!fire2:example.org", "\uD83D\uDD25")
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			listOf(emoji, prefixed, dupA, dupB),
			{},
		)
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		assertEquals("\uD83D\uDE00", list.adapter.getItem(0))
		assertEquals("\u200BCafé 東京", list.adapter.getItem(1))
		assertEquals("\uD83D\uDD25 (!fire1:example.org)", list.adapter.getItem(2))
		assertEquals("\uD83D\uDD25 (!fire2:example.org)", list.adapter.getItem(3))
		val confirm = ConnectorForwardTargetPicker.showConfirmDialog(
			activity,
			emoji.copy(
				isEncrypted = true,
			),
			{
			},
		)
		val message = confirm.findViewById<android.widget.TextView>(android.R.id.message)!!
		assertEquals(
			activity.getString(
				R.string.connector_forward_confirm_message,
				"\uD83D\uDE00 (!emoji:example.org)",
			),
			message.text.toString(),
		)
	}

	@Test
	fun testDuplicatePickerCancelSendsNothing() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		var selected: ConnectorThread? = null
		var cancelled = false
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			listOf(createThread("!a:example.org", "Team"), createThread("!b:example.org", "Team")),
			{ selected = it },
			{ cancelled = true },
		)
		picker.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		ShadowLooper.idleMainLooper()
		assertTrue(cancelled)
		assertNull(selected)
	}

	@Test
	fun testTargetPickerDialogCancelSendsNothing() {
		val (activity, sender) = buildActivity()
		val target = createThread(targetRoomId, "Target")
		var cancelled = false
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			listOf(target),
			{ activity.showForwardConfirm(createMessageItem("body"), sender, it) },
			{ cancelled = true },
		)
		picker.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		ShadowLooper.idleMainLooper()
		assertTrue(cancelled)
		assertEquals(0, sender.sentMessages.size)
	}

	@Test
	fun testConfirmDialogCancelSendsNothing() {
		val (activity, sender) = buildActivity()
		val target = createThread(targetRoomId, "Target")
		var cancelled = false
		val confirm = ConnectorForwardTargetPicker.showConfirmDialog(
			activity,
			target,
			{ activity.sendForwardedMessage("body", sender, target.threadId) },
			{ cancelled = true },
		)
		confirm.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		ShadowLooper.idleMainLooper()
		assertTrue(cancelled)
		assertEquals(0, sender.sentMessages.size)
	}

	@Test
	fun testActionOnlyForText() {
		val (activity, sender) = buildActivity()
		val base = createMessageItem("Sample")
		for (nonText in listOf(
			base.copy(type = ConnectorMessageType.DELETED),
			base.copy(type = ConnectorMessageType.PHOTO),
			base.copy(type = ConnectorMessageType.FILE),
		)) {
			activity.onForwardMessageClicked(nonText)
			ShadowLooper.idleMainLooper()
			assertNull(activity.getActiveForwardDialog())
			assertEquals(0, sender.sentMessages.size)
		}
	}

	@Test
	fun testSendFailureSurfacesExistingFailedState() {
		val (activity, sender) = buildActivity(sendSuccess = false)
		assertNull(activity.getForwardFailedSnackbar())
		activity.sendForwardedMessage("Sample message", sender, targetRoomId)
		ShadowLooper.idleMainLooper()
		assertNotNull("Failure must surface snackbar", activity.getForwardFailedSnackbar())
		assertEquals(1, sender.sendAttempts)
	}

	@Test
	fun testSendExceptionSurfacesExistingFailedState() {
		val (activity, sender) = buildActivity(throwOnSend = true)
		assertNull(activity.getForwardFailedSnackbar())
		activity.sendForwardedMessage("Sample message", sender, targetRoomId)
		ShadowLooper.idleMainLooper()
		assertNotNull("Exception must surface snackbar", activity.getForwardFailedSnackbar())
		assertEquals(1, sender.sendAttempts)
	}

	@Test
	fun testSuccessfulForwardSendsPlainBodyWithoutRelation() {
		val (activity, sender) = buildActivity(sendSuccess = true)
		val target = createThread(targetRoomId, "Target Room")
		val secret = "Secret plain text to forward"
		ShadowLog.clear()
		activity.showForwardConfirm(createMessageItem(secret), sender, target)
		val confirm = activity.getActiveForwardDialog()
		assertNotNull(confirm)
		confirm!!.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		ShadowLooper.idleMainLooper()

		assertEquals(listOf(targetRoomId to secret), sender.sentMessages)
		val loggedSecret = ShadowLog.getLogs().any {
			it.msg.contains(secret) || it.tag.contains(secret)
		}
		assertFalse("Message body must not be logged during forward", loggedSecret)
	}

	@Test
	fun rejectedLookupRetriesFromSnackbarAfterExecutorRecovery() {
		var lookups = 0
		val (activity, _) = buildActivity(threadsProvider = {
			lookups++
			listOf(createThread(targetRoomId, "Target Room"))
		})
		val executor = activity.ioExecutor
		activity.ioExecutor = Executor { throw RejectedExecutionException() }
		activity.onForwardMessageClicked(createMessageItem("Sample"))

		assertEquals(0, lookups)
		assertNull(activity.getActiveForwardDialog())
		assertEquals(1, snackbarViews(activity, R.string.connector_forward_load_failed).size)
		activity.ioExecutor = executor
		snackbarViews(activity, R.string.connector_conversation_retry_refresh).single().performClick()
		ShadowLooper.idleMainLooper()
		assertEquals(1, lookups)
		assertNotNull(activity.getActiveForwardDialog())
	}

	@Test
	fun rejectedSendCanBeRetriedAfterExecutorRecovery() {
		val (activity, sender) = buildActivity()
		val executor = activity.ioExecutor
		activity.ioExecutor = Executor { throw RejectedExecutionException() }
		activity.sendForwardedMessage("Sample", sender, targetRoomId)

		assertEquals(0, sender.sendAttempts)
		assertNotNull(activity.getForwardFailedSnackbar())
		assertEquals(1, snackbarViews(activity, R.string.connector_conversation_send_failed).size)
		activity.ioExecutor = executor
		activity.sendForwardedMessage("Sample", sender, targetRoomId)
		ShadowLooper.idleMainLooper()
		assertEquals(listOf(targetRoomId to "Sample"), sender.sentMessages)
	}

	@Test
	fun testLoadFailureThenRetryOpensPicker() {
		var fail = true
		val target = createThread(targetRoomId, "Target Room")
		val (activity, _) = buildActivity(threadsProvider = {
			if (fail) throw RuntimeException("boom") else listOf(target)
		})
		val item = createMessageItem("Sample")
		activity.onForwardMessageClicked(item)
		ShadowLooper.idleMainLooper()
		assertNull(activity.getActiveForwardDialog())
		fail = false
		activity.onForwardMessageClicked(item)
		ShadowLooper.idleMainLooper()
		assertNotNull(activity.getActiveForwardDialog())
	}

	@Test
	fun testEmptyResultShowsNoPicker() {
		val (activity, _) = buildActivity()
		activity.onForwardMessageClicked(createMessageItem("Sample"))
		ShadowLooper.idleMainLooper()
		assertNull(activity.getActiveForwardDialog())
	}

	private fun rooms(n: Int) = (1..n).map { createThread("!r$it:example.org", "Room $it") }

	private fun limitNoteViews(activity: ConnectorConversationActivity): List<View> {
		val views = ArrayList<View>()
		activity.getActiveForwardDialog()!!.window!!.decorView.findViewsWithText(
			views,
			activity.getString(R.string.connector_forward_limit_note),
			View.FIND_VIEWS_WITH_TEXT,
		)
		return views
	}

	private fun textViews(root: View, text: String): List<View> {
		val found = ArrayList<View>()
		if (root is android.widget.TextView && root.text.toString() == text) found.add(root)
		if (root is android.view.ViewGroup) {
			for (i in 0 until root.childCount) found.addAll(textViews(root.getChildAt(i), text))
		}
		return found
	}

	private fun snackbarViews(activity: ConnectorConversationActivity, textRes: Int): List<View> {
		ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
		val list = activity.javaClass.getDeclaredField("list").apply { isAccessible = true }
			.get(activity) as View
		return textViews(list.rootView, activity.getString(textRes))
	}

	@Test
	fun testMayHaveMoreOnlyAtLookupBound() {
		assertFalse(ConnectorForwardTargetPicker.mayHaveMore(rooms(99)))
		assertTrue(ConnectorForwardTargetPicker.mayHaveMore(rooms(100)))
	}

	@Test
	fun testBoundCountsRoomsBeforeFiltering() {
		val all = rooms(98) +
			createThread(sourceRoomId, "Source") +
			createThread("!inv:example.org", "Invite", isInvited = true)
		assertTrue(ConnectorForwardTargetPicker.mayHaveMore(all))
		assertEquals(98, ConnectorForwardTargetPicker.filterTargets(all, sourceRoomId).size)
	}

	@Test
	fun testPickerShowsLimitNoteOnlyAtBound() {
		val (atBound, _) = buildActivity(threadsProvider = { rooms(100) })
		atBound.onForwardMessageClicked(createMessageItem("Sample"))
		ShadowLooper.idleMainLooper()
		assertEquals(1, limitNoteViews(atBound).size)
		val (below, _) = buildActivity(threadsProvider = { rooms(99) })
		below.onForwardMessageClicked(createMessageItem("Sample"))
		ShadowLooper.idleMainLooper()
		assertTrue(limitNoteViews(below).isEmpty())
	}

	@Test
	fun testEmptyEligibleResultAtBoundShowsNoPicker() {
		val all = (1..99).map { createThread("!inv$it:example.org", "Invite $it", isInvited = true) } +
			createThread(sourceRoomId, "Source")
		val (activity, _) = buildActivity(threadsProvider = { all })
		activity.onForwardMessageClicked(createMessageItem("Sample"))
		ShadowLooper.idleMainLooper()
		assertNull(activity.getActiveForwardDialog())
		assertEquals(1, snackbarViews(activity, R.string.connector_forward_no_targets_may_have_more).size)
		assertTrue(snackbarViews(activity, R.string.connector_forward_no_targets).isEmpty())
	}

	@Test
	fun testNavigationDuringLookupOpensNoStalePicker() {
		val target = createThread(targetRoomId, "Target Room")
		val (activity, _) = buildActivity(threadsProvider = { listOf(target) })
		val queued = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { queued.add(it) }
		activity.onForwardMessageClicked(createMessageItem("Sample"))
		setField(activity, "threadId", "!other:example.org")
		queued.forEach { it.run() }
		ShadowLooper.idleMainLooper()
		assertNull(activity.getActiveForwardDialog())
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun recreationReopensOnlyThePickerWithItsQueryAndSendsNothing() {
		var lookups = 0
		val connector = FakeMatrixConnector(
			threadsProvider = {
				lookups++
				listOf(createThread(targetRoomId, "Target"), createThread("!o:example.org", "Other"))
			},
		)
		val source = syntheticSource()
		connector.messages = listOf(source)
		installComponent(connector, Executor { it.run() })

		val first = open()
		first.get().onForwardMessageClicked(createMessageItem("Synthetic body"))
		ShadowLooper.idleMainLooper()
		search(first).setText("targ")

		val second = recreate(first)
		assertEquals("targ", search(second).text.toString())
		val picker = second.get().getActiveForwardDialog()!!
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		assertEquals(1, list.adapter.count)
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		ShadowLooper.idleMainLooper()
		val confirm = second.get().getActiveForwardDialog()!!
		assertNull(confirm.findViewById<EditText>(android.R.id.input))

		val third = recreate(second)
		assertFalse(confirm.isShowing)
		assertEquals("targ", search(third).text.toString())
		assertEquals(3, lookups)

		val cancelled = third.get().getActiveForwardDialog()!!
		cancelled.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		ShadowLooper.idleMainLooper()
		val fourth = recreate(third)
		assertNull(fourth.get().getActiveForwardDialog())

		fourth.get().onForwardMessageClicked(createMessageItem("Synthetic body"))
		ShadowLooper.idleMainLooper()
		connector.messages = emptyList()
		val fifth = recreate(fourth)
		assertNull(fifth.get().getActiveForwardDialog())
		connector.messages = listOf(source)
		assertNull(recreate(fifth).get().getActiveForwardDialog())
		assertEquals(4, lookups)
		assertEquals(0, connector.sendAttempts)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun rotatingDuringTheRestoredLookupKeepsThePickerAndQuery() {
		var lookups = 0
		var targets = listOf(createThread(targetRoomId, "Target"))
		val connector = FakeMatrixConnector(
			threadsProvider = {
				lookups++
				targets
			},
		)
		connector.messages = listOf(syntheticSource())
		val queued = mutableListOf<Runnable>()
		installComponent(connector, Executor { queued.add(it) })

		// Runs what is queued now, leaving anything those tasks queue for the next call.
		fun runQueued() {
			val tasks = queued.toList()
			queued.clear()
			tasks.forEach { it.run() }
			ShadowLooper.idleMainLooper()
		}

		val first = open()
		runQueued()
		first.get().onForwardMessageClicked(createMessageItem("Synthetic body"))
		runQueued()
		search(first).setText("targ")

		val second = recreate(first)
		runQueued()
		assertNull(second.get().getActiveForwardDialog())
		val third = recreate(second)
		runQueued()
		runQueued()
		assertEquals("targ", search(third).text.toString())
		// The first lookup and the third activity's; the abandoned one also ran but showed nothing.
		assertEquals(3, lookups)

		// A lookup that ends without targets is finished and is not repeated.
		targets = emptyList()
		val fourth = recreate(third)
		runQueued()
		runQueued()
		assertNull(fourth.get().getActiveForwardDialog())
		recreate(fourth)
		runQueued()
		runQueued()
		assertEquals(4, lookups)
		assertEquals(0, connector.sendAttempts)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun recreationKeepsPickerFiltersAndDropsAVanishedServer() {
		val rooms = listOf(
			createThread("!da:a.org", "DA", isDirect = true),
			createThread("!ga:a.org", "GA", isDirect = false),
			createThread("!db:b.org", "DB", isDirect = true),
			createThread("!gb:b.org", "GB", isDirect = false),
		)
		var targets = rooms
		val connector = FakeMatrixConnector(threadsProvider = { targets })
		connector.messages = listOf(syntheticSource())
		installComponent(connector, Executor { it.run() })
		val first = open()
		first.get().onForwardMessageClicked(createMessageItem("Synthetic body"))
		ShadowLooper.idleMainLooper()
		spinner(first, R.id.connectorForwardServerFilter).setSelection(2)
		spinner(first, R.id.connectorForwardKindFilter).setSelection(2)
		ShadowLooper.idleMainLooper()

		val second = recreate(first)
		assertFilters(second, server = 2, kind = 2, shown = 1)
		val picker = second.get().getActiveForwardDialog()!!
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		ShadowLooper.idleMainLooper()

		// Rotating on the confirmation reopens the picker with the same filters.
		val third = recreate(second)
		assertFilters(third, server = 2, kind = 2, shown = 1)

		targets = rooms.take(2) + createThread("!gc:c.org", "GC", isDirect = false)
		val fourth = recreate(third)
		assertFilters(fourth, server = 0, kind = 2, shown = 2, total = 3)
		// The dropped server does not come back with its rooms.
		targets = rooms
		assertFilters(recreate(fourth), server = 0, kind = 2, shown = 2)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun switchingRoomDiscardsThePickerFilters() {
		val connector = FakeMatrixConnector(
			threadsProvider = {
				listOf(
					createThread(targetRoomId, "Direct", isDirect = true),
					createThread("!g:b.org", "Group", isDirect = false),
				)
			},
		)
		connector.messages = listOf(syntheticSource())
		installComponent(connector, Executor { it.run() })
		val controller = open()
		controller.get().onForwardMessageClicked(createMessageItem("Synthetic body"))
		ShadowLooper.idleMainLooper()
		spinner(controller, R.id.connectorForwardKindFilter).setSelection(2)
		ShadowLooper.idleMainLooper()

		val other = Intent(controller.get().intent)
			.putExtra(ConnectorConversationActivity.THREAD_ID, "!other:example.org")
		controller.newIntent(other)
		ShadowLooper.idleMainLooper()
		assertNull(controller.get().getActiveForwardDialog())
		assertNull(recreate(controller).get().getActiveForwardDialog())
	}

	private fun spinner(from: ActivityController<ConnectorConversationActivity>, id: Int) =
		from.get().getActiveForwardDialog()!!.findViewById<Spinner>(id)!!

	private fun assertFilters(
		from: ActivityController<ConnectorConversationActivity>,
		server: Int,
		kind: Int,
		shown: Int,
		total: Int = 4,
	) {
		val serverSpinner = spinner(from, R.id.connectorForwardServerFilter)
		assertEquals(server, serverSpinner.selectedItemPosition)
		assertEquals(kind, spinner(from, R.id.connectorForwardKindFilter).selectedItemPosition)
		val picker = from.get().getActiveForwardDialog()!!
		assertEquals(shown, picker.findViewById<ListView>(android.R.id.list)!!.adapter.count)
		val count = picker.findViewById<TextView>(R.id.connectorForwardRoomCount)!!
		assertEquals("$shown of $total rooms", count.text.toString())
	}

	private fun syntheticSource() = ConnectorMessage(
		source = ConnectorSources.MATRIX,
		threadId = sourceRoomId,
		messageId = "$1",
		dateSeconds = 1000,
		isOutgoing = false,
		text = "Synthetic body",
		sourceMessageOrder = 1L,
		type = ConnectorMessageType.TEXT,
	)

	private fun installComponent(connector: ReadOnlyConnector, executor: Executor) {
		val app = RuntimeEnvironment.getApplication()
			as ConnectorConversationActivityTest.LifecycleApplication
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(executor)
	}

	private fun open(state: Bundle? = null): ActivityController<ConnectorConversationActivity> {
		val intent = Intent(
			RuntimeEnvironment.getApplication(),
			ConnectorConversationActivity::class.java,
		)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, sourceRoomId)
		return Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent).also {
			it.get().setTheme(R.style.BriarTheme)
			it.create(state).start().resume().visible()
			ShadowLooper.idleMainLooper()
		}
	}

	private fun recreate(
		from: ActivityController<ConnectorConversationActivity>,
	): ActivityController<ConnectorConversationActivity> {
		val saved = Bundle()
		from.saveInstanceState(saved).pause().stop().destroy()
		return open(saved)
	}

	private fun search(from: ActivityController<ConnectorConversationActivity>) =
		from.get().getActiveForwardDialog()!!.findViewById<EditText>(android.R.id.input)!!

	private fun createThread(
		id: String,
		title: String,
		isInvited: Boolean = false,
		source: ConnectorSource = ConnectorSources.MATRIX,
		isDirect: Boolean? = null,
	) = ConnectorThread(
		source,
		id,
		title,
		1000,
		"latest",
		false,
		ConnectorMessageType.TEXT,
		isInvited = isInvited,
		isDirect = isDirect,
	)

	private fun createMessageItem(text: String) = ConnectorConversationMessageItem(
		ConnectorSources.MATRIX,
		sourceRoomId,
		"$1",
		1000L,
		false,
		text,
		ConnectorMessageType.TEXT,
	)

	private fun buildActivity(
		sendSuccess: Boolean = true,
		throwOnSend: Boolean = false,
		threadsProvider: () -> List<ConnectorThread> = { emptyList() },
	): Pair<ConnectorConversationActivity, FakeMatrixConnector> {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val root = FrameLayout(activity).apply { id = android.R.id.content }
		val list = BriarRecyclerView(activity)
		root.addView(list)
		setField(activity, "list", list)
		setField(activity, "threadId", sourceRoomId)
		val connector = FakeMatrixConnector(sendSuccess, throwOnSend, threadsProvider)
		setField(activity, "connector", connector)
		setField(activity, "textSender", connector)
		activity.ioExecutor = Executor { it.run() }
		return activity to connector
	}

	private fun setField(target: Any, name: String, value: Any?) {
		var clazz: Class<*>? = target.javaClass
		while (clazz != null) {
			try {
				val field = clazz.getDeclaredField(name)
				field.isAccessible = true
				field.set(target, value)
				return
			} catch (_: NoSuchFieldException) {
				clazz = clazz.superclass
			}
		}
		error("Field $name not found on ${target.javaClass}")
	}

	private class FakeMatrixConnector(
		var sendSuccess: Boolean = true,
		var throwOnSend: Boolean = false,
		val threadsProvider: () -> List<ConnectorThread> = { emptyList() },
	) : ReadOnlyConnector,
		ConnectorTextSender {
		override val source: ConnectorSource = ConnectorSources.MATRIX
		override fun isEnabled(): Boolean = true
		override fun isAuthorized(): Boolean = true
		var sendAttempts = 0
		var messages = emptyList<ConnectorMessage>()
		val sentMessages = mutableListOf<Pair<String, String>>()
		override fun getRecentThreads(limit: Int): List<ConnectorThread> = threadsProvider()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(messages)
		override fun sendText(threadId: String, text: String): Boolean {
			sendAttempts++
			if (throwOnSend) throw RuntimeException("Simulated error")
			return if (sendSuccess) {
				sentMessages.add(threadId to text)
				true
			} else {
				false
			}
		}
	}
}
