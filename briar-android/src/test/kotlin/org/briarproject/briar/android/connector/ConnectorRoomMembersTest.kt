package org.briarproject.briar.android.connector

import android.app.Application
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.view.menu.MenuBuilder
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.matrix.MatrixSetupActivity
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership.INVITED
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership.JOINED
import org.briarproject.briar.api.connector.ConnectorRoomNotifications
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixAuthSession.Snapshot
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorRoomMembersTest {
	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!room:example.org", null)
	}

	@Test
	fun menuActionShowsOnlyForAuthorizedMatrixConnector() {
		val activity = newActivity()
		val menu = MenuBuilder(activity)
		activity.menuInflater.inflate(R.menu.connector_conversation_actions, menu)
		val item = menu.findItem(R.id.action_connector_room_members)
		assertNotNull(item)

		val matrix = FakeMembersConnector(source = ConnectorSources.MATRIX)
		setField(activity, "connector", matrix)
		activity.onPrepareOptionsMenu(menu)
		assertTrue(item.isVisible)

		matrix.authorized = false
		activity.onPrepareOptionsMenu(menu)
		assertFalse(item.isVisible)

		setField(activity, "connector", FakeMembersConnector(source = ConnectorSources.TELEGRAM))
		activity.onPrepareOptionsMenu(menu)
		assertFalse(item.isVisible)
	}

	@Test
	fun showsLoadingThenJoinedInvitedDisplayNameFallbackAndTruncatedNote() {
		val pending = ArrayList<Runnable>()
		val connector = FakeMembersConnector(
			pages = ArrayDeque(
				listOf(
					MemberPage(
						listOf(
							Member("@carol:example.org", "Carol", INVITED),
							Member("@bob:example.org", null, JOINED),
							Member("@alice:example.org", "Alice", JOINED),
						),
						hasMore = true,
					),
				),
			),
		)
		val activity = newActivity(connector, Executor { pending.add(it) })
		activity.showRoomMembers()
		val dialog = activity.activeMembersDialog!!
		assertTrue(dialog.isShowing)
		assertEquals(
			activity.getString(R.string.connector_room_members_loading),
			memberText(dialog),
		)
		assertEquals(View.GONE, dialog.getButton(DialogInterface.BUTTON_POSITIVE).visibility)
		assertEquals(View.GONE, dialog.getButton(DialogInterface.BUTTON_NEUTRAL).visibility)

		pending.removeAt(0).run()
		shadowOf(activity.mainLooper).idle()
		assertEquals(
			listOf(
				"@bob:example.org",
				"Alice",
				"Carol (Invited)",
				"",
				"Showing first 3 members",
			).joinToString("\n"),
			memberText(dialog),
		)
		assertEquals(ConnectorConversationActivity.ROOM_MEMBERS_PAGE_SIZE, connector.lastLimit)
		assertEquals(View.GONE, dialog.getButton(DialogInterface.BUTTON_POSITIVE).visibility)
		val copyButton = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
		assertEquals(View.VISIBLE, copyButton.visibility)
		assertFalse(copyButton.isEnabled)
	}

	@Test
	fun showsFailureAndRecoversOnRetry() {
		val connector = FakeMembersConnector(
			pages = ArrayDeque(
				listOf(
					null,
					MemberPage(listOf(Member("@alice:example.org", "Alice", JOINED)), hasMore = false),
				),
			),
		)
		val activity = newActivity(connector, Executor { it.run() })
		activity.showRoomMembers()
		shadowOf(activity.mainLooper).idle()
		val dialog = activity.activeMembersDialog!!
		assertEquals(activity.getString(R.string.connector_room_members_failed), memberText(dialog))
		val retry = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
		assertEquals(View.VISIBLE, retry.visibility)
		assertTrue(retry.isEnabled)

		retry.performClick()
		shadowOf(activity.mainLooper).idle()
		assertEquals("Alice", memberText(dialog))
		assertEquals(View.GONE, retry.visibility)
	}

	@Test
	fun rejectedMembersLoadRecoversOnRetry() {
		val connector = FakeMembersConnector(
			pages = ArrayDeque(
				listOf(MemberPage(listOf(Member("@alice:example.org", "Alice", JOINED)))),
			),
		)
		var reject = true
		val activity = newActivity(
			connector,
			Executor {
				if (reject) throw RejectedExecutionException()
				it.run()
			},
		)
		activity.showRoomMembers()
		val dialog = activity.activeMembersDialog!!
		val retry = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
		assertTrue(dialog.isShowing)
		assertEquals(0, connector.loadCalls)
		assertEquals(activity.getString(R.string.connector_room_members_failed), memberText(dialog))
		assertEquals(View.VISIBLE, retry.visibility)
		assertTrue(retry.isEnabled)

		reject = false
		retry.performClick()
		shadowOf(activity.mainLooper).idle()
		assertEquals(1, connector.loadCalls)
		assertEquals("Alice", memberText(dialog))
		assertEquals(View.GONE, retry.visibility)
	}

	@Test
	fun rejectedMembersLoadIgnoresCancellationAndDismissesInvalidSession() {
		for (cancel in listOf(true, false)) {
			val connector = FakeMembersConnector()
			lateinit var dialog: androidx.appcompat.app.AlertDialog
			val activity = newActivity(
				connector,
				Executor {
					dialog = shownDialog()
					if (cancel) dialog.cancel() else connector.current = false
					throw RejectedExecutionException()
				},
			)
			activity.showRoomMembers()
			shadowOf(activity.mainLooper).idle()
			assertFalse(dialog.isShowing)
			assertEquals(0, connector.loadCalls)
			assertEquals(
				activity.getString(R.string.connector_room_members_loading),
				memberText(dialog),
			)
			val retry = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
			assertEquals(View.GONE, retry.visibility)
			assertFalse(retry.isEnabled)
		}
	}

	@Test
	fun cancelledDialogFenceSkipsExecutionAndIgnoresInFlightCompletion() {
		val pending = ArrayList<Runnable>()
		val connector = FakeMembersConnector(
			pages = ArrayDeque(
				listOf(MemberPage(listOf(Member("@alice:example.org", "Alice", JOINED)))),
			),
		)
		val activity = newActivity(connector, Executor { pending.add(it) })
		activity.showRoomMembers()
		val dialog = activity.activeMembersDialog!!
		dialog.cancel()
		shadowOf(activity.mainLooper).idle()
		assertFalse(dialog.isShowing)
		pending.removeAt(0).run()
		shadowOf(activity.mainLooper).idle()
		assertEquals(0, connector.loadCalls)
		assertFalse(dialog.isShowing)

		// Cancel while load is already in flight before the UI callback drains.
		val inFlight = ArrayList<Runnable>()
		val activity2 = newActivity(connector, Executor { inFlight.add(it) })
		activity2.showRoomMembers()
		val dialog2 = activity2.activeMembersDialog!!
		connector.onLoad = { dialog2.dismiss() }
		inFlight.removeAt(0).run()
		shadowOf(activity2.mainLooper).idle()
		assertEquals(1, connector.loadCalls)
		assertFalse(dialog2.isShowing)
		assertEquals(
			activity2.getString(R.string.connector_room_members_loading),
			memberText(dialog2),
		)
	}

	@Test
	fun logoutFenceDismissesDialogAndDoesNotRenderStaleMembers() {
		val pending = ArrayList<Runnable>()
		val connector = FakeMembersConnector(
			pages = ArrayDeque(
				listOf(
					MemberPage(listOf(Member("@alice:example.org", "Alice", JOINED))),
					MemberPage(listOf(Member("@bob:example.org", "Bob", JOINED))),
				),
			),
		)
		val activity = newActivity(connector, Executor { pending.add(it) })
		activity.showRoomMembers()
		val dialog = activity.activeMembersDialog!!
		connector.current = false
		pending.removeAt(0).run()
		shadowOf(activity.mainLooper).idle()
		assertEquals(0, connector.loadCalls)
		assertFalse(dialog.isShowing)

		// Logout while load is in flight dismisses dialog and refuses to render stale members.
		connector.current = true
		connector.onLoad = { connector.current = false }
		activity.showRoomMembers()
		val dialog2 = activity.activeMembersDialog!!
		pending.removeAt(0).run()
		shadowOf(activity.mainLooper).idle()
		assertEquals(1, connector.loadCalls)
		assertFalse(dialog2.isShowing)
		assertEquals(
			activity.getString(R.string.connector_room_members_loading),
			memberText(dialog2),
		)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun recreationReopensFilteredMembersOnlyWhileOpenAndSessionCurrent() {
		val page = MemberPage(
			listOf(
				Member("@alice:example.org", "Alice", JOINED),
				Member("@bob:example.org", "Bob", JOINED),
			),
		)
		val connector = FakeMembersConnector(pages = ArrayDeque(List(3) { page }))
		fun open(state: Bundle? = null) = openActivity(connector, state)
		fun recreate(
			from: ActivityController<ConnectorConversationActivity>,
		): ActivityController<ConnectorConversationActivity> {
			val saved = Bundle()
			from.saveInstanceState(saved).pause().stop().destroy()
			return open(saved)
		}

		val first = open()
		first.get().showRoomMembers()
		shadowOf(first.get().mainLooper).idle()
		val original = first.get().activeMembersDialog!!
		ConnectorConversationActivity.MemberListView.findIn(original)!!.filter.setText("bo")

		val second = recreate(first)
		val reopened = second.get().activeMembersDialog!!
		assertFalse(original.isShowing)
		assertTrue(reopened.isShowing)
		assertEquals(2, connector.loadCalls)
		val content = ConnectorConversationActivity.MemberListView.findIn(reopened)!!
		assertEquals("bo", content.filter.text.toString())
		assertTrue(content.renderedText().contains("@bob:example.org"))
		assertFalse(content.renderedText().contains("Alice"))
		content.filter.setText("")
		assertTrue(content.renderedText().contains("Alice"))

		reopened.dismiss()
		shadowOf(second.get().mainLooper).idle()
		val third = recreate(second)
		assertNull(third.get().activeMembersDialog)

		third.get().showRoomMembers()
		shadowOf(third.get().mainLooper).idle()
		connector.current = false
		assertNull(recreate(third).get().activeMembersDialog)
		assertEquals(3, connector.loadCalls)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun mentionInsertsCanonicalIdAtComposerCursorWithoutSending() {
		val connector = MentionConnector(membersPages(4))
		val activity = openActivity(connector).get()
		val composer = activity.findViewById<EditText>(R.id.connectorConversationComposeText)

		fun mention(text: String, start: Int, end: Int = start): String {
			composer.setText(text)
			composer.setSelection(start, end)
			val dialog = showMembersAndSelect(activity, "Alice")
			val button = ConnectorConversationActivity.MemberListView.findIn(dialog)!!.mention
			assertEquals(View.VISIBLE, button.visibility)
			assertTrue(button.isEnabled)
			button.performClick()
			shadowOf(activity.mainLooper).idle()
			assertFalse(dialog.isShowing)
			return composer.text.toString()
		}

		assertEquals("@alice:example.org ", mention("", 0))
		assertEquals("@alice:example.org ".length, composer.selectionStart)
		assertEquals("hi @alice:example.org there", mention("hi there", 2))
		assertEquals("hi @alice:example.org ".length - 1, composer.selectionStart)
		assertEquals("ask @alice:example.org ", mention("ask ", 4))
		assertEquals("ask @alice:example.org now", mention("ask bob now", 7, 4))
		assertEquals(0, connector.sends)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun mentionIsDisabledForInvalidIdsAndHiddenWithoutComposer() {
		val connector = MentionConnector(membersPages(2))
		val activity = openActivity(connector).get()
		val invalid = showMembersAndSelect(activity, "Mallory")
		val button = ConnectorConversationActivity.MemberListView.findIn(invalid)!!.mention
		assertEquals(View.VISIBLE, button.visibility)
		assertFalse(button.isEnabled)
		invalid.dismiss()

		activity.findViewById<View>(R.id.connectorConversationComposeBar).visibility = View.GONE
		val dialog = showMembersAndSelect(activity, "Alice")
		val hidden = ConnectorConversationActivity.MemberListView.findIn(dialog)!!.mention
		assertEquals(View.GONE, hidden.visibility)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun mentionDoesNothingWhenComposerBecomesUnavailable() {
		val activity = openActivity(MentionConnector(membersPages(1))).get()
		val composer = activity.findViewById<EditText>(R.id.connectorConversationComposeText)
		val dialog = showMembersAndSelect(activity, "Alice")
		composer.isEnabled = false
		ConnectorConversationActivity.MemberListView.findIn(dialog)!!.mention.performClick()
		shadowOf(activity.mainLooper).idle()
		assertEquals("", composer.text.toString())
		assertTrue(dialog.isShowing)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun directChatOpensSetupWithCanonicalIdOnlyForOtherValidMembers() {
		val page = MemberPage(
			listOf(
				Member("@alice:example.org", "Alice", JOINED),
				Member("@me:example.org", "Me", JOINED),
				Member("not-an-id", "Mallory", JOINED),
			),
		)
		val activity = openActivity(MentionConnector(ArrayDeque(List(3) { page }))).get()
		activity.matrixAuthSession = mock(MatrixAuthSession::class.java)
		`when`(activity.matrixAuthSession.getSnapshot()).thenReturn(
			Snapshot(MatrixAuthState.READY, RecoverableErrorDetail.NONE, userId = "@me:example.org"),
		)
		for (label in listOf("Me (You)", "Mallory")) {
			val dialog = showMembersAndSelect(activity, label)
			val button = ConnectorConversationActivity.MemberListView.findIn(dialog)!!.directChat
			assertEquals(View.VISIBLE, button.visibility)
			assertFalse(button.isEnabled)
			dialog.dismiss()
		}

		val dialog = showMembersAndSelect(activity, "Alice")
		val button = ConnectorConversationActivity.MemberListView.findIn(dialog)!!.directChat
		assertTrue(button.isEnabled)
		assertNull(shadowOf(activity).nextStartedActivity)
		button.performClick()
		shadowOf(activity.mainLooper).idle()
		assertFalse(dialog.isShowing)
		val started = shadowOf(activity).nextStartedActivity
		assertEquals(MatrixSetupActivity::class.java.name, started.component!!.className)
		assertEquals(
			"@alice:example.org",
			started.getStringExtra(MatrixSetupActivity.EXTRA_DIRECT_CHAT_USER_ID),
		)
	}

	@Test
	fun marksOnlyOwnRowAcrossDuplicatesFilteringAndSessionChange() {
		val page = MemberPage(
			listOf(
				Member("@other:example.org", "Sam", JOINED),
				Member("@me:example.org", "Sam", INVITED),
			),
		)
		val activity = newActivity(FakeMembersConnector(pages = ArrayDeque(List(3) { page })))
		activity.matrixAuthSession = mock(MatrixAuthSession::class.java)
		val mine = "Sam (@me:example.org) (Invited) (You) · Duplicate name"
		val other = "Sam (@other:example.org) · Duplicate name"
		for ((own, expected) in listOf(
			"@me:example.org" to "$other\n$mine",
			"@other:example.org" to "${other.replace(" ·", " (You) ·")}\n${mine.replace(" (You)", "")}",
			null to "$other\n${mine.replace(" (You)", "")}",
		)) {
			`when`(activity.matrixAuthSession.getSnapshot()).thenReturn(
				Snapshot(MatrixAuthState.READY, RecoverableErrorDetail.NONE, userId = own),
			)
			activity.showRoomMembers()
			shadowOf(activity.mainLooper).idle()
			val dialog = activity.activeMembersDialog!!
			assertEquals(expected, memberText(dialog))
			val content = ConnectorConversationActivity.MemberListView.findIn(dialog)!!
			content.filter.setText("@me:")
			assertEquals(own == "@me:example.org", content.renderedText().endsWith("(You) · Duplicate name"))
			assertFalse(content.renderedText().contains("@other:"))
			dialog.dismiss()
			shadowOf(activity.mainLooper).idle()
		}
	}

	private fun membersPages(count: Int): ArrayDeque<MemberPage?> {
		val page = MemberPage(
			listOf(
				Member("@alice:example.org", "Alice", JOINED),
				Member("not-an-id", "Mallory", JOINED),
			),
		)
		return ArrayDeque(List(count) { page })
	}

	private fun openActivity(
		connector: ReadOnlyConnector,
		state: Bundle? = null,
	): ActivityController<ConnectorConversationActivity> {
		val app = RuntimeEnvironment.getApplication()
			as ConnectorConversationActivityTest.LifecycleApplication
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, "!room:example.org")
		return Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent).also {
			it.get().setTheme(R.style.BriarTheme)
			it.create(state).start().resume().visible()
			shadowOf(it.get().mainLooper).idle()
		}
	}

	private fun showMembersAndSelect(
		activity: ConnectorConversationActivity,
		label: String,
	): androidx.appcompat.app.AlertDialog {
		activity.showRoomMembers()
		shadowOf(activity.mainLooper).idle()
		val dialog = activity.activeMembersDialog!!
		val rows = ConnectorConversationActivity.MemberListView.findIn(dialog)!!.memberRows
		(0 until rows.childCount)
			.map { rows.getChildAt(it) as TextView }
			.first { it.text.toString() == label }
			.performClick()
		return dialog
	}

	@Test
	fun rejectedInitialNotificationsReadIsRetryable() {
		val connector = FakeMembersConnector()
		var reject = true
		val activity = newActivity(
			connector,
			Executor {
				if (reject) throw RejectedExecutionException()
				it.run()
			},
		)
		activity.showRoomNotificationsForTest()
		val dialog = shownDialog()
		val button = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
		assertEquals(0, connector.notifications.calls)
		assertTrue(button.isEnabled)
		assertEquals(activity.getString(R.string.connector_conversation_refresh), button.text.toString())
		assertEquals(
			activity.getString(R.string.connector_room_notifications_failed),
			messageText(dialog),
		)

		reject = false
		button.performClick()
		shadowOf(activity.mainLooper).idle()
		assertEquals(1, connector.notifications.calls)
		assertEquals(activity.getString(R.string.connector_room_unmuted), messageText(dialog))
		assertTrue(button.isEnabled)
	}

	@Test
	fun rejectedToggleKeepsConfirmedStateAndRetrySucceeds() {
		val connector = FakeMembersConnector()
		var reject = false
		val activity = newActivity(
			connector,
			Executor {
				if (reject) throw RejectedExecutionException()
				it.run()
			},
		)
		activity.showRoomNotificationsForTest()
		shadowOf(activity.mainLooper).idle()
		val dialog = shownDialog()
		val button = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
		assertEquals(activity.getString(R.string.connector_room_unmuted), messageText(dialog))

		reject = true
		button.performClick()
		assertEquals(0, connector.notifications.sets)
		assertTrue(button.isEnabled)
		assertEquals(activity.getString(R.string.connector_room_unmuted), messageText(dialog))
		assertEquals(activity.getString(R.string.connector_room_mute), button.text.toString())

		reject = false
		button.performClick()
		shadowOf(activity.mainLooper).idle()
		assertEquals(1, connector.notifications.sets)
		assertEquals(activity.getString(R.string.connector_room_muted), messageText(dialog))
	}

	@Test
	fun rejectedNotificationsAfterDismissIsNotTouched() {
		val connector = FakeMembersConnector()
		var onSubmit: (() -> Unit)? = null
		val activity = newActivity(
			connector,
			Executor {
				onSubmit?.let { hook ->
					hook()
					throw RejectedExecutionException()
				}
				it.run()
			},
		)
		activity.showRoomNotificationsForTest()
		shadowOf(activity.mainLooper).idle()
		val dialog = shownDialog()
		val button = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
		onSubmit = { dialog.dismiss() }
		button.performClick()
		assertEquals(0, connector.notifications.sets)
		assertFalse(button.isEnabled)
	}

	private fun ConnectorConversationActivity.showRoomNotificationsForTest() {
		val m = ConnectorConversationActivity::class.java.getDeclaredMethod("showRoomNotifications")
		m.isAccessible = true
		m.invoke(this)
	}

	private fun shownDialog(): androidx.appcompat.app.AlertDialog =
		org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog

	private fun newActivity(
		connector: FakeMembersConnector? = null,
		executor: Executor = Executor { it.run() },
	): ConnectorConversationActivity {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		setField(activity, "threadId", "!room:example.org")
		activity.ioExecutor = executor
		if (connector != null) setField(activity, "connector", connector)
		return activity
	}

	private fun memberText(dialog: androidx.appcompat.app.AlertDialog): String =
		ConnectorConversationActivity.MemberListView.findIn(dialog)!!.renderedText()

	private fun messageText(dialog: androidx.appcompat.app.AlertDialog): String =
		dialog.findViewById<TextView>(android.R.id.message)!!.text.toString()

	private fun setField(activity: ConnectorConversationActivity, name: String, value: Any?) {
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply {
			isAccessible = true
			set(activity, value)
		}
	}

	private class FakeMembersConnector(
		override val source: org.briarproject.briar.api.connector.ConnectorSource =
			ConnectorSources.MATRIX,
		var authorized: Boolean = true,
		var current: Boolean = true,
		private val pages: ArrayDeque<MemberPage?> = ArrayDeque(),
	) : ReadOnlyConnector,
		ConnectorRoomMembers,
		ConnectorRoomNotifications {
		val notifications = FakeNotifications()
		var loadCalls = 0
		var lastLimit = 0
		var onLoad: (() -> Unit)? = null

		override fun isEnabled() = true
		override fun isAuthorized() = authorized
		override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(emptyList())

		override fun prepareRoomMembers(threadId: String) =
			object : ConnectorRoomMembers.PreparedMembers {
				override fun isCurrent() = current && authorized
				override fun loadMembers(limit: Int): MemberPage? {
					loadCalls++
					lastLimit = limit
					onLoad?.invoke()
					return if (pages.isEmpty()) null else pages.removeFirst()
				}
			}

		override fun prepareRoomNotifications(
			threadId: String,
		): ConnectorRoomNotifications.PreparedNotifications = notifications
	}

	private class MentionConnector(pages: ArrayDeque<MemberPage?>) :
		ReadOnlyConnector by FakeMembersConnector(pages = pages),
		ConnectorRoomMembers,
		ConnectorTextSender {
		private val members = FakeMembersConnector(pages = pages)
		var sends = 0

		override fun prepareRoomMembers(threadId: String) = members.prepareRoomMembers(threadId)

		override fun sendText(threadId: String, text: String): Boolean {
			sends++
			return true
		}
	}

	private class FakeNotifications : ConnectorRoomNotifications.PreparedNotifications {
		var calls = 0
		var sets = 0
		var muted = false
		override fun isCurrent() = true
		override fun readMuted(): Boolean {
			calls++
			return muted
		}

		override fun setMuted(muted: Boolean): Boolean {
			sets++
			this.muted = muted
			return muted
		}
	}
}
