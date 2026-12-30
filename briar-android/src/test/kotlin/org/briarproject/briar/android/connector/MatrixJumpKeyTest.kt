package org.briarproject.briar.android.connector

import android.app.Application
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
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
class MatrixJumpKeyTest {

	private var clicks = 0
	private val activity = run {
		val preferences = RuntimeEnvironment.getApplication().getSharedPreferences("test", 0)
		Localizer.initialize(preferences)
		Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
	}
	private val button = View(activity).apply { setOnClickListener { clicks++ } }
	private val findBar = View(activity).apply { visibility = View.GONE }

	init {
		activity.setTheme(R.style.BriarTheme)
		setField("jumpToLatestButton", button)
		setField("findBar", findBar)
		setField("findQuery", EditText(activity))
		setField("findCount", TextView(activity))
		setField("findPrevious", ImageButton(activity))
		setField("findNext", ImageButton(activity))
	}

	private fun setField(name: String, value: Any) {
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply {
			isAccessible = true
			set(activity, value)
		}
	}

	private fun press(
		meta: Int = KeyEvent.META_CTRL_ON,
		action: Int = KeyEvent.ACTION_DOWN,
		repeat: Int = 0,
		keyCode: Int = KeyEvent.KEYCODE_DPAD_DOWN,
	) = activity.dispatchKeyEvent(KeyEvent(0L, 0L, action, keyCode, repeat, meta))

	@Test fun ctrlDownClicksTheShownButtonOncePerPress() {
		assertTrue(press())
		// The click hides the real button; the rest of the press is still consumed.
		button.visibility = View.GONE
		assertTrue(press(repeat = 1))
		assertTrue(press(meta = 0, repeat = 2))
		assertTrue(press(action = KeyEvent.ACTION_UP))
		assertEquals(1, clicks)
	}

	@Test fun ctrlDownClicksWithFindOpen() {
		findBar.visibility = View.VISIBLE
		assertTrue(press())
		assertEquals(1, clicks)
	}

	@Test fun hiddenButtonLeavesTheWholePressAlone() {
		button.visibility = View.GONE
		assertFalse(press())
		// A key held since before the button appeared does not jump.
		button.visibility = View.VISIBLE
		assertFalse(press(repeat = 1))
		assertFalse(press(action = KeyEvent.ACTION_UP))
		assertEquals(0, clicks)
	}

	@Test fun otherChordsAreLeftAlone() {
		assertFalse(press(meta = 0))
		assertFalse(press(meta = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON))
		assertFalse(press(meta = KeyEvent.META_ALT_ON))
		assertFalse(press(keyCode = KeyEvent.KEYCODE_DPAD_UP))
		assertEquals(0, clicks)
	}
}
