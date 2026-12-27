package org.briarproject.briar.android.connector

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.View.MeasureSpec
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "w320dp-h568dp-mdpi")
class ConnectorMemberCopyLinkTest {
	private var current = true
	private lateinit var activity: ConnectorConversationActivity
	private lateinit var content: ConnectorConversationActivity.MemberListView
	private lateinit var clipboard: ClipboardManager

	@Before
	fun openRoster() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val page = MemberPage(
			listOf(
				Member("@alice:example.org:8448", "Alice", JOINED),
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
		clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		clipboard.setPrimaryClip(ClipData.newPlainText(null, "sentinel"))
		activity.showRoomMembers()
		shadowOf(activity.mainLooper).idle()
		content = ConnectorConversationActivity.MemberListView.findIn(activity.activeMembersDialog!!)!!
	}

	private fun select(label: String) {
		val rows = content.memberRows
		(0 until rows.childCount).map { rows.getChildAt(it) as TextView }
			.first { it.text.toString() == label }.performClick()
	}

	@Test
	fun copiesSensitiveProfileLinkOnlyForValidSelection() {
		assertFalse(content.copyLink.isEnabled)
		content.copyLink.performClick()
		assertEquals("sentinel", clipboard.primaryClip!!.getItemAt(0).text)
		select("Bad")
		assertFalse(content.copyLink.isEnabled)
		content.copyLink.performClick()
		assertEquals("sentinel", clipboard.primaryClip!!.getItemAt(0).text)
		select("Alice")
		assertTrue(content.copyLink.isEnabled)
		content.copyLink.performClick()
		val clip = clipboard.primaryClip!!
		assertEquals("https://matrix.to/#/%40alice%3Aexample.org%3A8448", clip.getItemAt(0).text)
		assertTrue(clip.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
	}

	@Test
	fun expiredSessionDismissesWithoutCopying() {
		select("Alice")
		val dialog = activity.activeMembersDialog!!
		current = false
		content.copyLink.performClick()
		assertFalse(dialog.isShowing)
		assertEquals("sentinel", clipboard.primaryClip!!.getItemAt(0).text)
	}

	@Test
	fun narrowDialog() = checkLayout(280, 544)

	@Test
	@Config(qualifiers = "w640dp-h360dp-land-mdpi")
	fun landscapeDialog() = checkLayout(580, 336)

	private fun checkLayout(width: Int, height: Int) {
		content.mention.visibility = View.VISIBLE
		val decor = activity.activeMembersDialog!!.window!!.decorView
		decor.measure(
			MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
			MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST),
		)
		decor.layout(0, 0, width, decor.measuredHeight)
		val visible = Rect()
		assertTrue(content.scroll.getGlobalVisibleRect(visible))
		assertTrue(visible.height() >= 48)
		select("Alice")
		val button = content.copyLink
		assertTrue(button.getGlobalVisibleRect(visible))
		assertEquals(button.width, visible.width())
		assertEquals(button.height, visible.height())
		assertTrue(button.right <= content.findMessages.left)
	}
}
