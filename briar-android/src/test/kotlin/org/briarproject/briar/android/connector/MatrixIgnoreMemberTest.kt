package org.briarproject.briar.android.connector

import android.content.DialogInterface
import android.widget.CheckedTextView
import org.briarproject.bramble.api.connection.ConnectionRegistry
import org.briarproject.bramble.api.contact.ContactManager
import org.briarproject.bramble.api.db.TransactionManager
import org.briarproject.bramble.api.event.EventBus
import org.briarproject.bramble.api.lifecycle.LifecycleManager
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.bramble.api.system.AndroidExecutor
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationActivity.MemberListView
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.android.contact.ContactListViewModel
import org.briarproject.briar.android.contact.MatrixActiveNotifications
import org.briarproject.briar.android.contact.MatrixPostedNotifications
import org.briarproject.briar.api.android.AndroidNotificationManager
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorFileDownloader
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ConnectorUserIgnorer
import org.briarproject.briar.api.connector.ConnectorUserIgnorer.IgnoreResult
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.api.conversation.ConversationManager
import org.briarproject.briar.api.identity.AuthorManager
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.ErrorKind
import org.matrix.rustcomponents.sdk.EventOrTransactionId.EventId
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.FakeTimelineEventSpec
import org.matrix.rustcomponents.sdk.RoomMember
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = LifecycleApplication::class)
class MatrixIgnoreMemberTest {
	private val client = org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient()

	@After
	fun tearDown() {
		MatrixPostedNotifications.cancelAll()
		org.matrix.rustcomponents.sdk.NotificationSettings.modes.clear()
		client.close()
		FakeMatrixSdkState.reset()
	}

