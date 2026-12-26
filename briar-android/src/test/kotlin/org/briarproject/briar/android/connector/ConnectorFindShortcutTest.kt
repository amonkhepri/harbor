package org.briarproject.briar.android.connector

import android.app.Application
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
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
class ConnectorFindShortcutTest {

	private val activity = run {
		val preferences = RuntimeEnvironment.getApplication().getSharedPreferences("test", 0)
		Localizer.initialize(preferences)
		Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
	}
	private val findBar = View(activity).apply { visibility = View.GONE }
	private val findQuery = EditText(activity)

	init {
		activity.setTheme(R.style.BriarTheme)
		setField("findBar", findBar)
		setField("findQuery", findQuery)
		setField("findCount", TextView(activity))
		setField("findPrevious", ImageButton(activity))
		setField("findNext", ImageButton(activity))
		setField("connector", DisabledMatrixConnector())
	}

	private fun setField(name: String, value: Any?) {
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply {
			isAccessible = true
			set(activity, value)
		}
	}

	private fun press(
		keyCode: Int,
		meta: Int = 0,
		action: Int = KeyEvent.ACTION_DOWN,
		repeat: Int = 0,
	) = activity.dispatchKeyEvent(KeyEvent(0L, 0L, action, keyCode, repeat, meta))

	private fun ctrlF() = press(KeyEvent.KEYCODE_F, KeyEvent.META_CTRL_ON)

	@Test fun ctrlFOpensFindAndKeepsItOpenWithItsQuery() {
		assertTrue(ctrlF())
		assertEquals(View.VISIBLE, findBar.visibility)
		findQuery.setText("hello")
		// The held key, even after Ctrl is let go, neither toggles find nor types into it.
		assertTrue(press(KeyEvent.KEYCODE_F, KeyEvent.META_CTRL_ON, repeat = 1))
		assertTrue(press(KeyEvent.KEYCODE_F, repeat = 2))
		assertTrue(press(KeyEvent.KEYCODE_F, action = KeyEvent.ACTION_UP))
		assertTrue(ctrlF())
		assertEquals(View.VISIBLE, findBar.visibility)
		assertEquals("hello", findQuery.text.toString())
	}

	@Test fun escapeClosesFindAndConsumesTheWholePress() {
		ctrlF()
		findQuery.setText("hello")
		assertTrue(press(KeyEvent.KEYCODE_ESCAPE))
		assertEquals(View.GONE, findBar.visibility)
		assertEquals("", findQuery.text.toString())
		assertTrue(press(KeyEvent.KEYCODE_ESCAPE, repeat = 1))
		assertTrue(press(KeyEvent.KEYCODE_ESCAPE, action = KeyEvent.ACTION_UP))
	}

	@Test fun otherKeysAndEscapeWithFindClosedAreLeftAlone() {
		assertFalse(press(KeyEvent.KEYCODE_ESCAPE))
		assertFalse(press(KeyEvent.KEYCODE_F))
		assertFalse(press(KeyEvent.KEYCODE_F, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON))
		assertFalse(press(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON))
		assertEquals(View.GONE, findBar.visibility)
	}

	@Test fun ctrlFDoesNothingWhereFindIsNotOffered() {
		val telegram = object : ReadOnlyConnector by DisabledMatrixConnector() {
			override val source = ConnectorSources.TELEGRAM
		}
		for (connector in listOf(telegram, null)) {
			setField("connector", connector)
			assertFalse(ctrlF())
			assertEquals(View.GONE, findBar.visibility)
		}
	}
}
