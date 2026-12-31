package org.briarproject.briar.android.connector

import android.app.Application
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.View
import android.widget.EditText
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.matrix.DisabledMatrixConnector
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.setField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixShortcutHelpTest {
	@Test
	fun helpListsOnlyKeysThatWouldAct() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val findBar = View(activity).apply { visibility = View.GONE }
		val composeBar = View(activity).apply { visibility = View.GONE }
		val composeText = EditText(activity)
		val latest = View(activity).apply { visibility = View.GONE }
		setField(activity, "findBar", findBar)
		setField(activity, "composeBar", composeBar)
		setField(activity, "composeText", composeText)
		setField(activity, "jumpToLatestButton", latest)
		setField(activity, "connector", DisabledMatrixConnector())
		fun help(): List<Pair<Int, Int>> {
			val groups = mutableListOf<KeyboardShortcutGroup>()
			activity.onProvideKeyboardShortcuts(groups, null, 0)
			assertEquals("Conversation", groups.single().label.toString())
			return groups.single().items.map { it.keycode to it.modifiers }
		}
		val find = KeyEvent.KEYCODE_F to KeyEvent.META_CTRL_ON
		val whileFinding = listOf(
			find,
			KeyEvent.KEYCODE_F3 to 0,
			KeyEvent.KEYCODE_F3 to KeyEvent.META_SHIFT_ON,
			KeyEvent.KEYCODE_ESCAPE to 0,
		)

		// A read-only room offers no composer keys.
		assertEquals(listOf(find), help())
		findBar.visibility = View.VISIBLE
		assertEquals(whileFinding, help())

		findBar.visibility = View.GONE
		latest.visibility = View.VISIBLE
		composeBar.visibility = View.VISIBLE
		assertEquals(
			listOf(
				find,
				KeyEvent.KEYCODE_DPAD_DOWN to KeyEvent.META_CTRL_ON,
				KeyEvent.KEYCODE_ENTER to KeyEvent.META_CTRL_ON,
			),
			help(),
		)

		// A send or upload leaves the composer visible but unusable.
		val composerIdle = help()
		val composerBusy = composerIdle.dropLast(1)
		composeText.isEnabled = false
		assertEquals(composerBusy, help())
		composeText.isEnabled = true
		setField(activity, "sendInFlight", true)
		assertEquals(composerBusy, help())
	}
}
