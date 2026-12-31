package org.briarproject.briar.android.connector

import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorConversationActivity.MemberListView
import org.briarproject.briar.android.connector.ConnectorConversationActivity.MemberStatusFilter as Status
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership.INVITED
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership.JOINED
import org.briarproject.briar.api.connector.ConnectorSources.MATRIX_ID
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.matrix.DisabledMatrixConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = LifecycleApplication::class)
class MatrixRosterServerTest {
	private val page = MemberPage(
		listOf(
			Member("@a:ex.org", "Alice", JOINED),
			Member("@ai:EX.ORG", "Alicia", INVITED),
			Member("@p:ex.org:8448", "Alice", JOINED),
			Member("@e:ex.org.x", "Alice", JOINED),
			Member("@s:a.ex.org", "Sub", JOINED),
			Member("@o:other.io", "ex.org", JOINED),
			Member("@v:[::1]:8448", "V6", JOINED),
			Member("not-an-id", "Broken", JOINED),
			Member("!r:ex.org", "RoomSigil", JOINED),
			Member("@b:ex.org:0", "ZeroPort", JOINED),
			Member("@b:ex.org/p", "Slash", JOINED),
			Member("@b:ex\u0430.org", "Homograph", JOINED),
		),
		hasMore = true,
	)

	@Test
	fun narrowsExactServerIgnoringLookalikesDisplayNamesAndInvalidIds() {
		val connector = FakeConnector(page)
		val first = openActivity(connector)
		val activity = first.get()
		val content = openRoster(activity)

		assertEquals(View.VISIBLE, content.serverBar.visibility)
		assertEquals(content.serverSpinner.id, content.serverLabel.labelFor)
		val expected =
			listOf("All servers", "[::1]:8448", "a.ex.org", "ex.org", "ex.org.x", "ex.org:8448", "other.io")
		assertEquals(expected, serverItems(content))
		assertEquals("12 of 12 loaded", content.count.text.toString())
		assertTrue(content.renderedText().contains("Showing first 12 members"))
		val badIds =
			listOf("@:ex.org", "@a:", "@a:ex.org:99999", "@a:ex.org:08448", "@a:ex..org", "@a:ex\u202e.org")
		badIds.forEach { assertNull(activity.canonicalMemberServer(it)) }

		pick(activity, content, "ex.org")
		assertFiltered(content, "2 of 12 loaded", "Alice (@a:ex.org) · Duplicate name\nAlicia (Invited)")

		content.filter.setText("alic")
		assertFiltered(
			content,
			"2 of 12 loaded",
			"Alice (@a:ex.org) · Duplicate name\nAlicia (@ai:EX.ORG) (Invited)",
		)
		content.statusButtons.getValue(Status.INVITED).performClick()
		assertFiltered(content, "1 of 12 loaded", "Alicia (@ai:EX.ORG) (Invited)")

		pick(activity, content, "ex.org:8448")
		assertEquals("0 of 12 loaded", content.count.text.toString())
		assertEquals("No matching loaded members.", content.renderedText())
		content.statusButtons.getValue(Status.ALL).performClick()
		assertFiltered(content, "1 of 12 loaded", "Alice (@p:ex.org:8448) · Duplicate name")

		content.filter.setText("")
		pick(activity, content, "[::1]:8448")
		assertFiltered(content, "1 of 12 loaded", "V6")

		pick(activity, content, "All servers")
		assertEquals("12 of 12 loaded", content.count.text.toString())
		assertTrue(content.renderedText().contains("Showing first 12 members"))
		assertTrue(content.renderedText().contains("Broken"))
		assertEquals(1, connector.loadCalls)

		pick(activity, content, "ex.org")
		content.filter.setText("ali")
		content.statusButtons.getValue(Status.JOINED).performClick()
		val saved = Bundle()
		first.saveInstanceState(saved).pause().stop().destroy()

		val reopened = reopenRoster(connector, saved)
		assertEquals("ex.org", reopened.serverFilter)
		assertEquals("ali", reopened.filter.text.toString())
		assertEquals(Status.JOINED, reopened.statusFilter)
		assertFiltered(reopened, "1 of 12 loaded", "Alice (@a:ex.org) · Duplicate name")
	}

