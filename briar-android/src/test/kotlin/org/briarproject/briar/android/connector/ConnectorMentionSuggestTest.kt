package org.briarproject.briar.android.connector

import android.os.Bundle
import android.text.TextUtils
import android.view.View
import android.view.View.MeasureSpec
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorConversationActivity.Companion.ROOM_MEMBERS_PAGE_SIZE
import org.briarproject.briar.android.connector.ConnectorConversationActivity.Companion.intent
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.Success
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership
import org.briarproject.briar.api.connector.ConnectorRoomMembers.PreparedMembers
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorSources.MATRIX_ID
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = LifecycleApplication::class)
class ConnectorMentionSuggestTest {
	private val alice = page(m("@alice:ex.org", "Alice"))
	private lateinit var activity: ConnectorConversationActivity
	private lateinit var composer: EditText
	private lateinit var bar: ScrollView
	private lateinit var list: LinearLayout

	@Before
	fun reset() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		ConnectorDraftStore.clearAll()
	}

	@Test
	fun prefixFilteringLoadsOnceCapsListAndInsertsMention() {
		val page = page(
			Member("@grace:ex.org", "Grace", Membership.INVITED),
			m("@frank:ex.org", "Frank"),
			m("@erin:ex.org", "Erin"),
			m("@dave:ex.org"),
			m("@jdoe:ex.org", "Jane Doe"),
			m("@alice:ex.org", "Alice"),
			m("not-an-id", "Mallory"),
		)
		val connector = FakeMentionConnector("!r1:e" to page)
		launch(connector)
		type("@")
		assertEquals(1, connector.loads)
		assertEquals(ROOM_MEMBERS_PAGE_SIZE, connector.limit)
		assertEquals(listOf("@dave:ex.org", "Alice", "Erin", "Frank", "Jane Doe"), labels())
		type("al")
		assertEquals(listOf("Alice"), labels())
		tap(0)
		assertEquals("@alice:ex.org ", composer.text.toString())
		assertHidden()
		assertEquals(0, connector.sends)
		type("@jd", clear = true)
		assertEquals(listOf("Jane Doe\n@jdoe:ex.org"), labels())
		type("z")
		assertHidden()
		composer.setText("hi  there")
		composer.setSelection(3)
		composer.text.insert(3, "@gr")
		assertEquals(listOf("Grace (Invited)"), labels())
		tap(0)
		assertEquals("hi @grace:ex.org there", composer.text.toString())
		assertHidden()
		assertEquals(1, connector.loads)
	}

	@Test
	fun duplicateNamesShowUnellipsizedMatrixIds() {
		val longName = "Alice Elizabeth Montgomery-Smythe"
		launch(
			FakeMentionConnector(
				"!r1:e" to page(m("@a2:e", longName), m("@a1:e", longName), m("@al_bare:e")),
			),
		)
		type("hi @al")
		assertEquals(listOf("@al_bare:e", "$longName\n@a1:e", "$longName\n@a2:e"), labels())
		assertNull(rowLine(0, 0).ellipsize)
		assertEquals(TextUtils.TruncateAt.END, rowLine(1, 0).ellipsize)
		assertNull(rowLine(1, 1).ellipsize)
		assertNull(rowLine(2, 1).ellipsize)
		tap(2)
		assertEquals("hi @a2:e ", composer.text.toString())
		assertHidden()
	}

	@Test
	fun cursorMoveRefreshesOrHidesAndStaleRowClickIsRejected() {
		val connector = FakeMentionConnector(
			"!r1:e" to page(m("@alice:ex.org", "Alice"), m("@bob:ex.org", "Bob")),
		).also(::launch)
		type("@bo and @al")
		assertEquals(listOf("Alice"), labels())
		val staleAliceRow = list.getChildAt(0)
		composer.setSelection(3)
		assertEquals(listOf("Bob"), labels())
		staleAliceRow.performClick()
		assertEquals("@bo and @al", composer.text.toString())
		tap(0)
		assertEquals("@bob:ex.org and @al", composer.text.toString())
		assertHidden()
		composer.setSelection(composer.length())
		assertEquals(listOf("Alice"), labels())
		composer.setSelection(14)
		assertHidden()
		composer.setSelection(composer.length())
		assertEquals(listOf("Alice"), labels())
		composer.setSelection(16, composer.length())
		assertHidden()
		composer.setSelection(composer.length())
		assertEquals(listOf("Alice"), labels())
		assertEquals(1, connector.loads)
	}

	@Test
	fun shortWindowScrollsSuggestionsWithoutPushingComposerOffScreen() {
		val members = page(
			m("@a:e", "Alice"),
			m("@b:e", "Bob"),
			m("@c:e", "Carol"),
			m("@d:e", "Dave"),
			m("@e:e", "Erin"),
			m("@f:e", "Frank"),
		)
		launch(FakeMentionConnector("!r1:e" to members))
		activity.findViewById<View>(R.id.connectorConversationReplyBar).visibility = View.VISIBLE
		type("@")
		assertEquals(5, list.childCount)
		val root = activity.findViewById<View>(android.R.id.content)
		root.measure(
			MeasureSpec.makeMeasureSpec(320, MeasureSpec.EXACTLY),
			MeasureSpec.makeMeasureSpec(200, MeasureSpec.EXACTLY),
		)
		root.layout(0, 0, 320, 200)
		val composeBar = activity.findViewById<View>(R.id.connectorConversationComposeBar)
		assertTrue(composeBar.height > 0)
		assertTrue(composeBar.bottom <= root.height)
		assertTrue(bar.height <= (bar.parent as View).height)
		assertTrue(list.measuredHeight > bar.height)
		assertTrue(bar.canScrollVertically(1))
	}

	@Test
	fun loadFailureHidesSuggestionsWithoutRetryingPerKeystroke() {
		val failing = FakeMentionConnector("!r1:e" to null).also(::launch)
		type("@a")
		type("l")
		assertEquals(1, failing.loads)
		assertHidden()
		val rejected = FakeMentionConnector("!r1:e" to alice)
		launch(rejected, executor = Executor { throw RejectedExecutionException() })
		type("@al")
		assertEquals(0, rejected.loads)
		assertHidden()
	}

	@Test
	fun roomSwitchDropsStaleLoadAndLoadsNewRoom() {
		val pending = ArrayList<Runnable>()
		val connector = FakeMentionConnector("!r1:e" to alice, "!r2:e" to page(m("@bob:ex.org", "Bob")))
		val controller = launch(connector, executor = Executor { pending.add(it) })
		pending.clear()
		type("@al")
		controller.newIntent(intent(activity, MATRIX_ID, "!r2:e"))
		while (pending.isNotEmpty()) pending.removeAt(0).run()
		shadowOf(activity.mainLooper).idle()
		assertHidden()
		assertEquals(0, connector.loads)
		type("@b")
		while (pending.isNotEmpty()) pending.removeAt(0).run()
		shadowOf(activity.mainLooper).idle()
		assertEquals(listOf("Bob"), labels())
		tap(0)
		assertEquals("@bob:ex.org ", composer.text.toString())
	}

	@Test
	fun draftRestoreAndRecreationWaitForUserEdit() {
		val connector = FakeMentionConnector("!r1:e" to alice)
		ConnectorDraftStore.setDraft(MATRIX_ID, "!r1:e", "hi @al")
		val first = launch(connector)
		assertHidden()
		assertEquals(0, connector.loads)
		val saved = Bundle().also { first.saveInstanceState(it).pause().stop().destroy() }
		launch(connector, state = saved)
		assertEquals("hi @al", composer.text.toString())
		composer.setSelection(composer.length())
		assertHidden()
		assertEquals(0, connector.loads)
		type("i")
		assertEquals(1, connector.loads)
		assertEquals(listOf("Alice"), labels())
	}

	@Test
	fun emailAddressesAndNonMatrixDoNotTrigger() {
		val connector = FakeMentionConnector("!r1:e" to alice).also(::launch)
		for (sample in listOf("alice@ex.org", "mail alice@ex.org", "alice@", "@@alice")) {
			type(sample, clear = true)
			assertHidden()
		}
		assertEquals(0, connector.loads)
		val tg = FakeMentionConnector("!r1:e" to alice, matrix = false).also(::launch)
		type("@al")
		assertHidden()
		assertEquals(0, tg.loads)
	}

	private fun tap(index: Int) = list.getChildAt(index).performClick()
	private fun assertHidden() = assertEquals(View.GONE, bar.visibility)
	private fun type(s: String, clear: Boolean = false) {
		if (clear) composer.setText("")
		composer.append(s)
		shadowOf(activity.mainLooper).idle()
	}
	private fun m(id: String, name: String? = null) = Member(id, name, Membership.JOINED)
	private fun page(vararg members: Member) = MemberPage(members.toList())
	private fun rowLine(row: Int, line: Int) =
		(list.getChildAt(row) as LinearLayout).getChildAt(line) as TextView
	private fun labels() = List(list.childCount) { i ->
		val row = list.getChildAt(i) as LinearLayout
		(0 until row.childCount).joinToString("\n") { (row.getChildAt(it) as TextView).text }
	}

	private fun launch(
		connector: ReadOnlyConnector,
		state: Bundle? = null,
		executor: Executor = Executor { it.run() },
	) = (RuntimeEnvironment.getApplication() as LifecycleApplication).let { app ->
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(executor)
		val launchIntent = intent(app, connector.source.id, "!r1:e")
		Robolectric.buildActivity(ConnectorConversationActivity::class.java, launchIntent).also {
			activity = it.get().apply { setTheme(R.style.BriarTheme) }
			it.create(state).start().resume().visible()
			shadowOf(activity.mainLooper).idle()
			composer = activity.findViewById(R.id.connectorConversationComposeText)
			bar = activity.findViewById(R.id.connectorConversationMentionSuggestions)
			list = bar.getChildAt(0) as LinearLayout
		}
	}

	private class FakeMentionConnector(
		vararg rooms: Pair<String, MemberPage?>,
		matrix: Boolean = true,
	) : ReadOnlyConnector,
		ConnectorRoomMembers,
		ConnectorTextSender {
		override val source = if (matrix) ConnectorSources.MATRIX else ConnectorSources.TELEGRAM
		private val pages = rooms.toMap()
		var loads = 0
		var limit = 0
		var sends = 0
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int) = emptyList<Nothing>()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) = Success(emptyList())
		override fun sendText(threadId: String, text: String) = ++sends > 0
		override fun prepareRoomMembers(threadId: String) = object : PreparedMembers {
			override fun isCurrent() = true
			override fun loadMembers(limit: Int): MemberPage? {
				loads++
				this@FakeMentionConnector.limit = limit
				return pages[threadId]
			}
		}
	}
}
