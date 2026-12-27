package org.briarproject.briar.android.connector

import android.app.Application
import android.view.KeyEvent
import android.widget.EditText
import androidx.fragment.app.FragmentController
import androidx.savedstate.SavedStateRegistryController
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessageEditor
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.withSettings
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ConnectorEditLastShortcutTest {
	private val activity = run {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		Robolectric.buildActivity(ConnectorConversationActivity::class.java).get().apply {
			setTheme(R.style.BriarTheme)
		}
	}
	private val composer = ConnectorComposeText(activity)
	private val own = messageForConfirmation("latest")
	private val ineligible = listOf(
		own.copy(connectorMessageId = "incoming", isOutgoing = false),
		own.copy(connectorMessageId = "failed", localEchoStatus = ConnectorLocalEchoStatus.FAILED),
		own.copy(connectorMessageId = "deleted", type = ConnectorMessageType.DELETED),
		own.copy(connectorMessageId = "photo", type = ConnectorMessageType.PHOTO),
	)

	init {
		getField<SavedStateRegistryController>(activity, "mSavedStateRegistryController")
			.performRestore(null)
		getField<FragmentController>(activity, "mFragments").apply {
			attachHost(null)
			dispatchCreate()
			dispatchActivityCreated()
			dispatchStart()
			dispatchResume()
		}
		val editor = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorMessageEditor::class.java),
		)
		setField(activity, "connector", editor)
		setField(activity, "threadId", "room")
		setField(activity, "composeText", composer)
		activity.bindSendShortcut()
		load(listOf(messageForConfirmation("older"), own) + ineligible)
	}

	private fun load(rows: List<ConnectorConversationMessageItem>) {
		setField(activity, "messageState", ConnectorConversationMessageListState(messages = rows))
	}

	private fun up(repeat: Int = 0, meta: Int = 0): Boolean = composer.dispatchKeyEvent(
		KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP, repeat, meta),
	)

	private fun dialog() = activity.supportFragmentManager.run {
		executePendingTransactions()
		findFragmentByTag(ConnectorEditMessageDialogFragment.TAG) as? ConnectorEditMessageDialogFragment
	}

	@Test fun opensNewestEligibleOwnText() {
		assertTrue(up())
		val edit = dialog()!!
		assertEquals("latest", edit.requireArguments().getString("messageId"))
		val input = edit.requireDialog().findViewById<EditText>(android.R.id.edit)
		assertEquals("typo", input!!.text.toString())
	}

	@Test fun preservesDraftAndNormalNavigation() {
		for (draft in listOf("hello", " ")) {
			composer.setText(draft)
			up()
			assertEquals(draft, composer.text.toString())
		}
		composer.setText("")
		up(meta = KeyEvent.META_SHIFT_ON)
		up(repeat = 1)
		assertNull(dialog())
	}

	@Test fun ignoresIneligibleRows() {
		load(ineligible)
		up()
		assertNull(dialog())
	}

	@Test fun requiresEditorCapability() {
		setField(activity, "connector", mock(ReadOnlyConnector::class.java))
		up()
		assertNull(dialog())
	}
}
