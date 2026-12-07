package org.briarproject.briar.android.connector

import android.app.Application
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorReplyReference
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorReplyPreviewTest {
	@Test fun replyPreviewAndUnavailableOriginalAreClearedOnReuse() {
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val row = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX, "room", "event", 1, true, "answer", ConnectorMessageType.TEXT,
			isReply = true, replyReference = ConnectorReplyReference("target", "original"),
		)
		val preview = view.findViewById<TextView>(R.id.connectorReplyPreview)
		holder.bind(row)
		assertEquals(View.VISIBLE, preview.visibility)
		assertEquals("original", preview.text.toString())
		holder.bind(row.copy(replyReference = ConnectorReplyReference("target", null)))
		assertEquals(
			view.context.getString(R.string.connector_reply_original_unavailable),
			preview.text.toString(),
		)
		holder.bind(row.copy(isReply = false, replyReference = null))
		assertEquals(View.GONE, preview.visibility)
	}
}
