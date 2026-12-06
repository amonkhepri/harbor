package org.briarproject.briar.android.connector

import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectorReplyJumpTest {
	private val target = ConnectorConversationMessageItem(
		ConnectorSources.MATRIX,
		"room",
		"target",
		1,
		false,
		"original",
		ConnectorMessageType.TEXT,
	)
	private val reply = target.copy(connectorMessageId = "reply")

	@Test fun findsCurrentPositionAfterTimelineInsertion() {
		val rows = listOf(ConnectorConversationRow.NewMessages, ConnectorConversationRow.Message(target))
		assertEquals(1, replyTargetRowIndex(rows, reply, "target"))
		val refreshed = listOf(ConnectorConversationRow.Message(reply)) + rows
		assertEquals(2, replyTargetRowIndex(refreshed, reply, "target"))
	}

	@Test fun missingRedactedAndOtherRoomTargetsAreUnavailable() {
		assertEquals(-1, replyTargetRowIndex(emptyList(), reply, "target"))
		val redacted = target.copy(type = ConnectorMessageType.DELETED)
		assertEquals(
			-1,
			replyTargetRowIndex(listOf(ConnectorConversationRow.Message(redacted)), reply, "target"),
		)
		val otherRoom = target.copy(connectorThreadId = "other")
		assertEquals(
			-1,
			replyTargetRowIndex(listOf(ConnectorConversationRow.Message(otherRoom)), reply, "target"),
		)
	}
}
