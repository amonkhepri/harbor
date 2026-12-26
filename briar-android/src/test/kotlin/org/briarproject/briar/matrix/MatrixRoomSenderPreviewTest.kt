package org.briarproject.briar.matrix

import org.briarproject.bramble.test.SettableClock
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.util.concurrent.atomic.AtomicLong

class MatrixRoomSenderPreviewTest {
	@Test
	fun latestSenderLabelIsCarriedOnlyForIncomingMessages() {
		var latest = MatrixMessageSnapshot("\$event", "@alice:example.org", "Hi", 1, false)
		val rooms = object : MatrixRoomSnapshotClient {
			override fun getJoinedRooms(limit: Int) =
				listOf(MatrixRoomSnapshot("!room:example.org", "Room"))
		}
		val messages = object : MatrixMessageSnapshotClient {
			override fun getRecentMessages(roomId: String, limit: Int) = listOf(latest)
		}
		val auth = mock(MatrixAuthSession::class.java)
		`when`(auth.getSnapshot()).thenReturn(
			MatrixAuthSession.Snapshot(
				MatrixAuthState.READY,
				MatrixAuthSession.RecoverableErrorDetail.NONE,
			),
		)
		val connector = MatrixRoomConnector(
			rooms,
			auth,
			messages,
			mock(MatrixMessageSendClient::class.java),
			SettableClock(AtomicLong(0L)),
		)
		fun label() = connector.getRecentThreads(10).single().latestSenderLabel

		assertEquals("@alice:example.org", label())
		latest = latest.copy(senderDisplayName = " ")
		assertEquals("@alice:example.org", label())
		latest = latest.copy(senderDisplayName = "Alice")
		assertEquals("Alice", label())
		latest = latest.copy(isOutgoing = true)
		assertEquals(null, label())
	}
}
