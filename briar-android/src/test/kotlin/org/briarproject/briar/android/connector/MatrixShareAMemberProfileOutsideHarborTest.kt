package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.widget.TextView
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixShareAMemberProfileOutsideHarborTest {
	private var current = true
	private lateinit var activity: ConnectorConversationActivity
	private lateinit var content: ConnectorConversationActivity.MemberListView

	@Before
	fun openRoster() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val page = MemberPage(
			listOf(
				Member("@a+b=c:example.org:8448", "Alice", JOINED),
				Member("@bad:example.org/path", "Bad", JOINED),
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
					override fun isCurrent() = current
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
		activity.showRoomMembers()
		shadowOf(activity.mainLooper).idle()
		content = ConnectorConversationActivity.MemberListView.findIn(activity.activeMembersDialog!!)!!
	}

	private fun select(label: String) {
		val rows = content.memberRows
		(0 until rows.childCount).map { rows.getChildAt(it) as TextView }
			.first { it.text.toString() == label }.performClick()
	}

	private fun nextStarted() = shadowOf(activity).nextStartedActivity

	@Test
	fun sharesEscapedProfileLinkOfSelectedRowOnly() {
		assertFalse(content.shareLink.isEnabled)
		content.shareLink.performClick()
		select("Bad")
		assertFalse(content.shareLink.isEnabled)
		content.shareLink.performClick()
		assertNull(nextStarted())
		select("Alice")
		assertTrue(content.shareLink.isEnabled)
		content.shareLink.performClick()
		val chooser = nextStarted()
		assertEquals(Intent.ACTION_CHOOSER, chooser.action)
		@Suppress("DEPRECATION")
		val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
		assertEquals(Intent.ACTION_SEND, send.action)
		assertEquals("text/plain", send.type)
		assertEquals(
			"https://matrix.to/#/%40a%2Bb%3Dc%3Aexample.org%3A8448",
			send.getStringExtra(Intent.EXTRA_TEXT),
		)
		assertNull(send.getStringExtra(Intent.EXTRA_SUBJECT))
	}

	@Test
	fun expiredSessionDismissesWithoutSharing() {
		select("Alice")
		val dialog = activity.activeMembersDialog!!
		current = false
		content.shareLink.performClick()
		assertFalse(dialog.isShowing)
		assertNull(nextStarted())
	}

	@Test
	fun absentChooserReportsErrorAndKeepsRoster() {
		shadowOf(RuntimeEnvironment.getApplication()).checkActivities(true)
		select("Alice")
		content.shareLink.performClick()
		assertEquals(
			activity.getString(R.string.error_start_activity),
			ShadowToast.getTextOfLatestToast(),
		)
		assertTrue(activity.activeMembersDialog!!.isShowing)
	}
}
