package org.briarproject.briar.android.connector

import android.app.Application
import android.content.DialogInterface
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership.JOINED
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixInsertSeveralMemberMentionsTogetherTest {
	private lateinit var draft: EditText
	private lateinit var activity: ConnectorConversationActivity
	private lateinit var content: ConnectorConversationActivity.MemberListView

	@Before
	fun openRoster() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val page = MemberPage(
			(1..6).map { Member("@$it:example.org", "Alex", JOINED) } + listOf(
				Member("@1:example.org", "Duplicate", JOINED),
				Member("invalid", "Bad", JOINED),
				Member("@guest:example.org", "Guest", ConnectorRoomMembers.Membership.INVITED),
			),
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
					override fun isCurrent() = true
					override fun loadMembers(limit: Int) = page
				}
		}
		activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		fun setField(name: String, value: Any) {
			activity.javaClass.getDeclaredField(name).apply {
				isAccessible = true
				set(activity, value)
			}
		}
		setField("threadId", "!room:example.org")
		setField("connector", connector)
		activity.ioExecutor = Executor { it.run() }
		draft = EditText(activity).apply {
			setText("leftRIGHT")
			setSelection(4)
		}
		setField("composeBar", draft)
		setField("composeText", draft)
		activity.showRoomMembers()
		shadowOf(activity.mainLooper).idle()
		content = ConnectorConversationActivity.MemberListView.findIn(activity.activeMembersDialog!!)!!
	}

	private fun picker(): AlertDialog {
		assertTrue(content.mentionSeveral.isShown)
		content.mentionSeveral.performClick()
		return ShadowDialog.getLatestDialog() as AlertDialog
	}

	private fun AlertDialog.toggle(index: Int) {
		listView.performItemClick(listView.adapter.getView(index, null, listView), index, index.toLong())
	}

	@Test
	fun insertsOnlyFiveDistinctJoinedIdsInSelectionOrderAtCursor() {
		val dialog = picker()
		val insert = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
		assertFalse(insert.isEnabled)
		assertEquals(6, dialog.listView.count)
		assertEquals("Alex (@1:example.org)", dialog.listView.adapter.getItem(0))
		assertEquals("Alex (@2:example.org)", dialog.listView.adapter.getItem(1))
		for (i in 0..5) dialog.toggle(i)
		assertFalse(dialog.listView.isItemChecked(5))
		dialog.toggle(0)
		dialog.toggle(5)
		assertEquals("leftRIGHT", draft.text.toString())
		insert.performClick()
		shadowOf(activity.mainLooper).idle()
		val prefix = "left " + (2..6).joinToString(" ") { "@$it:example.org" } + " "
		assertEquals(prefix + "RIGHT", draft.text.toString())
		assertEquals(prefix.length, draft.selectionStart)
		assertEquals(prefix.length, draft.selectionEnd)
	}

	@Test
	fun cancellationPreservesDraftAndClearsChoices() {
		val dialog = picker()
		dialog.toggle(1)
		dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		shadowOf(activity.mainLooper).idle()
		assertEquals("leftRIGHT", draft.text.toString())
		assertEquals(4, draft.selectionStart)
		assertFalse(picker().getButton(DialogInterface.BUTTON_POSITIVE).isEnabled)
	}
}
