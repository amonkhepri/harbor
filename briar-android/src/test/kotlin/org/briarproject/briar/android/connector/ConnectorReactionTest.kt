package org.briarproject.briar.android.connector

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorReactionRemover
import org.briarproject.briar.api.connector.ConnectorReactionSender
import org.briarproject.briar.api.connector.ConnectorReactionSummary
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.withSettings
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers.setField
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ConnectorReactionTest {

	@Test
	fun reactionDialogPassesArgumentsAndProvidesChoices() {
		val args = ConnectorReactionDialogFragment.newInstance("room", "a").requireArguments()
		assertEquals("room", args.getString("threadId"))
		assertEquals("a", args.getString("messageId"))
		assertEquals(6, ConnectorReactionDialogFragment.DEFAULT_REACTIONS.size)
		assertEquals("👍", ConnectorReactionDialogFragment.DEFAULT_REACTIONS[0])
	}

	@Test
	fun confirmReactionDelegatesToSenderAndProtectsAgainstDuplicateSubmissions() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorReactionSender::class.java),
		)
		ConnectorConversationActivity::class.java.getDeclaredField("reactionSender").apply {
			isAccessible = true
			set(activity, connector)
		}
		val pending = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { pending.add(it) }

		// Blank reaction is ignored
		activity.confirmReaction("room", "a", " ")
		activity.confirmReaction("room", "", "👍")

		// First valid reaction schedules execution
		activity.confirmReaction("room", "a", "👍")
		assertEquals(1, pending.size)

		// Duplicate in-flight submission for same (room, message, reaction) is blocked
		activity.confirmReaction("room", "a", "👍")
		assertEquals(1, pending.size)

		// Different reaction on same message can proceed
		activity.confirmReaction("room", "a", "❤️")
		assertEquals(2, pending.size)

		activity.finish()
		pending.forEach { it.run() }

		val sender = connector as ConnectorReactionSender
		verify(sender).sendReaction("room", "a", "👍")
		verify(sender).sendReaction("room", "a", "❤️")
		verifyNoMoreInteractions(sender)
	}

	@Test
	fun reactionDialogIncludesOwnReactionsAndAppendsCustomReactions() {
		val dialog = ConnectorReactionDialogFragment.newInstance(
			"room",
			"a",
			arrayListOf("👍", "🚀"),
		)
		val args = dialog.requireArguments()
		assertEquals(arrayListOf("👍", "🚀"), args.getStringArrayList("ownReactions"))
	}

	@Test
	fun confirmReactionWithRemoveDelegatesToRemoverAndProtectsAgainstDuplicateSubmissions() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(
				ConnectorReactionSender::class.java,
				ConnectorReactionRemover::class.java,
			),
		)
		ConnectorConversationActivity::class.java.getDeclaredField("reactionSender").apply {
			isAccessible = true
			set(activity, connector)
		}
		ConnectorConversationActivity::class.java.getDeclaredField("reactionRemover").apply {
			isAccessible = true
			set(activity, connector)
		}
		val pending = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { pending.add(it) }

		// Blank reaction is ignored
		activity.confirmReaction("room", "a", " ", isRemove = true)
		activity.confirmReaction("room", "", "👍", isRemove = true)

		// First valid removal schedules execution
		activity.confirmReaction("room", "a", "👍", isRemove = true)
		assertEquals(1, pending.size)

		// Duplicate in-flight removal for same (room, message, reaction) is blocked
		activity.confirmReaction("room", "a", "👍", isRemove = true)
		assertEquals(1, pending.size)

		activity.finish()
		pending.forEach { it.run() }

		val remover = connector as ConnectorReactionRemover
		verify(remover).removeReaction("room", "a", "👍")
		verifyNoMoreInteractions(remover)
	}

	@Test
	fun customReactionKeyAcceptsOnlyOneShortEmoji() {
		val accepted = listOf("🚀", "👍🏽", "👩‍👩‍👧‍👦", "🏳️‍🌈", "🇵🇱", "1️⃣", "⭐")
		accepted.forEach {
			assertEquals(it, ConnectorReactionDialogFragment.customReactionKey(" $it "))
		}
		assertEquals("❤️", ConnectorReactionDialogFragment.customReactionKey("❤"))
		val tooLong = List(12) { "👩" }.joinToString("\u200D")
		listOf("", "  ", "ok", "1", ":)", "🚀a", "🚀🚀", "🇵", "\u200D", tooLong).forEach {
			assertNull(it, ConnectorReactionDialogFragment.customReactionKey(it))
		}
	}

	@Test
	fun otherEntryRejectsBadOrOwnInputThenSendsAndRetries() {
		val (activity, connector, pending) = attachReactingActivity()
		val sender = connector as ConnectorReactionSender
		`when`(sender.sendReaction("room", "a", "🚀")).thenReturn(false, true)
		val dialog = ConnectorReactionDialogFragment()
			.createCustomDialog(activity, "room", "a", listOf("🦊")) as AlertDialog
		dialog.show()
		ShadowLooper.idleMainLooper()
		val input = dialog.findViewById<EditText>(android.R.id.input)!!
		fun submit(text: String) {
			input.setText(text)
			dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
			ShadowLooper.idleMainLooper()
		}

		submit("hello")
		assertEquals(
			activity.getString(R.string.connector_reaction_other_invalid),
			input.error.toString(),
		)
		submit("🦊")
		assertEquals(
			activity.getString(R.string.connector_reaction_other_own),
			input.error.toString(),
		)
		assertTrue(dialog.isShowing)
		assertTrue(pending.isEmpty())

		submit("🚀")
		assertFalse(dialog.isShowing)
		pending.removeAt(0).run()
		ShadowLooper.idleMainLooper()
		activity.retryAction().performClick()
		pending.removeAt(0).run()
		verify(sender, times(2)).sendReaction("room", "a", "🚀")
	}

	@Test
	fun rejectedReactionSendCanBeRetried() {
		assertReactionRetry(isRemove = false)
	}

	@Test
	fun rejectedReactionRemovalCanBeRetried() {
		assertReactionRetry(isRemove = true)
	}

	@Test
	fun failedReactionAddCanBeRetriedOnceFromTheSnackbar() {
		assertSnackbarRetry(isRemove = false)
	}

	@Test
	fun failedReactionRemovalCanBeRetriedOnceFromTheSnackbar() {
		assertSnackbarRetry(isRemove = true)
	}

	@Test
	fun reactionRetryIsIgnoredAfterRoomLeaveSessionLossOrDestroy() {
		val (activity, connector, pending) = attachReactingActivity()
		val sender = connector as ConnectorReactionSender
		fun failThenTapRetry(makeStale: () -> Unit) {
			activity.confirmReaction("room", "a", "👍")
			pending.removeAt(0).run()
			ShadowLooper.idleMainLooper()
			val action = activity.retryAction()
			makeStale()
			action.performClick()
			assertTrue(pending.isEmpty())
		}

		failThenTapRetry { setField(activity, "threadId", "other") }
		setField(activity, "threadId", "room")
		failThenTapRetry { `when`(connector.isSessionExpired()).thenReturn(true) }
		`when`(connector.isSessionExpired()).thenReturn(false)
		failThenTapRetry { activity.finish() }

		verify(sender, times(3)).sendReaction("room", "a", "👍")
	}

	@Test
	fun tappingAReactionSenderCopiesThatIdAndTheOverflowRowCopiesNothing() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		activity.setTheme(R.style.BriarTheme)
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val senders = listOf("@alice:example.org", "@bob:example.org")
		holder.bind(
			ConnectorConversationMessageItem(
				ConnectorSources.MATRIX,
				"!room:example.org",
				"\$event",
				1_000L,
				false,
				"body",
				ConnectorMessageType.TEXT,
				reactions = listOf(ConnectorReactionSummary("👍", 4, senderIds = senders)),
			),
		)
		val chip = view.findViewById<ViewGroup>(R.id.connectorReactionChips).getChildAt(0)
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		fun tapRow(index: Int) {
			chip.performLongClick()
			val list = (ShadowDialog.getLatestDialog() as AlertDialog).listView
			ShadowLooper.idleMainLooper()
			list.performItemClick(list, index, index.toLong())
			ShadowLooper.idleMainLooper()
		}

		clipboard.setPrimaryClip(ClipData.newPlainText(null, "untouched"))
		tapRow(senders.size)
		assertEquals("untouched", clipboard.primaryClip!!.getItemAt(0).text.toString())
		assertNull(ShadowToast.getLatestToast())

		tapRow(1)
		assertEquals("@bob:example.org", clipboard.primaryClip!!.getItemAt(0).text.toString())
		assertEquals(
			activity.getString(R.string.connector_room_member_id_copied),
			ShadowToast.getTextOfLatestToast(),
		)
	}

	@Test
	fun reactionSenderListNamesKnownMembersAndKeepsOtherIds() {
		val ids = listOf("@a:x.org", "@b:x.org", "@blank:x.org", "@gone:x.org")
		val page = ConnectorRoomMembers.MemberPage(
			listOf(member(ids[0], "Sam"), member(ids[1], "Sam"), member(ids[2], " ")),
		)
		val senders = openSenderList(ids, count = 6) { page }
		val more = senders.activity.getString(R.string.connector_reaction_more_senders, 2)
		assertEquals(ids + more, senders.rows())

		senders.finishLoading()

		assertEquals(
			listOf("Sam (@a:x.org)", "Sam (@b:x.org)", ids[2], ids[3], more),
			senders.rows(),
		)
		val list = senders.dialog.listView
		list.performItemClick(list, 1, 1L)
		val clipboard = senders.activity
			.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		assertEquals(ids[1], clipboard.primaryClip!!.getItemAt(0).text.toString())
	}

	@Test
	fun reactionSenderListKeepsIdsWhenTheMemberLoadFails() {
		val ids = listOf("@a:x.org")
		listOf<() -> ConnectorRoomMembers.MemberPage?>(
			{ null },
			{ throw IllegalStateException() },
		).forEach { load ->
			val senders = openSenderList(ids, load = load)
			senders.finishLoading()
			assertEquals(ids, senders.rows())
		}
	}

	@Test
	fun reactionSenderNamesAreDroppedAfterARoomSwitchOrSessionChange() {
		val ids = listOf("@a:x.org")
		val page = ConnectorRoomMembers.MemberPage(listOf(member(ids[0], "Sam")))

		val switched = openSenderList(ids) { page }
		setField(switched.activity, "threadId", "!other:x.org")
		switched.finishLoading()
		assertEquals(ids, switched.rows())

		val replaced = openSenderList(ids) { page }
		`when`(replaced.prepared.isCurrent()).thenReturn(false)
		replaced.finishLoading()
		assertEquals(ids, replaced.rows())
		verify(replaced.prepared, never()).loadMembers(50)
	}

	private fun member(id: String, name: String) = ConnectorRoomMembers.Member(
		id,
		name,
		ConnectorRoomMembers.Membership.JOINED,
	)

	private class SenderList(
		val activity: ConnectorConversationActivity,
		val prepared: ConnectorRoomMembers.PreparedMembers,
		val dialog: AlertDialog,
		private val pending: MutableList<Runnable>,
	) {
		fun finishLoading() {
			pending.removeAt(0).run()
			ShadowLooper.idleMainLooper()
		}

		fun rows() = (0 until dialog.listView.adapter.count).map {
			dialog.listView.adapter.getItem(it).toString()
		}
	}

	private fun openSenderList(
		ids: List<String>,
		count: Int = ids.size,
		load: () -> ConnectorRoomMembers.MemberPage?,
	): SenderList {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorRoomMembers::class.java),
		)
		`when`(connector.source)
			.thenReturn(ConnectorSource(ConnectorSources.MATRIX_ID, "Matrix"))
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		val prepared = mock(ConnectorRoomMembers.PreparedMembers::class.java)
		`when`(prepared.isCurrent()).thenReturn(true)
		`when`(prepared.loadMembers(50)).thenAnswer { load() }
		`when`((connector as ConnectorRoomMembers).prepareRoomMembers("!room:x.org"))
			.thenReturn(prepared)
		setField(activity, "connector", connector)
		setField(activity, "threadId", "!room:x.org")
		val pending = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { pending.add(it) }

		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		holder.onReactionSendersShown = activity::loadReactionSenderNames
		holder.bind(
			ConnectorConversationMessageItem(
				ConnectorSources.MATRIX,
				"!room:x.org",
				"\$event",
				1_000L,
				false,
				"body",
				ConnectorMessageType.TEXT,
				reactions = listOf(ConnectorReactionSummary("👍", count, senderIds = ids)),
			),
		)
		view.findViewById<ViewGroup>(R.id.connectorReactionChips).getChildAt(0).performLongClick()
		ShadowLooper.idleMainLooper()
		return SenderList(
			activity,
			prepared,
			ShadowDialog.getLatestDialog() as AlertDialog,
			pending,
		)
	}

	private fun assertSnackbarRetry(isRemove: Boolean) {
		val (activity, connector, pending) = attachReactingActivity()
		val sender = connector as ConnectorReactionSender
		val remover = connector as ConnectorReactionRemover
		`when`(sender.sendReaction("room", "a", "👍")).thenReturn(false, true)
		`when`(remover.removeReaction("room", "a", "👍")).thenReturn(false, true)

		activity.confirmReaction("room", "a", "👍", isRemove)
		pending.removeAt(0).run()
		ShadowLooper.idleMainLooper()
		val action = activity.retryAction()
		action.performClick()
		action.performClick()
		assertEquals(1, pending.size)
		pending.removeAt(0).run()
		ShadowLooper.idleMainLooper()

		assertTrue(pending.isEmpty())
		if (isRemove) {
			verify(remover, times(2)).removeReaction("room", "a", "👍")
			verify(sender, never()).sendReaction("room", "a", "👍")
		} else {
			verify(sender, times(2)).sendReaction("room", "a", "👍")
			verify(remover, never()).removeReaction("room", "a", "👍")
		}
	}

	private fun ConnectorConversationActivity.retryAction(): Button {
		val action = getReactionFailedSnackbar()!!.view
			.findViewById<Button>(com.google.android.material.R.id.snackbar_action)
		assertEquals(getString(R.string.connector_conversation_retry_refresh), action.text.toString())
		return action
	}

	private fun attachReactingActivity(): Triple<
		ConnectorConversationActivity,
		ReadOnlyConnector,
		MutableList<Runnable>,
		> {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val list = BriarRecyclerView(activity)
		FrameLayout(activity).apply { id = android.R.id.content }.addView(list)
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(
				ConnectorReactionSender::class.java,
				ConnectorReactionRemover::class.java,
			),
		)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		mapOf(
			"list" to list,
			"connector" to connector,
			"reactionSender" to connector,
			"reactionRemover" to connector,
			"threadId" to "room",
		).forEach { (name, value) -> setField(activity, name, value) }
		val pending = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { pending.add(it) }
		return Triple(activity, connector, pending)
	}

	private fun assertReactionRetry(isRemove: Boolean) {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val sender = mock(ConnectorReactionSender::class.java)
		val remover = mock(ConnectorReactionRemover::class.java)
		activity.javaClass.getDeclaredField("reactionSender").apply {
			isAccessible = true
			set(activity, sender)
		}
		activity.javaClass.getDeclaredField("reactionRemover").apply {
			isAccessible = true
			set(activity, remover)
		}
		var submissions = 0
		activity.ioExecutor = Executor {
			submissions++
			throw RejectedExecutionException()
		}
		activity.confirmReaction("room", "a", "👍", isRemove)
		assertEquals(1, submissions)
		verifyNoMoreInteractions(sender, remover)

		doReturn(true).`when`(sender).sendReaction("room", "a", "👍")
		doReturn(true).`when`(remover).removeReaction("room", "a", "👍")
		activity.ioExecutor = Executor { it.run() }
		activity.confirmReaction("room", "a", "👍", isRemove)
		if (isRemove) {
			verify(remover).removeReaction("room", "a", "👍")
		} else {
			verify(sender).sendReaction("room", "a", "👍")
		}
		verifyNoMoreInteractions(sender, remover)
	}
}
