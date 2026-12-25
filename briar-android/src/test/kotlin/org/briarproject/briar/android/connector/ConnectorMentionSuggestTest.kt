package org.briarproject.briar.android.connector

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationActivity.Companion.intent
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.Success
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.`when`
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [21], application = LifecycleApplication::class)
class ConnectorMentionSuggestTest {
	private val alice = page(m("@alice:e", "Alice"))
	private lateinit var act: ConnectorConversationActivity
	private lateinit var composer: android.widget.EditText
	private lateinit var conn: FakeConn
	private fun bar() = act.findViewById<ScrollView?>(R.id.connectorConversationMentionSuggestions)
	private fun list() = bar()!!.getChildAt(0) as LinearLayout

	@Before
	fun reset() = ConnectorDraftStore.clearAll()

	@Test
	fun prefixFilteringDuplicateNamesAndMentionInsert() {
		val long = "Alice Elizabeth Montgomery-Smythe"
		val members = MemberPage(
			listOf(Member("@g:e", "Grace", Membership.INVITED), m("@f:e", "Frank"), m("@d:e")) +
				listOf(m("@jd:e", "Jane"), m("@a2:e", long), m("@a1:e", long), m("bad", "Mallory")),
		)
		open(FakeConn("!r1:e" to members))
		expect("@", 1, "@d:e", "$long (@a1:e)", "$long (@a2:e)", "Frank", "Jane")
		assertEquals(ConnectorConversationActivity.ROOM_MEMBERS_PAGE_SIZE, conn.limit)
		assertEquals(null, (list().getChildAt(1) as TextView).ellipsize)
		expect("al", 1, "$long (@a1:e)", "$long (@a2:e)")
		pick(1, "@a2:e ")
		assertEquals(0, conn.sends)
		expect("@jd", 1, "Jane (@jd:e)", clear = true)
		expect("z", 1)
		composer.setText("hi  there")
		composer.setSelection(3)
		composer.text.insert(3, "@gr")
		check(1, "Grace (Invited)")
		pick(0, "hi @g:e there")
	}

	@Test
	fun cursorMoveSyncsSuggestionsAndShortWindowScrolls() {
		val members = MemberPage(listOf(m("@bob:e", "Bob")) + (1..5).map { m("@a$it:e", "Alice $it") })
		open(FakeConn("!r1:e" to members))
		act.findViewById<View>(R.id.connectorConversationReplyBar).visibility = View.VISIBLE
		type("@bo and @al")
		val root = act.findViewById<View>(android.R.id.content)
		val ex = View.MeasureSpec.EXACTLY
		root.measure(View.MeasureSpec.makeMeasureSpec(320, ex), View.MeasureSpec.makeMeasureSpec(200, ex))
		root.layout(0, 0, 320, 200)
		val compose = act.findViewById<View>(R.id.connectorConversationComposeBar)
		assertTrue(compose.height > 0 && compose.bottom <= root.height)
		assertTrue(bar()!!.height <= (bar()!!.parent as View).height && bar()!!.canScrollVertically(1))
		val stale = list().getChildAt(0)
		composer.setSelection(3)
		check(1, "Bob")
		stale.performClick()
		assertEquals("@bo and @al", composer.text.toString())
		pick(0, "@bob:e and @al")
		composer.setSelection(composer.length())
		assertEquals(5, list().childCount)
		composer.setSelection(9)
		check(1)
		composer.setSelection(composer.length())
		composer.setSelection(11, composer.length())
		check(1)
	}

	@Test
	fun unavailableAndFailedLoadsRecoverWithoutPerKeystrokeRetry() {
		open(FakeConn("!r1:e" to null).apply { available = false })
		expect("@a", 0)
		conn.available = true
		expect("l", 1)
		expect("i", 1)
		conn.pages["!r1:e"] = page()
		expect(" @a", 2)
		expect("l", 2)
		conn.nextSession(alice)
		expect("i", 3, "Alice")
		conn.nextSession(null)
		expect("@a", 4, clear = true)
		conn.nextSession(alice)
		expect("l", 5, "Alice")
		open(FakeConn("!r1:e" to alice), exec = Executor { throw RejectedExecutionException() })
		expect("@al", 0)
	}

