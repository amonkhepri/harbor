package org.briarproject.briar.android.connector

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import android.widget.EditText
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorConversationActivity.MemberListView
import org.briarproject.briar.android.connector.ConnectorConversationActivity.MemberStatusFilter as Status
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership
import org.briarproject.briar.api.connector.ConnectorSources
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
class MatrixRosterStatusTest {
	private val mixedPage = MemberPage(
		listOf(
			Member("@a:ex", "Alex", Membership.JOINED),
			Member("@b:ex", "Bob", Membership.JOINED),
			Member("@ai:ex", "Alex", Membership.INVITED),
			Member("@c:ex", "Carol", Membership.INVITED),
		),
		hasMore = true,
	)

	@Test
	fun filtersMixedPageByStatusQueryCountsAndRecreation() {
		val connector = FakeConnector(mixedPage)
		val first = openActivity(connector)
		val content = openRoster(first.get())
		assertEquals(View.VISIBLE, content.statusBar.visibility)
		assertEquals(Status.ALL, content.statusFilter)
		assertEquals("4 of 4 loaded", content.count.text.toString())
		assertTrue(content.renderedText().contains("Showing first 4 members"))

		content.pick(Status.JOINED)
		assertFiltered(content, "2 of 4 loaded", "Alex (@a:ex) · Duplicate name\nBob")

		content.pick(Status.INVITED)
		assertFiltered(
			content,
			"2 of 4 loaded",
			"Alex (@ai:ex) (Invited) · Duplicate name\nCarol (Invited)",
		)

		content.filter.setText("alex")
		assertFiltered(content, "1 of 4 loaded", "Alex (@ai:ex) (Invited) · Duplicate name")

		content.pick(Status.JOINED)
		assertFiltered(content, "1 of 4 loaded", "Alex (@a:ex) · Duplicate name")

		content.pick(Status.ALL)
		assertFiltered(
			content,
			"2 of 4 loaded",
			"Alex (@a:ex) · Duplicate name\nAlex (@ai:ex) (Invited) · Duplicate name",
		)

		content.filter.setText("")
		assertEquals("4 of 4 loaded", content.count.text.toString())
		assertTrue(content.renderedText().contains("Showing first 4 members"))
		assertEquals(1, connector.loadCalls)

		content.filter.setText("alex")
		content.pick(Status.INVITED)
		val saved = Bundle()
		first.saveInstanceState(saved).pause().stop().destroy()
		val reopened = MemberListView.findIn(openActivity(connector, saved).get().activeMembersDialog!!)!!
		assertEquals(Status.INVITED, reopened.statusFilter)
		assertEquals("alex", reopened.filter.text.toString())
		assertFiltered(reopened, "1 of 4 loaded", "Alex (@ai:ex) (Invited) · Duplicate name")
	}

	@Test
	fun handlesEmptyStatusIntersectionsAndEmptyPage() {
		val activity = openActivity(
			FakeConnector(MemberPage(listOf(Member("@a:ex", "Alice", Membership.JOINED)))),
		).get()
		val content = openRoster(activity)

		content.pick(Status.INVITED)
		assertNoMatches(content, "0 of 1 loaded")
		assertEquals(View.VISIBLE, content.statusBar.visibility)
		assertEquals(View.GONE, content.memberRows.visibility)

		content.pick(Status.JOINED)
		assertFiltered(content, "1 of 1 loaded", "Alice")

		activity.bindMemberFilter(content, mixedPage)
		content.filter.setText("carol")
		assertNoMatches(content, "0 of 4 loaded")
		content.pick(Status.INVITED)
		assertFiltered(content, "1 of 4 loaded", "Carol (@c:ex) (Invited)")

		activity.bindMemberFilter(content, MemberPage(emptyList()))
		listOf(content.statusBar, content.filter, content.count)
			.forEach { assertEquals(View.GONE, it.visibility) }
	}

	@Test
	fun hidingSelectedMemberByStatusClearsSelectionBeforeMemberActions() {
		val activity = openActivity(FakeConnector(mixedPage)).get()
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		clipboard.setPrimaryClip(ClipData.newPlainText(null, "sentinel"))
		val composer = activity.findViewById<EditText>(R.id.connectorConversationComposeText)
		val findBar = activity.findViewById<View>(R.id.connectorConversationFindBar)

		val content = openRoster(activity)
		val dialog = activity.activeMembersDialog!!
		val copyId = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
		val actions =
			listOf(copyId, content.copyLink, content.findMessages, content.mention, content.directChat)
		fun assertCleared() {
			assertNull(content.selectedMember)
			assertTrue(actions.none { it.isEnabled })
		}

		content.memberRows.findViewWithTag<View>("@c:ex").performClick()
		assertEquals("@c:ex", content.selectedMember?.userId)
		assertTrue(actions.all { it.isEnabled })

		content.pick(Status.JOINED)
		assertCleared()
		actions.forEach { it.performClick() }
		shadowOf(activity.mainLooper).idle()
		assertEquals("sentinel", clipboard.primaryClip!!.getItemAt(0).text)
		assertEquals("", composer.text.toString())
		assertEquals(View.GONE, findBar.visibility)
		assertNull(shadowOf(activity).nextStartedActivity)
		assertTrue(dialog.isShowing)

		content.pick(Status.ALL)
		assertCleared()

		content.memberRows.findViewWithTag<View>("@b:ex").performClick()
		content.pick(Status.JOINED)
		assertEquals("@b:ex", content.selectedMember?.userId)
		assertTrue(actions.all { it.isEnabled })
		content.filter.setText("carol")
		assertCleared()
	}

	private fun MemberListView.pick(status: Status) = statusButtons.getValue(status).performClick()

	private fun assertFiltered(content: MemberListView, count: String, rows: String) {
		assertEquals(count, content.count.text.toString())
		assertEquals("Loaded members only\n$rows", content.renderedText())
	}

	private fun assertNoMatches(content: MemberListView, count: String) {
		assertEquals(count, content.count.text.toString())
		assertEquals("No matching loaded members.", content.renderedText())
	}

	private fun openRoster(activity: ConnectorConversationActivity): MemberListView {
		activity.showRoomMembers()
		shadowOf(activity.mainLooper).idle()
		return MemberListView.findIn(activity.activeMembersDialog!!)!!
	}

	private fun openActivity(connector: FakeConnector, state: Bundle? = null) =
		(RuntimeEnvironment.getApplication() as LifecycleApplication).let { app ->
			Localizer.initialize(app.getSharedPreferences("test", 0))
			`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
			`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
			`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
			`when`(app.component.ioExecutor()).thenReturn(Executor { r -> r.run() })
			val intent =
				ConnectorConversationActivity.intent(app, ConnectorSources.MATRIX_ID, "!roster-status:ex")
			Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent).also {
				it.get().setTheme(R.style.BriarTheme)
				it.create(state).start().resume().visible()
				shadowOf(it.get().mainLooper).idle()
			}
		}

	private class FakeConnector(private val page: MemberPage) :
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