	@Test
	fun hidesSingleServerResetsUnavailableServerAndClearsHiddenSelection() {
		val connector = FakeConnector(page)
		val first = openActivity(connector)
		val activity = first.get()
		val content = openRoster(activity)
		val copyId = activity.activeMembersDialog!!.getButton(DialogInterface.BUTTON_NEUTRAL)
		val actions =
			listOf(copyId, content.copyLink, content.findMessages, content.mention, content.directChat)

		content.memberRows.findViewWithTag<View>("@p:ex.org:8448").performClick()
		assertEquals("@p:ex.org:8448", content.selectedMember?.userId)
		assertTrue(actions.all { it.isEnabled })

		pick(activity, content, "ex.org")
		assertNull(content.selectedMember)
		assertTrue(actions.none { it.isEnabled })

		content.memberRows.findViewWithTag<View>("@a:ex.org").performClick()
		pick(activity, content, "All servers")
		assertEquals("@a:ex.org", content.selectedMember?.userId)
		assertTrue(actions.all { it.isEnabled })

		pick(activity, content, "other.io")
		val saved = Bundle()
		first.saveInstanceState(saved).pause().stop().destroy()

		connector.page =
			MemberPage(listOf(Member("@a:ex.org", "Alice", JOINED), Member("@b:a.ex.org", "Bob", JOINED)))
		val multi = reopenRoster(connector, saved)
		assertEquals(View.VISIBLE, multi.serverBar.visibility)
		assertNull(multi.serverFilter)
		assertEquals("2 of 2 loaded", multi.count.text.toString())

		val sameServer = listOf("@a:ex.org", "@b:EX.ORG", "bad").map { Member(it, it, JOINED) }
		connector.page = MemberPage(sameServer)
		val single = reopenRoster(connector, saved)
		assertEquals(View.GONE, single.serverBar.visibility)
		assertNull(single.serverFilter)
		assertEquals("3 of 3 loaded", single.count.text.toString())

		activity.bindMemberFilter(single, MemberPage(emptyList()))
		assertEquals(View.GONE, single.serverBar.visibility)
		assertNull(single.serverFilter)
	}

	private fun serverItems(content: MemberListView) = (0 until content.serverSpinner.adapter.count)
		.map { content.serverSpinner.adapter.getItem(it).toString() }

	private fun pick(activity: ConnectorConversationActivity, content: MemberListView, label: String) {
		val index = serverItems(content).indexOf(label)
		assertTrue("Missing server option: $label", index >= 0)
		content.serverSpinner.setSelection(index)
		shadowOf(activity.mainLooper).idle()
	}

	private fun assertFiltered(content: MemberListView, count: String, rows: String) {
		assertEquals(count, content.count.text.toString())
		assertEquals("Loaded members only\n$rows", content.renderedText())
	}

	private fun openRoster(activity: ConnectorConversationActivity): MemberListView {
		activity.showRoomMembers()
		shadowOf(activity.mainLooper).idle()
		return MemberListView.findIn(activity.activeMembersDialog!!)!!
	}

	private fun reopenRoster(connector: FakeConnector, saved: Bundle) =
		MemberListView.findIn(openActivity(connector, saved).get().activeMembersDialog!!)!!

	private fun openActivity(connector: FakeConnector, state: Bundle? = null) =
		(RuntimeEnvironment.getApplication() as LifecycleApplication).let { app ->
			Localizer.initialize(app.getSharedPreferences("test", 0))
			`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
			`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
			`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
			`when`(app.component.ioExecutor()).thenReturn(Executor { r -> r.run() })
			val intent = ConnectorConversationActivity.intent(app, MATRIX_ID, "!roster-srv:ex")
			Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent).also {
				it.get().setTheme(R.style.BriarTheme)
				it.create(state).start().resume().visible()
				shadowOf(it.get().mainLooper).idle()
			}
		}

	private class FakeConnector(var page: MemberPage) :
		ReadOnlyConnector by DisabledMatrixConnector(),
		ConnectorRoomMembers,
		ConnectorTextSender {
		var loadCalls = 0
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun sendText(threadId: String, text: String) = true
		override fun prepareRoomMembers(threadId: String) =
			object : ConnectorRoomMembers.PreparedMembers {
				override fun isCurrent() = true
				override fun loadMembers(limit: Int) = page.also { loadCalls++ }
			}
	}
}