	@Test
	fun roomSwitchDraftRestoreEmailsAndNonMatrixGuard() {
		val pending = ArrayList<Runnable>()
		fun drain() = pending.toList().also { pending.clear() }.forEach(Runnable::run).also { idle() }
		val rooms = FakeConn("!r1:e" to alice, "!r2:e" to page(m("@bob:e", "Bob")))
		val ctrl = open(rooms, exec = Executor { pending.add(it) })
		pending.clear()
		type("@al")
		ctrl.newIntent(intent(act, ConnectorSources.MATRIX_ID, "!r2:e"))
		drain()
		check(0)
		type("@b")
		drain()
		check(1, "Bob")
		pick(0, "@bob:e ")
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!r1:e", "hi @al")
		val saved = Bundle().also {
			open(conn).also { check(1) }.saveInstanceState(it).pause().stop().destroy()
		}
		open(conn, state = saved)
		assertEquals("hi @al", composer.text.toString())
		composer.setSelection(composer.length())
		check(1)
		listOf("alice@e.org", "a b@e.org", "alice@", "@@alice").forEach { expect(it, 1, clear = true) }
		expect("hi @al", 2, "Alice", clear = true)
		open(FakeConn("!r1:e" to alice, mx = false))
		expect("@al", 0)
	}

	private fun idle() = org.robolectric.Shadows.shadowOf(act.mainLooper).idle()
	private fun m(id: String, name: String? = null) = Member(id, name, Membership.JOINED)
	private fun page(vararg members: Member) = MemberPage(members.toList())
	private fun type(s: String, clear: Boolean = false) {
		if (clear) composer.setText("")
		composer.append(s)
		idle()
	}
	private fun pick(i: Int, expected: String) {
		list().getChildAt(i).performClick()
		assertEquals(expected, composer.text.toString())
		assertEquals(View.GONE, bar()?.visibility ?: View.GONE)
	}
	private fun expect(s: String, loads: Int, vararg shown: String, clear: Boolean = false) =
		type(s, clear).also { check(loads, *shown) }
	private fun check(loads: Int, vararg shown: String) {
		assertEquals(loads, conn.loads)
		assertEquals(if (shown.isEmpty()) View.GONE else View.VISIBLE, bar()?.visibility ?: View.GONE)
		val l = bar()?.getChildAt(0) as? LinearLayout
		val n = l?.childCount ?: 0
		assertEquals(shown.toList(), List(n) { (l!!.getChildAt(it) as TextView).text.toString() })
	}

	private fun open(c: FakeConn, state: Bundle? = null, exec: Executor = Executor(Runnable::run)) =
		(org.robolectric.RuntimeEnvironment.getApplication() as LifecycleApplication).let { app ->
			org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("t", 0))
			conn = c
			`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
			`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
			`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(c))
			`when`(app.component.ioExecutor()).thenReturn(exec)
			val i = intent(app, c.source.id, "!r1:e")
			org.robolectric.Robolectric.buildActivity(ConnectorConversationActivity::class.java, i).also {
				act = it.get().apply { setTheme(R.style.BriarTheme) }
				it.create(state).start().resume().visible()
				idle()
				composer = act.findViewById(R.id.connectorConversationComposeText)
			}
		}

	private class FakeConn(vararg rooms: Pair<String, MemberPage?>, mx: Boolean = true) :
		org.briarproject.briar.api.connector.ReadOnlyConnector,
		ConnectorRoomMembers,
		org.briarproject.briar.api.connector.ConnectorTextSender {
		override val source = if (mx) ConnectorSources.MATRIX else ConnectorSources.TELEGRAM
		val pages = rooms.toMap().toMutableMap()
		var available = true
		var gen = 0
		var loads = 0
		var limit = 0
		var sends = 0
		fun nextSession(p: MemberPage?) = pages.set("!r1:e", p).also { gen++ }
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int) = emptyList<Nothing>()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) = Success(emptyList())
		override fun sendText(threadId: String, text: String) = ++sends > 0
		override fun prepareRoomMembers(threadId: String) = gen.takeIf { available }?.let { g ->
			object : ConnectorRoomMembers.PreparedMembers {
				override fun isCurrent() = gen == g
				override fun loadMembers(limit: Int) = pages[threadId].also {
					loads++
					this@FakeConn.limit = limit
				}
			}
		}
	}
}
