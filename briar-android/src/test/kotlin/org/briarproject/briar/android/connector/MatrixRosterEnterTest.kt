package org.briarproject.briar.android.connector

import android.content.DialogInterface
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorConversationActivity.MemberListView
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership
import org.briarproject.briar.api.connector.ConnectorSources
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
class MatrixRosterEnterTest {
	private val connector = FakeConnector()
	private val enterKeys = listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)

	@Test
	fun doneAndEnterSelectOnlyASingleShownMemberWithoutRunningAnAction() {
		val (activity, content) = openRoster()
		assertEquals(EditorInfo.IME_ACTION_DONE, content.filter.imeOptions)
		for (query in listOf("", "nobody")) {
			content.filter.setText(query)
			content.filter.onEditorAction(EditorInfo.IME_ACTION_DONE)
			enterKeys.forEach { content.press(it) }
			assertNull(content.selectedMember)
		}

		content.filter.setText("bob")
		content.filter.onEditorAction(EditorInfo.IME_ACTION_DONE)
		assertSelected(activity, content, "@bob:ex")

		for (key in enterKeys) {
			content.filter.setText("nobody")
			content.filter.setText("alice")
			assertTrue(content.press(key, repeat = 1))
			assertNull(content.selectedMember)
			assertTrue(content.press(key))
			assertTrue(content.press(key, repeat = 1))
			assertTrue(content.press(key, action = KeyEvent.ACTION_UP))
			assertSelected(activity, content, "@alice:ex")
		}

		// Widening the filter keeps the selection, and Enter does not change it.
		content.filter.setText("")
		enterKeys.forEach { content.press(it) }
		assertEquals("@alice:ex", content.selectedMember?.userId)

		content.filter.setText("bob")
		connector.current = false
		content.press(KeyEvent.KEYCODE_ENTER)
		shadowOf(activity.mainLooper).idle()
		assertNull(content.selectedMember)
		assertNull(activity.activeMembersDialog)
	}

	private fun assertSelected(
		activity: ConnectorConversationActivity,
		content: MemberListView,
		userId: String,
	) {
		shadowOf(activity.mainLooper).idle()
		val dialog = activity.activeMembersDialog!!
		assertEquals(userId, content.selectedMember?.userId)
		assertTrue(dialog.getButton(DialogInterface.BUTTON_NEUTRAL).isEnabled)
		assertTrue(content.findMessages.isEnabled)
		assertNull(shadowOf(activity).nextStartedActivity)
	}

	private fun MemberListView.press(key: Int, repeat: Int = 0, action: Int = KeyEvent.ACTION_DOWN) =
		filter.dispatchKeyEvent(KeyEvent(0L, 0L, action, key, repeat))

	private fun openRoster(): Pair<ConnectorConversationActivity, MemberListView> {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		Localizer.initialize(app.getSharedPreferences("test", 0))
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { r -> r.run() })
		val intent =
			ConnectorConversationActivity.intent(app, ConnectorSources.MATRIX_ID, "!roster-enter:ex")
		val controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		controller.get().setTheme(R.style.BriarTheme)
		val activity = controller.setup().get()
		activity.showRoomMembers()
		shadowOf(activity.mainLooper).idle()
		return activity to MemberListView.findIn(activity.activeMembersDialog!!)!!
	}

	private class FakeConnector :
		ReadOnlyConnector by DisabledMatrixConnector(),
		ConnectorRoomMembers {
		var current = true
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun prepareRoomMembers(threadId: String) =
			object : ConnectorRoomMembers.PreparedMembers {
				override fun isCurrent() = current
				override fun loadMembers(limit: Int) = MemberPage(
					listOf(
						Member("@alice:ex", "Alice", Membership.JOINED),
						Member("@bob:ex", "Bob", Membership.JOINED),
					),
				)
			}
	}
}
