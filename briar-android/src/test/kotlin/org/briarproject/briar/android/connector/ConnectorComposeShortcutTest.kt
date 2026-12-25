package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.recyclerview.widget.LinearLayoutManager
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.matrix.DisabledMatrixConnector
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ConnectorComposeShortcutTest {

	@get:Rule val rule = InstantTaskExecutorRule()

	private val work = mutableListOf<Runnable>()
	private val activity = run {
		val preferences = RuntimeEnvironment.getApplication().getSharedPreferences("test", 0)
		Localizer.initialize(preferences)
		val intent = Intent()
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
		Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent).get()
	}
	private val composeText = ConnectorComposeText(activity).apply {
		inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
	}

	init {
		val sender = object : ConnectorTextSender {
			override fun sendText(threadId: String, text: String) = true
		}
		activity.setTheme(R.style.BriarTheme)
		setField("list", BriarRecyclerView(activity))
		setField("layoutManager", LinearLayoutManager(activity))
		setField("findBar", View(activity))
		setField("findQuery", EditText(activity))
		setField("findCount", TextView(activity))
		setField("findPrevious", ImageButton(activity))
		setField("findNext", ImageButton(activity))
		setField("composeBar", View(activity))
		setField("composeText", composeText)
		setField("sendButton", Button(activity))
		setField("attachButton", ImageButton(activity))
		setField("fileButton", ImageButton(activity))
		setField("textSender", sender)
		setField("connector", DisabledMatrixConnector())
		setField("threadId", "!room:example.org")
		activity.ioExecutor = Executor { work.add(it) }
		activity.bindSendShortcut()
	}

	private fun setField(name: String, value: Any) {
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply {
			isAccessible = true
			set(activity, value)
		}
	}

	private fun type(text: String) {
		composeText.setText(text)
		composeText.setSelection(composeText.length())
	}

	private fun press(
		keyCode: Int,
		action: Int = KeyEvent.ACTION_DOWN,
		repeat: Int = 0,
		meta: Int = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON,
	) = composeText.dispatchKeyEvent(KeyEvent(0L, 0L, action, keyCode, repeat, meta))

	@Test fun ctrlEnterSendsOncePerPressFromEitherEnterKey() {
		for (keyCode in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) {
			work.clear()
			setField("sendInFlight", false)
			composeText.isEnabled = true
			type("hello")
			press(keyCode)
			assertEquals(1, work.size)
			// Even with the composer usable again, the held key and its release send nothing.
			setField("sendInFlight", false)
			composeText.isEnabled = true
			press(keyCode, repeat = 1)
			press(keyCode, action = KeyEvent.ACTION_UP)
			assertEquals(1, work.size)
			assertEquals("hello", composeText.text.toString())
		}
	}

	@Test fun ctrlEnterSendsNothingForBlankTextOrWhileSending() {
		type("  \n ")
		press(KeyEvent.KEYCODE_ENTER)
		assertEquals(0, work.size)
		type("hello")
		setField("sendInFlight", true)
		press(KeyEvent.KEYCODE_ENTER)
		assertEquals(0, work.size)
	}

	@Test fun plainEnterInsertsNewLine() {
		type("hello")
		press(KeyEvent.KEYCODE_ENTER, meta = 0)
		press(KeyEvent.KEYCODE_ENTER, action = KeyEvent.ACTION_UP, meta = 0)
		assertEquals("hello\n", composeText.text.toString())
		assertEquals(0, work.size)
	}
}
