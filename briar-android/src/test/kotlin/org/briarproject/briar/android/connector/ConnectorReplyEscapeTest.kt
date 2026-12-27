package org.briarproject.briar.android.connector

import android.app.Application
import android.view.KeyEvent
import android.view.View
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.matrix.DisabledMatrixConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ConnectorReplyEscapeTest {
	private val activity = run {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
	}
	private val composer = ConnectorComposeText(activity)
	private val replyBar = View(activity)

	init {
		activity.setTheme(R.style.BriarTheme)
		setField("connector", DisabledMatrixConnector())
		setField("composeBar", View(activity))
		setField("composeText", composer)
		setField("replyBar", replyBar)
		activity.bindSendShortcut()
		composer.setText("draft")
	}

	private fun setField(name: String, value: Any) {
		activity.javaClass.getDeclaredField(name).apply {
			isAccessible = true
			set(activity, value)
		}
	}

	private fun escape(action: Int = KeyEvent.ACTION_DOWN, repeat: Int = 0, meta: Int = 0) =
		composer.dispatchKeyEvent(KeyEvent(0L, 0L, action, KeyEvent.KEYCODE_ESCAPE, repeat, meta))

	@Test fun escapeClearsOnlyTheOriginalReplyAndKeepsDraft() {
		activity.setReplyTarget(ConnectorReplyTarget("first", "First"))
		assertTrue(escape())
		assertEquals(View.GONE, replyBar.visibility)
		assertEquals("draft", composer.text.toString())
		activity.setReplyTarget(ConnectorReplyTarget("second", "Second"))
		assertTrue(escape(repeat = 1))
		assertTrue(escape(KeyEvent.ACTION_UP))
		assertEquals(View.VISIBLE, replyBar.visibility)
	}

	@Test fun escapeWithoutReplyFallsThrough() {
		assertFalse(escape())
		assertFalse(escape(KeyEvent.ACTION_UP))
		assertEquals("draft", composer.text.toString())
	}

	@Test fun modifiedEscapeAndEscapeWhileSendingLeaveReplyAlone() {
		activity.setReplyTarget(ConnectorReplyTarget("first", "First"))
		assertFalse(escape(meta = KeyEvent.META_CTRL_ON))
		setField("sendInFlight", true)
		assertFalse(escape())
		assertEquals(View.VISIBLE, replyBar.visibility)
	}
}