	@Test
	fun ignoresUnignoresRefreshesTimelineHandlesFailuresSessionLossAndSuppressesAlerts() {
		assertFalse(
			(org.briarproject.briar.matrix.DisabledMatrixConnector() as Any) is ConnectorUserIgnorer,
		)
		val sdk = FakeMatrixSdkState
		val (room, other, self) = Triple("!room:ex", "!other:ex", "@self:matrix.example.org")
		val (alice, bob) = "@alice:ex" to "@bob:ex"
		val ok = MatrixAuthSession.RecoverableErrorDetail.NONE
		val ready = MatrixAuthSession.Snapshot(MatrixAuthState.READY, ok, userId = self)
		var snap = ready
		var expired = 0
		client.setOnSessionExpiredListener { expired++ }
		assertEquals(ok, client.login("https://matrix.example.org", "self", "p"))
		sdk.roomsToReturn = listOf(FakeRoomSpec(room, isDirect = false), FakeRoomSpec(other))
		val roster = listOf(RoomMember(self, "Self"), RoomMember(alice, "Alice"), RoomMember(bob, "Bob"))
		sdk.roomMembersByRoom = mapOf(room to roster)
		sdk.ignoredUsers.add(bob)
		fun evt(id: String, s: String, b: String, ts: ULong) =
			TimelineItem(FakeTimelineEventSpec(EventId(id), s, b, ts))
		sdk.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					evt("\$1", alice, "hi", 10uL),
					evt("\$2", bob, "spam", 20uL),
					evt("\$3", self, "mine", 30uL),
				),
			),
		)
		val auth = mock(MatrixAuthSession::class.java)
		`when`(auth.getSnapshot()).thenAnswer { snap }
		val clock = mock(org.briarproject.bramble.api.system.Clock::class.java)
		val conn = org.briarproject.briar.matrix.MatrixRoomConnector(client, auth, client, client, clock)
		val queue = ArrayDeque<Runnable>()
		var sync = true
		val app = appWith(conn, auth) { if (sync) it.run() else queue.addLast(it) }
		val src = org.briarproject.briar.api.connector.ConnectorSources.MATRIX_ID
		val intent = ConnectorConversationActivity.intent(app, src, room, "Room")
		val ctrl = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		var act = ctrl.get().apply { setTheme(R.style.BriarTheme) }.also { ctrl.setup() }
		fun idle() = org.robolectric.Shadows.shadowOf(act.mainLooper).idle()
		fun messages() = act.messageState.messages.map { it.text }
		fun openRoster(): MemberListView {
			act.showRoomMembers()
			if (!sync) queue.removeLast().run().also { idle() } else idle()
			return MemberListView.findIn(act.activeMembersDialog!!)!!
		}
		fun select(v: MemberListView, id: String) = (0 until v.memberRows.childCount)
			.map { v.memberRows.getChildAt(it) as CheckedTextView }.first { it.tag == id }.performClick()
		fun actIgnore(v: MemberListView, id: String, confirm: Boolean? = true): String? {
			ShadowToast.reset()
			select(v, id)
			v.ignore.performClick()
			val dlg = act.activeIgnoreDialog!!
			assertTrue(dlg.findViewById<android.widget.TextView>(android.R.id.message)!!.text.contains(id))
			if (confirm != null) {
				val btn = if (confirm) DialogInterface.BUTTON_POSITIVE else DialogInterface.BUTTON_NEGATIVE
				dlg.getButton(btn).performClick().also { idle() }
			}
			return ShadowToast.getTextOfLatestToast()
		}
		assertEquals(listOf("hi", "mine"), messages()) // Before any roster or alert read.
		fun preview() = conn.getRecentThreads(10).first { it.threadId == room }.latestMessageText
		val full = sdk.timelineDiffsToReturn
		sdk.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(listOf(evt("\$1", alice, "hi", 10uL), evt("\$2", bob, "spam", 20uL))),
		)
		assertEquals("hi", preview()) // The inbox skips bob's newer message.
		sdk.timelineDiffsToReturn = full
		var changes = 0
		var strayChanges = 0
		conn.observeIgnored { changes++ }
		org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient()
			.observeIgnored { strayChanges++ } // Another session.
		var view = openRoster()
		assertTrue(view.renderedText().contains("Bob (Ignored)"))
		select(view, self)
		assertFalse(view.ignore.isEnabled)
		assertEquals(IgnoreResult.OWN_ACCOUNT, conn.prepareUserIgnore()!!.ignoreUser(self))
		assertEquals(IgnoreResult.FAILED, conn.prepareUserIgnore()!!.ignoreUser("bad-id"))
		assertNull(actIgnore(view, alice, confirm = false))
		val recent = sdk.timelineDiffsToReturn
		sdk.timelineDiffsToReturn =
			listOf(TimelineDiff.Reset(listOf(evt("\$0", alice, "old", 5uL), evt("\$1", alice, "hi", 10uL))))
		org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(act, "loadEarlier")
		idle()
		assertEquals(listOf("old", "hi", "mine"), messages())
		sdk.timelineDiffsToReturn = recent
		assertEquals("Ignored $alice", actIgnore(view, alice))
		assertTrue(sdk.ignoreActions == listOf(true to alice) && messages() == listOf("mine"))
		assertTrue(view.renderedText().contains("Alice (Ignored)"))
		select(view, alice)
		assertEquals(act.getString(R.string.matrix_unignore_action), view.ignore.text.toString())
		assertEquals(IgnoreResult.ALREADY_IGNORED, conn.prepareUserIgnore()!!.ignoreUser(alice))
		assertEquals(IgnoreResult.NOT_IGNORED, conn.prepareUserIgnore()!!.unignoreUser("@carol:ex"))
		assertEquals(1, sdk.ignoreActions.size)
		sdk.ignoredUsers.add("@carol:ex")
		val before = changes
		repeat(2) { conn.prepareUserIgnore()!!.ignoreUser(alice) }
		assertTrue("@carol:ex" in conn.confirmedIgnored()!! && changes == before + 1)
		sdk.ignoredUsers.remove("@carol:ex")
		assertEquals("Stopped ignoring $alice", actIgnore(view, alice))
		assertEquals(listOf(true to alice, false to alice), sdk.ignoreActions)
		assertEquals(listOf("old", "hi", "mine"), messages())
		sdk.timelineFailureToThrow = ClientException.Generic("fail", "")
		assertEquals("Ignored $alice", actIgnore(view, alice))
		assertEquals(listOf("mine"), messages())
		sdk.timelineFailureToThrow = null
		assertEquals("Stopped ignoring $alice", actIgnore(view, alice))
		assertEquals(listOf("old", "hi", "mine"), messages())
		// Recreated while the ignore is pending, with a download that retains the shown rows.
		val dir = java.io.File(app.cacheDir, "kept").apply { mkdirs() }
		val file = java.io.File(dir, "a.txt").apply { writeText("x") }
		act.messageState = act.messageState.copy(
			messages = act.messageState.messages.map {
				it.copy(
					type = ConnectorMessageType.FILE,
					downloadState = ConnectorDownloadState.DOWNLOADED,
					downloadedFile = file,
				)
			},
		)
		org.robolectric.util.ReflectionHelpers
			.getField<MutableMap<String, java.io.File>>(act, "downloadDirs")
			.put(act.messageState.messages.first().stableId, dir)
		act.activeMembersDialog?.dismiss()
		val reply = ConnectorReplyTarget("\$1", "hi").also(act::setReplyTarget)
		sync = false
		actIgnore(openRoster(), alice)
		sync = true
		ctrl.recreate()
		act = ctrl.get()
		idle()
		assertEquals(listOf("old", "hi", "mine"), messages())
		queue.removeFirst().run().also { idle() }
		assertEquals(listOf("mine"), messages())
		ConnectorDraftStore.setDraft(src, room, "typed text")
		ConnectorDraftStore.setReply(src, room, reply)
		act.restoreDraft(null)
		act.saveDraft()
		assertEquals("typed text", ConnectorDraftStore.getDraft(src, room))
		ConnectorDraftStore.setDraft(src, room, null)
		act.restoreDraft(null)
		val preview = R.id.connectorConversationReplyPreview
		assertEquals("", act.findViewById<android.widget.TextView>(preview).text.toString())
		act.activeMembersDialog?.dismiss()
		view = openRoster()
		assertEquals("Stopped ignoring $alice", actIgnore(view, alice))
		// Another activity completes two ignores while this one is stopped with snapshots open.
		assertEquals("Stopped ignoring $bob", actIgnore(view, bob))
		act.activeMembersDialog!!.dismiss()
		assertEquals(listOf("old", "hi", "spam", "mine"), messages())
		val first = act
		val second = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		act = second.get().apply { setTheme(R.style.BriarTheme) }.also { second.setup() }
		idle()
		sync = false
		for (id in listOf(alice, bob)) {
			actIgnore(openRoster(), id)
			act.activeMembersDialog!!.dismiss()
		}
		sync = true
		act = first
		act.findViewById<android.view.View>(R.id.connectorConversationFindBar).visibility =
			android.view.View.VISIBLE
		act.findViewById<android.widget.EditText>(R.id.connectorConversationFindQuery).setText("i")
		val results = act.showFindResultsDialog()!!
		act.messageState = act.messageState.copy(
			messages = act.messageState.messages.map {
				it.copy(
					type = ConnectorMessageType.FILE,
					downloadState = ConnectorDownloadState.DOWNLOADED,
					downloadedFile = file.apply { parentFile!!.mkdirs() }.apply { writeText("x") },
				)
			},
		)
		act.showDownloadedFiles()
		val downloads = act.activeDownloadedFilesDialog!!
		ctrl.pause().stop()
		sdk.timelineFailureToThrow = ClientException.Generic("fail", "")
		while (queue.isNotEmpty()) queue.removeFirst().run()
		ctrl.restart().start().resume()
		idle()
		assertEquals(listOf("mine"), messages())
		assertFalse(results.isShowing || downloads.isShowing)
		second.pause().stop().destroy()
		sdk.timelineFailureToThrow = null
		view = openRoster()
		assertEquals("Stopped ignoring $alice", actIgnore(view, alice))
		fun api(k: ErrorKind, c: String) = ClientException.MatrixApi(k, c, c, "")
		listOf(
			api(ErrorKind.ConnectionFailed, "M_UNKNOWN") to R.string.matrix_ignore_offline_toast,
			ClientException.Generic("boom", "") to R.string.matrix_ignore_failed_toast,
		).forEach { (ex, res) ->
			sdk.ignoreUserFailureToThrow = ex
			val (reads, published) = sdk.timelineCallCount to changes
			assertEquals(act.getString(res), actIgnore(view, alice))
			assertTrue(act.activeMembersDialog!!.isShowing && view.ignore.isEnabled)
			assertTrue(reads == sdk.timelineCallCount && published == changes) // Nothing to apply.
		}
		sdk.ignoreUserFailureToThrow = null
		// Another client changes the list; roster reads reconcile it both ways.
		for ((change, shown) in listOf(true to listOf("mine"), false to listOf("old", "hi", "mine"))) {
			if (change) sdk.ignoredUsers.add(alice) else sdk.ignoredUsers.remove(alice)
			act.activeMembersDialog!!.dismiss()
			openRoster()
			assertEquals(shown, messages())
		}
		sdk.ignoredUsersFailureToThrow = ClientException.Generic("fail", "")
		act.activeMembersDialog!!.dismiss()
		assertFalse(openRoster().also { select(it, alice) }.ignore.isEnabled)
		sdk.ignoredUsersFailureToThrow = null
		act.activeMembersDialog!!.dismiss()
		val lost = act.getString(R.string.matrix_ignore_lost_toast)
		fun assertLost() = assertTrue(
			act.activeMembersDialog?.isShowing != true && lost == ShadowToast.getTextOfLatestToast(),
		)
		assertEquals(0, expired)
		sdk.ignoreUserFailureToThrow = api(ErrorKind.Forbidden, "M_UNKNOWN_TOKEN")
		actIgnore(openRoster(), alice)
		assertTrue(expired == 1).also { assertLost() }
		sdk.ignoreUserFailureToThrow = null
		sync = false
		actIgnore(openRoster(), alice, confirm = null)
		val exp = MatrixAuthSession.RecoverableErrorDetail.SESSION_EXPIRED
		snap = MatrixAuthSession.Snapshot(MatrixAuthState.RECOVERABLE_ERROR, exp)
		act.activeIgnoreDialog!!.getButton(DialogInterface.BUTTON_POSITIVE).performClick().also { idle() }
		assertLost().also { assertNull(conn.prepareUserIgnore()) }
		snap = ready
		actIgnore(openRoster(), alice)
		client.logout()
		queue.removeFirst().run().also { idle() }
		assertLost()
		assertEquals(ok, client.login("https://matrix.example.org", "self", "p"))
		sdk.ignoredUsers.add(alice)
		openRoster()
		act.activeMembersDialog!!.dismiss()
		// As after process death: only the saved bundle knows the reply, and no row is loaded.
		fun restored(author: String?, id: String, load: Boolean = false): String {
			val saved = android.os.Bundle().apply {
				putString("replyToId", id)
				putString("replyPreview", "secret")
				putString("replyAuthor", author)
			}
			sync = false
			val fresh = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
			fresh.get().setTheme(R.style.BriarTheme)
			fresh.create(saved)
			while (load && queue.isNotEmpty()) queue.removeFirst().run()
			val text = fresh.get().findViewById<android.widget.TextView>(preview).text.toString()
			fresh.destroy()
			queue.clear()
			sync = true
			return text
		}
		assertEquals("", restored(alice, "\$cold8"))
		assertFalse(restored(null, "\$cold9").contains("secret"))
		assertEquals("", restored(null, "\$1", load = true)) // Its row names an ignored sender.
		assertEquals(listOf(0, true), listOf(strayChanges, changes > 0))
		// A new session starts without the old one's ignores, then ignores the same sender.
		client.logout()
		assertEquals(ok, client.login("https://matrix.example.org", "self", "p"))
		sdk.ignoredUsers.remove(alice)
		act.markBackgrounded().also { act.reloadOnResume() }
		act.setReplyTarget(reply)
		conn.prepareUserIgnore()!!.ignoreUser(alice).also { idle() }
		assertEquals("", act.findViewById<android.widget.TextView>(preview).text.toString())
		sdk.ignoredUsers.remove(alice)
		sync = false
		actIgnore(openRoster(), alice)
		val inFlight = queue.removeFirst()
		val callsBefore = sdk.roomMembersCallCount
		ctrl.newIntent(ConnectorConversationActivity.intent(act, src, other, "Other"))
		assertTrue(act.activeIgnoreDialog == null && act.activeMembersDialog == null)
		inFlight.run().also { idle() }
		assertTrue(ShadowToast.getTextOfLatestToast() == null && callsBefore == sdk.roomMembersCallCount)
		val mgr = app.getSystemService(android.app.NotificationManager::class.java)
		mgr.createNotificationChannel(android.app.NotificationChannel("contacts", "M", 3))
		var beforePost = {}
		val notifier = MatrixActiveNotifications(app) { beforePost().also { _ -> it() } }
		val shown = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
		notifier.onActivityResumed(shown)
		val allMessages = org.matrix.rustcomponents.sdk.RoomNotificationMode.ALL_MESSAGES
		org.matrix.rustcomponents.sdk.NotificationSettings.modes[room] = allMessages
		val thread = conn.getRecentThreads(10).first { it.threadId == room }
		sdk.ignoredUsers.remove(alice)
		val fence = Any()
		fun alerts(diff: TimelineDiff): Int {
			sdk.timelineDiffsToReturn = listOf(diff)
			notifier.update(conn, fence, listOf(thread)) { true }
			return mgr.activeNotifications.size
		}
		try {
			assertEquals(0, alerts(TimelineDiff.Reset(listOf(evt("\$b0", alice, "hi", 1000uL)))))
			assertEquals(0, alerts(TimelineDiff.Append(listOf(evt("\$b1", bob, "spam", 2000uL)))))
			sdk.ignoredUsersFailureToThrow = ClientException.Generic("fail", "")
			assertEquals(0, alerts(TimelineDiff.Reset(listOf(evt("\$b2", alice, "hi", 3000uL)))))
			sdk.ignoredUsersFailureToThrow = null
			assertEquals(1, alerts(TimelineDiff.Reset(listOf(evt("\$b3", alice, "hi", 4000uL)))))
			MatrixPostedNotifications.cancelAll()
			sdk.ignoredUsers.clear()
			assertEquals(1, alerts(TimelineDiff.Reset(listOf(evt("\$b4", bob, "back", 5000uL)))))
			MatrixPostedNotifications.cancelAll()
			beforePost = { conn.prepareUserIgnore()!!.ignoreUser(alice) }
			assertEquals(0, alerts(TimelineDiff.Reset(listOf(evt("\$b5", alice, "late", 6000uL)))))
			client.logout()
			assertNull(conn.confirmedIgnored())
			// A first open that cannot read the list shows nothing.
			sync = true
			assertEquals(ok, client.login("https://matrix.example.org", "self", "p"))
			sdk.ignoredUsersFailureToThrow = ClientException.Generic("fail", "")
			val blind = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
			act = blind.get().apply { setTheme(R.style.BriarTheme) }.also { blind.setup() }
			idle()
			assertTrue(messages().isEmpty())
			assertEquals("", conn.getRecentThreads(10).first { it.threadId == room }.latestMessageText)
			val failed = act.getString(R.string.connector_conversation_load_failed, "Matrix")
			assertEquals(failed, act.messageState.emptyText)
			// An expired token on that first read offers sign-in, not a retry.
			client.setOnSessionExpiredListener {
				snap = MatrixAuthSession.Snapshot(MatrixAuthState.RECOVERABLE_ERROR, exp)
			}
			sdk.ignoredUsersFailureToThrow = api(ErrorKind.Forbidden, "M_UNKNOWN_TOKEN")
			val late = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
			act = late.get().apply { setTheme(R.style.BriarTheme) }.also { late.setup() }
			idle()
			val gone = act.getString(R.string.connector_conversation_session_expired, "Matrix")
			assertEquals(gone, act.messageState.emptyText)
		} finally {
			notifier.close()
		}
	}

	@Test
	fun withholdsIgnoredQuotesAndCapturedContentAndPagesPastIgnoredHistory() {
		val sdk = FakeMatrixSdkState
		val (room, alice, bob) = Triple("!room:ex", "@alice:ex", "@bob:ex")
		val parent = "\$original:example.org" // The fake's replies all point here.
		val conn = signIn(FakeRoomSpec(room, isDirect = false), FakeRoomSpec("!other:ex"))
		fun evt(id: String, s: String, b: String, ts: ULong, reply: Boolean = false) =
			TimelineItem(FakeTimelineEventSpec(EventId(id), s, b, ts, isReply = reply))
		fun serve(vararg items: TimelineItem) {
			sdk.timelineDiffsToReturn = listOf(TimelineDiff.Reset(items.toList()))
		}
		val spam = evt(parent, bob, "spam", 20uL)
		val reply = evt("\$r", alice, "re", 30uL, reply = true)
		sdk.ignoredUsers.add(bob)
		serve(spam, reply)
		var sync = true
		val queue = ArrayDeque<Runnable>()
		val app = appWith(conn, auth) { if (sync) it.run() else queue.addLast(it) }
		val src = org.briarproject.briar.api.connector.ConnectorSources.MATRIX_ID
		val intent = ConnectorConversationActivity.intent(app, src, room, "Room")
		val ctrl = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		val act = ctrl.get().apply { setTheme(R.style.BriarTheme) }.also { ctrl.setup() }
		fun idle() = org.robolectric.Shadows.shadowOf(act.mainLooper).idle()
		fun messages() = act.messageState.messages.map { it.text }
		fun quote() = act.messageState.messages.single { it.text == "re" }.replyReference!!.preview
		fun reload() = act.markBackgrounded().also { act.reloadOnResume() }.also { idle() }
		fun older() = org.robolectric.util.ReflectionHelpers
			.callInstanceMethod<Unit>(act, "loadEarlier").also { idle() }
		idle()
		assertNull(quote()) // Its parent is bob's.
		serve(reply)
		reload()
		assertNull(quote()) // And stays withheld once the parent leaves the window.
		serve(evt("\$s", alice, "re", 40uL, reply = true))
		org.robolectric.util.ReflectionHelpers.getField<MutableMap<String?, String>>(
			act,
			"replyAuthors",
		).clear()
		reload()
		assertNull(quote()) // An unknown author is withheld while anyone is ignored.
		conn.prepareUserIgnore()!!.unignoreUser(bob)
		idle()
		assertEquals("original", quote())
		// A whole older page from an ignored sender must not stop the paging.
		conn.prepareUserIgnore()!!.ignoreUser(bob)
		val mine = evt("\$m", alice, "new", 90uL)
		serve(mine)
		reload()
		val flood = evt("\$b", bob, "flood", 60uL)
		serve(flood, mine)
		older()
		assertEquals(listOf("new"), messages())
		serve(evt("\$a", alice, "old", 50uL), flood)
		older()
		assertEquals(listOf("old", "new"), messages())
		serve(mine)
		conn.prepareUserIgnore()!!.unignoreUser(bob)
		idle()
		assertEquals(listOf("old", "flood", "new"), messages()) // No gap remains.
		ctrl.pause().stop().destroy()
		// The whole recent window is ignored: older history is still reachable.
		conn.prepareUserIgnore()!!.ignoreUser(bob)
		serve(flood)
		val next = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		val second = next.get().apply { setTheme(R.style.BriarTheme) }.also { next.setup() }
		idle()
		assertTrue(second.messageState.messages.isEmpty())
		serve(evt("\$a", alice, "old", 50uL), flood)
		org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(second, "loadEarlier")
		idle()
		assertEquals(listOf("old"), second.messageState.messages.map { it.text })
		// Content captured before an ignore is dropped by the steps that finish after it.
		conn.prepareUserIgnore()!!.unignoreUser(bob)
		serve(spam)
		idle()
		second.markBackgrounded().also { second.reloadOnResume() }
		fun finish() {
			while (queue.isNotEmpty()) queue.removeFirst().run().also { idle() }
		}
		idle()
		val item = second.messageState.messages.single { it.text == "spam" }
		val meta = ConnectorAttachmentMetadata(fileName = "spam.png", size = 1L)
		val photo = item.copy(type = ConnectorMessageType.PHOTO, attachment = meta)
		fun call(name: String, vararg args: Pair<Class<*>, Any>) {
			val parameters = args.map {
				org.robolectric.util.ReflectionHelpers.ClassParameter(it.first, it.second)
			}
			org.robolectric.util.ReflectionHelpers
				.callInstanceMethod<Unit>(second, name, *parameters.toTypedArray())
		}
		call(
			"showDownloadBlockedDialog",
			ConnectorConversationMessageItem::class.java to photo,
			ConnectorAttachmentMetadata::class.java to meta,
		)
		val notice = second.activeDownloadNoticeDialog!!

		// A long-press menu and a select-text dialog, both holding bob's message.
		fun find(v: android.view.View): androidx.recyclerview.widget.RecyclerView? =
			v as? androidx.recyclerview.widget.RecyclerView
				?: (v as? android.view.ViewGroup)?.let { group ->
					(0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) }
				}
		val rows = find(second.findViewById(R.id.connectorConversationList))!!

		@Suppress("UNCHECKED_CAST")
		val adapter = rows.adapter as androidx.recyclerview.widget.RecyclerView.Adapter<
			androidx.recyclerview.widget.RecyclerView.ViewHolder,
			>
		val row = (0 until adapter.itemCount).firstNotNullOf { i ->
			val holder = adapter.createViewHolder(rows, adapter.getItemViewType(i))
			adapter.bindViewHolder(holder, i)
			(holder as? ConnectorConversationAdapter.MessageViewHolder)?.also {
				(rows.parent as android.view.ViewGroup).addView(it.itemView)
			}?.takeIf { it.itemView.performLongClick() }
		}
		row.latestPopupMenu!!.menu
			.performIdentifierAction(ConnectorConversationAdapter.MessageViewHolder.ACTION_SELECT_TEXT, 0)
		val selectText = org.robolectric.shadows.ShadowDialog.getLatestDialog()
		assertTrue(selectText !== notice && selectText.isShowing)
		row.itemView.performLongClick()
		var menuClosed = false
		row.latestPopupMenu!!.setOnDismissListener { menuClosed = true }
		// A forward lookup and an image download are still running when bob is ignored.
		sync = false
		second.onForwardMessageClicked(item)
		val downloader = object : ConnectorFileDownloader {
			override fun downloadFile(
				threadId: String,
				messageId: String,
				attachment: ConnectorAttachmentMetadata,
				destinationDir: java.io.File,
				isCancelled: () -> Boolean,
			) = ConnectorFileDownloader.DownloadResult.Success(
				java.io.File(destinationDir, "spam.png").apply { writeText("x") },
			)
		}
		call(
			"startFileDownload",
			ConnectorConversationMessageItem::class.java to photo,
			ConnectorAttachmentMetadata::class.java to meta,
			ConnectorFileDownloader::class.java to downloader,
		)
		conn.prepareUserIgnore()!!.ignoreUser(bob)
		idle()
		assertFalse(notice.isShowing || selectText.isShowing)
		assertTrue(menuClosed)
		assertFalse(
			row.latestPopupMenu!!.menu.performIdentifierAction(
				ConnectorConversationAdapter.MessageViewHolder.ACTION_SELECT_TEXT,
				0,
			),
		)
		assertFalse(org.robolectric.shadows.ShadowDialog.getLatestDialog().isShowing)
		finish()
		assertNull(second.getActiveForwardDialog())
		assertNull(org.robolectric.Shadows.shadowOf(second).nextStartedActivity)
	}

	@Test
	fun backToBackChangesAreNotUndoneByALaggingSyncedCopy() {
		val (alice, bob) = "@alice:ex" to "@bob:ex"
		val conn = signIn(FakeRoomSpec("!room:ex", isDirect = false))
		val ignorer = conn.prepareUserIgnore()!!
		ignorer.ignoreUser(alice)
		ignorer.ignoreUser(bob)
		assertEquals(setOf(alice, bob), ignorer.ignoredUsers())
		ignorer.unignoreUser(alice)
		ignorer.unignoreUser(bob)
		assertEquals(emptySet<String>(), ignorer.ignoredUsers())
		assertEquals(IgnoreResult.IGNORED, ignorer.ignoreUser(alice))
		assertEquals(IgnoreResult.UNIGNORED, ignorer.unignoreUser(alice))
		assertEquals(IgnoreResult.IGNORED, ignorer.ignoreUser(alice))
		FakeMatrixSdkState.afterIgnoreWrite = { FakeMatrixSdkState.ignoredUsers.remove(alice) }
		assertEquals(IgnoreResult.FAILED, ignorer.ignoreUser(bob))
		assertEquals(setOf(bob), conn.confirmedIgnored())
		FakeMatrixSdkState.afterIgnoreWrite = { FakeMatrixSdkState.ignoredUsers.add(bob) }
		assertEquals(IgnoreResult.FAILED, ignorer.unignoreUser(bob))
		assertEquals(setOf(bob), conn.confirmedIgnored())
	}

	@Test
	fun withholdsCachedInboxPreviewsAcrossAChangeAndAFailedReload() {
		val sdk = FakeMatrixSdkState
		val (room, bob) = "!room:ex" to "@bob:ex"
		val conn = signIn(FakeRoomSpec(room, isDirect = false))
		sdk.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(TimelineItem(FakeTimelineEventSpec(EventId("\$b"), bob, "spam", 20uL))),
			),
		)
		var fail = false
		var afterRead = {}
		val inbox = object : ReadOnlyConnector by conn, ConnectorUserIgnorer by conn {
			override fun getRecentThreads(limit: Int): List<ConnectorThread> {
				if (fail) throw IllegalStateException("offline")
				return conn.getRecentThreads(limit).also { afterRead() }
			}
		}
		val app = org.robolectric.RuntimeEnvironment.getApplication() as LifecycleApplication
		val ui = android.os.Handler(android.os.Looper.getMainLooper())
		val executor = mock(AndroidExecutor::class.java)
		`when`(executor.runOnUiThread(any(Runnable::class.java) ?: Runnable {})).thenAnswer {
			ui.post(it.getArgument(0))
			null
		}
		val queue = ArrayDeque<Runnable>()
		val vm = ContactListViewModel(
			app,
			{ it.run() },
			mock(LifecycleManager::class.java),
			mock(TransactionManager::class.java),
			executor,
			mock(ContactManager::class.java),
			mock(AuthorManager::class.java),
			mock(ConversationManager::class.java),
			mock(ConnectionRegistry::class.java),
			mock(EventBus::class.java),
			mock(AndroidNotificationManager::class.java),
			object : ConnectorRegistry {
				override val connectors = listOf<ReadOnlyConnector>(inbox)
			},
			{ queue.addLast(it) },
			auth,
			app.getSharedPreferences("inbox", 0),
		)
		fun idle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
		fun preview() = vm.connectorThreadItems.value!!.single().let {
			listOfNotNull(it.previewText, it.previewSenderLabel)
		}
		fun load() {
			while (queue.isNotEmpty()) queue.removeFirst().run().also { idle() }
		}
		vm.loadConnectorThreads()
		load()
		assertEquals("spam", preview().first())
		// Withheld at once, and a reload that then fails cannot bring it back.
		conn.prepareUserIgnore()!!.ignoreUser(bob)
		idle()
		assertEquals(listOf(""), preview())
		fail = true
		load()
		assertEquals(listOf(""), preview())
		fail = false
		conn.prepareUserIgnore()!!.unignoreUser(bob)
		idle()
		load()
		assertEquals("spam", preview().first())
		// A load that read the preview before the change does not publish it.
		afterRead = {
			afterRead = {}
			conn.prepareUserIgnore()!!.ignoreUser(bob)
		}
		vm.loadConnectorThreads()
		queue.removeFirst().run()
		idle()
		assertEquals(listOf(""), preview())
		fail = true
		load()
		assertEquals(listOf(""), preview())

		// The background load has already posted its result when the ignore completes.
		fail = false
		conn.prepareUserIgnore()!!.unignoreUser(bob)
		idle()
		load()
		assertEquals("spam", preview().first())
		val delivered = mutableListOf<String>()
		vm.connectorThreadItems.observeForever { items ->
			items.singleOrNull()?.let { delivered.add(it.previewText.orEmpty()) }
		}
		delivered.clear()
		vm.loadConnectorThreads()
		queue.removeFirst().run()
		conn.prepareUserIgnore()!!.ignoreUser(bob)
		idle()
		assertTrue(delivered.isNotEmpty())
		assertTrue(delivered.all { it.isEmpty() })
	}

	@Test
	fun doesNotRestoreALinkDialogSavedBeforeAnIgnore() {
		val conn = signIn(FakeRoomSpec("!room:ex", isDirect = false))
		val app = appWith(conn, auth) { it.run() }
		val src = org.briarproject.briar.api.connector.ConnectorSources.MATRIX_ID
		val intent = ConnectorConversationActivity.intent(app, src, "!room:ex", "Room")
		fun open(saved: android.os.Bundle?) =
			Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent).also {
				it.get().setTheme(R.style.BriarTheme)
				it.create(saved).start().resume()
				org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
			}
		fun ConnectorConversationActivity.links() = supportFragmentManager.fragments
			.filterIsInstance<org.briarproject.briar.android.widget.LinkDialogFragment>().size
		val first = open(null)
		ConnectorMessageLinks.showLinkDialog(
			first.get().findViewById(R.id.connectorConversationList),
			"https://spam.example.org",
		)
		org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
		assertEquals(1, first.get().links())
		val saved = android.os.Bundle()
		first.saveInstanceState(saved).pause().stop()
		conn.prepareUserIgnore()!!.ignoreUser("@bob:ex")
		first.destroy()
		assertEquals(0, open(saved).get().links())
	}

	@Test
	fun closesADialConfirmationWhenItsSenderIsIgnored() {
		if (!org.briarproject.briar.BuildConfig.MATRIX_CONNECTOR_ENABLED) return
		val conn = signIn(FakeRoomSpec("!room:ex", isDirect = false))
		val body = "call tel:+12025550123"
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(TimelineItem(FakeTimelineEventSpec(EventId("\$1"), "@bob:ex", body, 10uL))),
			),
		)
		val app = appWith(conn, auth) { it.run() }
		val src = org.briarproject.briar.api.connector.ConnectorSources.MATRIX_ID
		val intent = ConnectorConversationActivity.intent(app, src, "!room:ex", "Room")
		val ctrl = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		val act = ctrl.get().apply { setTheme(R.style.BriarTheme) }.also { ctrl.setup() }
		val main = org.robolectric.Shadows.shadowOf(act.mainLooper)
		main.idle()
		val rows = act.findViewById<android.view.View>(R.id.connectorConversationList)
			.let(::findRecycler)!!
		rows.measure(
			android.view.View.MeasureSpec.makeMeasureSpec(1000, android.view.View.MeasureSpec.EXACTLY),
			android.view.View.MeasureSpec.makeMeasureSpec(2000, android.view.View.MeasureSpec.EXACTLY),
		)
		rows.layout(0, 0, 1000, 2000)
		val text = (0 until rows.childCount).firstNotNullOf {
			rows.getChildAt(it).findViewById<android.widget.TextView>(R.id.connectorMessageText)
		}
		val link = (text.text as android.text.Spanned)
			.getSpans(0, text.length(), android.text.style.ClickableSpan::class.java).single()
		fun open(): androidx.appcompat.app.AlertDialog {
			link.onClick(text)
			main.idle()
			return org.robolectric.shadows.ShadowDialog.getLatestDialog()
				as androidx.appcompat.app.AlertDialog
		}
		open().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		main.idle()
		val started = org.robolectric.Shadows.shadowOf(act).nextStartedActivity
		assertEquals("tel:+12025550123", started.dataString)
		val dialog = open()
		assertTrue(dialog.isShowing)
		conn.prepareUserIgnore()!!.ignoreUser("@bob:ex")
		main.idle()
		assertFalse(dialog.isShowing)
		assertNull(org.robolectric.Shadows.shadowOf(act).nextStartedActivity)
	}

	private fun findRecycler(v: android.view.View): androidx.recyclerview.widget.RecyclerView? =
		v as? androidx.recyclerview.widget.RecyclerView
			?: (v as? android.view.ViewGroup)?.let { group ->
				(0 until group.childCount).firstNotNullOfOrNull { findRecycler(group.getChildAt(it)) }
			}

	private fun appWith(
		conn: org.briarproject.briar.matrix.MatrixRoomConnector,
		session: MatrixAuthSession,
		io: (Runnable) -> Unit,
	): LifecycleApplication {
		val app = org.robolectric.RuntimeEnvironment.getApplication() as LifecycleApplication
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		with(app.component) {
			`when`(accountManager().hasDatabaseKey()).thenReturn(true)
			`when`(lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
			`when`(connectorRegistry().connectors).thenReturn(listOf(conn))
			`when`(matrixAuthSession()).thenReturn(session)
			`when`(ioExecutor()).thenReturn { io(it) }
		}
		return app
	}

	private val auth = mock(MatrixAuthSession::class.java)

	private fun signIn(vararg rooms: FakeRoomSpec): org.briarproject.briar.matrix.MatrixRoomConnector {
		val ok = MatrixAuthSession.RecoverableErrorDetail.NONE
		assertEquals(ok, client.login("https://matrix.example.org", "self", "p"))
		FakeMatrixSdkState.roomsToReturn = rooms.toList()
		`when`(auth.getSnapshot())
			.thenReturn(MatrixAuthSession.Snapshot(MatrixAuthState.READY, ok, userId = "@me:ex"))
		val clock = mock(org.briarproject.bramble.api.system.Clock::class.java)
		return org.briarproject.briar.matrix.MatrixRoomConnector(client, auth, client, client, clock)
	}
}
