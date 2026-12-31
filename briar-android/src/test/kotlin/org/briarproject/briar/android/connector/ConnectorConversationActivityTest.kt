package org.briarproject.briar.android.connector

import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.assertNotEquals
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.os.Looper
import android.text.Editable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.URLSpan
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.CheckedTextView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.ActionBar
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.view.menu.MenuItemImpl
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentController
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.savedstate.SavedStateRegistryController
import com.google.android.material.R as MaterialR
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.matrix.MatrixSetupActivity
import org.briarproject.briar.android.util.UiUtils.formatDate
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorDecryptionRetry
import org.briarproject.briar.api.connector.ConnectorFileDownloader
import org.briarproject.briar.api.connector.ConnectorFileDownloader.FailureCause
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageEditor
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorNavigationContext
import org.briarproject.briar.api.connector.ConnectorReactionRemover
import org.briarproject.briar.api.connector.ConnectorReactionSender
import org.briarproject.briar.api.connector.ConnectorReactionSummary
import org.briarproject.briar.api.connector.ConnectorReconnectAction
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorReplySender
import org.briarproject.briar.api.connector.ConnectorRoomLeaver
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership.INVITED
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership.JOINED
import org.briarproject.briar.api.connector.ConnectorRoomNotifications
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import android.os.Bundle
import org.briarproject.bramble.BrambleAppComponent
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.android.AndroidComponent
import org.briarproject.briar.android.BriarApplication
import org.briarproject.briar.android.widget.LinkDialogFragment
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.Mockito.verify
import org.robolectric.fakes.RoboMenuItem
import org.junit.After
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers.callInstanceMethod
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField
import java.io.File
import java.util.Calendar
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorConversationActivityTest {

	@Before
	fun setUp() {
		resetFileProviderCache()
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
	}

	@After
	fun tearDown() {
		resetFileProviderCache()
	}

	private fun resetFileProviderCache() {
		runCatching {
			val field = FileProvider::class.java.getDeclaredField("sCache")
			field.isAccessible = true
			(field.get(null) as? MutableMap<*, *>)?.clear()
		}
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
	@Config(application = LifecycleApplication::class)
	fun leaveDialogNamesRoomAcrossRecreationAndKeepsButtonBehaviour() {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorRoomLeaver::class.java),
		)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		var leaves = 0
		`when`((connector as ConnectorRoomLeaver).prepareLeave("!room:example.org"))
			.thenReturn(object : ConnectorRoomLeaver.PreparedLeave {
				override fun isCurrent() = true
				override fun leave(): Boolean {
					leaves++
					return true
				}
			})
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })

		for ((title, expected) in listOf(
			" Synthetic\n\u202Eroom " to "Synthetic room",
			null to "!room:example.org",
			"   " to "!room:example.org",
			"\u200B\u2066\u0000" to "!room:example.org",
		)) {
			val intent = Intent(app, ConnectorConversationActivity::class.java)
				.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
				.putExtra(ConnectorConversationActivity.THREAD_ID, "!room:example.org")
				.putExtra(ConnectorConversationActivity.THREAD_TITLE, title)
			val controller =
				Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
			controller.get().setTheme(R.style.BriarTheme)
			controller.setup()
			fun dialog(): AlertDialog {
				ShadowLooper.idleMainLooper()
				val fragment = controller.get().supportFragmentManager
					.findFragmentByTag(ConnectorLeaveRoomDialogFragment.TAG)
				return (fragment as ConnectorLeaveRoomDialogFragment).requireDialog() as AlertDialog
			}
			fun assertNamed(dialog: AlertDialog) = assertEquals(
				"Leave $expected? You may not be able to rejoin without an invite.",
				dialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
			)
			fun open() = controller.get()
				.onOptionsItemSelected(RoboMenuItem(R.id.action_leave_connector_room))
			val before = leaves

			open()
			assertNamed(dialog())
			controller.recreate()
			assertNamed(dialog())
			dialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
			ShadowLooper.idleMainLooper()
			assertEquals(before, leaves)
			assertFalse(controller.get().isFinishing)

			open()
			dialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
			ShadowLooper.idleMainLooper()
			assertEquals(before + 1, leaves)
			assertTrue(controller.get().isFinishing)
			controller.pause().stop().destroy()
		}

		// A room delivered to the open screen is named instead of the launch room.
		val launch = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, "!other:example.org")
			.putExtra(ConnectorConversationActivity.THREAD_TITLE, "Other room")
		val controller =
			Robolectric.buildActivity(ConnectorConversationActivity::class.java, launch)
		controller.get().setTheme(R.style.BriarTheme)
		controller.setup().newIntent(
			Intent(launch)
				.putExtra(ConnectorConversationActivity.THREAD_ID, "!room:example.org")
				.putExtra(ConnectorConversationActivity.THREAD_TITLE, "Next room"),
		)
		controller.get().onOptionsItemSelected(RoboMenuItem(R.id.action_leave_connector_room))
		ShadowLooper.idleMainLooper()
		val fragment = controller.get().supportFragmentManager
			.findFragmentByTag(ConnectorLeaveRoomDialogFragment.TAG)
		val dialog = (fragment as ConnectorLeaveRoomDialogFragment).requireDialog()
		assertEquals(
			"Leave Next room? You may not be able to rejoin without an invite.",
			dialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
		)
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
	fun dismissingChangedEditAsksBeforeDiscarding() {
		val activity = attachActivityForDialogs()
		fun open(): Pair<ConnectorEditMessageDialogFragment, AlertDialog> {
			val fragment = ConnectorEditMessageDialogFragment.newInstance(
				"!room:example.org",
				"\$edit3",
				"Original",
			)
			fragment.showNow(activity.supportFragmentManager, ConnectorEditMessageDialogFragment.TAG)
			ShadowLooper.idleMainLooper()
			return fragment to fragment.requireDialog() as AlertDialog
		}
		fun click(dialog: AlertDialog, button: Int) {
			dialog.getButton(button).performClick()
			ShadowLooper.idleMainLooper()
		}

		val (fragment, dialog) = open()
		dialog.findViewById<EditText>(android.R.id.edit)!!.setText("Correction")
		dialog.onBackPressed()
		ShadowLooper.idleMainLooper()
		val prompt = fragment.activeAbandonDialog!!
		assertTrue(prompt.isShowing)
		click(prompt, DialogInterface.BUTTON_NEGATIVE)
		assertFalse(prompt.isShowing)
		assertTrue(dialog.isShowing)
		assertEquals("Correction", dialog.findViewById<EditText>(android.R.id.edit)!!.text.toString())

		click(dialog, DialogInterface.BUTTON_NEGATIVE)
		click(fragment.activeAbandonDialog!!, DialogInterface.BUTTON_POSITIVE)
		assertFalse(dialog.isShowing)

		for (useBack in listOf(true, false)) {
			val (unchanged, unchangedDialog) = open()
			if (useBack) {
				unchangedDialog.onBackPressed()
				ShadowLooper.idleMainLooper()
			} else {
				click(unchangedDialog, DialogInterface.BUTTON_NEGATIVE)
			}
			assertFalse(unchangedDialog.isShowing)
			assertEquals(null, unchanged.activeAbandonDialog)
		}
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
	fun forwardResultConfirmsSuccessAndRetriesFailureOncePerTap() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val root = FrameLayout(activity).apply { id = android.R.id.content }
		val list = BriarRecyclerView(activity)
		root.addView(list)
		setField(activity, "list", list)
		setField(activity, "threadId", "!source:example.org")
		val queued = mutableListOf<Runnable>()
		val queue = Executor { queued.add(it) }
		activity.ioExecutor = queue
		var result: () -> Boolean = { true }
		val sent = mutableListOf<Pair<String, String>>()
		val sender = object : ConnectorTextSender {
			override fun sendText(threadId: String, text: String): Boolean {
				sent.add(threadId to text)
				return result()
			}
		}
		val target = "!target:example.org" to "synthetic body"
		fun send() {
			activity.sendForwardedMessage(target.second, sender, target.first, "Team")
		}
		fun runQueued() {
			queued.toList().also { queued.clear() }.forEach { it.run() }
			ShadowLooper.idleMainLooper()
		}
		fun shown(view: View, text: String): Boolean = (view as? TextView)?.text?.toString() == text ||
			view is ViewGroup &&
			(0 until view.childCount).any { shown(view.getChildAt(it), text) }
		fun retryButton() = activity.getForwardFailedSnackbar()!!.view
			.findViewById<Button>(com.google.android.material.R.id.snackbar_action)
		val confirmation = activity.getString(R.string.connector_forward_succeeded, "Team")

		send()
		runQueued()
		ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
		assertTrue(shown(root, confirmation))
		assertNull(activity.getForwardFailedSnackbar())

		for (failure in listOf({ false }, { throw IllegalStateException() })) {
			sent.clear()
			result = failure
			send()
			runQueued()
			assertTrue(queued.isEmpty())
			assertEquals(listOf(target), sent)
			val retry = retryButton()
			assertEquals(
				activity.getString(R.string.connector_conversation_retry_refresh),
				retry.text.toString(),
			)
			result = { true }
			retry.performClick()
			retry.performClick()
			assertEquals(1, queued.size)
			runQueued()
			assertEquals(listOf(target, target), sent)
		}

		sent.clear()
		activity.ioExecutor = Executor { throw RejectedExecutionException() }
		send()
		assertTrue(sent.isEmpty())
		val rejectedRetry = retryButton()
		activity.ioExecutor = queue
		rejectedRetry.performClick()
		rejectedRetry.performClick()
		runQueued()
		assertEquals(listOf(target), sent)

		// A Retry left over from the previous room does nothing.
		sent.clear()
		result = { false }
		send()
		runQueued()
		val staleRetry = retryButton()
		setField(activity, "threadId", "!other:example.org")
		staleRetry.performClick()
		assertTrue(queued.isEmpty())

		// A failure arriving after a room switch offers no Retry.
		setField(activity, "threadId", "!source:example.org")
		send()
		setField(activity, "threadId", "!other:example.org")
		runQueued()
		assertEquals("", retryButton().text.toString())
		assertEquals(listOf(target, target), sent)
	}

	@Test
	fun forwardConfirmationBackKeepsFilterAndSendsOnlyToNewChoice() {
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
		val targets = listOf("Team A", "Team B", "Other").map {
			ConnectorThread(
				ConnectorSources.MATRIX,
				"!${it.last()}:example.org",
				it,
				1000,
				"latest",
				false,
				ConnectorMessageType.TEXT,
			)
		}
		val item = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!source:example.org",
			"$1",
			1000L,
			false,
			"synthetic body",
			ConnectorMessageType.TEXT,
		)
		fun choose(position: Int) {
			val list = activity.getActiveForwardDialog()!!.findViewById<ListView>(android.R.id.list)!!
			list.performItemClick(list.adapter.getView(position, null, null), position, 0L)
			ShadowLooper.idleMainLooper()
		}
		fun click(button: Int) {
			activity.getActiveForwardDialog()!!.getButton(button).performClick()
			ShadowLooper.idleMainLooper()
		}

		activity.showForwardTargetPicker(item, sender, targets)
		activity.getActiveForwardDialog()!!.findViewById<EditText>(android.R.id.input)!!
			.setText("team")
		choose(0)
		click(DialogInterface.BUTTON_NEUTRAL)

		val picker = activity.getActiveForwardDialog()!!
		assertEquals(
			"team",
			picker.findViewById<EditText>(android.R.id.input)!!.text.toString(),
		)
		assertEquals(2, picker.findViewById<ListView>(android.R.id.list)!!.adapter.count)
		assertTrue(sent.isEmpty())
		choose(1)
		click(DialogInterface.BUTTON_POSITIVE)
		assertEquals(listOf("!B:example.org" to item.text), sent)
	}

	@Test
	fun fullRosterScrollsBelowFilterWhenHeightIsLimited() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val content = ConnectorConversationActivity.MemberListView(RuntimeEnvironment.getApplication())
		val page = MemberPage(
			List(50) { Member("@member$it:example.org", null, JOINED) },
			hasMore = true,
		)
		activity.bindMemberFilter(content, page)
		val density = content.resources.displayMetrics.density
		content.measure(
			View.MeasureSpec.makeMeasureSpec((320 * density).toInt(), View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec((160 * density).toInt(), View.MeasureSpec.AT_MOST),
		)
		content.layout(0, 0, content.measuredWidth, content.measuredHeight)
		assertTrue(content.filter.height > 0)
		assertTrue(content.filter.bottom <= content.scroll.top)
		assertTrue(content.count.width > 0)
		assertTrue(content.count.left >= content.filter.right)
		assertTrue(content.scroll.height > 0)
		assertTrue(content.scroll.bottom <= content.height)
		assertTrue(content.scroll.canScrollVertically(1))
	}

	@Test
	fun filtersLoadedMembersByNameAndFullIdAndClearsEmptyResult() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val content = ConnectorConversationActivity.MemberListView(RuntimeEnvironment.getApplication())
		val page = MemberPage(
			listOf(
				Member("@a:one.example", "Alex", JOINED),
				Member("@b:two.example", "Alex", JOINED),
				Member("@bob:one.example", null, JOINED),
			),
			hasMore = true,
		)
		activity.bindMemberFilter(content, page)
		val original = content.renderedText()
		assertEquals("3 of 3 loaded", content.count.text.toString())
		assertTrue(original.contains("Alex (@a:one.example)"))
		assertTrue(original.contains("Alex (@b:two.example)"))

		content.filter.setText(" aLeX ")
		assertEquals(
			"Loaded members only\nAlex (@a:one.example) · Duplicate name\nAlex (@b:two.example) · Duplicate name",
			content.renderedText(),
		)
		assertEquals("2 of 3 loaded", content.count.text.toString())
		content.filter.setText("@b:two.example")
		assertEquals("1 of 3 loaded", content.count.text.toString())
		assertEquals(
			"Loaded members only\nAlex (@b:two.example) · Duplicate name",
			content.renderedText(),
		)
		content.filter.setText("nobody")
		assertEquals("No matching loaded members.", content.renderedText())
		assertEquals("0 of 3 loaded", content.count.text.toString())
		content.filter.text.clear()
		assertEquals(original, content.renderedText())
		assertEquals("3 of 3 loaded", content.count.text.toString())
		activity.bindMemberFilter(content, MemberPage(emptyList(), hasMore = false))
		assertEquals(View.GONE, content.count.visibility)
	}

	@Test
	fun copiesOnlySelectedFilteredMemberCanonicalMatrixId() {
		var sessionCurrent = true
		val page = MemberPage(
			listOf(
				Member("@alex.smith:one.example", "Alex Smith", JOINED),
				Member("@alex.smyth:two.example", "Alex Smyth", JOINED),
				Member("@bob:one.example", "Bob", JOINED),
				Member("@carol:three.example", "Carol", INVITED),
			),
			hasMore = false,
		)
		val connector = object : ReadOnlyConnector, ConnectorRoomMembers {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(emptyList())

			override fun prepareRoomMembers(threadId: String) =
				object : ConnectorRoomMembers.PreparedMembers {
					override fun isCurrent() = sessionCurrent
					override fun loadMembers(limit: Int) = page
				}
		}
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		setField(activity, "threadId", "!room:example.org")
		setField(activity, "connector", connector)
		activity.ioExecutor = Executor { it.run() }

		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		clipboard.setPrimaryClip(ClipData.newPlainText(null, "sentinel"))
		ShadowLog.clear()
		ShadowToast.reset()

		activity.showRoomMembers()
		shadowOf(activity.mainLooper).idle()
		val dialog = activity.activeMembersDialog!!
		val content = ConnectorConversationActivity.MemberListView.findIn(dialog)!!
		val copyButton = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
		assertEquals(View.VISIBLE, copyButton.visibility)
		assertEquals(
			activity.getString(R.string.connector_room_member_copy_id),
			copyButton.text.toString(),
		)
		assertFalse(copyButton.isEnabled)

		content.filter.setText("Alex")
		assertEquals(2, content.memberRows.childCount)
		val firstRow = content.memberRows.getChildAt(0) as CheckedTextView
		val secondRow = content.memberRows.getChildAt(1) as CheckedTextView
		assertEquals("Alex Smith (@alex.smith:one.example)", firstRow.text.toString())
		assertEquals("Alex Smyth (@alex.smyth:two.example)", secondRow.text.toString())
		assertFalse(copyButton.isEnabled)

		// Selecting a member enables explicit copy without touching the clipboard.
		secondRow.performClick()
		assertFalse(firstRow.isChecked)
		assertTrue(secondRow.isChecked)
		assertTrue(copyButton.isEnabled)
		assertEquals("sentinel", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

		copyButton.performClick()
		val clip = requireNotNull(clipboard.primaryClip)
		assertEquals(1, clip.itemCount)
		assertEquals("@alex.smyth:two.example", clip.getItemAt(0).text.toString())
		assertEquals(
			activity.getString(R.string.connector_room_member_id_copied),
			ShadowToast.getTextOfLatestToast(),
		)
		assertFalse(
			"Member name or Matrix ID must not be logged",
			ShadowLog.getLogs().any {
				it.msg.contains("Alex") || it.msg.contains("@alex.smyth:two.example")
			},
		)

		// Filtering out the selected member clears selection and disables copy.
		content.filter.setText("Smith")
		assertEquals(1, content.memberRows.childCount)
		assertNull(content.selectedMember)
		assertFalse(copyButton.isEnabled)
		copyButton.performClick()
		assertEquals("@alex.smyth:two.example", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

		// Invited member row copies only the canonical Matrix ID without the "(Invited)" label.
		content.filter.setText("Carol")
		assertEquals(1, content.memberRows.childCount)
		val invitedRow = content.memberRows.getChildAt(0) as CheckedTextView
		assertEquals("Carol (@carol:three.example) (Invited)", invitedRow.text.toString())
		invitedRow.performClick()
		copyButton.performClick()
		assertEquals("@carol:three.example", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

		// Session invalidation dismisses the dialog without touching the clipboard.
		clipboard.setPrimaryClip(ClipData.newPlainText(null, "sentinel"))
		sessionCurrent = false
		copyButton.performClick()
		assertFalse(dialog.isShowing)
		assertEquals("sentinel", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
	}

	@Test
	@Config(sdk = [28])
	fun copyRoomMemberIdEnforcesCanonicalIdSensitiveClipAndSdkToast() {
		fun connectorFor(source: ConnectorSource) = object : ReadOnlyConnector {
			override val source = source
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(emptyList())
		}
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		setField(activity, "connector", connectorFor(ConnectorSources.MATRIX))
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		clipboard.setPrimaryClip(ClipData.newPlainText(null, "sentinel"))

		ShadowToast.reset()
		assertTrue(activity.copyRoomMemberId("@alice.test:example.org:8448", sdkInt = 32))
		val clip = requireNotNull(clipboard.primaryClip)
		assertEquals("@alice.test:example.org:8448", clip.getItemAt(0).text.toString())
		assertTrue(clip.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
		assertEquals(
			activity.getString(R.string.connector_room_member_id_copied),
			ShadowToast.getTextOfLatestToast(),
		)

		ShadowToast.reset()
		assertTrue(activity.copyRoomMemberId("@bob:example.org", sdkInt = 33))
		assertEquals("@bob:example.org", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
		assertNull(ShadowToast.getLatestToast())

		clipboard.setPrimaryClip(ClipData.newPlainText(null, "sentinel"))
		for (invalid in listOf("", "Alice", "@:example.org", "@alice:", "@a:b\nspoof", "@a:\u202eb")) {
			assertFalse(activity.copyRoomMemberId(invalid))
		}
		setField(activity, "connector", connectorFor(ConnectorSources.TELEGRAM))
		assertFalse(activity.copyRoomMemberId("@alice:example.org"))
		assertEquals("sentinel", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
	}

	class LifecycleApplication :
		Application(),
		BriarApplication {
		val component = mock(AndroidComponent::class.java, RETURNS_DEEP_STUBS)
		override fun getApplicationComponent() = component
		override fun getBrambleAppComponent() = mock(BrambleAppComponent::class.java)
		override fun getDefaultSharedPreferences() = getSharedPreferences("test", 0)
		override fun isRunningInBackground() = false
		override fun isInstrumentationTest() = true
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun findsLoadedMessagesFromSelectedRoomMember() {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		val messages = listOf(
			matrixMessage("\$a1", 1_700_000_010).copy(sender = "Alex"),
			matrixMessage("\$a2", 1_700_000_020).copy(sender = "Alex"),
			matrixMessage("\$b", 1_700_000_030).copy(sender = "B\u200Cea\u00A0 \u200FLee"),
			matrixMessage("\$n", 1_700_000_040).copy(sender = "@noname:example.org"),
		)
		var sessionCurrent = true
		val page = MemberPage(
			listOf(
				Member("@a:one.example", "Alex", JOINED),
				Member("@a:two.example", "Alex", JOINED),
				Member("@bea:example.org", "Bea Lee", JOINED),
				Member("@noname:example.org", null, JOINED),
				Member("@quiet:example.org", "Quiet", JOINED),
			),
		)
		val connector = object : ReadOnlyConnector, ConnectorRoomMembers {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(messages)

			override fun prepareRoomMembers(threadId: String) =
				object : ConnectorRoomMembers.PreparedMembers {
					override fun isCurrent() = sessionCurrent
					override fun loadMembers(limit: Int) = page
				}
		}
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, "!room:example.org")
		val controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		val activity = controller.get()
		activity.setTheme(R.style.BriarTheme)
		controller.create().start().resume().visible()
		awaitAdapterRows(getField(activity, "adapter")) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == messages.size
		}
		val bar = activity.findViewById<View>(R.id.connectorConversationFindBar)
		val query = activity.findViewById<EditText>(R.id.connectorConversationFindQuery)
		val sender = activity.findViewById<EditText>(R.id.connectorConversationFindSender)
		val linksOnly = activity.findViewById<CheckBox>(R.id.connectorConversationFindLinksOnly)
		val count = activity.findViewById<TextView>(R.id.connectorConversationFindCount)
		fun select(userId: String): Pair<AlertDialog, Button> {
			activity.showRoomMembers()
			shadowOf(activity.mainLooper).idle()
			val dialog = activity.activeMembersDialog!!
			val content = ConnectorConversationActivity.MemberListView.findIn(dialog)!!
			assertFalse(content.findMessages.isEnabled)
			content.memberRows.findViewWithTag<View>(userId).performClick()
			return dialog to content.findMessages
		}
		fun find(userId: String) {
			val (dialog, button) = select(userId)
			button.performClick()
			shadowOf(activity.mainLooper).idle()
			assertFalse(dialog.isShowing)
			assertEquals(View.VISIBLE, bar.visibility)
		}
		fun matches(total: Int) = activity.getString(R.string.connector_conversation_find_count, 1, total)

		find("@a:two.example")
		assertEquals("Alex", sender.text.toString())
		assertEquals(matches(2), count.text.toString())

		query.setText("absent")
		linksOnly.isChecked = true
		find("@noname:example.org")
		assertEquals("@noname:example.org", sender.text.toString())
		assertEquals("", query.text.toString())
		assertFalse(linksOnly.isChecked)
		assertEquals(matches(1), count.text.toString())

		find("@quiet:example.org")
		assertEquals("Quiet", sender.text.toString())
		assertEquals(
			activity.getString(R.string.connector_conversation_find_no_matches),
			count.text.toString(),
		)

		// The roster name is sanitized, while the timeline row keeps the raw profile name.
		find("@bea:example.org")
		assertEquals("Bea Lee", sender.text.toString())
		assertEquals(matches(1), count.text.toString())

		val (dialog, button) = select("@a:one.example")
		sessionCurrent = false
		button.performClick()
		assertFalse(dialog.isShowing)
		assertEquals("Bea Lee", sender.text.toString())
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun findFromSenderMessageMenuFillsSenderFilter() {
		val messages = listOf(
			matrixMessage("\$first", 1_700_000_000).copy(sender = "Alex"),
			matrixMessage("\$namesake", 1_700_000_010).copy(sender = "Alex"),
			matrixMessage("\$other", 1_700_000_020).copy(sender = "Bea"),
			matrixMessage("\$own", 1_700_000_030, isOutgoing = true).copy(sender = "Me"),
			matrixMessage("\$gone", 1_700_000_040, type = ConnectorMessageType.DELETED)
				.copy(sender = "Alex"),
			matrixMessage("\$nameless", 1_700_000_050).copy(sender = " "),
		)
		val connector = SyntheticMatrixReplyConnector({ messages })
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, "!room:example.org")
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
			.also { it.get().setTheme(R.style.BriarTheme) }
			.setup().get()
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == messages.size
		}
		fun menuFor(messageId: String): PopupMenu? {
			val index = adapter.currentList.indexOfFirst {
				(it as? ConnectorConversationRow.Message)?.item?.connectorMessageId == messageId
			}
			val parent = FrameLayout(activity)
			val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(index))
				as ConnectorConversationAdapter.MessageViewHolder
			parent.addView(holder.itemView)
			adapter.onBindViewHolder(holder, index)
			holder.itemView.performLongClick()
			return holder.latestPopupMenu
		}
		val action = ConnectorConversationAdapter.MessageViewHolder.ACTION_FIND_FROM_SENDER
		for (id in listOf("\$own", "\$gone", "\$nameless")) {
			assertNull(menuFor(id)?.menu?.findItem(action))
		}

		val bar = activity.findViewById<View>(R.id.connectorConversationFindBar)
		val query = activity.findViewById<EditText>(R.id.connectorConversationFindQuery)
		val sender = activity.findViewById<EditText>(R.id.connectorConversationFindSender)
		val count = activity.findViewById<TextView>(R.id.connectorConversationFindCount)
		val menu = menuFor("\$first")!!.menu
		assertTrue(menu.performIdentifierAction(action, 0))
		assertEquals(View.VISIBLE, bar.visibility)
		assertEquals("Alex", sender.text.toString())
		// Namesakes share a label, and the deleted row is not searchable.
		val both = activity.getString(R.string.connector_conversation_find_count, 1, 2)
		assertEquals(both, count.text.toString())

		// An open find bar starts over with only the sender filled in.
		query.setText("absent")
		assertTrue(menuFor("\$other")!!.menu.performIdentifierAction(action, 0))
		assertEquals("Bea", sender.text.toString())
		assertEquals("", query.text.toString())

		val staleMenu = menuFor("\$first")!!.menu
		setField(activity, "threadId", "!other:example.org")
		sender.setText("")
		assertTrue(staleMenu.performIdentifierAction(action, 0))
		assertEquals("", sender.text.toString())
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun clearFiltersResetsEveryFindInputWithOneSearchAndKeepsBarOpen() {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		val messages = listOf(matrixMessage("\$m", 1_700_000_000, "release notes"))
		val connector = SyntheticMatrixReplyConnector({ messages })
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, "!room:example.org")
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
			.also { it.get().setTheme(R.style.BriarTheme) }
			.setup().get()
		awaitAdapterRows(getField(activity, "adapter")) { rows ->
			rows.any { it is ConnectorConversationRow.Message }
		}
		activity.onOptionsItemSelected(RoboMenuItem(R.id.action_find_connector_conversation))
		val bar = activity.findViewById<View>(R.id.connectorConversationFindBar)
		val clear = activity.findViewById<Button>(R.id.connectorConversationFindClear)
		val count = activity.findViewById<TextView>(R.id.connectorConversationFindCount)
		val texts = listOf(
			R.id.connectorConversationFindQuery,
			R.id.connectorConversationFindSender,
			R.id.connectorConversationFindAttachmentSuffix,
		).map { activity.findViewById<EditText>(it) }
		val boxes = listOf(
			R.id.connectorConversationFindWholeWord,
			R.id.connectorConversationFindMatchCase,
			R.id.connectorConversationFindAcrossLines,
			R.id.connectorConversationFindLinksOnly,
			R.id.connectorConversationFindOutgoingOnly,
		).map { activity.findViewById<CheckBox>(it) }
		fun pickDate() {
			val dialog = activity.showFindDatePicker(isEnd = false)!!
			dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
			ShadowLooper.idleMainLooper()
		}
		fun assertCleared() {
			assertTrue(texts.all { it.text.isEmpty() })
			assertTrue(boxes.none { it.isChecked })
			assertFalse(getField<ConnectorSearchDateRange>(activity, "findDateRange").isActive)
			assertFalse(getField<ConnectorConversationSearchState>(activity, "searchState").isActive)
			assertEquals("", count.text.toString())
			assertFalse(clear.isEnabled)
			assertEquals(View.VISIBLE, bar.visibility)
			assertTrue(texts.first().isFocused)
		}

		assertFalse(clear.isEnabled)
		val setters = texts.map { { it.setText("release") } } +
			boxes.map { { it.isChecked = true } } + { pickDate() }
		for (set in setters) {
			set()
			assertTrue(clear.isEnabled)
			clear.performClick()
			assertCleared()
		}

		setters.forEach { it() }
		var countWrites = 0
		count.addTextChangedListener(object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
			override fun afterTextChanged(s: Editable?) {
				countWrites++
			}
		})
		clear.performClick()
		assertCleared()
		assertEquals(1, countWrites)

		texts.first().setText("release")
		assertEquals("1/1", count.text.toString())
		activity.onBackPressedDispatcher.onBackPressed()
		assertEquals(View.GONE, bar.visibility)
		assertFalse(clear.isEnabled)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun backClosesFindBarBeforeLeavingConversation() {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		val connector = SyntheticMatrixReplyConnector({ emptyList() })
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, "!room:example.org")
		fun open(state: Bundle? = null) =
			Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent).also {
				it.get().setTheme(R.style.BriarTheme)
				it.create(state).start().resume().visible()
			}
		val controller = open()
		val activity = controller.get()
		val bar = activity.findViewById<View>(R.id.connectorConversationFindBar)
		val query = activity.findViewById<EditText>(R.id.connectorConversationFindQuery)
		val linksOnly = activity.findViewById<CheckBox>(R.id.connectorConversationFindLinksOnly)
		fun openFind(target: ConnectorConversationActivity) = target.onOptionsItemSelected(
			RoboMenuItem(R.id.action_find_connector_conversation),
		)

		openFind(activity)
		query.setText("release")
		linksOnly.isChecked = true
		activity.onBackPressedDispatcher.onBackPressed()
		assertEquals(View.GONE, bar.visibility)
		assertEquals("", query.text.toString())
		assertFalse(linksOnly.isChecked)
		assertFalse(activity.isFinishing)

		openFind(activity)
		controller.newIntent(
			Intent(intent).putExtra(ConnectorConversationActivity.THREAD_ID, "!other:example.org"),
		)
		assertEquals(View.GONE, bar.visibility)
		activity.onBackPressedDispatcher.onBackPressed()
		assertTrue(activity.isFinishing)

		val searching = open()
		openFind(searching.get())
		val saved = Bundle()
		searching.saveInstanceState(saved)
		val restored = open(saved).get()
		restored.onBackPressedDispatcher.onBackPressed()
		assertFalse(restored.isFinishing)
		openFind(restored)
		restored.onOptionsItemSelected(RoboMenuItem(android.R.id.home))
		assertTrue(restored.isFinishing)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun reactionChipTapsSendExactArgumentsOncePerInFlightKey() {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		val message = matrixMessage("\$m", 1_700_000_000).copy(
			reactions = listOf(
				ConnectorReactionSummary("👍", 2, isOwn = true, senderIds = listOf("@me:example.org")),
				ConnectorReactionSummary("party", 1, senderIds = listOf("@a:example.org")),
			),
		)
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(
				ConnectorReactionSender::class.java,
				ConnectorReactionRemover::class.java,
			),
		)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		`when`(connector.getRecentMessageReadResult(anyString(), anyInt()))
			.thenReturn(ConnectorMessageReadResult.Success(listOf(message)))
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, "!room:example.org")
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
			.also { it.get().setTheme(R.style.BriarTheme) }
			.setup().get()
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		awaitAdapterRows(adapter) { rows -> rows.any { it is ConnectorConversationRow.Message } }
		val index = adapter.currentList.indexOfFirst { it is ConnectorConversationRow.Message }
		val holder = adapter.onCreateViewHolder(
			FrameLayout(activity),
			adapter.getItemViewType(index),
		) as ConnectorConversationAdapter.MessageViewHolder
		adapter.onBindViewHolder(holder, index)
		val chips = holder.itemView.findViewById<ViewGroup>(R.id.connectorReactionChips)
		val queued = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { queued.add(it) }

		repeat(2) {
			chips.getChildAt(0).performClick()
			chips.getChildAt(1).performClick()
		}
		assertEquals(2, queued.size)
		queued.forEach { it.run() }

		val sender = connector as ConnectorReactionSender
		val remover = connector as ConnectorReactionRemover
		verify(remover).removeReaction("!room:example.org", "\$m", "👍")
		verify(sender).sendReaction("!room:example.org", "\$m", "party")
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun keyboardSearchAndEnterStepToNextFindMatchOnce() {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		val messages = listOf("alpha one", "alpha two", "alpha three beta")
			.mapIndexed { i, text -> matrixMessage("\$m$i", 1_700_000_000 + i, text) }
		val connector = SyntheticMatrixReplyConnector({ messages })
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, "!room:example.org")
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
			.also { it.get().setTheme(R.style.BriarTheme) }
			.setup().get()
		awaitAdapterRows(getField(activity, "adapter")) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == messages.size
		}
		activity.onOptionsItemSelected(RoboMenuItem(R.id.action_find_connector_conversation))
		val query = activity.findViewById<EditText>(R.id.connectorConversationFindQuery)
		val compose = activity.findViewById<EditText>(R.id.connectorConversationComposeText)
		assertEquals(EditorInfo.IME_ACTION_SEARCH, query.imeOptions and EditorInfo.IME_MASK_ACTION)
		assertFalse(compose.imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_SEARCH)
		fun selected() = getField<ConnectorConversationSearchState>(activity, "searchState").selectedIndex
		fun enter(keyCode: Int, repeat: Int = 0) {
			query.dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, keyCode, repeat))
		}
		fun release(keyCode: Int) {
			query.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
		}

		for ((text, count) in listOf("absent" to 0, "beta" to 1, "alpha" to 3)) {
			query.setText(text)
			query.requestFocus()
			fun expected(steps: Int) = if (count == 0) -1 else steps % count
			assertEquals(expected(0), selected())
			for (step in 1..3) {
				query.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
				assertEquals(expected(step), selected())
			}
			var steps = 3
			for (keyCode in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) {
				enter(keyCode)
				enter(keyCode, repeat = 1)
				release(keyCode)
				assertEquals(expected(++steps), selected())
				assertTrue(query.isFocused)
			}
		}

		val next = activity.findViewById<ImageButton>(R.id.connectorConversationFindNext)
		val previous = activity.findViewById<ImageButton>(R.id.connectorConversationFindPrevious)
		fun notice(step: () -> Unit): String? {
			ShadowToast.reset()
			step()
			return ShadowToast.getTextOfLatestToast()
		}
		val toFirst = activity.getString(R.string.connector_find_wrapped_to_first)
		val toLast = activity.getString(R.string.connector_find_wrapped_to_last)
		for (text in listOf("absent", "beta")) {
			query.setText(text)
			assertNull(notice { next.performClick() })
			assertNull(notice { previous.performClick() })
			assertNull(notice { query.onEditorAction(EditorInfo.IME_ACTION_SEARCH) })
		}
		assertNull(notice { query.setText("alpha") })
		assertEquals(toLast, notice { previous.performClick() })
		assertEquals(toFirst, notice { next.performClick() })
		assertNull(notice { next.performClick() })
		assertNull(notice { next.performClick() })
		assertEquals(toFirst, notice { query.onEditorAction(EditorInfo.IME_ACTION_SEARCH) })
		previous.performClick()
		assertEquals(toFirst, notice { enter(KeyEvent.KEYCODE_ENTER) })
		previous.performClick()
		// Narrowing the results re-selects a match without counting as a wrap.
		assertNull(notice { query.setText("alpha t") })

		query.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
		val before = selected()
		compose.setText("draft")
		compose.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
		assertEquals(before, selected())
		assertEquals("draft", compose.text.toString())
		assertTrue(connector.sentTexts.isEmpty())

		val countView = activity.findViewById<TextView>(R.id.connectorConversationFindCount)
		var countWrites = 0
		countView.addTextChangedListener(object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
			override fun afterTextChanged(s: Editable?) {
				countWrites++
			}
		})
		query.setText("absent")
		callInstanceMethod<Unit>(activity, "updateFindUi")
		assertEquals(
			app.getString(R.string.connector_conversation_find_no_matches),
			countView.text.toString(),
		)
		assertEquals(1, countWrites)
	}

	@Test
	fun clearingHiddenFindInputsDoesNotTriggerIntermediateSearch() {
		val context = RuntimeEnvironment.getApplication()
		val bar = View(context)
		val query = EditText(context)
		val sender = EditText(context)
		val wholeWord = CheckBox(context)
		val linksOnly = CheckBox(context)
		var searches = 0
		ConnectorConversationActivity.bindFindInputs(
			bar,
			query,
			sender,
			wholeWord,
			linksOnly,
		) { searches++ }
		query.setText("hello")
		sender.setText("Alice")
		wholeWord.isChecked = true
		linksOnly.isChecked = true
		assertEquals(4, searches)

		bar.visibility = View.GONE
		query.setText("")
		sender.setText("")
		wholeWord.isChecked = false
		linksOnly.isChecked = false
		assertEquals(4, searches)

		bar.visibility = View.VISIBLE
		sender.setText("Bob")
		wholeWord.isChecked = true
		linksOnly.isChecked = true
		assertEquals(7, searches)
	}

	@Test
	fun findLinksOnlyFiltersLoadedMatrixMessagesAndResetsOnClose() {
		val currentMessages = listOf(
			matrixMessage("\$plain", 1_700_000_010, "Release notes on example.org"),
			matrixMessage("\$link", 1_700_000_020, "Release notes (https://example.org/v1)!"),
			matrixMessage(
				"\$deleted",
				1_700_000_030,
				"Release notes https://example.org/old",
				type = ConnectorMessageType.DELETED,
			),
		)
		val matrixConnector = object : ReadOnlyConnector {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(currentMessages)
		}
		val activity = attachActivityForDownloads(matrixConnector, emptyList())
		val findBar = getField<View>(activity, "findBar")
		val findQuery = getField<EditText>(activity, "findQuery")
		val findCount = getField<TextView>(activity, "findCount")
		val findPrevious = getField<ImageButton>(activity, "findPrevious")
		val findNext = getField<ImageButton>(activity, "findNext")
		val findSender = EditText(activity)
		val findWholeWord = CheckBox(activity)
		val findLinksOnly = CheckBox(activity)
		setField(activity, "findSender", findSender)
		setField(activity, "findWholeWord", findWholeWord)
		setField(activity, "findLinksOnly", findLinksOnly)
		val onFindChanged = ConnectorConversationActivity::class.java
			.getDeclaredMethod("onFindQueryChanged")
			.apply { isAccessible = true }
		ConnectorConversationActivity.bindFindInputs(
			findBar,
			findQuery,
			findSender,
			findWholeWord,
			findLinksOnly,
		) { onFindChanged.invoke(activity) }

		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == currentMessages.size
		}
		assertEquals(View.VISIBLE, findLinksOnly.visibility)

		findBar.visibility = View.VISIBLE
		findQuery.setText("Release")
		assertEquals(
			activity.getString(R.string.connector_conversation_find_count, 1, 2),
			findCount.text.toString(),
		)

		findLinksOnly.isChecked = true
		assertEquals(
			activity.getString(R.string.connector_conversation_find_count, 1, 1),
			findCount.text.toString(),
		)
		assertTrue(findPrevious.isEnabled)
		assertTrue(findNext.isEnabled)
		val searchState = getField<ConnectorConversationSearchState>(activity, "searchState")
		assertEquals(listOf("matrix:!room:example.org:\$link"), searchState.matchIds)

		findQuery.setText("")
		assertEquals(
			activity.getString(R.string.connector_conversation_find_count, 1, 1),
			findCount.text.toString(),
		)

		ConnectorConversationActivity::class.java
			.getDeclaredMethod("closeFind")
			.apply { isAccessible = true }
			.invoke(activity)
		assertFalse(findLinksOnly.isChecked)
		assertEquals(View.GONE, findBar.visibility)
		assertEquals("", findCount.text.toString())
		assertFalse(findPrevious.isEnabled)
		assertFalse(findNext.isEnabled)

		val telegramConnector = object : ReadOnlyConnector {
			override val source = ConnectorSources.TELEGRAM
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(emptyList())
		}
		setField(activity, "connector", telegramConnector)
		ConnectorConversationActivity::class.java
			.getDeclaredMethod("updateFindUi")
			.apply { isAccessible = true }
			.invoke(activity)
		assertEquals(View.GONE, findLinksOnly.visibility)
	}

	@Test
	fun findOutgoingOnlyExcludesNamesakeHitsAndResetsOnClose() {
		val messages = listOf(
			matrixMessage("\$theirs", 1_700_000_010, "Release notes").copy(sender = "Alice"),
			matrixMessage("\$mine", 1_700_000_020, "Release notes", isOutgoing = true)
				.copy(sender = "Alice"),
		)
		val matrixConnector = object : ReadOnlyConnector {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(messages)
		}
		val activity = attachActivityForDownloads(matrixConnector, emptyList())
		val findBar = getField<View>(activity, "findBar")
		val findQuery = getField<EditText>(activity, "findQuery")
		val outgoingOnly = CheckBox(activity)
		setField(activity, "findOutgoingOnly", outgoingOnly)
		val onFindChanged = ConnectorConversationActivity::class.java
			.getDeclaredMethod("onFindQueryChanged")
			.apply { isAccessible = true }
		ConnectorConversationActivity.bindFindInputs(
			findBar,
			findQuery,
			null,
			findOutgoingOnly = outgoingOnly,
		) { onFindChanged.invoke(activity) }
		fun matchIds() = getField<ConnectorConversationSearchState>(activity, "searchState").matchIds

		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == messages.size
		}
		assertEquals(View.VISIBLE, outgoingOnly.visibility)

		findBar.visibility = View.VISIBLE
		findQuery.setText("Release")
		assertEquals(2, matchIds().size)
		outgoingOnly.isChecked = true
		assertEquals(listOf("matrix:!room:example.org:\$mine"), matchIds())
		findQuery.setText("")
		assertEquals(listOf("matrix:!room:example.org:\$mine"), matchIds())

		ConnectorConversationActivity::class.java
			.getDeclaredMethod("closeFind")
			.apply { isAccessible = true }
			.invoke(activity)
		assertFalse(outgoingOnly.isChecked)
		assertEquals(emptyList<String>(), matchIds())
	}

	@Test
	fun findMatchCaseSeparatesLoadedMatrixBodiesAndRestoresDefault() {
		val messages = listOf(
			matrixMessage("\$upper", 1_700_000_010, "ABC"),
			matrixMessage("\$lower", 1_700_000_020, "abc"),
			matrixMessage("\$upperPart", 1_700_000_030, "xABCx"),
			matrixMessage("\$lowerPart", 1_700_000_040, "xabcx"),
		)
		val matrixConnector = object : ReadOnlyConnector {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(messages)
		}
		val activity = attachActivityForDownloads(matrixConnector, emptyList())
		val layout = activity.layoutInflater.inflate(R.layout.activity_connector_conversation, null)
		val matchCase = layout.findViewById<CheckBox>(R.id.connectorConversationFindMatchCase)
		assertFalse(matchCase.isChecked)
		val wholeWord = CheckBox(activity)
		setField(activity, "findMatchCase", matchCase)
		setField(activity, "findWholeWord", wholeWord)
		val findBar = getField<View>(activity, "findBar")
		val findQuery = getField<EditText>(activity, "findQuery")
		val onFindChanged = ConnectorConversationActivity::class.java
			.getDeclaredMethod("onFindQueryChanged")
			.apply { isAccessible = true }
		ConnectorConversationActivity.bindFindInputs(
			findBar,
			findQuery,
			null,
			wholeWord,
			findMatchCase = matchCase,
		) { onFindChanged.invoke(activity) }
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == messages.size
		}
		assertEquals(View.VISIBLE, matchCase.visibility)
		fun assertMatches(vararg ids: String) = assertEquals(
			ids.map { "matrix:!room:example.org:\$$it" },
			getField<ConnectorConversationSearchState>(activity, "searchState").matchIds,
		)

		findBar.visibility = View.VISIBLE
		findQuery.setText("ABC")
		assertMatches("upper", "lower", "upperPart", "lowerPart")
		matchCase.isChecked = true
		assertMatches("upper", "upperPart")
		wholeWord.isChecked = true
		assertMatches("upper")
		findQuery.setText("abc")
		assertMatches("lower")
		wholeWord.isChecked = false
		assertMatches("lower", "lowerPart")
		matchCase.isChecked = false
		assertMatches("upper", "lower", "upperPart", "lowerPart")
		wholeWord.isChecked = true
		assertMatches("upper", "lower")

		matchCase.isChecked = true
		ConnectorConversationActivity::class.java
			.getDeclaredMethod("closeFind")
			.apply { isAccessible = true }
			.invoke(activity)
		assertFalse(matchCase.isChecked)
	}

	@Test
	fun findAcrossLineBreaksMarksOriginalOffsetsThroughSecondWord() {
		val body = "Intro: release\n   notes attached"
		val messages = listOf(
			matrixMessage("\$split", 1_700_000_010, body),
			matrixMessage("\$joined", 1_700_000_020, "releasenotes"),
		)
		val matrixConnector = object : ReadOnlyConnector {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(messages)
		}
		val activity = attachActivityForDownloads(matrixConnector, emptyList())
		val layout = activity.layoutInflater.inflate(R.layout.activity_connector_conversation, null)
		val acrossLines =
			layout.findViewById<CheckBox>(R.id.connectorConversationFindAcrossLines)
		setField(activity, "findAcrossLines", acrossLines)
		val findBar = getField<View>(activity, "findBar")
		val findQuery = getField<EditText>(activity, "findQuery")
		val onFindChanged = ConnectorConversationActivity::class.java
			.getDeclaredMethod("onFindQueryChanged")
			.apply { isAccessible = true }
		ConnectorConversationActivity.bindFindInputs(
			findBar,
			findQuery,
			null,
			findAcrossLines = acrossLines,
		) { onFindChanged.invoke(activity) }
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == messages.size
		}
		assertEquals(View.VISIBLE, acrossLines.visibility)
		fun matchIds() = getField<ConnectorConversationSearchState>(activity, "searchState").matchIds
		fun markedText(): String? {
			val position = adapter.currentList.indexOfFirst {
				it.rowId == "matrix:!room:example.org:\$split"
			}
			val holder = adapter.createViewHolder(
				FrameLayout(activity),
				adapter.getItemViewType(position),
			)
			adapter.bindViewHolder(holder, position)
			val rendered = holder.itemView.findViewById<TextView>(R.id.connectorMessageText).text
			val spanned = rendered as? Spanned ?: return null
			val span = spanned.getSpans(0, spanned.length, BackgroundColorSpan::class.java)
				.singleOrNull() ?: return null
			return spanned.substring(spanned.getSpanStart(span), spanned.getSpanEnd(span))
		}

		findBar.visibility = View.VISIBLE
		findQuery.setText("release notes")
		assertEquals(emptyList<String>(), matchIds())
		assertNull(markedText())

		acrossLines.isChecked = true
		assertEquals(listOf("matrix:!room:example.org:\$split"), matchIds())
		assertEquals("release\n   notes", markedText())

		ConnectorConversationActivity::class.java
			.getDeclaredMethod("closeFind")
			.apply { isAccessible = true }
			.invoke(activity)
		assertFalse(acrossLines.isChecked)
		assertNull(markedText())
	}

	@Test
	fun findAttachmentExtensionMatchesOnlyLoadedFileLabelSuffixAndResetsOnClose() {
		fun fileMessage(id: String, seconds: Int, fileName: String) =
			matrixMessage(id, seconds, "", type = ConnectorMessageType.FILE).copy(
				attachment = ConnectorAttachmentMetadata(
					fileName = fileName,
					mimeType = "application/octet-stream",
					size = 10L,
					uri = "mxc://example.org/file",
				),
			)
		val messages = listOf(
			fileMessage("\$upper", 1_700_000_010, "a.PDF"),
			fileMessage("\$zip", 1_700_000_020, "a.pdf.zip"),
			matrixMessage("\$text", 1_700_000_030, "see the pdf in a.pdf"),
			fileMessage("\$bare", 1_700_000_040, "notpdf"),
		)
		val matrixConnector = object : ReadOnlyConnector {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(messages)
		}
		val activity = attachActivityForDownloads(matrixConnector, emptyList())
		val layout = activity.layoutInflater.inflate(R.layout.activity_connector_conversation, null)
		val suffix =
			layout.findViewById<EditText>(R.id.connectorConversationFindAttachmentSuffix)
		setField(activity, "findAttachmentSuffix", suffix)
		val findBar = getField<View>(activity, "findBar")
		val findQuery = getField<EditText>(activity, "findQuery")
		val onFindChanged = ConnectorConversationActivity::class.java
			.getDeclaredMethod("onFindQueryChanged")
			.apply { isAccessible = true }
		ConnectorConversationActivity.bindFindInputs(
			findBar,
			findQuery,
			null,
			findAttachmentSuffix = suffix,
		) { onFindChanged.invoke(activity) }
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == messages.size
		}
		assertEquals(View.VISIBLE, suffix.visibility)
		fun assertMatches(vararg ids: String) = assertEquals(
			ids.map { "matrix:!room:example.org:\$$it" },
			getField<ConnectorConversationSearchState>(activity, "searchState").matchIds,
		)

		findBar.visibility = View.VISIBLE
		suffix.setText(".pdf")
		assertMatches("upper")
		suffix.setText("pdf")
		assertMatches("upper")
		findQuery.setText("a.")
		assertMatches("upper")
		suffix.setText("")
		assertMatches("upper", "zip", "text")

		suffix.setText("zip")
		ConnectorConversationActivity::class.java
			.getDeclaredMethod("closeFind")
			.apply { isAccessible = true }
			.invoke(activity)
		assertEquals("", suffix.text.toString())
		assertMatches()
	}

	@Test
	fun findDateRangeNarrowsLoadedMatrixQueryAndResets() {
		fun dayStart(day: Int) = ConnectorSearchDate(2025, Calendar.MARCH, day).toDayStartMillis()
		fun fakeConnector(src: ConnectorSource, msgs: List<ConnectorMessage>) =
			object : ReadOnlyConnector {
				override val source = src
				override fun isEnabled() = true
				override fun isAuthorized() = true
				override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
				override fun getRecentMessageReadResult(threadId: String, limit: Int) =
					ConnectorMessageReadResult.Success(msgs)
			}
		val msgs = listOf(
			matrixMessage("\$d1", (dayStart(8) / 1_000L).toInt() + 60, "Deploy checklist"),
			matrixMessage("\$d2", (dayStart(9) / 1_000L).toInt() + 60, "Deploy checklist"),
			matrixMessage("\$d3", (dayStart(10) / 1_000L).toInt() + 60, "Deploy checklist"),
		)
		val activity =
			attachActivityForDownloads(fakeConnector(ConnectorSources.MATRIX, msgs), emptyList())
		val findBar = getField<View>(activity, "findBar")
		val findQuery = getField<EditText>(activity, "findQuery")
		val findCount = getField<TextView>(activity, "findCount")
		val layout = activity.layoutInflater.inflate(R.layout.activity_connector_conversation, null)
		val dateRow = layout.findViewById<View>(R.id.connectorConversationFindDateRange)
		val fromButton = layout.findViewById<Button>(R.id.connectorConversationFindFromDate)
		val toButton = layout.findViewById<Button>(R.id.connectorConversationFindToDate)
		val resetButton = layout.findViewById<Button>(R.id.connectorConversationFindDateReset)
		assertTrue(fromButton.maxLines > 1 && fromButton.ellipsize == null)
		assertTrue(toButton.maxLines > 1 && toButton.ellipsize == null)
		setField(activity, "findDateRangeRow", dateRow)
		setField(activity, "findFromDate", fromButton)
		setField(activity, "findToDate", toButton)
		setField(activity, "findDateReset", resetButton)
		activity.bindFindDateControls()
		val onChanged = ConnectorConversationActivity::class.java
			.getDeclaredMethod("onFindQueryChanged").apply { isAccessible = true }
		ConnectorConversationActivity.bindFindInputs(findBar, findQuery, null) {
			onChanged.invoke(activity)
		}
		activity.retryRefresh()
		awaitAdapterRows(getField(activity, "adapter")) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == msgs.size
		}
		assertEquals(View.VISIBLE, dateRow.visibility)
		assertEquals(View.GONE, resetButton.visibility)
		assertTrue(fromButton.isEnabled && toButton.isEnabled)

		findBar.visibility = View.VISIBLE
		findQuery.setText("Deploy")
		assertEquals("1/3", findCount.text.toString())

		fun pick(isEnd: Boolean, day: Int) = activity.showFindDatePicker(isEnd)!!.also { dialog ->
			assertEquals(dayStart(8), dialog.datePicker.minDate)
			assertEquals(dayStart(10), dialog.datePicker.maxDate)
			dialog.updateDate(2025, Calendar.MARCH, day)
			dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
			ShadowLooper.idleMainLooper()
		}
		pick(isEnd = false, day = 9)
		assertEquals("1/2", findCount.text.toString())
		assertEquals(View.VISIBLE, resetButton.visibility)

		pick(isEnd = true, day = 9)
		assertEquals("1/1", findCount.text.toString())
		assertEquals(
			listOf("matrix:!room:example.org:\$d2"),
			getField<ConnectorConversationSearchState>(activity, "searchState").matchIds,
		)

		resetButton.performClick()
		assertEquals(View.GONE, resetButton.visibility)
		assertEquals("1/3", findCount.text.toString())

		setField(activity, "connector", fakeConnector(ConnectorSources.TELEGRAM, emptyList()))
		ConnectorConversationActivity::class.java
			.getDeclaredMethod("updateFindUi").apply { isAccessible = true }.invoke(activity)
		assertEquals(View.GONE, dateRow.visibility)
		assertNull(activity.showFindDatePicker(isEnd = false))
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
	@Config(sdk = [28])
	fun matrixRoomDetailsShowAndCopyAliasOrRoomIdAcrossRoomSwitch() {
		val activity = attachActivityForDialogs()
		activity.supportActionBar
		val header = activity.findViewById<View>(androidx.appcompat.R.id.action_bar)
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		fun clipText() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
		fun open(): AlertDialog {
			assertTrue(header.performClick())
			return getField(activity, "roomDetailsDialog")
		}
		fun message(dialog: AlertDialog) =
			dialog.findViewById<TextView>(android.R.id.message)!!.text.toString()
		fun copy(dialog: AlertDialog) {
			dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
			shadowOf(Looper.getMainLooper()).idle()
		}
		val connector = mock(ReadOnlyConnector::class.java)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		setField(activity, "connector", connector)
		setField(activity, "threadId", "!first:example.org")

		activity.bindRoomDetails("Topic", "#first:example.org")
		val first = open()
		assertEquals(
			"Canonical alias: #first:example.org\nRoom ID: !first:example.org\n\nTopic",
			message(first),
		)
		ShadowToast.reset()
		copy(first)
		assertEquals("#first:example.org", clipText())
		assertEquals("Room alias copied", ShadowToast.getTextOfLatestToast())

		val stale = open()
		activity.bindRoomDetails(null, null, roomId = "")
		assertFalse(stale.isShowing)
		assertFalse(header.performClick())
		clipboard.setPrimaryClip(ClipData.newPlainText(null, "sentinel"))
		activity.copyRoomIdentifier()
		assertEquals("sentinel", clipText())

		setField(activity, "threadId", "!second:example.org")
		activity.bindRoomDetails(null, null)
		val second = open()
		assertEquals("Room ID: !second:example.org", message(second))
		ShadowToast.reset()
		copy(second)
		assertEquals("!second:example.org", clipText())
		assertEquals("Room ID copied", ShadowToast.getTextOfLatestToast())

		ShadowToast.reset()
		activity.copyRoomIdentifier(sdkInt = 33)
		assertNull(ShadowToast.getLatestToast())
	}

	@Test
	@Config(sdk = [28])
	fun matrixRoomTopicLinksAreInspectedAndCopyKeepsTheIdentifier() {
		val activity = attachActivityForDialogs()
		activity.supportActionBar
		val header = activity.findViewById<View>(androidx.appcompat.R.id.action_bar)
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		fun clipText() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
		val connector = mock(ReadOnlyConnector::class.java)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		setField(activity, "connector", connector)
		setField(activity, "threadId", "!room:example.org")
		val url = "https://example.org/rules"
		val alias = "#https://alias.example.org:example.org"

		activity.bindRoomDetails("Read $url today", alias)
		assertTrue(header.performClick())
		val dialog = getField<AlertDialog>(activity, "roomDetailsDialog")
		val view = dialog.findViewById<TextView>(android.R.id.message)!!
		fun links() = (view.text as? Spanned)
			?.getSpans(0, view.text.length, URLSpan::class.java).orEmpty()
		val expected = "Canonical alias: $alias\nRoom ID: !room:example.org\n\nRead $url today"
		assertEquals(expected, view.text.toString())
		assertEquals(listOf(url), links().map { it.url })
		assertEquals(expected.lastIndexOf(url), (view.text as Spanned).getSpanStart(links()[0]))

		links()[0].onClick(view)
		activity.supportFragmentManager.executePendingTransactions()
		assertTrue(activity.supportFragmentManager.fragments.any { it is LinkDialogFragment })
		assertNull(shadowOf(activity).nextStartedActivity)

		assertTrue((links()[0] as ConnectorMessageLinks.WebUrlSpan).onLongClick(view))
		val inspect = getField<AlertDialog>(activity, "roomLinkDialog")
		assertEquals(url, inspect.findViewById<TextView>(android.R.id.message)!!.text.toString())
		assertNull(shadowOf(activity).nextStartedActivity)
		inspect.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals(url, clipText())

		dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals(alias, clipText())

		assertTrue(header.performClick())
		val rebound = getField<AlertDialog>(activity, "roomDetailsDialog")
		val plain = rebound.findViewById<TextView>(android.R.id.message)!!
		activity.bindRoomDetails("No links here", null)
		assertEquals("Room ID: !room:example.org\n\nNo links here", plain.text.toString())
		assertNull(plain.movementMethod)
		rebound.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals("!room:example.org", clipText())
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
	fun copyFileNameWritesExactSanitizedNameAndToastsOnlyBeforeAndroid13() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		fun clipText() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
		fun file(name: String?) = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$1",
			dateMillis = 1000L,
			isOutgoing = false,
			text = "body is not the name",
			type = ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(fileName = name),
		)

		ShadowToast.reset()
		activity.onCopyFileNameClicked(file("../dir\\re\u202Epo\u0007rt\u2066.pdf"), sdkInt = 32)
		assertEquals("report.pdf", clipText())
		assertEquals(
			activity.getString(R.string.connector_conversation_file_name_copied_toast),
			ShadowToast.getTextOfLatestToast(),
		)

		ShadowToast.reset()
		val longName = "a".repeat(300) + ".pdf"
		activity.onCopyFileNameClicked(file(longName), sdkInt = 33)
		assertEquals(ConnectorFileMetadataFormatter.sanitizeFileName(longName, ""), clipText())
		assertEquals(ConnectorFileMetadataFormatter.MAX_FILENAME_LENGTH, clipText()!!.length)
		assertNull(ShadowToast.getLatestToast())

		clipboard.setPrimaryClip(ClipData.newPlainText(null, "sentinel"))
		val rejected = listOf(
			file(null),
			file(" \u202E "),
			file("a.pdf").copy(type = ConnectorMessageType.PHOTO),
			file("a.pdf").copy(type = ConnectorMessageType.TEXT),
			file("a.pdf").copy(connectorSource = ConnectorSources.TELEGRAM),
		)
		rejected.forEach { activity.onCopyFileNameClicked(it, sdkInt = 32) }
		assertEquals("sentinel", clipText())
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

	private fun attachActivityForDownloads(
		downloader: ReadOnlyConnector,
		messages: List<ConnectorConversationMessageItem>,
	): ConnectorConversationActivity {
		val activity = attachActivityForDialogs()
		val list = BriarRecyclerView(activity)
		val layoutManager = LinearLayoutManager(activity).apply { stackFromEnd = true }
		list.setLayoutManager(layoutManager)
		list.setAdapter(getField<ConnectorConversationAdapter>(activity, "adapter"))
		setField(activity, "list", list)
		setField(activity, "layoutManager", layoutManager)
		setField(activity, "composeBar", FrameLayout(activity))
		setField(activity, "composeText", ConnectorComposeText(activity))
		setField(activity, "sendButton", Button(activity))
		setField(activity, "attachButton", ImageButton(activity))
		setField(activity, "fileButton", ImageButton(activity))
		setField(activity, "findBar", FrameLayout(activity))
		setField(activity, "findQuery", EditText(activity))
		setField(activity, "findCount", TextView(activity))
		setField(activity, "findPrevious", ImageButton(activity))
		setField(activity, "findNext", ImageButton(activity))
		setField(activity, "connector", downloader)
		setField(activity, "sourceName", ConnectorSources.MATRIX.displayName)
		setField(activity, "threadId", "!room:example.org")
		setField(activity, "messageState", ConnectorConversationMessageListState(messages = messages))
		activity.ioExecutor = Executor { it.run() }
		return activity
	}

	private fun fakeMatrixDownloader(
		fetched: MutableList<String>,
		failure: () -> FailureCause? = { null },
		onReconnect: () -> Unit = {},
	): ReadOnlyConnector =
		object : ReadOnlyConnector, ConnectorFileDownloader, ConnectorReconnectAction {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(emptyList())

			override fun downloadFile(
				threadId: String,
				messageId: String,
				attachment: ConnectorAttachmentMetadata,
				destinationDir: File,
				isCancelled: () -> Boolean,
			): ConnectorFileDownloader.DownloadResult {
				fetched.add(messageId)
				failure()?.let { return ConnectorFileDownloader.DownloadResult.Failure(it) }
				val size = attachment.size
				if (size == null || size <= 0L || size > ConnectorFileDownloader.MAX_FILE_BYTES) {
					return ConnectorFileDownloader.DownloadResult.Failure(
						ConnectorFileDownloader.FailureCause.OVERSIZE,
					)
				}
				destinationDir.mkdirs()
				val file = File(destinationDir, "downloaded.bin").apply { writeText("ok") }
				return ConnectorFileDownloader.DownloadResult.Success(file)
			}

			override fun prepareReconnect(navigationContext: ConnectorNavigationContext?) =
				object : ConnectorReconnectAction.PreparedReconnect {
					override val navigationContext = navigationContext
					override fun isCurrent() = true
					override fun reconnect() = true.also { onReconnect() }
				}
		}

	private fun matrixFileItem(
		id: String,
		fileName: String?,
		size: Long?,
		type: ConnectorMessageType = ConnectorMessageType.FILE,
	) = ConnectorConversationMessageItem(
		connectorSource = ConnectorSources.MATRIX,
		connectorThreadId = "!room:example.org",
		connectorMessageId = id,
		dateMillis = 1000L,
		isOutgoing = false,
		text = fileName ?: "",
		type = type,
		attachment = ConnectorAttachmentMetadata(
			fileName = fileName,
			mimeType = "application/octet-stream",
			size = size,
			uri = "mxc://example.org/$id",
		),
	)

	@Test
	fun smallAndExactTenMiBMatrixFilesStartDownloadDirectlyWithoutNotice() {
		val fetched = mutableListOf<String>()
		val small = matrixFileItem("\$small", "notes.txt", 512L)
		val boundary = matrixFileItem(
			"\$boundary",
			"ten.bin",
			ConnectorFileDownloader.MAX_FILE_BYTES,
		)
		val activity = attachActivityForDownloads(
			fakeMatrixDownloader(fetched),
			listOf(small, boundary),
		)

		activity.onFileClicked(small)
		ShadowLooper.idleMainLooper()
		assertNull(activity.activeDownloadNoticeDialog)
		assertEquals(listOf("\$small"), fetched)

		activity.onFileClicked(boundary)
		ShadowLooper.idleMainLooper()
		assertNull(activity.activeDownloadNoticeDialog)
		assertEquals(listOf("\$small", "\$boundary"), fetched)
		val states = getField<ConnectorConversationMessageListState>(activity, "messageState")
			.messages.map { it.downloadState }
		assertEquals(
			listOf(ConnectorDownloadState.DOWNLOADED, ConnectorDownloadState.DOWNLOADED),
			states,
		)
		activity.clearOwnedDownloads()
	}

	@Test
	fun thrownMatrixDownloadFailsCleansUpAndRetriesWhileCancelledStaysIdle() {
		val fetched = mutableListOf<String>()
		val delegate = fakeMatrixDownloader(fetched)
		val stagingDirs = mutableListOf<File>()
		var throwing = true
		val downloader = object :
			ReadOnlyConnector by delegate,
			ConnectorFileDownloader {
			override fun downloadFile(
				threadId: String,
				messageId: String,
				attachment: ConnectorAttachmentMetadata,
				destinationDir: File,
				isCancelled: () -> Boolean,
			): ConnectorFileDownloader.DownloadResult {
				stagingDirs.add(destinationDir)
				destinationDir.mkdirs()
				File(destinationDir, "partial.bin").writeText("part")
				if (throwing) throw IllegalStateException("synthetic")
				return (delegate as ConnectorFileDownloader).downloadFile(
					threadId,
					messageId,
					attachment,
					destinationDir,
					isCancelled,
				)
			}
		}
		val item = matrixFileItem("\$thrown", "notes.txt", 512L)
		val activity = attachActivityForDownloads(downloader, listOf(item))
		fun state() = getField<ConnectorConversationMessageListState>(activity, "messageState")
			.messages.single().downloadState

		activity.onFileClicked(item)
		ShadowLooper.idleMainLooper()
		assertEquals(ConnectorDownloadState.FAILED, state())
		assertFalse(stagingDirs.single().exists())
		assertTrue(activity.ownedDownloadDirs.isEmpty())

		throwing = false
		activity.onFileClicked(item)
		ShadowLooper.idleMainLooper()
		assertEquals(ConnectorDownloadState.DOWNLOADED, state())
		activity.clearOwnedDownloads()

		throwing = true
		val queued = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { queued.add(it) }
		setField(activity, "messageState", ConnectorConversationMessageListState(messages = listOf(item)))
		activity.onFileClicked(item)
		activity.onFileClicked(item)
		queued.single().run()
		ShadowLooper.idleMainLooper()
		assertEquals(ConnectorDownloadState.IDLE, state())
		assertFalse(stagingDirs.last().exists())
		assertTrue(activity.ownedDownloadDirs.isEmpty())
	}

	@Test
	fun matrixDownloadFailureCausesRetryCancelAndRoomSwitch() {
		val causes = listOf(
			FailureCause.LOGGED_OUT to R.string.connector_file_download_failed_logged_out,
			FailureCause.NETWORK_ERROR to R.string.connector_file_download_failed_network,
			FailureCause.NOT_FOUND to R.string.connector_file_download_failed_not_found,
			FailureCause.OVERSIZE to R.string.connector_file_download_failed_oversize,
		)
		var failure: FailureCause? = null
		val fetched = mutableListOf<String>()
		var reconnects = 0
		val items = listOf(
			matrixFileItem("\$f1", "report.pdf", 512L, ConnectorMessageType.FILE),
			matrixFileItem("\$p1", "photo.jpg", 512L, ConnectorMessageType.PHOTO),
		)
		val downloader = fakeMatrixDownloader(fetched, { failure }, { reconnects++ })
		val queued = mutableListOf<Runnable>()
		val activity = attachActivityForDownloads(downloader, items).apply {
			val listView = getField<BriarRecyclerView>(this, "list")
			FrameLayout(this).apply {
				id = android.R.id.content
				addView(listView)
			}
			connectorRegistry = object : ConnectorRegistry {
				override val connectors = listOf(downloader)
			}
			setField(this, "fileUpload", ConnectorFileUploadState())
			setField(this, "imageUpload", ConnectorImageUploadState())
			ioExecutor = Executor { queued.add(it) }
		}
		val rowView = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(rowView, onFileClicked = {})
		fun state() = getField<ConnectorConversationMessageListState>(activity, "messageState")
		fun msg(id: String) = state().messages.first { it.connectorMessageId == id }
		fun drain() {
			queued.removeAt(0).run()
			ShadowLooper.idleMainLooper()
		}
		fun switchRoom(roomId: String) {
			val intent = ConnectorConversationActivity.intent(activity, ConnectorSources.MATRIX_ID, roomId)
			activity.javaClass.getDeclaredMethod("onNewIntent", Intent::class.java)
				.apply { isAccessible = true }.invoke(activity, intent)
		}

		for ((cause, res) in causes) {
			failure = cause
			val expected = activity.getString(res)
			for (target in items) {
				val before = fetched.size
				activity.onFileClicked(target)
				drain()
				assertEquals(before + 1, fetched.size)
				val updated = msg(target.connectorMessageId)
				assertEquals(ConnectorDownloadState.FAILED, updated.downloadState)
				assertEquals(cause, updated.downloadFailureCause)
				holder.bind(updated)
				val rendered = if (target.type == ConnectorMessageType.FILE) {
					val desc = rowView.findViewById<View>(R.id.connectorFileLayout).contentDescription
					assertTrue(desc.contains(expected))
					rowView.findViewById<TextView>(R.id.connectorFileDetails).text
				} else {
					rowView.findViewById<TextView>(R.id.connectorMessageText).text
				}
				assertTrue(rendered.contains(expected))

				val view = activity.getDownloadFailedSnackbar()!!.view
				assertEquals(expected, view.findViewById<TextView>(MaterialR.id.snackbar_text).text)
				val action = view.findViewById<Button>(MaterialR.id.snackbar_action)
				if (cause == FailureCause.LOGGED_OUT) {
					assertEquals(View.VISIBLE, action.visibility)
					assertEquals(activity.getString(R.string.connector_reconnect), action.text.toString())
					val beforeReconnect = reconnects
					action.performClick()
					assertEquals(beforeReconnect + 1, reconnects)
					assertEquals(
						MatrixSetupActivity::class.java.name,
						shadowOf(activity).nextStartedActivity.component?.className,
					)
				} else {
					assertTrue(action.visibility != View.VISIBLE)
				}
			}
		}
		assertEquals(
			FailureCause.OVERSIZE,
			state().reconcile(items).messages.first().downloadFailureCause,
		)

		for (target in items) {
			failure = FailureCause.NETWORK_ERROR
			activity.onFileClicked(target)
			drain()
			assertNotNull(activity.getDownloadFailedSnackbar())
			failure = null
			activity.onFileClicked(target)
			assertNull(activity.getDownloadFailedSnackbar())
			assertEquals(ConnectorDownloadState.DOWNLOADING, msg(target.connectorMessageId).downloadState)
			assertNull(msg(target.connectorMessageId).downloadFailureCause)
			drain()
			assertEquals(ConnectorDownloadState.DOWNLOADED, msg(target.connectorMessageId).downloadState)
			assertNull(msg(target.connectorMessageId).downloadFailureCause)
			assertNull(activity.getDownloadFailedSnackbar())
		}
		activity.clearOwnedDownloads()

		val cancelItem = items.first()
		setField(activity, "messageState", ConnectorConversationMessageListState(listOf(cancelItem)))
		fun assertSilentIdle() {
			assertEquals(ConnectorDownloadState.IDLE, msg(cancelItem.connectorMessageId).downloadState)
			assertNull(msg(cancelItem.connectorMessageId).downloadFailureCause)
			assertNull(activity.getDownloadFailedSnackbar())
		}
		failure = FailureCause.CANCELLED
		activity.onFileClicked(cancelItem)
		drain()
		assertSilentIdle()

		failure = FailureCause.NETWORK_ERROR
		activity.onFileClicked(cancelItem)
		activity.onFileClicked(cancelItem)
		drain()
		assertSilentIdle()

		activity.onFileClicked(cancelItem)
		drain()
		assertNotNull(activity.getDownloadFailedSnackbar())
		switchRoom("!other:example.org")
		assertNull(activity.getDownloadFailedSnackbar())

		val other = cancelItem.copy(connectorThreadId = "!other:example.org", connectorMessageId = "\$f2")
		setField(activity, "messageState", ConnectorConversationMessageListState(listOf(other)))
		failure = FailureCause.LOGGED_OUT
		queued.clear()
		activity.onFileClicked(other)
		switchRoom("!third:example.org")
		drain()
		assertNull(activity.getDownloadFailedSnackbar())
		assertTrue(activity.ownedDownloadDirs.isEmpty())
	}

	@Test
	fun thrownDecryptionRetryReportsUnavailableOnceAndStaysQuietAfterLeavingRoom() {
		var calls = 0
		val delegate = fakeMatrixDownloader(mutableListOf())
		val retry = object : ReadOnlyConnector by delegate, ConnectorDecryptionRetry {
			override fun retryDecryption(threadId: String, sessionId: String): Boolean {
				calls++
				throw IllegalStateException("synthetic")
			}
		}
		val activity = attachActivityForDownloads(retry, emptyList())
		activity.javaClass.getDeclaredMethod("configureDecryptionRetry").apply {
			isAccessible = true
		}.invoke(activity)
		val click = checkNotNull(
			getField<ConnectorConversationAdapter>(activity, "adapter").onDecryptClicked,
		)
		val item = matrixFileItem(
			"\$locked",
			null,
			null,
			type = ConnectorMessageType.UNDECRYPTABLE,
		).copy(decryptionSessionId = "session")
		val queued = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { queued.add(it) }
		ShadowToast.reset()

		click(item)
		queued.removeAt(0).run()
		ShadowLooper.idleMainLooper()
		assertEquals(1, ShadowToast.shownToastCount())
		assertEquals(
			activity.getString(R.string.connector_decrypt_unavailable),
			ShadowToast.getTextOfLatestToast(),
		)

		ShadowToast.reset()
		click(item)
		setField(activity, "threadId", "!other:example.org")
		queued.removeAt(0).run()
		ShadowLooper.idleMainLooper()
		assertEquals(2, calls)
		assertEquals(0, ShadowToast.shownToastCount())
	}

	@Test
	fun unknownAndNonPositiveSizeMatrixFilesShowNoticeWithoutDownloadOrFetch() {
		val fetched = mutableListOf<String>()
		val unknown = matrixFileItem("\$unknown", "../secret/\u202ereport\n.pdf", null)
		val zeroSized = matrixFileItem("\$zero", "   ", 0L)
		val negativeSized = matrixFileItem("\$neg", null, -5L, type = ConnectorMessageType.PHOTO)
		val activity = attachActivityForDownloads(
			fakeMatrixDownloader(fetched),
			listOf(unknown, zeroSized, negativeSized),
		)

		activity.onFileClicked(unknown)
		ShadowLooper.idleMainLooper()
		val dialog = activity.activeDownloadNoticeDialog!!
		assertTrue(dialog.isShowing)
		assertEquals(
			activity.getString(R.string.connector_download_blocked_title),
			dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)!!.text.toString(),
		)
		assertEquals(
			activity.getString(
				R.string.connector_download_blocked_unknown_size_message,
				"report.pdf",
			),
			dialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
		)
		val okButton = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
		assertEquals(activity.getString(android.R.string.ok), okButton.text.toString())
		assertEquals(View.GONE, dialog.getButton(DialogInterface.BUTTON_NEGATIVE).visibility)
		assertEquals(View.GONE, dialog.getButton(DialogInterface.BUTTON_NEUTRAL).visibility)
		assertTrue(fetched.isEmpty())

		okButton.performClick()
		ShadowLooper.idleMainLooper()
		assertFalse(dialog.isShowing)
		assertNull(activity.activeDownloadNoticeDialog)
		assertTrue(fetched.isEmpty())
		val state = getField<ConnectorConversationMessageListState>(activity, "messageState")
			.messages.first()
		assertNull(state.downloadState)

		activity.onFileClicked(zeroSized)
		ShadowLooper.idleMainLooper()
		val zeroDialog = activity.activeDownloadNoticeDialog!!
		assertEquals(
			activity.getString(
				R.string.connector_download_blocked_unknown_size_message,
				activity.getString(R.string.connector_message_file),
			),
			zeroDialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
		)
		zeroDialog.cancel()
		ShadowLooper.idleMainLooper()
		assertNull(activity.activeDownloadNoticeDialog)
		assertTrue(fetched.isEmpty())

		activity.onFileClicked(negativeSized)
		ShadowLooper.idleMainLooper()
		val negDialog = activity.activeDownloadNoticeDialog!!
		assertEquals(
			activity.getString(
				R.string.connector_download_blocked_unknown_size_message,
				activity.getString(R.string.connector_message_photo),
			),
			negDialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
		)
		negDialog.dismiss()
		ShadowLooper.idleMainLooper()
		assertTrue(fetched.isEmpty())
	}

	@Test
	fun largeMatrixFileAboveTenMiBShowsSizeNoticeWithoutDownloadOrFetch() {
		val fetched = mutableListOf<String>()
		val largeSize = ConnectorFileDownloader.MAX_FILE_BYTES + 1L
		val large = matrixFileItem("\$large", "archive.zip", largeSize)
		val activity = attachActivityForDownloads(fakeMatrixDownloader(fetched), listOf(large))

		activity.onFileClicked(large)
		ShadowLooper.idleMainLooper()
		val dialog = activity.activeDownloadNoticeDialog!!
		assertTrue(dialog.isShowing)
		assertEquals(
			activity.getString(R.string.connector_download_blocked_title),
			dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)!!.text.toString(),
		)
		val expectedSize = ConnectorFileMetadataFormatter.formatFileSize(activity, largeSize)!!
		assertEquals(
			activity.getString(
				R.string.connector_download_blocked_large_message,
				"archive.zip",
				expectedSize,
			),
			dialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
		)
		val okButton = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
		assertEquals(activity.getString(android.R.string.ok), okButton.text.toString())
		assertEquals(View.GONE, dialog.getButton(DialogInterface.BUTTON_NEGATIVE).visibility)
		assertEquals(View.GONE, dialog.getButton(DialogInterface.BUTTON_NEUTRAL).visibility)
		assertTrue(fetched.isEmpty())

		okButton.performClick()
		ShadowLooper.idleMainLooper()
		assertFalse(dialog.isShowing)
		assertNull(activity.activeDownloadNoticeDialog)
		assertTrue(fetched.isEmpty())
		val state = getField<ConnectorConversationMessageListState>(activity, "messageState")
			.messages.single()
		assertNull(state.downloadState)
	}

	@Test
	fun downloadBlockedNoticeIgnoresFinishingActivity() {
		val fetched = mutableListOf<String>()
		val large = matrixFileItem(
			"\$gone",
			"video.mp4",
			ConnectorFileDownloader.MAX_FILE_BYTES + 1024L,
		)
		val activity = attachActivityForDownloads(fakeMatrixDownloader(fetched), listOf(large))

		activity.finish()
		activity.onFileClicked(large)
		ShadowLooper.idleMainLooper()
		assertNull(activity.activeDownloadNoticeDialog)
		assertTrue(fetched.isEmpty())
	}

	private fun matrixMessage(
		id: String,
		seconds: Int,
		text: String = "msg-$id",
		isOutgoing: Boolean = false,
		isHighlighted: Boolean = false,
		type: ConnectorMessageType = ConnectorMessageType.TEXT,
	) = ConnectorMessage(
		source = ConnectorSources.MATRIX,
		threadId = "!room:example.org",
		messageId = id,
		dateSeconds = seconds,
		isOutgoing = isOutgoing,
		text = text,
		sourceMessageOrder = seconds.toLong(),
		type = type,
		isHighlighted = isHighlighted,
	)

	private fun awaitAdapterRows(
		adapter: ConnectorConversationAdapter,
		predicate: (List<ConnectorConversationRow>) -> Boolean,
	) {
		val deadline = System.currentTimeMillis() + 5_000L
		while (!predicate(adapter.currentList) && System.currentTimeMillis() < deadline) {
			ShadowLooper.idleMainLooper()
			Thread.sleep(10)
		}
		ShadowLooper.idleMainLooper()
		assertTrue("Adapter rows did not commit expected state", predicate(adapter.currentList))
	}

	@Test
	fun removeFailedMessageSkipsRetryInFlightAndSurvivesRefresh() {
		val connector = SyntheticMatrixReplyConnector(
			{ listOf(matrixMessage("\$server", 1_700_000_000)) },
			sendResult = false,
		)
		val activity = attachActivityForDownloads(connector, emptyList())
		setField(activity, "textSender", connector)
		var state = ConnectorConversationMessageListState()
		for (text in listOf("first", "second")) {
			state = state.beginTextSend(ConnectorSources.MATRIX, "!room:example.org", text)
			state = state.completeSend(state.localEchoes.last().item.stableId, false)
		}
		setField(activity, "messageState", state)
		val (first, second) = state.messages
		val queued = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { queued.add(it) }
		fun messageState() = getField<ConnectorConversationMessageListState>(activity, "messageState")

		activity.onRetrySendClicked(first)
		activity.onRemoveFailedClicked(first)
		assertEquals(2, messageState().localEchoes.size)
		queued.removeAt(0).run()
		ShadowLooper.idleMainLooper()

		activity.onRemoveFailedClicked(first)
		assertTrue(queued.isEmpty())
		assertEquals(listOf("!room:example.org" to "first"), connector.sentTexts)
		activity.ioExecutor = Executor { it.run() }
		activity.retryRefresh()
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>()
				.map { it.item.text } == listOf("msg-\$server", second.text)
		}
		assertEquals(listOf(second.stableId), messageState().localEchoes.map { it.item.stableId })
	}

	@Test
	fun exactTimesMenuItemTogglesAdapterForMatrixRoom() {
		val connector = object : ReadOnlyConnector {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(emptyList())
		}
		val activity = attachActivityForDownloads(connector, emptyList())
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		val menu = MenuBuilder(activity)
		activity.onCreateOptionsMenu(menu)
		val item = (0 until menu.size())
			.map { menu.getItem(it) }
			.single { it.title == activity.getString(R.string.connector_show_exact_times) }
			as MenuItemImpl
		activity.onPrepareOptionsMenu(menu)
		assertTrue(item.isVisible)
		assertFalse(item.isChecked)

		assertTrue(item.invoke())
		assertTrue(adapter.showExactTimes)
		assertTrue(item.isChecked)

		assertTrue(item.invoke())
		assertFalse(adapter.showExactTimes)
		assertFalse(item.isChecked)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun exactTimesChoiceSurvivesReopenAndRoomSwitchUntilToggledOff() {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		val connector = object : ReadOnlyConnector {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(emptyList())
		}
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		fun intent(room: String) = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, room)
		fun open(room: String) = Robolectric
			.buildActivity(ConnectorConversationActivity::class.java, intent(room))
			.also {
				it.get().setTheme(R.style.BriarTheme)
				it.create().start().resume().visible()
			}
		fun shown(activity: ConnectorConversationActivity) =
			getField<ConnectorConversationAdapter>(activity, "adapter").showExactTimes
		fun toggle(activity: ConnectorConversationActivity) {
			val menu = MenuBuilder(activity)
			activity.onCreateOptionsMenu(menu)
			val title = activity.getString(R.string.connector_show_exact_times)
			val item = (0 until menu.size()).map { menu.getItem(it) }.single { it.title == title }
			assertTrue((item as MenuItemImpl).invoke())
		}

		val first = open("!first:example.org")
		assertFalse(shown(first.get()))
		toggle(first.get())
		val stored = PreferenceManager.getDefaultSharedPreferences(app)
		assertEquals(mapOf("connector.EXACT_TIMES" to true), stored.all)
		assertTrue(first.get().getPreferences(Context.MODE_PRIVATE).all.isEmpty())
		first.pause().stop().destroy()

		val reopened = open("!first:example.org")
		assertTrue(shown(reopened.get()))
		reopened.newIntent(intent("!second:example.org"))
		assertTrue(shown(reopened.get()))
		reopened.pause().stop().destroy()

		val other = open("!second:example.org")
		assertTrue(shown(other.get()))
		toggle(other.get())
		assertEquals(mapOf("connector.EXACT_TIMES" to false), stored.all)
		other.pause().stop().destroy()

		val afterToggleOff = open("!first:example.org")
		assertFalse(shown(afterToggleOff.get()))
		toggle(afterToggleOff.get())
		assertTrue(shown(afterToggleOff.get()))
		afterToggleOff.pause().stop().destroy()

		assertTrue(stored.edit().clear().commit())
		val afterClear = open("!first:example.org")
		assertFalse(shown(afterClear.get()))
		afterClear.pause().stop().destroy()
	}

	@Test
	fun jumpToMentionSkipsOrdinaryMessagesAndWrapsAcrossTwoMentionsAfterRefresh() {
		val currentMessages = mutableListOf(
			matrixMessage("\$ord1", 1_700_000_010, "ordinary 1"),
			matrixMessage("\$m1", 1_700_000_020, "@me first mention", isHighlighted = true),
			matrixMessage(
				"\$out",
				1_700_000_030,
				"own highlighted",
				isOutgoing = true,
				isHighlighted = true,
			),
			matrixMessage(
				"\$del",
				1_700_000_040,
				"deleted highlighted",
				isHighlighted = true,
				type = ConnectorMessageType.DELETED,
			),
			matrixMessage("\$ord2", 1_700_000_050, "ordinary 2"),
			matrixMessage("\$m2", 1_700_000_060, "@me second mention", isHighlighted = true),
			matrixMessage("\$ord3", 1_700_000_070, "ordinary 3"),
		)
		val connector = object : ReadOnlyConnector {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(currentMessages.toList())
		}
		val activity = attachActivityForDownloads(connector, emptyList())
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		val list = getField<BriarRecyclerView>(activity, "list")
		val scrolledTo = mutableListOf<Int>()
		val recordingLayoutManager = object : LinearLayoutManager(activity) {
			override fun scrollToPosition(position: Int) {
				scrolledTo.add(position)
				super.scrollToPosition(position)
			}
		}.apply { stackFromEnd = true }
		list.setLayoutManager(recordingLayoutManager)
		setField(activity, "layoutManager", recordingLayoutManager)

		val menu = MenuBuilder(activity)
		activity.onCreateOptionsMenu(menu)
		val mentionMenuItem = (0 until menu.size())
			.map { menu.getItem(it) }
			.single { it.title == activity.getString(R.string.connector_jump_to_mention) }
			as MenuItemImpl

		activity.onPrepareOptionsMenu(menu)
		assertFalse(mentionMenuItem.isVisible)

		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == currentMessages.size
		}
		activity.onPrepareOptionsMenu(menu)
		assertTrue(mentionMenuItem.isVisible)

		val initialRows = adapter.currentList
		val initialFirstIndex = initialRows.indexOfFirst {
			(it as? ConnectorConversationRow.Message)?.item?.connectorMessageId == "\$m1"
		}
		assertTrue(initialFirstIndex > 0)

		// First click jumps to first loaded mention with no wrap feedback.
		scrolledTo.clear()
		ShadowToast.reset()
		assertTrue(mentionMenuItem.invoke())
		assertEquals(listOf(initialFirstIndex), scrolledTo)
		assertNull(ShadowToast.getLatestToast())

		// Refresh inserts earlier and later ordinary messages, shifting both mention positions.
		currentMessages.add(0, matrixMessage("\$older", 1_700_000_001, "older ordinary"))
		currentMessages.add(matrixMessage("\$newer", 1_700_000_080, "newer ordinary"))
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == currentMessages.size
		}
		val refreshedRows = adapter.currentList
		val shiftedFirstIndex = refreshedRows.indexOfFirst {
			(it as? ConnectorConversationRow.Message)?.item?.connectorMessageId == "\$m1"
		}
		val shiftedSecondIndex = refreshedRows.indexOfFirst {
			(it as? ConnectorConversationRow.Message)?.item?.connectorMessageId == "\$m2"
		}
		assertEquals(initialFirstIndex + 1, shiftedFirstIndex)
		assertTrue(shiftedSecondIndex > shiftedFirstIndex + 1)

		// Second click after refresh skips ordinary/outgoing/deleted rows to reach the second mention.
		scrolledTo.clear()
		ShadowToast.reset()
		assertTrue(mentionMenuItem.invoke())
		assertEquals(listOf(shiftedSecondIndex), scrolledTo)
		assertNull(ShadowToast.getLatestToast())

		// Third click wraps back to the first loaded mention at its shifted index with wrap feedback.
		scrolledTo.clear()
		ShadowToast.reset()
		assertTrue(mentionMenuItem.invoke())
		assertEquals(listOf(shiftedFirstIndex), scrolledTo)
		assertEquals(
			activity.getString(R.string.connector_jump_to_mention_wrapped),
			ShadowToast.getTextOfLatestToast(),
		)
	}

	@Test
	fun jumpToMentionHandlesSingleMentionRedactionTelegramAndFinishing() {
		val currentMessages = mutableListOf(
			matrixMessage("\$ord", 1_700_000_010, "ordinary"),
			matrixMessage("\$only", 1_700_000_020, "@me only mention", isHighlighted = true),
		)
		val matrixConnector = object : ReadOnlyConnector {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(currentMessages.toList())
		}
		val activity = attachActivityForDownloads(matrixConnector, emptyList())
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		val menu = MenuBuilder(activity)
		activity.onCreateOptionsMenu(menu)
		val mentionMenuItem = (0 until menu.size())
			.map { menu.getItem(it) }
			.single { it.title == activity.getString(R.string.connector_jump_to_mention) }

		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == 2
		}
		activity.onPrepareOptionsMenu(menu)
		assertTrue(mentionMenuItem.isVisible)

		val onlyIndex = adapter.currentList.indexOfFirst {
			(it as? ConnectorConversationRow.Message)?.item?.connectorMessageId == "\$only"
		}
		val jumps = mutableListOf<Int>()

		// Single mention: first jump does not wrap; second jump wraps with feedback.
		ShadowToast.reset()
		val first = activity.jumpToNextMention(scrollTo = { jumps.add(it) })!!
		assertFalse(first.wrapped)
		assertEquals(listOf(onlyIndex), jumps)
		assertNull(ShadowToast.getLatestToast())

		ShadowToast.reset()
		val second = activity.jumpToNextMention(scrollTo = { jumps.add(it) })!!
		assertTrue(second.wrapped)
		assertEquals(listOf(onlyIndex, onlyIndex), jumps)
		assertEquals(
			activity.getString(R.string.connector_jump_to_mention_wrapped),
			ShadowToast.getTextOfLatestToast(),
		)

		// Non-Matrix room hides the action and ignores direct mention jumps.
		val telegramConnector = object : ReadOnlyConnector {
			override val source = ConnectorSources.TELEGRAM
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(emptyList())
		}
		setField(activity, "connector", telegramConnector)
		activity.onPrepareOptionsMenu(menu)
		assertFalse(mentionMenuItem.isVisible)
		assertNull(activity.jumpToNextMention(scrollTo = { jumps.add(it) }))

		// Redacting the only mention hides the menu item and shows empty feedback on direct call.
		setField(activity, "connector", matrixConnector)
		currentMessages[1] = currentMessages[1].copy(type = ConnectorMessageType.DELETED)
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>()
				.any { it.item.connectorMessageId == "\$only" && it.item.type == ConnectorMessageType.DELETED }
		}
		activity.onPrepareOptionsMenu(menu)
		assertFalse(mentionMenuItem.isVisible)
		ShadowToast.reset()
		assertNull(activity.jumpToNextMention(scrollTo = { jumps.add(it) }))
		assertEquals(
			activity.getString(R.string.connector_no_loaded_mentions),
			ShadowToast.getTextOfLatestToast(),
		)

		// Finishing activity ignores mention jump without toast or scroll.
		currentMessages[1] = matrixMessage(
			"\$restored",
			1_700_000_030,
			"@me again",
			isHighlighted = true,
		)
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>()
				.any { it.item.connectorMessageId == "\$restored" }
		}
		ShadowToast.reset()
		activity.finish()
		assertNull(activity.jumpToNextMention(scrollTo = { jumps.add(it) }))
		assertEquals(2, jumps.size)
		assertNull(ShadowToast.getLatestToast())
	}

	private class SyntheticMatrixReplyConnector(
		private val currentMessages: () -> List<ConnectorMessage>,
		var sendResult: Boolean = true,
	) : ReadOnlyConnector,
		ConnectorTextSender,
		ConnectorReplySender {
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(currentMessages())

		val sentTexts = mutableListOf<Pair<String, String>>()
		val sentReplies = mutableListOf<Triple<String, String, String>>()

		override fun sendText(threadId: String, text: String): Boolean {
			sentTexts.add(threadId to text)
			return sendResult
		}

		override fun sendReply(threadId: String, replyToMessageId: String, text: String): Boolean {
			sentReplies.add(Triple(threadId, replyToMessageId, text))
			return sendResult
		}
	}

	private lateinit var activity: ConnectorConversationActivity
	private lateinit var list: RecyclerView

	private fun openSwipeTimeline(messages: List<ConnectorMessage>, unread: String? = null) {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors)
			.thenReturn(listOf(SyntheticMatrixReplyConnector({ messages })))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, ROOM)
		val state = unread?.let {
			Bundle().apply {
				putBoolean("unreadCaptured", true)
				putString("unreadAnchor", "matrix:$ROOM:$it")
			}
		}
		val controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		activity = controller.get()
		activity.setTheme(R.style.BriarTheme)
		controller.create(state).start().resume().visible()
		list = activity.findViewById<BriarRecyclerView>(R.id.connectorConversationList).recyclerView
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		awaitAdapterRows(adapter) { it.isNotEmpty() }
		layOut()
	}

	private fun layOut() {
		ShadowLooper.idleMainLooper()
		list.measure(exactly(WIDTH), exactly(HEIGHT))
		list.layout(0, 0, WIDTH, HEIGHT)
		ShadowLooper.idleMainLooper()
	}

	private fun exactly(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)

	private fun rowOf(id: String): View = (0 until list.childCount).map(list::getChildAt).first {
		val row = adapterRows()[list.getChildAdapterPosition(it)]
		(row as? ConnectorConversationRow.Message)?.item?.connectorMessageId == id
	}

	private fun adapterRows() = getField<ConnectorConversationAdapter>(activity, "adapter").currentList

	/** Robolectric's draw skips item decorations, which is where the dragged row is moved. */
	private fun draw() {
		callInstanceMethod<Unit>(list, "onDraw", from(Canvas::class.java, Canvas()))
	}

	/** Drags from the middle of [row], drawing each frame, and finishes with [end]. */
	private fun drag(row: View, dx: Float, dy: Float = 0f, end: Int = MotionEvent.ACTION_UP) {
		val down = SystemClock.uptimeMillis()
		val x = WIDTH / 2f
		val y = (row.top + row.bottom) / 2f
		fun send(action: Int, fraction: Float) {
			val time = SystemClock.uptimeMillis()
			val event = MotionEvent.obtain(down, time, action, x + dx * fraction, y + dy * fraction, 0)
			list.dispatchTouchEvent(event)
			event.recycle()
			draw()
		}
		send(MotionEvent.ACTION_DOWN, 0f)
		for (step in 1..10) send(MotionEvent.ACTION_MOVE, step / 10f)
		send(end, 1f)
		ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
		draw()
	}

	private fun reply(): ConnectorReplyTarget? = getField(activity, "replyTarget")

	@Test
	@Config(application = LifecycleApplication::class)
	fun startToEndSwipeSelectsTheRowAndSpringsItBack() {
		openSwipeTimeline(
			listOf(matrixMessage("\$a", 1_700_000_000), matrixMessage("\$b", 1_700_000_060)),
		)
		val row = rowOf("\$a")

		drag(row, -WIDTH * 0.6f) // end-to-start
		assertNull(reply())
		drag(row, WIDTH * 0.1f) // too short
		assertNull(reply())
		drag(row, WIDTH * 0.6f, end = MotionEvent.ACTION_CANCEL)
		assertNull(reply())

		drag(row, WIDTH * 0.9f)
		assertEquals("\$a", reply()?.messageId)
		assertEquals(
			View.VISIBLE,
			activity.findViewById<View>(R.id.connectorConversationReplyBar).visibility,
		)
		assertEquals(0f, row.translationX, 0f)
		assertNotNull(rowOf("\$a").parent)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun rightToLeftLayoutSwipesTheOtherWay() {
		openSwipeTimeline(listOf(matrixMessage("\$a", 1_700_000_000)))
		list.layoutDirection = View.LAYOUT_DIRECTION_RTL
		layOut()

		drag(rowOf("\$a"), WIDTH * 0.6f)
		assertNull(reply())
		drag(rowOf("\$a"), -WIDTH * 0.6f)
		assertEquals("\$a", reply()?.messageId)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun separatorsDeletedRowsAndSendInFlightDoNotSwipe() {
		val gone = matrixMessage("\$gone", 1_700_090_000, type = ConnectorMessageType.DELETED)
		openSwipeTimeline(listOf(matrixMessage("\$a", 1_700_000_000), gone), unread = "\$gone")
		val separators = (0 until list.childCount).map(list::getChildAt).filter {
			adapterRows()[list.getChildAdapterPosition(it)] !is ConnectorConversationRow.Message
		}
		assertTrue(adapterRows().contains(ConnectorConversationRow.NewMessages))
		assertTrue(separators.size >= 2)

		for (row in separators + rowOf("\$gone")) {
			drag(row, WIDTH * 0.6f)
			assertNull(reply())
		}
		setField(activity, "sendInFlight", true)
		drag(rowOf("\$a"), WIDTH * 0.6f)
		assertNull(reply())
		assertEquals(0f, rowOf("\$a").translationX, 0f)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun verticalDragStillScrollsAndLongPressStillOpensTheMenu() {
		openSwipeTimeline((1..40).map { matrixMessage("\$m$it", 1_700_000_000 + it) })
		val before = list.computeVerticalScrollOffset()
		drag(list.getChildAt(list.childCount / 2), 0f, HEIGHT / 2f)
		assertNotEquals(before, list.computeVerticalScrollOffset())
		assertNull(reply())

		list.stopScroll()
		layOut()
		val row = list.getChildAt(list.childCount / 2)
		val down = SystemClock.uptimeMillis()
		val y = (row.top + row.bottom) / 2f
		list.dispatchTouchEvent(
			MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, WIDTH / 2f, y, 0),
		)
		ShadowLooper.idleMainLooper(
			ViewConfiguration.getLongPressTimeout() + 100L,
			TimeUnit.MILLISECONDS,
		)
		val holder = list.getChildViewHolder(row) as ConnectorConversationAdapter.MessageViewHolder
		assertNotNull(holder.latestPopupMenu)
	}

	private companion object {
		const val ROOM = "!room:example.org"
		const val WIDTH = 400
		const val HEIGHT = 800
	}

	private fun attachActivityForReplySwitching(
		connector: SyntheticMatrixReplyConnector,
	): Triple<ConnectorConversationActivity, View, TextView> {
		val activity = attachActivityForDownloads(connector, emptyList())
		val replyBar = FrameLayout(activity).apply { visibility = View.GONE }
		val replyPreview = TextView(activity)
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		adapter.onReplyClicked = activity::selectReplyTarget
		setField(activity, "textSender", connector)
		setField(activity, "replySender", connector)
		setField(activity, "replyBar", replyBar)
		setField(activity, "replyPreview", replyPreview)
		setField(activity, "typingIndicator", TextView(activity))
		return Triple(activity, replyBar, replyPreview)
	}

	@Test
	fun switchReplyTargetFromAnotherRowRetainsUnsentTextAndSendsOnlyNewTarget() {
		val currentMessages = mutableListOf(
			matrixMessage("\$msgA", 1_700_000_010, "First Matrix message"),
			matrixMessage("\$msgB", 1_700_000_020, "Second Matrix message"),
		)
		val connector = SyntheticMatrixReplyConnector({ currentMessages.toList() })
		val (activity, replyBar, replyPreview) = attachActivityForReplySwitching(connector)
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		val composeText = getField<EditText>(activity, "composeText")
		val composeBar = getField<View>(activity, "composeBar")
		composeBar.visibility = View.VISIBLE

		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == 2
		}

		val parent = FrameLayout(activity)
		val indexA = adapter.currentList.indexOfFirst {
			(it as? ConnectorConversationRow.Message)?.item?.connectorMessageId == "\$msgA"
		}
		val indexB = adapter.currentList.indexOfFirst {
			(it as? ConnectorConversationRow.Message)?.item?.connectorMessageId == "\$msgB"
		}
		val holderA = adapter.onCreateViewHolder(
			parent,
			adapter.getItemViewType(indexA),
		) as ConnectorConversationAdapter.MessageViewHolder
		val holderB = adapter.onCreateViewHolder(
			parent,
			adapter.getItemViewType(indexB),
		) as ConnectorConversationAdapter.MessageViewHolder
		parent.addView(holderA.itemView)
		parent.addView(holderB.itemView)
		adapter.onBindViewHolder(holderA, indexA)
		adapter.onBindViewHolder(holderB, indexB)

		ShadowToast.reset()
		assertTrue(holderA.itemView.performLongClick())
		assertTrue(
			holderA.latestPopupMenu!!.menu.performIdentifierAction(
				ConnectorConversationAdapter.MessageViewHolder.ACTION_REPLY,
				0,
			),
		)
		assertEquals(
			"\$msgA",
			getField<ConnectorReplyTarget?>(activity, "replyTarget")?.messageId,
		)
		assertEquals(View.VISIBLE, replyBar.visibility)
		assertEquals(
			activity.getString(R.string.connector_conversation_replying_to, "First Matrix message"),
			replyPreview.text.toString(),
		)
		assertNull(ShadowToast.getLatestToast())

		composeText.setText("Draft response text")
		composeText.setSelection(5)

		ShadowToast.reset()
		assertTrue(holderB.itemView.performLongClick())
		assertTrue(
			holderB.latestPopupMenu!!.menu.performIdentifierAction(
				ConnectorConversationAdapter.MessageViewHolder.ACTION_REPLY,
				0,
			),
		)
		assertEquals(
			"\$msgB",
			getField<ConnectorReplyTarget?>(activity, "replyTarget")?.messageId,
		)
		assertEquals(View.VISIBLE, replyBar.visibility)
		assertEquals(
			activity.getString(R.string.connector_conversation_replying_to, "Second Matrix message"),
			replyPreview.text.toString(),
		)
		assertEquals("Draft response text", composeText.text.toString())
		assertEquals(5, composeText.selectionStart)
		assertEquals(5, composeText.selectionEnd)
		assertEquals(
			activity.getString(R.string.connector_reply_target_switched),
			ShadowToast.getTextOfLatestToast(),
		)

		// Re-selecting the already active reply target keeps the draft without re-announcing a switch.
		ShadowToast.reset()
		assertTrue(holderB.itemView.performLongClick())
		assertTrue(
			holderB.latestPopupMenu!!.menu.performIdentifierAction(
				ConnectorConversationAdapter.MessageViewHolder.ACTION_REPLY,
				0,
			),
		)
		assertEquals("Draft response text", composeText.text.toString())
		assertNull(ShadowToast.getLatestToast())

		ConnectorConversationActivity::class.java
			.getDeclaredMethod("onSendClicked")
			.apply { isAccessible = true }
			.invoke(activity)
		ShadowLooper.idleMainLooper()

		assertEquals(
			listOf(Triple("!room:example.org", "\$msgB", "Draft response text")),
			connector.sentReplies,
		)
		assertTrue(connector.sentTexts.isEmpty())
		assertNull(getField<ConnectorReplyTarget?>(activity, "replyTarget"))
		assertEquals(View.GONE, replyBar.visibility)
		assertEquals("", replyPreview.text.toString())
		assertEquals("", composeText.text.toString())
	}

	@Test
	fun invalidReplySwitchKeepsTargetAndRefreshReconcilesEditedOrRedactedTarget() {
		val currentMessages = mutableListOf(
			matrixMessage("\$msgA", 1_700_000_010, "Original A"),
			matrixMessage("\$msgB", 1_700_000_020, "Original B"),
			matrixMessage("\$msgC", 1_700_000_030, "Original C"),
		)
		val connector = SyntheticMatrixReplyConnector({ currentMessages.toList() })
		val (activity, replyBar, replyPreview) = attachActivityForReplySwitching(connector)
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		val composeText = getField<EditText>(activity, "composeText")
		getField<View>(activity, "composeBar").visibility = View.VISIBLE

		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == 3
		}
		val loadedItems = adapter.currentList
			.filterIsInstance<ConnectorConversationRow.Message>()
			.map { it.item }
		val itemA = loadedItems.single { it.connectorMessageId == "\$msgA" }
		val itemB = loadedItems.single { it.connectorMessageId == "\$msgB" }
		val staleItemC = loadedItems.single { it.connectorMessageId == "\$msgC" }

		activity.selectReplyTarget(itemA)
		composeText.setText("Unsent reply text")
		ShadowToast.reset()
		activity.selectReplyTarget(itemB)
		assertEquals("\$msgB", getField<ConnectorReplyTarget?>(activity, "replyTarget")?.messageId)
		assertEquals(
			activity.getString(R.string.connector_reply_target_switched),
			ShadowToast.getTextOfLatestToast(),
		)

		// Redact C in loaded state, then verify stale/invalid switch attempts keep B and draft text.
		currentMessages[2] = currentMessages[2].copy(type = ConnectorMessageType.DELETED)
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>()
				.any { it.item.connectorMessageId == "\$msgC" && it.item.type == ConnectorMessageType.DELETED }
		}

		for (invalid in listOf(
			staleItemC,
			itemA.copy(type = ConnectorMessageType.DELETED),
			itemA.copy(localEchoStatus = ConnectorLocalEchoStatus.FAILED),
			itemA.copy(connectorThreadId = "!other:example.org"),
			itemA.copy(connectorSource = ConnectorSources.TELEGRAM),
		)) {
			ShadowToast.reset()
			activity.selectReplyTarget(invalid)
			assertEquals("\$msgB", getField<ConnectorReplyTarget?>(activity, "replyTarget")?.messageId)
			assertEquals("Unsent reply text", composeText.text.toString())
			assertNull(ShadowToast.getLatestToast())
		}

		setField(activity, "sendInFlight", true)
		ShadowToast.reset()
		activity.selectReplyTarget(itemA)
		assertEquals("\$msgB", getField<ConnectorReplyTarget?>(activity, "replyTarget")?.messageId)
		assertNull(ShadowToast.getLatestToast())
		setField(activity, "sendInFlight", false)

		// Refresh editing B and redacting old target A updates B's preview without clearing draft or toast.
		ShadowToast.reset()
		currentMessages[0] = currentMessages[0].copy(type = ConnectorMessageType.DELETED)
		currentMessages[1] = currentMessages[1].copy(text = "Edited B")
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>()
				.any { it.item.connectorMessageId == "\$msgB" && it.item.text == "Edited B" }
		}
		assertEquals("\$msgB", getField<ConnectorReplyTarget?>(activity, "replyTarget")?.messageId)
		assertEquals(
			activity.getString(R.string.connector_conversation_replying_to, "Edited B"),
			replyPreview.text.toString(),
		)
		assertEquals("Unsent reply text", composeText.text.toString())
		assertNull(ShadowToast.getLatestToast())

		// Refresh redacting active target B clears the reply bar while retaining unsent text.
		currentMessages[1] = currentMessages[1].copy(type = ConnectorMessageType.DELETED)
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>()
				.any { it.item.connectorMessageId == "\$msgB" && it.item.type == ConnectorMessageType.DELETED }
		}
		assertNull(getField<ConnectorReplyTarget?>(activity, "replyTarget"))
		assertEquals(View.GONE, replyBar.visibility)
		assertEquals("Unsent reply text", composeText.text.toString())

		// Finishing activity ignores new reply selections.
		val freshD = matrixMessage("\$msgD", 1_700_000_040, "Fresh D")
		currentMessages.add(freshD)
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>()
				.any { it.item.connectorMessageId == "\$msgD" }
		}
		val itemD = adapter.currentList
			.filterIsInstance<ConnectorConversationRow.Message>()
			.single { it.item.connectorMessageId == "\$msgD" }
			.item
		activity.finish()
		activity.selectReplyTarget(itemD)
		assertNull(getField<ConnectorReplyTarget?>(activity, "replyTarget"))
	}

	private fun cachedAttachmentFile(
		activity: ConnectorConversationActivity,
		subDirName: String,
		fileName: String,
		bytes: ByteArray = "safe content".toByteArray(),
	): File {
		val dir =
			File(File(activity.cacheDir, ConnectorConversationActivity.ATTACHMENTS_DIR_NAME), subDirName)
		dir.mkdirs()
		activity.ownedDownloadDirs.add(dir)
		return File(dir, fileName).apply { writeBytes(bytes) }
	}

	private fun registerViewerForFile(
		activity: ConnectorConversationActivity,
		file: File,
		mimeType: String,
	): android.net.Uri {
		val authority = "${activity.packageName}.connector.fileprovider"
		val uri = FileProvider.getUriForFile(activity, authority, file)
		val viewIntent = Intent(Intent.ACTION_VIEW).apply {
			setDataAndType(uri, mimeType)
			addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
		}
		val resolveInfo = ResolveInfo().apply {
			activityInfo = ActivityInfo().apply {
				packageName = "org.example.viewer"
				name = "org.example.viewer.OpenActivity"
			}
		}
		shadowOf(activity.packageManager).addResolveInfoForIntent(viewIntent, resolveInfo)
		return uri
	}

	@Test
	fun downloadedFilesMenuListsOnlyAvailableLoadedMatrixFilesAndRoutesThroughSafeOpen() {
		val fetched = mutableListOf<String>()
		val activity = attachActivityForDownloads(fakeMatrixDownloader(fetched), emptyList())
		val list = getField<BriarRecyclerView>(activity, "list")
		FrameLayout(activity).apply {
			id = android.R.id.content
			addView(list)
		}
		val menu = MenuBuilder(activity)
		activity.onCreateOptionsMenu(menu)
		val menuItem = (0 until menu.size())
			.map { menu.getItem(it) }
			.single { it.title == activity.getString(R.string.connector_downloaded_files) }
			as MenuItemImpl

		activity.onPrepareOptionsMenu(menu)
		assertFalse(menuItem.isVisible)

		val notesFile = cachedAttachmentFile(activity, "mx217_a", "notes.txt")
		val reportFile = cachedAttachmentFile(activity, "mx217_b", "report.pdf")
		val missingFile = File(File(activity.cacheDir, "matrix_attachments"), "missing.pdf")
		val photoFile = cachedAttachmentFile(activity, "mx217_photo", "pic.jpg")
		val elfFile = cachedAttachmentFile(
			activity,
			"mx217_elf",
			"disguised.txt",
			byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 0x02, 0x01),
		)

		val messages = listOf(
			matrixFileItem("\$notes", "notes.txt", 512L).copy(
				attachment = ConnectorAttachmentMetadata("notes.txt", "text/plain", 512L, "mxc://e/1"),
				downloadState = ConnectorDownloadState.DOWNLOADED,
				downloadedFile = notesFile,
			),
			matrixFileItem("\$idle", "idle.pdf", 256L).copy(
				downloadState = ConnectorDownloadState.IDLE,
			),
			matrixFileItem("\$missing", "missing.pdf", 256L).copy(
				downloadState = ConnectorDownloadState.DOWNLOADED,
				downloadedFile = missingFile,
			),
			matrixFileItem("\$photo", "pic.jpg", 256L, ConnectorMessageType.PHOTO).copy(
				downloadState = ConnectorDownloadState.DOWNLOADED,
				downloadedFile = photoFile,
			),
			matrixFileItem("\$otherRoom", "other.pdf", 256L).copy(
				connectorThreadId = "!other:example.org",
				downloadState = ConnectorDownloadState.DOWNLOADED,
				downloadedFile = notesFile,
			),
			matrixFileItem("\$elf", "disguised.txt", 64L).copy(
				attachment = ConnectorAttachmentMetadata("disguised.txt", "text/plain", 64L, "mxc://e/elf"),
				downloadState = ConnectorDownloadState.DOWNLOADED,
				downloadedFile = elfFile,
			),
			matrixFileItem("\$report", "../secret/\u202ereport\n.pdf", 2048L).copy(
				attachment = ConnectorAttachmentMetadata(
					"../secret/\u202ereport\n.pdf",
					"application/pdf",
					2048L,
					"mxc://e/2",
				),
				downloadState = ConnectorDownloadState.DOWNLOADED,
				downloadedFile = reportFile,
			),
		)
		setField(activity, "messageState", ConnectorConversationMessageListState(messages = messages))

		// Hidden for non-Matrix source even when messages exist.
		val telegramConnector = object : ReadOnlyConnector {
			override val source = ConnectorSources.TELEGRAM
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(emptyList())
		}
		val matrixConnector = getField<ReadOnlyConnector>(activity, "connector")
		setField(activity, "connector", telegramConnector)
		activity.onPrepareOptionsMenu(menu)
		assertFalse(menuItem.isVisible)
		setField(activity, "connector", matrixConnector)

		activity.onPrepareOptionsMenu(menu)
		assertTrue(menuItem.isVisible)

		val expectedPdfUri = registerViewerForFile(activity, reportFile, "application/pdf")
		val expectedNotesUri = registerViewerForFile(activity, notesFile, "text/plain")
		registerViewerForFile(activity, elfFile, "text/plain")

		assertTrue(menuItem.invoke())
		ShadowLooper.idleMainLooper()
		val dialog = activity.activeDownloadedFilesDialog!!
		assertTrue(dialog.isShowing)
		val listView = dialog.listView!!
		assertEquals(4, listView.count)
		val labels = (0 until listView.count).map { listView.adapter.getItem(it).toString() }
		assertTrue(labels[0].startsWith("report.pdf"))
		assertFalse(labels[0].contains(".."))
		assertTrue(labels[1].startsWith("disguised.txt"))
		assertTrue(labels[2].startsWith("pic.jpg"))
		assertTrue(labels[3].startsWith("notes.txt"))

		// Selecting the safe PDF routes through FileProvider chooser without fetching.
		shadowOf(activity).clearNextStartedActivities()
		listView.performItemClick(listView.getChildAt(0), 0, listView.adapter.getItemId(0))
		ShadowLooper.idleMainLooper()
		assertFalse(dialog.isShowing)
		assertNull(activity.activeDownloadedFilesDialog)
		val started = shadowOf(activity).nextStartedActivity
		assertNotNull(started)
		assertEquals(Intent.ACTION_CHOOSER, started.action)
		val inner = started.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
		assertEquals(Intent.ACTION_VIEW, inner.action)
		assertEquals("application/pdf", inner.type)
		assertEquals(expectedPdfUri, inner.data)
		assertTrue((inner.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
		assertTrue(fetched.isEmpty())

		// Selecting an ELF file disguised as text is blocked by safe open without launch or fetch.
		shadowOf(activity).clearNextStartedActivities()
		assertTrue(menuItem.invoke())
		ShadowLooper.idleMainLooper()
		val elfDialog = activity.activeDownloadedFilesDialog!!
		val elfList = elfDialog.listView!!
		elfList.performItemClick(elfList.getChildAt(1), 1, elfList.adapter.getItemId(1))
		ShadowLooper.idleMainLooper()
		assertNull(shadowOf(activity).nextStartedActivity)
		assertTrue(fetched.isEmpty())

		// The photo shifts notes.txt to the fourth row. It must still open its own file.
		assertTrue(menuItem.invoke())
		ShadowLooper.idleMainLooper()
		val notesList = activity.activeDownloadedFilesDialog!!.listView!!
		notesList.performItemClick(notesList.getChildAt(3), 3, notesList.adapter.getItemId(3))
		ShadowLooper.idleMainLooper()
		val chooser = shadowOf(activity).nextStartedActivity
		assertEquals(Intent.ACTION_CHOOSER, chooser.action)
		val notesIntent = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
		assertEquals(expectedNotesUri, notesIntent.data)
		assertTrue(fetched.isEmpty())

		activity.clearOwnedDownloads()
	}

	@Test
	fun downloadedFilesWithSameNameShowDateAndIncomingSenderAndOpenOwnFile() {
		val fetched = mutableListOf<String>()
		val activity = attachActivityForDownloads(fakeMatrixDownloader(fetched), emptyList())
		val day = 24L * 60L * 60L * 1000L
		val dates = listOf(400L * day, 800L * day, 1200L * day, 0L)
		val senders = listOf("Alice", "Bob\u202e\n", "Me", "  ")
		val files = dates.indices.map {
			cachedAttachmentFile(activity, "mx272_$it", "document.pdf")
		}
		val messages = dates.indices.map {
			matrixFileItem("\$doc$it", "document.pdf", 2048L).copy(
				dateMillis = dates[it],
				sender = senders[it],
				isOutgoing = it == 2,
				downloadState = ConnectorDownloadState.DOWNLOADED,
				downloadedFile = files[it],
			)
		}
		setField(activity, "messageState", ConnectorConversationMessageListState(messages = messages))
		val uris = files.map { registerViewerForFile(activity, it, "application/octet-stream") }

		activity.showDownloadedFiles()
		ShadowLooper.idleMainLooper()
		val adapter = activity.activeDownloadedFilesDialog!!.listView!!.adapter
		val labels = (0 until adapter.count).map { adapter.getItem(it).toString() }

		// Rows are newest-loaded first; unknown date and blank or own sender are omitted.
		val base = labels[0]
		assertTrue(base.startsWith("document.pdf"))
		fun labelWith(vararg parts: String) = parts.fold(base) { label, part ->
			activity.getString(R.string.connector_file_details, label, part)
		}
		assertEquals(
			listOf(
				base,
				labelWith(formatDate(activity, dates[2])),
				labelWith(formatDate(activity, dates[1]), "Bob"),
				labelWith(formatDate(activity, dates[0]), "Alice"),
			),
			labels,
		)
		assertEquals(4, labels.toSet().size)

		labels.indices.forEach { row ->
			shadowOf(activity).clearNextStartedActivities()
			activity.showDownloadedFiles()
			ShadowLooper.idleMainLooper()
			val list = activity.activeDownloadedFilesDialog!!.listView!!
			list.performItemClick(list.getChildAt(row), row, list.adapter.getItemId(row))
			ShadowLooper.idleMainLooper()
			val chooser = shadowOf(activity).nextStartedActivity
			val view = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
			assertEquals(uris[files.lastIndex - row], view.data)
		}
		assertTrue(fetched.isEmpty())

		activity.clearOwnedDownloads()
	}

	@Test
	fun downloadedFilesEvictedOrRedactedWhileOpenDoesNotLaunchOrFetch() {
		val fetched = mutableListOf<String>()
		val activity = attachActivityForDownloads(fakeMatrixDownloader(fetched), emptyList())
		val fileA = cachedAttachmentFile(activity, "mx217_evict_a", "alpha.txt")
		val fileB = cachedAttachmentFile(activity, "mx217_evict_b", "beta.txt")
		registerViewerForFile(activity, fileA, "text/plain")
		registerViewerForFile(activity, fileB, "text/plain")

		val itemA = matrixFileItem("\$alpha", "alpha.txt", 128L).copy(
			attachment = ConnectorAttachmentMetadata("alpha.txt", "text/plain", 128L, "mxc://e/a"),
			downloadState = ConnectorDownloadState.DOWNLOADED,
			downloadedFile = fileA,
		)
		val itemB = matrixFileItem("\$beta", "beta.txt", 128L).copy(
			attachment = ConnectorAttachmentMetadata("beta.txt", "text/plain", 128L, "mxc://e/b"),
			downloadState = ConnectorDownloadState.DOWNLOADED,
			downloadedFile = fileB,
		)
		setField(
			activity,
			"messageState",
			ConnectorConversationMessageListState(messages = listOf(itemA, itemB)),
		)

		activity.showDownloadedFiles()
		ShadowLooper.idleMainLooper()
		val dialog = activity.activeDownloadedFilesDialog!!
		assertTrue(dialog.isShowing)
		val listView = dialog.listView!!
		assertEquals(2, listView.count)
		assertTrue(listView.adapter.getItem(0).toString().startsWith("beta.txt"))

		// Evict beta.txt on disk while the dialog is still open, then select it.
		assertTrue(fileB.delete())
		ShadowToast.reset()
		shadowOf(activity).clearNextStartedActivities()
		listView.performItemClick(listView.getChildAt(0), 0, listView.adapter.getItemId(0))
		ShadowLooper.idleMainLooper()

		assertFalse(dialog.isShowing)
		assertNull(shadowOf(activity).nextStartedActivity)
		assertTrue(fetched.isEmpty())
		assertEquals(
			activity.getString(R.string.connector_downloaded_file_unavailable),
			ShadowToast.getTextOfLatestToast(),
		)
		val stateAfterEvict = getField<ConnectorConversationMessageListState>(activity, "messageState")
		val updatedB = stateAfterEvict.messages.single { it.connectorMessageId == "\$beta" }
		assertEquals(ConnectorDownloadState.IDLE, updatedB.downloadState)
		assertNull(updatedB.downloadedFile)

		// Reopening now lists only alpha.txt; redacting alpha while open also prevents launch/fetch.
		activity.showDownloadedFiles()
		ShadowLooper.idleMainLooper()
		val secondDialog = activity.activeDownloadedFilesDialog!!
		val secondList = secondDialog.listView!!
		assertEquals(1, secondList.count)
		assertTrue(secondList.adapter.getItem(0).toString().startsWith("alpha.txt"))

		val redactedState = markMessageDeleted(stateAfterEvict, itemA)
		setField(activity, "messageState", redactedState)
		ShadowToast.reset()
		shadowOf(activity).clearNextStartedActivities()
		secondList.performItemClick(secondList.getChildAt(0), 0, secondList.adapter.getItemId(0))
		ShadowLooper.idleMainLooper()

		assertNull(shadowOf(activity).nextStartedActivity)
		assertTrue(fetched.isEmpty())
		assertEquals(
			activity.getString(R.string.connector_downloaded_file_unavailable),
			ShadowToast.getTextOfLatestToast(),
		)

		// No downloaded files left shows empty toast without opening dialog.
		ShadowToast.reset()
		activity.showDownloadedFiles()
		ShadowLooper.idleMainLooper()
		assertNull(activity.activeDownloadedFilesDialog)
		assertEquals(
			activity.getString(R.string.connector_no_downloaded_files),
			ShadowToast.getTextOfLatestToast(),
		)
		assertTrue(fetched.isEmpty())

		activity.clearOwnedDownloads()
	}

	@Test
	fun copyQuoteFormatsVisibleAuthorAndMultilinePrefixesOnReceivedMatrixTextOnly() {
		val currentMessages = listOf(
			matrixMessage(
				"\$incoming",
				1_700_000_010,
				"First line\r\n\r\n> Prior quote\nLine four\u2028Line five",
			).copy(sender = "Alice\nFake\u202e"),
			matrixMessage("\$outgoing", 1_700_000_020, "My own reply").copy(
				isOutgoing = true,
				sender = "Me",
			),
			matrixMessage(
				"\$deleted",
				1_700_000_030,
				"Redacted body",
				type = ConnectorMessageType.DELETED,
			).copy(sender = "Alice"),
			matrixMessage(
				"\$photo",
				1_700_000_040,
				"Photo caption",
				type = ConnectorMessageType.PHOTO,
			).copy(sender = "Alice"),
		)
		val connector = object : ReadOnlyConnector {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(currentMessages)
		}
		val activity = attachActivityForDownloads(connector, emptyList())
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		adapter.onCopyQuoteClicked = { activity.onCopyQuoteClicked(it) }
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == currentMessages.size
		}

		fun bindHolder(messageId: String): ConnectorConversationAdapter.MessageViewHolder {
			val index = adapter.currentList.indexOfFirst {
				(it as? ConnectorConversationRow.Message)?.item?.connectorMessageId == messageId
			}
			val parent = FrameLayout(activity)
			val holder = adapter.onCreateViewHolder(
				parent,
				adapter.getItemViewType(index),
			) as ConnectorConversationAdapter.MessageViewHolder
			parent.addView(holder.itemView)
			adapter.onBindViewHolder(holder, index)
			return holder
		}

		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		ShadowLog.clear()
		ShadowToast.reset()
		val incomingHolder = bindHolder("\$incoming")
		assertTrue(incomingHolder.itemView.performLongClick())
		val incomingMenu = incomingHolder.latestPopupMenu!!.menu
		val quoteAction = incomingMenu.findItem(
			ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY_QUOTE,
		)
		assertNotNull(quoteAction)
		assertEquals(
			activity.getString(R.string.connector_conversation_copy_quote),
			quoteAction.title,
		)
		assertTrue(
			incomingMenu.performIdentifierAction(
				ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY_QUOTE,
				0,
			),
		)

		val expectedQuote = "> Alice Fake:\n> First line\n>\n> > Prior quote\n> Line four\n> Line five"
		assertEquals(expectedQuote, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
		val loggedSecret = ShadowLog.getLogs().any {
			it.msg.contains("First line") || it.msg.contains("Alice Fake")
		}
		assertFalse("Quoted message content must not be logged", loggedSecret)

		// Outgoing, redacted, and non-text rows must not offer Copy as quote.
		for (id in listOf("\$outgoing", "\$deleted", "\$photo")) {
			val holder = bindHolder(id)
			holder.latestPopupMenu = null
			holder.itemView.performLongClick()
			assertNull(
				holder.latestPopupMenu?.menu?.findItem(
					ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY_QUOTE,
				),
			)
		}
	}

	@Test
	fun copyQuoteHandlesAuthorlessBodySdkToastAndEditedReloadedTarget() {
		val currentMessages = mutableListOf(
			matrixMessage("\$authorless", 1_700_000_010, "Line A\nLine B").copy(sender = " \u202e\n"),
			matrixMessage("\$editable", 1_700_000_020, "Original body").copy(sender = "Bob"),
		)
		val connector = object : ReadOnlyConnector {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(currentMessages.toList())
		}
		val activity = attachActivityForDownloads(connector, emptyList())
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == 2
		}
		val loadedItems = adapter.currentList
			.filterIsInstance<ConnectorConversationRow.Message>()
			.map { it.item }
		val authorless = loadedItems.single { it.connectorMessageId == "\$authorless" }
		val staleEditable = loadedItems.single { it.connectorMessageId == "\$editable" }
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

		ShadowToast.reset()
		activity.onCopyQuoteClicked(authorless, sdkInt = 32)
		assertEquals("> Line A\n> Line B", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
		assertEquals(
			activity.getString(R.string.connector_quote_copied_toast),
			ShadowToast.getTextOfLatestToast(),
		)

		// Edit target in loaded state, then verify stale menu click quotes updated text and skips API 33+ toast.
		currentMessages[1] = currentMessages[1].copy(text = "Edited line 1\nEdited line 2")
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>()
				.any { it.item.connectorMessageId == "\$editable" && it.item.text.startsWith("Edited") }
		}
		ShadowToast.reset()
		activity.onCopyQuoteClicked(staleEditable, sdkInt = 33)
		assertEquals(
			"> Bob:\n> Edited line 1\n> Edited line 2",
			clipboard.primaryClip?.getItemAt(0)?.text?.toString(),
		)
		assertNull(ShadowToast.getLatestToast())
	}

	@Test
	fun copyQuoteRejectsRedactedAndInvalidTargetsWithoutChangingClipboard() {
		val currentMessages = mutableListOf(
			matrixMessage("\$target", 1_700_000_010, "Secret text").copy(sender = "Alice"),
		)
		val connector = object : ReadOnlyConnector {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(currentMessages.toList())
		}
		val activity = attachActivityForDownloads(connector, emptyList())
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>().size == 1
		}
		val staleTarget = adapter.currentList
			.filterIsInstance<ConnectorConversationRow.Message>()
			.single()
			.item

		// Redact target after the menu snapshot was captured.
		currentMessages[0] = currentMessages[0].copy(type = ConnectorMessageType.DELETED)
		activity.retryRefresh()
		awaitAdapterRows(adapter) { rows ->
			rows.filterIsInstance<ConnectorConversationRow.Message>()
				.any {
					it.item.connectorMessageId == "\$target" && it.item.type == ConnectorMessageType.DELETED
				}
		}

		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		clipboard.setPrimaryClip(ClipData.newPlainText(null, "sentinel"))

		val freshBase = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$other",
			dateMillis = 1_700_000_020_000L,
			isOutgoing = false,
			text = "Fresh text",
			type = ConnectorMessageType.TEXT,
			sender = "Alice",
		)
		val invalidTargets = listOf(
			staleTarget,
			freshBase.copy(type = ConnectorMessageType.DELETED),
			freshBase.copy(type = ConnectorMessageType.PHOTO),
			freshBase.copy(type = ConnectorMessageType.FILE),
			freshBase.copy(type = ConnectorMessageType.UNDECRYPTABLE),
			freshBase.copy(isOutgoing = true),
			freshBase.copy(localEchoStatus = ConnectorLocalEchoStatus.PENDING),
			freshBase.copy(text = "   \n  "),
			freshBase.copy(connectorThreadId = "!other:example.org"),
			freshBase.copy(connectorSource = ConnectorSources.TELEGRAM),
		)
		for (invalid in invalidTargets) {
			ShadowToast.reset()
			activity.onCopyQuoteClicked(invalid, sdkInt = 32)
			assertEquals("sentinel", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
			assertNull(ShadowToast.getLatestToast())
		}

		// Finishing activity ignores valid targets without changing clipboard.
		activity.finish()
		ShadowToast.reset()
		activity.onCopyQuoteClicked(freshBase, sdkInt = 32)
		assertEquals("sentinel", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
		assertNull(ShadowToast.getLatestToast())
	}

	@Test
	fun discardDraftNeedsConfirmationAndLeavesOtherRoomDraft() {
		val source = ConnectorSources.MATRIX_ID
		val room = "!room:example.org"
		val otherRoom = "!other:example.org"
		ConnectorDraftStore.clearAll()
		try {
			ConnectorDraftStore.setDraft(source, room, "Long unsent draft")
			ConnectorDraftStore.setDraft(source, otherRoom, "Other draft")
			val activity = attachActivityForDownloads(FakeQuickMuteConnector(), emptyList())
			activity.restoreDraft(null)
			val composeText = getField<EditText>(activity, "composeText")
			val menu = MenuBuilder(activity)
			activity.onCreateOptionsMenu(menu)
			val label = activity.getString(R.string.connector_discard_draft)
			val item = (0 until menu.size()).map(menu::getItem)
				.single { it.title == label } as MenuItemImpl
			activity.onPrepareOptionsMenu(menu)
			assertTrue(item.isVisible)

			assertTrue(item.invoke())
			activity.activeDiscardDraftDialog!!
				.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
			ShadowLooper.idleMainLooper()
			assertEquals("Long unsent draft", composeText.text.toString())
			assertEquals("Long unsent draft", ConnectorDraftStore.getDraft(source, room))

			assertTrue(item.invoke())
			activity.activeDiscardDraftDialog!!
				.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
			ShadowLooper.idleMainLooper()
			assertEquals("", composeText.text.toString())
			assertNull(ConnectorDraftStore.getDraft(source, room))
			val clearedMenu = MenuBuilder(activity)
			activity.onCreateOptionsMenu(clearedMenu)
			activity.onPrepareOptionsMenu(clearedMenu)
			val clearedItem = (0 until clearedMenu.size()).map(clearedMenu::getItem)
				.single { it.title == label } as MenuItemImpl
			assertFalse(clearedItem.isVisible)

			val reopened = attachActivityForDownloads(FakeQuickMuteConnector(), emptyList())
			val reopenedText = getField<EditText>(reopened, "composeText")
			reopened.restoreDraft(null)
			assertEquals("", reopenedText.text.toString())
			setField(reopened, "threadId", otherRoom)
			reopened.restoreDraft(null)
			assertEquals("Other draft", reopenedText.text.toString())
		} finally {
			ConnectorDraftStore.clearAll()
		}
	}

	private class FakeQuickMuteConnector(
		override val source: ConnectorSource = ConnectorSources.MATRIX,
		var enabled: Boolean = true,
		var authorized: Boolean = true,
		var sessionCurrent: Boolean = true,
		var muted: Boolean? = false,
	) : ReadOnlyConnector,
		ConnectorRoomNotifications {
		var prepareReturnsNull = false
		var failReads = false
		var nextWriteOverride: ((Boolean) -> Boolean?)? = null
		var readCalls = 0
		var writeCalls = 0

		override fun isEnabled() = enabled
		override fun isAuthorized() = authorized
		override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(emptyList())

		override fun prepareRoomNotifications(
			threadId: String,
		): ConnectorRoomNotifications.PreparedNotifications? = if (!authorized || prepareReturnsNull) {
			null
		} else {
			object : ConnectorRoomNotifications.PreparedNotifications {
				override fun isCurrent() = sessionCurrent && authorized
				override fun readMuted(): Boolean? {
					readCalls++
					check(!failReads) { "synthetic read failure" }
					return muted
				}

				override fun setMuted(muted: Boolean): Boolean? {
					writeCalls++
					nextWriteOverride?.let { override ->
						nextWriteOverride = null
						return override(muted)
					}
					this@FakeQuickMuteConnector.muted = muted
					return muted
				}
			}
		}
	}

	private fun openQuickMuteActivity(
		connector: FakeQuickMuteConnector,
		executor: Executor = Executor { it.run() },
	): Triple<ConnectorConversationActivity, MenuBuilder, MenuItemImpl> {
		val activity = attachActivityForDownloads(connector, emptyList())
		activity.ioExecutor = executor
		val menu = MenuBuilder(activity)
		activity.onCreateOptionsMenu(menu)
		val labels = setOf(
			activity.getString(R.string.connector_room_mute),
			activity.getString(R.string.connector_room_unmute),
		)
		val item = (0 until menu.size()).map(menu::getItem).single { it.title in labels } as MenuItemImpl
		return Triple(activity, menu, item)
	}

	private fun assertQuickMuteMenu(
		activity: ConnectorConversationActivity,
		menu: MenuBuilder,
		item: MenuItemImpl,
		title: String,
		enabled: Boolean = true,
	) {
		activity.onPrepareOptionsMenu(menu)
		assertTrue(item.isVisible)
		assertEquals(enabled, item.isEnabled)
		assertEquals(title, item.title)
	}

	@Test
	fun quickMuteRejectsWriteThenSucceedsAndPersistsMenuStateAfterReopening() {
		val connector = FakeQuickMuteConnector(muted = false)
		val pending = ArrayDeque<Runnable>()
		var mode = "immediate"
		val executor = Executor { task ->
			when (mode) {
				"queued" -> pending.addLast(task)
				"reject" -> throw RejectedExecutionException()
				else -> task.run()
			}
		}
		val (activity, menu, item) = openQuickMuteActivity(connector, executor)
		val muteLabel = activity.getString(R.string.connector_room_mute)
		val unmuteLabel = activity.getString(R.string.connector_room_unmute)
		val failedToast = activity.getString(R.string.connector_room_notifications_failed)
		ShadowToast.reset()
		assertQuickMuteMenu(activity, menu, item, muteLabel)
		assertEquals(1, connector.readCalls)
		assertNull(ShadowToast.getLatestToast())

		// Reject a connector write while verifying in-flight disablement and duplicate-click guard.
		mode = "queued"
		connector.nextWriteOverride = { null }
		assertTrue(item.invoke())
		assertQuickMuteMenu(activity, menu, item, muteLabel, enabled = false)
		assertNull(ShadowToast.getLatestToast())
		activity.toggleQuickRoomMute()
		assertEquals(1, pending.size)
		pending.removeFirst().run()
		ShadowLooper.idleMainLooper()
		assertEquals(1, connector.writeCalls)
		assertEquals(false, connector.muted)
		assertEquals(failedToast, ShadowToast.getTextOfLatestToast())
		assertQuickMuteMenu(activity, menu, item, muteLabel)

		// Reject an executor write and verify state stays unmuted and retryable.
		mode = "reject"
		ShadowToast.reset()
		assertTrue(item.invoke())
		assertEquals(1, connector.writeCalls)
		assertEquals(failedToast, ShadowToast.getTextOfLatestToast())
		assertQuickMuteMenu(activity, menu, item, muteLabel)

		// Succeed the write and show success only after acknowledgment.
		mode = "queued"
		ShadowToast.reset()
		assertTrue(item.invoke())
		assertNull(ShadowToast.getLatestToast())
		assertQuickMuteMenu(activity, menu, item, muteLabel, enabled = false)
		pending.removeFirst().run()
		ShadowLooper.idleMainLooper()
		assertEquals(2, connector.writeCalls)
		assertEquals(true, connector.muted)
		assertEquals(
			activity.getString(R.string.connector_room_muted),
			ShadowToast.getTextOfLatestToast(),
		)
		assertQuickMuteMenu(activity, menu, item, unmuteLabel)

		// Reopen the conversation and verify menu state reflects the acknowledged mute.
		mode = "immediate"
		val (reopened, reopenedMenu, reopenedItem) = openQuickMuteActivity(connector, executor)
		ShadowToast.reset()
		assertQuickMuteMenu(reopened, reopenedMenu, reopenedItem, unmuteLabel)
		assertEquals(2, connector.readCalls)
		assertNull(ShadowToast.getLatestToast())

		// Unmute from the reopened menu and verify menu state persists on a second reopen.
		assertTrue(reopenedItem.invoke())
		ShadowLooper.idleMainLooper()
		assertEquals(3, connector.writeCalls)
		assertEquals(false, connector.muted)
		assertEquals(
			reopened.getString(R.string.connector_room_unmuted),
			ShadowToast.getTextOfLatestToast(),
		)
		assertQuickMuteMenu(reopened, reopenedMenu, reopenedItem, muteLabel)

		val (reopenedAgain, menuAgain, itemAgain) = openQuickMuteActivity(connector, executor)
		assertQuickMuteMenu(reopenedAgain, menuAgain, itemAgain, muteLabel)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun headerShowsMutedOnlyForConfirmedMuteAcrossEntryPointsAndRoomSwitch() {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		val connector = FakeQuickMuteConnector(muted = true)
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		fun intent(room: String) = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, room)
		val controller = Robolectric.buildActivity(
			ConnectorConversationActivity::class.java,
			intent("!room:example.org"),
		)
		val activity = controller.get()
		activity.setTheme(R.style.BriarTheme)
		controller.create().start().resume().visible()
		ShadowLooper.idleMainLooper()
		val muted = activity.getString(R.string.connector_room_muted_header)
		fun assertHeader(expected: String?) {
			ShadowLooper.idleMainLooper()
			assertEquals(expected, activity.supportActionBar!!.subtitle?.toString())
		}
		assertHeader(muted)

		// Quick menu entry point: unmute, then mute.
		activity.toggleQuickRoomMute()
		assertHeader(null)
		activity.toggleQuickRoomMute()
		assertHeader(muted)

		// Notifications dialog entry point: unmute, then mute.
		val item = RoboMenuItem(R.id.action_connector_notifications)
		assertTrue(activity.onOptionsItemSelected(item))
		ShadowLooper.idleMainLooper()
		val dialog = ShadowDialog.getLatestDialog() as AlertDialog
		val button = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
		button.performClick()
		assertHeader(null)
		button.performClick()
		assertHeader(muted)
		dialog.dismiss()

		// A dialog write that finishes after dismissal still updates the header.
		val pending = ArrayDeque<Runnable>()
		val queued = Executor { pending.addLast(it) }
		fun runNext() {
			pending.removeFirst().run()
			ShadowLooper.idleMainLooper()
		}
		fun writeFromDialogThenDismiss() {
			activity.ioExecutor = Executor { it.run() }
			assertTrue(activity.onOptionsItemSelected(item))
			ShadowLooper.idleMainLooper()
			val latest = ShadowDialog.getLatestDialog() as AlertDialog
			activity.ioExecutor = queued
			latest.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
			latest.dismiss()
		}
		writeFromDialogThenDismiss()
		runNext()
		assertHeader(null)
		writeFromDialogThenDismiss()
		runNext()
		assertHeader(muted)

		// A late dialog result must not replace a newer quick-menu operation.
		writeFromDialogThenDismiss()
		val late = pending.removeFirst()
		activity.toggleQuickRoomMute()
		runNext()
		assertHeader(null)
		activity.toggleQuickRoomMute()
		runNext()
		assertHeader(muted)
		late.run()
		assertHeader(muted)
		activity.ioExecutor = Executor { it.run() }

		// A room switch drops the previous label; unknown and failed reads show nothing.
		connector.muted = null
		controller.newIntent(intent("!unknown:example.org"))
		assertHeader(null)
		connector.muted = true
		controller.newIntent(intent("!muted:example.org"))
		assertHeader(muted)
		connector.failReads = true
		controller.newIntent(intent("!failed:example.org"))
		assertHeader(null)
		connector.failReads = false
		connector.muted = false
		controller.newIntent(intent("!open:example.org"))
		assertHeader(null)
	}

	@Test
	fun quickMuteHidesWhenUnavailableOrIneligibleAndGuardsStaleSessions() {
		val connector = FakeQuickMuteConnector(muted = null)
		val (activity, menu, item) = openQuickMuteActivity(connector)
		val muteLabel = activity.getString(R.string.connector_room_mute)
		val failedToast = activity.getString(R.string.connector_room_notifications_failed)

		// Unavailable preference must hide quick mute rather than inferring unmuted.
		ShadowToast.reset()
		activity.onPrepareOptionsMenu(menu)
		assertFalse(item.isVisible)
		assertNull(ShadowToast.getLatestToast())
		activity.toggleQuickRoomMute()
		assertEquals(0, connector.writeCalls)

		// Confirmed unmuted state reveals quick mute; mismatched or null-prepared writes fail.
		connector.muted = false
		assertQuickMuteMenu(activity, menu, item, muteLabel)

		connector.nextWriteOverride = { false }
		ShadowToast.reset()
		assertTrue(item.invoke())
		ShadowLooper.idleMainLooper()
		assertEquals(failedToast, ShadowToast.getTextOfLatestToast())
		assertQuickMuteMenu(activity, menu, item, muteLabel)

		connector.prepareReturnsNull = true
		ShadowToast.reset()
		assertTrue(item.invoke())
		assertEquals(failedToast, ShadowToast.getTextOfLatestToast())
		connector.prepareReturnsNull = false

		// Disabled, unauthorized, blank threadId, and Telegram hide quick mute.
		fun assertHidden(mutate: () -> Unit, restore: () -> Unit) {
			mutate()
			activity.onPrepareOptionsMenu(menu)
			assertFalse(item.isVisible)
			restore()
		}
		assertHidden({ connector.enabled = false }, { connector.enabled = true })
		assertHidden({ connector.authorized = false }, { connector.authorized = true })
		assertHidden({
			setField(activity, "threadId", "")
		}, { setField(activity, "threadId", "!room:example.org") })
		assertHidden(
			{ setField(activity, "connector", FakeQuickMuteConnector(source = ConnectorSources.TELEGRAM)) },
			{ setField(activity, "connector", connector) },
		)
		assertQuickMuteMenu(activity, menu, item, muteLabel)

		// Session invalidation or finishing mid-write suppresses late toasts and stale menu state.
		val pending = ArrayDeque<Runnable>()
		activity.ioExecutor = Executor { pending.addLast(it) }
		ShadowToast.reset()
		assertTrue(item.invoke())
		connector.sessionCurrent = false
		pending.removeFirst().run()
		ShadowLooper.idleMainLooper()
		assertNull(ShadowToast.getLatestToast())
		activity.onPrepareOptionsMenu(menu)
		assertFalse(item.isVisible)

		connector.sessionCurrent = true
		activity.ioExecutor = Executor { it.run() }
		assertQuickMuteMenu(activity, menu, item, muteLabel)
		activity.ioExecutor = Executor { pending.addLast(it) }
		ShadowToast.reset()
		assertTrue(item.invoke())
		activity.finish()
		pending.removeFirst().run()
		ShadowLooper.idleMainLooper()
		assertNull(ShadowToast.getLatestToast())
	}
}
