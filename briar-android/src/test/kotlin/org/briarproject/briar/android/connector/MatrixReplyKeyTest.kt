package org.briarproject.briar.android.connector

import android.app.Application
import android.view.KeyEvent
import android.view.View
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorReplySender
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixReplyKeyTest {
	private val activity = run {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		Robolectric.buildActivity(ConnectorConversationActivity::class.java).get().apply {
			setTheme(R.style.BriarTheme)
		}
	}
	private val composer = ConnectorComposeText(activity)
	private val incoming = messageForConfirmation("latest").copy(isOutgoing = false)
	private val ineligible = listOf(
		incoming.copy(connectorMessageId = "own", isOutgoing = true),
		incoming.copy(connectorMessageId = "echo", localEchoStatus = ConnectorLocalEchoStatus.FAILED),
		incoming.copy(connectorMessageId = "deleted", type = ConnectorMessageType.DELETED),
		incoming.copy(connectorMessageId = "elsewhere", connectorThreadId = "other"),
		incoming.copy(connectorMessageId = ""),
	)

	init {
		val connector = mock(ReadOnlyConnector::class.java)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		setField(activity, "connector", connector)
		setField(activity, "replySender", mock(ConnectorReplySender::class.java))
		setField(activity, "threadId", "room")
		setField(activity, "composeBar", View(activity))
		setField(activity, "composeText", composer)
		activity.bindSendShortcut()
		load(listOf(incoming.copy(connectorMessageId = "older"), incoming) + ineligible)
		composer.setText("draft")
		composer.setSelection(2)
	}

	private fun load(rows: List<ConnectorConversationMessageItem>) {
		setField(activity, "messageState", ConnectorConversationMessageListState(messages = rows))
	}

	private fun up(meta: Int = KeyEvent.META_CTRL_ON, repeat: Int = 0): Boolean =
		composer.dispatchKeyEvent(
			KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP, repeat, meta),
		)

	private fun target(): String? = getField<ConnectorReplyTarget?>(activity, "replyTarget")?.messageId

	@Test fun selectsNewestEligibleIncomingAndKeepsDraft() {
		assertTrue(up())
		assertEquals("latest", target())
		assertEquals("draft", composer.text.toString())
		assertEquals(2, composer.selectionStart)
	}

	@Test fun heldKeyIsConsumedWithoutSelectingAgain() {
		assertTrue(up(repeat = 1))
		assertNull(target())
	}

	@Test fun ignoresIneligibleRows() {
		load(ineligible)
		assertFalse(up())
		assertNull(target())
	}

	@Test fun leavesTargetAloneWhileSending() {
		setField(activity, "sendInFlight", true)
		assertFalse(up())
		assertNull(target())
	}

	@Test fun plainAndOtherModifiedUpDoNotReply() {
		up(meta = 0)
		up(meta = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
		assertNull(target())
	}
}
