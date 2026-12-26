package org.briarproject.briar.android.connector

import android.app.Application
import android.widget.FrameLayout
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ConnectorMessageAccessibilityActionsTest {
	private val context = RuntimeEnvironment.getApplication()
	private val message = ConnectorConversationMessageItem(
		ConnectorSources.MATRIX,
		"room",
		"event",
		1000L,
		false,
		"Sample",
		ConnectorMessageType.TEXT,
	)
	private var replied: ConnectorConversationMessageItem? = null
	private var copied: ConnectorConversationMessageItem? = null
	private val adapter = ConnectorConversationAdapter(
		onReplyClicked = { replied = it },
		onCopyClicked = { copied = it },
	)
	private val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
		as ConnectorConversationAdapter.MessageViewHolder
	private val row = holder.itemView
	private val reply = context.getString(R.string.connector_conversation_reply)
	private val copy = context.getString(R.string.connector_conversation_copy_text)

	private fun actions() = row.createAccessibilityNodeInfo().actionList
		.filter { it.label != null }.associate { it.label.toString() to it.id }

	@Test
	fun namedActionsInvokeCallbacksAndDisappearOnRecycle() {
		holder.bind(message)
		val ids = actions()
		assertEquals(setOf(reply, copy), ids.keys)
		assertTrue(row.performAccessibilityAction(ids.getValue(reply), null))
		assertSame(message, replied)
		assertTrue(row.performAccessibilityAction(ids.getValue(copy), null))
		assertSame(message, copied)

		adapter.onViewRecycled(holder)
		assertTrue(actions().isEmpty())
		for (id in ids.values) assertFalse(row.performAccessibilityAction(id, null))
	}

	@Test
	fun failedEchoKeepsOnlyCopyAndCannotReceiveOldReplyAction() {
		holder.bind(message)
		val oldReply = actions().getValue(reply)
		val failed = message.copy(
			connectorMessageId = "local",
			isOutgoing = true,
			localEchoStatus = ConnectorLocalEchoStatus.FAILED,
		)
		holder.bind(failed)
		assertEquals(setOf(copy), actions().keys)
		assertFalse(row.performAccessibilityAction(oldReply, null))
		assertTrue(row.performAccessibilityAction(actions().getValue(copy), null))
		assertSame(failed, copied)

		holder.bind(message.copy(type = ConnectorMessageType.FILE))
		assertTrue(actions().isEmpty())
	}

	@Test
	fun rebindReflectsEachCapabilityIndependently() {
		holder.onCopyClicked = null
		holder.bind(message)
		assertEquals(setOf(reply), actions().keys)
		holder.onReplyClicked = null
		holder.bind(message)
		assertTrue(actions().isEmpty())
		holder.onCopyClicked = { copied = it }
		holder.bind(message)
		assertEquals(setOf(copy), actions().keys)
	}
}
