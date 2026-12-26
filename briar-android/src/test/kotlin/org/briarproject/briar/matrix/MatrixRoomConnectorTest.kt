package org.briarproject.briar.matrix

import org.briarproject.bramble.api.system.Clock
import org.briarproject.bramble.test.SettableClock
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorDirectChatStarter.PreparedDirectChat
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.LoadFailed
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.Success
import org.briarproject.briar.api.connector.ConnectorMessageReceiptState
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorNavigationContext
import org.briarproject.briar.api.connector.ConnectorReactionSummary
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.NONE
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

class MatrixRoomConnectorTest {
	@Test
	fun unreadCountUsesOnlyTheRequestedRoomAndRequiresAuthorization() {
		val auth = FakeMatrixAuthSession(MatrixAuthState.CREDENTIAL_ENTRY)
		var requestedRoom: String? = null
		val rooms = object : MatrixRoomSnapshotClient {
			override fun getJoinedRooms(limit: Int): List<MatrixRoomSnapshot> =
				error("Unread lookup must not list rooms")
			override fun getRoomUnreadCount(roomId: String): Int {
				requestedRoom = roomId
				return 3
			}
		}
		val connector = connector(authSession = auth, roomSnapshotClient = rooms)
		assertNull(connector.getThreadUnreadCount("room"))
		assertNull(requestedRoom)
		auth.state = MatrixAuthState.READY
		assertEquals(3, connector.getThreadUnreadCount("room"))
		assertEquals("room", requestedRoom)
	}

	@Test fun typingRequiresAuthorizationAndFencesQueuedStarts() {
		val auth = FakeMatrixAuthSession(MatrixAuthState.CREDENTIAL_ENTRY)
		var preparations = 0
		var queued: (() -> Boolean)? = null
		val sender = object : MatrixMessageSendClient by FakeMessageSendClient(true) {
			override fun prepareTyping(
				roomId: String,
			): org.briarproject.briar.api.connector.ConnectorTypingSender.PreparedTyping {
				preparations++
				return object : org.briarproject.briar.api.connector.ConnectorTypingSender.PreparedTyping {
					override fun isCurrent() = true
					override fun send(typing: Boolean, wanted: () -> Boolean) {
						queued = wanted
					}
				}
			}
		}
		val connector = connector(authSession = auth, messageSendClient = sender)
		assertNull(connector.prepareTyping("room"))
		assertEquals(0, preparations)
		auth.state = MatrixAuthState.READY
		val prepared = connector.prepareTyping("room")!!
		prepared.send(true) { true }
		assertTrue(queued!!.invoke())
		auth.state = MatrixAuthState.CREDENTIAL_ENTRY
		assertFalse(prepared.isCurrent())
		assertFalse(queued!!.invoke())
	}

	@Test fun leavePreparationRequiresAuthorizationAndUsesSelectedRoom() {
		val auth = FakeMatrixAuthSession(MatrixAuthState.CREDENTIAL_ENTRY)
		var preparedRoom: String? = null
		val sender = object : MatrixMessageSendClient by FakeMessageSendClient(true) {
			override fun prepareLeave(
				roomId: String,
			): org.briarproject.briar.api.connector.ConnectorRoomLeaver.PreparedLeave? {
				preparedRoom = roomId
				return null
			}
		}
		val connector = connector(authSession = auth, messageSendClient = sender)
		assertNull(connector.prepareLeave("room"))
		assertNull(preparedRoom)
		auth.state = MatrixAuthState.READY
		connector.prepareLeave("room")
		assertEquals("room", preparedRoom)
	}

	@Test fun directChatRequiresAuthorizationAndDelegatesToClient() {
		val auth = FakeMatrixAuthSession(MatrixAuthState.CREDENTIAL_ENTRY)
		var preparedUser: String? = null
		val rooms = object : MatrixRoomSnapshotClient by FakeRoomSnapshotClient(emptyList()) {
			override fun prepareDirectChat(userId: String): PreparedDirectChat? {
				preparedUser = userId
				return object : PreparedDirectChat {
					override fun isCurrent() = true
					override fun start(): String? = "!created:example.org"
				}
			}
		}
		val connector = connector(authSession = auth, roomSnapshotClient = rooms)
		assertNull(connector.prepareDirectChat("@bob:example.org"))
		assertNull(preparedUser)
		auth.state = MatrixAuthState.READY
		val prepared = connector.prepareDirectChat("@bob:example.org")
		org.junit.Assert.assertNotNull(prepared)
		assertEquals("@bob:example.org", preparedUser)
		assertEquals("!created:example.org", prepared!!.start())
	}

	@Test fun preparedRoomActionsFailClosedAfterSessionLoss() {
		for (expired in listOf(true, false)) {
			val auth = FakeMatrixAuthSession(MatrixAuthState.READY)
			val calls = mutableListOf<String>()
			val sender = object : MatrixMessageSendClient by FakeMessageSendClient(true) {
				override fun prepareMarkUnread(roomId: String) =
					object : org.briarproject.briar.api.connector.ConnectorUnreadMarker.PreparedMarkUnread {
						override fun isCurrent() = true
						override fun markUnread() = calls.add("unread")
					}
				override fun prepareLeave(roomId: String) =
					object : org.briarproject.briar.api.connector.ConnectorRoomLeaver.PreparedLeave {
						override fun isCurrent() = true
						override fun leave() = calls.add("leave")
					}
			}
			val rooms = object : MatrixRoomSnapshotClient by FakeRoomSnapshotClient(emptyList()) {
				override fun prepareAcceptInvitation(roomId: String) =
					object : org.briarproject.briar.api.connector.ConnectorRoomInvitationAccepter.PreparedAccept {
						override fun isCurrent() = true
						override fun accept() = calls.add("accept")
					}
				override fun prepareDeclineInvitation(roomId: String) =
					object : org.briarproject.briar.api.connector.ConnectorRoomInvitationDecliner.PreparedDecline {
						override fun isCurrent() = true
						override fun decline() = calls.add("decline")
					}
				override fun prepareDirectChat(userId: String) = object : PreparedDirectChat {
					override fun isCurrent() = true
					override fun start(): String {
						calls.add("direct")
						return "room"
					}
				}
			}
			val connector =
				connector(authSession = auth, messageSendClient = sender, roomSnapshotClient = rooms)
			val unread = connector.prepareMarkUnread("room")!!
			val accept = connector.prepareAcceptInvitation("room")!!
			val decline = connector.prepareDeclineInvitation("room")!!
			val direct = connector.prepareDirectChat("user")!!
			val leave = connector.prepareLeave("room")!!
			assertTrue(unread.isCurrent())
			assertTrue(accept.isCurrent())
			assertTrue(decline.isCurrent())
			assertTrue(direct.isCurrent())
			assertTrue(leave.isCurrent())
			assertTrue(unread.markUnread())
			assertTrue(accept.accept())
			assertTrue(decline.decline())
			assertEquals("room", direct.start())
			assertTrue(leave.leave())
			assertEquals(listOf("unread", "accept", "decline", "direct", "leave"), calls)
			calls.clear()
			if (expired) auth.expireSession() else auth.state = MatrixAuthState.CLOSED
			assertFalse(unread.isCurrent())
			assertFalse(accept.isCurrent())
			assertFalse(decline.isCurrent())
			assertFalse(direct.isCurrent())
			assertFalse(leave.isCurrent())
			assertFalse(unread.markUnread())
			assertFalse(accept.accept())
			assertFalse(decline.decline())
			assertNull(direct.start())
			assertFalse(leave.leave())
			assertTrue(calls.isEmpty())
		}
	}

	@Test
	fun `enabled and reports authorized only when the auth session is ready`() {
		val authSession = FakeMatrixAuthSession(MatrixAuthState.CREDENTIAL_ENTRY)
		val connector = connector(authSession = authSession)

		assertTrue(connector.isEnabled())
		assertFalse(connector.isAuthorized())

		authSession.state = MatrixAuthState.READY

		assertTrue(connector.isAuthorized())
	}

	@Test
	fun `getRecentThreads reports no known latest message when the message client returns null`() {
		val roomSnapshotClient = FakeRoomSnapshotClient(
			listOf(MatrixRoomSnapshot("!a:example.org", "Alpha")),
		)
		val connector = connector(
			roomSnapshotClient = roomSnapshotClient,
			messageSnapshotClient = FakeMessageSnapshotClient(null),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val threads = connector.getRecentThreads(10)

		assertEquals(1, threads.size)
		val thread = threads.single()
		assertEquals(ConnectorSources.MATRIX, thread.source)
		assertEquals("!a:example.org", thread.threadId)
		assertEquals("Alpha", thread.title)
		assertEquals(0, thread.latestActivityDateSeconds)
		assertEquals("", thread.latestMessageText)
		assertFalse(thread.isLatestMessageOutgoing)
		assertEquals(10, roomSnapshotClient.lastRequestedLimit)
		assertNull(thread.unreadCount)
	}

	@Test
	fun `topic lookup never enumerates rooms and fails closed without authorization`() {
		val auth = FakeMatrixAuthSession(MatrixAuthState.READY)
		val requestedRooms = mutableListOf<String>()
		val connector = connector(
			roomSnapshotClient = object : MatrixRoomSnapshotClient {
				override fun getJoinedRooms(limit: Int): List<MatrixRoomSnapshot> =
					error("Topic reads must not enumerate rooms or unread state")

				override fun getRoomTopic(roomId: String): String? {
					requestedRooms.add(roomId)
					return "Purpose"
				}
			},
			authSession = auth,
		)
		assertEquals("Purpose", connector.getThreadTopic("!a"))
		auth.state = MatrixAuthState.CREDENTIAL_ENTRY
		assertNull(connector.getThreadTopic("!a"))
		assertEquals(listOf("!a"), requestedRooms)
	}

	@Test
	fun `topics follow selected room and disappear without authorization`() {
		val auth = FakeMatrixAuthSession(MatrixAuthState.READY)
		val rooms = listOf(
			MatrixRoomSnapshot("!a", "Alpha", topic = "Purpose", canonicalAlias = "#alpha:example.org"),
			MatrixRoomSnapshot("!b", "Beta", topic = ""),
			MatrixRoomSnapshot("!c", "Gamma"),
		)
		val connector = connector(
			roomSnapshotClient = FakeRoomSnapshotClient(rooms),
			messageSnapshotClient = FakeMessageSnapshotClient(emptyList()),
			authSession = auth,
		)
		for (room in rooms) {
			assertEquals(
				room.canonicalAlias,
				connector.getRecentThreads(10).first {
					it.threadId == room.roomId
				}.canonicalAlias,
			)
			assertEquals(room.topic, connector.getThreadTopic(room.roomId))
			assertEquals(
				room.topic,
				connector.getRecentThreads(10).first {
					it.threadId == room.roomId
				}.topic,
			)
		}
		assertNull(connector.getThreadTopic("!missing"))
		auth.state = MatrixAuthState.CREDENTIAL_ENTRY
		assertNull(connector.getThreadTopic("!a"))
	}

	@Test
	fun `canonical alias lookup and invited snapshot respect authorization`() {
		val auth = FakeMatrixAuthSession(MatrixAuthState.READY)
		val requested = mutableListOf<String>()
		val invited =
			MatrixRoomSnapshot("!invite", "Invite", isInvited = true, canonicalAlias = "#invite:example.org")
		val rooms = object : MatrixRoomSnapshotClient {
			override fun getJoinedRooms(limit: Int) = emptyList<MatrixRoomSnapshot>()
			override fun getInvitedRooms(limit: Int) = listOf(invited)
			override fun getRoomCanonicalAlias(roomId: String): String? {
				requested.add(roomId)
				return if (roomId == invited.roomId) invited.canonicalAlias else null
			}
		}
		val connector = connector(roomSnapshotClient = rooms, authSession = auth)
		assertEquals(invited.canonicalAlias, connector.getRecentThreads(10).single().canonicalAlias)
		assertEquals(invited.canonicalAlias, connector.getThreadCanonicalAlias("!invite"))
		assertNull(connector.getThreadCanonicalAlias("!missing"))
		auth.state = MatrixAuthState.CREDENTIAL_ENTRY
		assertNull(connector.getThreadCanonicalAlias("!invite"))
		assertEquals(listOf("!invite", "!missing"), requested)
	}

	@Test
	fun `encryption flag follows room snapshots and disappears without authorization`() {
		val auth = FakeMatrixAuthSession(MatrixAuthState.READY)
		val joined = listOf(
			MatrixRoomSnapshot("!a", "Alpha", isEncrypted = true),
			MatrixRoomSnapshot("!b", "Beta", isEncrypted = false),
			MatrixRoomSnapshot("!c", "Gamma"),
		)
		val invited = listOf(MatrixRoomSnapshot("!d", "Delta", isInvited = true, isEncrypted = true))
		val connector = connector(
			roomSnapshotClient = FakeRoomSnapshotClient(joined, invited),
			messageSnapshotClient = FakeMessageSnapshotClient(emptyList()),
			authSession = auth,
		)
		val threads = connector.getRecentThreads(10)
		for (room in joined + invited) {
			assertEquals(room.isEncrypted, threads.first { it.threadId == room.roomId }.isEncrypted)
			assertEquals(room.isEncrypted, connector.getThreadEncryption(room.roomId))
		}
		assertNull(connector.getThreadEncryption("!missing"))
		auth.state = MatrixAuthState.CREDENTIAL_ENTRY
		assertNull(connector.getThreadEncryption("!a"))
	}

	@Test
	fun `member counts follow room snapshots and disappear without authorization`() {
		val auth = FakeMatrixAuthSession(MatrixAuthState.READY)
		val joined = listOf(
			MatrixRoomSnapshot("!a", "Alpha", memberCount = 7),
			MatrixRoomSnapshot("!b", "Beta", memberCount = 0),
			MatrixRoomSnapshot("!c", "Gamma"),
		)
		val invited = listOf(MatrixRoomSnapshot("!d", "Delta", isInvited = true, memberCount = 4))
		val connector = connector(
			roomSnapshotClient = FakeRoomSnapshotClient(joined, invited),
			authSession = auth,
		)
		val threads = connector.getRecentThreads(10)
		for (room in joined + invited) {
			assertEquals(room.memberCount, threads.first { it.threadId == room.roomId }.memberCount)
			assertEquals(room.memberCount, connector.getThreadMemberCount(room.roomId))
		}
		assertNull(connector.getThreadMemberCount("!missing"))
		auth.expireSession()
		assertNull(connector.getThreadMemberCount("!a"))
		auth.state = MatrixAuthState.CREDENTIAL_ENTRY
		assertNull(connector.getThreadMemberCount("!a"))
	}

	@Test
	fun `getRecentThreads carries unread count from room snapshot`() {
		val roomSnapshotClient = FakeRoomSnapshotClient(
			listOf(
				MatrixRoomSnapshot("!a:example.org", "Alpha", unreadCount = 5, isDirect = true),
				MatrixRoomSnapshot(
					"!b:example.org",
					"Beta",
					unreadCount = 0,
					isMarkedUnread = true,
					isDirect = false,
				),
				MatrixRoomSnapshot("!c:example.org", "Gamma", unreadCount = null),
			),
		)
		val connector = connector(
			roomSnapshotClient = roomSnapshotClient,
			messageSnapshotClient = FakeMessageSnapshotClient(emptyList()),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val threads = connector.getRecentThreads(10)

		assertEquals(true, threads[0].isDirect)
		assertEquals(false, threads[1].isDirect)
		assertNull(threads[2].isDirect)
		assertEquals(3, threads.size)
		assertEquals(5, threads[0].unreadCount)
		assertEquals(0, threads[1].unreadCount)
		assertEquals(true, threads[1].isMarkedUnread)
		assertNull(threads[2].isMarkedUnread)
		assertNull(threads[2].unreadCount)
	}

	@Test
	fun `getRecentThreads reports no known latest message when the room has no messages`() {
		val roomSnapshotClient = FakeRoomSnapshotClient(
			listOf(MatrixRoomSnapshot("!a:example.org", "Alpha")),
		)
		val connector = connector(
			roomSnapshotClient = roomSnapshotClient,
			messageSnapshotClient = FakeMessageSnapshotClient(emptyList()),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val thread = connector.getRecentThreads(10).single()

		assertEquals(0, thread.latestActivityDateSeconds)
		assertEquals("", thread.latestMessageText)
		assertFalse(thread.isLatestMessageOutgoing)
	}

	@Test
	fun `getRecentThreads wires the latest message preview per room`() {
		val roomSnapshotClient = FakeRoomSnapshotClient(
			listOf(MatrixRoomSnapshot("!a:example.org", "Alpha")),
		)
		val messageSnapshotClient = FakeMessageSnapshotClient(
			listOf(
				MatrixMessageSnapshot(
					eventId = "\$a:example.org",
					senderId = "@alice:example.org",
					bodyText = "hello",
					originServerTimestampSeconds = 42L,
					isOutgoing = true,
				),
			),
		)
		val connector = connector(
			roomSnapshotClient = roomSnapshotClient,
			messageSnapshotClient = messageSnapshotClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val thread = connector.getRecentThreads(10).single()

		assertEquals(42, thread.latestActivityDateSeconds)
		assertEquals("hello", thread.latestMessageText)
		assertTrue(thread.isLatestMessageOutgoing)
		assertEquals(ConnectorMessageType.TEXT, thread.latestMessageType)
		assertEquals("!a:example.org", messageSnapshotClient.lastRequestedRoomId)
		assertEquals(1, messageSnapshotClient.lastRequestedLimit)
	}

	@Test
	fun `getRecentThreads stops querying rooms once the overall preview budget is spent`() {
		val roomSnapshotClient = FakeRoomSnapshotClient(
			listOf(
				MatrixRoomSnapshot("!a:example.org", "Alpha"),
				MatrixRoomSnapshot("!b:example.org", "Beta"),
				MatrixRoomSnapshot("!c:example.org", "Gamma"),
			),
		)
		val clockMs = AtomicLong(0L)
		val messageSnapshotClient = BudgetProbingMessageSnapshotClient(
			clockMs = clockMs,
			// Beta's call stalls past the budget; Gamma's call must never happen.
			advanceOnRequestMs = mapOf("!a:example.org" to 0L, "!b:example.org" to 150L),
		)
		val connector = connector(
			roomSnapshotClient = roomSnapshotClient,
			messageSnapshotClient = messageSnapshotClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
			clock = SettableClock(clockMs),
			recentThreadsBudgetMs = 100L,
		)

		val threads = connector.getRecentThreads(10)

		assertEquals(3, threads.size)
		assertEquals("reply from !a:example.org", threads[0].latestMessageText)
		assertEquals("reply from !b:example.org", threads[1].latestMessageText)
		assertEquals("", threads[2].latestMessageText)
		assertEquals(0, threads[2].latestActivityDateSeconds)
		assertFalse(threads[2].isLatestMessageOutgoing)
		assertEquals(listOf("!a:example.org", "!b:example.org"), messageSnapshotClient.requestedRoomIds)
	}

	@Test
	fun `audio hint reaches inbox threads while generic files stay generic`() {
		val snapshot = MatrixMessageSnapshot(
			eventId = "\$file:example.org",
			senderId = "@alice:example.org",
			bodyText = "file",
			originServerTimestampSeconds = 42L,
			isOutgoing = false,
			type = ConnectorMessageType.FILE,
			isAudio = true,
		)
		fun thread(message: MatrixMessageSnapshot) = connector(
			roomSnapshotClient = FakeRoomSnapshotClient(
				listOf(MatrixRoomSnapshot("!a:example.org", "Alpha")),
			),
			messageSnapshotClient = FakeMessageSnapshotClient(listOf(message)),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		).getRecentThreads(10).single()

		assertEquals(
			org.briarproject.briar.api.connector.ConnectorMediaKind.AUDIO,
			thread(snapshot).latestMediaKind,
		)
		assertEquals(null, thread(snapshot.copy(isAudio = false)).latestMediaKind)
	}

	@Test
	fun `video MIME type of latest file sets video kind with audio precedence`() {
		fun kind(
			mimeType: String?,
			type: ConnectorMessageType = ConnectorMessageType.FILE,
			isAudio: Boolean = false,
		) = connector(
			roomSnapshotClient = FakeRoomSnapshotClient(
				listOf(MatrixRoomSnapshot("!a:example.org", "Alpha")),
			),
			messageSnapshotClient = FakeMessageSnapshotClient(
				listOf(
					MatrixMessageSnapshot(
						eventId = "\$file:example.org",
						senderId = "@alice:example.org",
						bodyText = "file",
						originServerTimestampSeconds = 42L,
						isOutgoing = false,
						type = type,
						attachment = ConnectorAttachmentMetadata(mimeType = mimeType),
						isAudio = isAudio,
					),
				),
			),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		).getRecentThreads(10).single().latestMediaKind

		val video = org.briarproject.briar.api.connector.ConnectorMediaKind.VIDEO
		val audio = org.briarproject.briar.api.connector.ConnectorMediaKind.AUDIO
		assertEquals(video, kind("video/mp4"))
		assertEquals(video, kind(" Video/MP4 "))
		assertEquals(audio, kind("audio/ogg", isAudio = true))
		assertEquals(audio, kind("video/mp4", isAudio = true))
		assertEquals(null, kind("application/pdf"))
		assertEquals(null, kind("video/"))
		assertEquals(null, kind("video/mp4\nforged"))
		assertEquals(null, kind(null))
		assertEquals(null, kind("video/mp4", type = ConnectorMessageType.TEXT))
	}

	@Test
	fun `older page maps messages and distinguishes failure and session expiry`() {
		val auth = FakeMatrixAuthSession(MatrixAuthState.READY)
		val snapshot = MatrixMessageSnapshot("\$old", "@alice", "older", 42L, false)
		val client = FakeMessageSnapshotClient(emptyList())
		val connector = connector(messageSnapshotClient = client, authSession = auth)
		client.olderPage = MatrixOlderMessagePage(listOf(snapshot), true)

		val result = connector.loadOlderMessages("!room", "\$anchor", 5) as
			org.briarproject.briar.api.connector.ConnectorOlderMessageReadResult.Success
		assertEquals(true, result.reachedStart)
		assertEquals("\$old", result.messages.single().messageId)
		assertEquals("!room", client.lastRequestedRoomId)
		assertEquals(5, client.lastRequestedLimit)

		client.olderPage = null
		assertEquals(
			org.briarproject.briar.api.connector.ConnectorOlderMessageReadResult.LoadFailed,
			connector.loadOlderMessages("!room", "\$anchor", 5),
		)
		auth.expireSession()
		assertEquals(
			org.briarproject.briar.api.connector.ConnectorOlderMessageReadResult.SessionExpired,
			connector.loadOlderMessages("!room", "\$anchor", 5),
		)
	}

	@Test
	fun `Matrix image snapshots use shared photo placeholders in inbox and conversation`() {
		val snapshot = MatrixMessageSnapshot(
			eventId = "\$image:example.org",
			senderId = "@alice:example.org",
			bodyText = "private image body",
			originServerTimestampSeconds = 42L,
			isOutgoing = false,
			type = ConnectorMessageType.PHOTO,
			isHighlighted = true,
		)
		val connector = connector(
			roomSnapshotClient = FakeRoomSnapshotClient(
				listOf(MatrixRoomSnapshot("!a:example.org", "Alpha")),
			),
			messageSnapshotClient = FakeMessageSnapshotClient(listOf(snapshot)),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val thread = connector.getRecentThreads(10).single()
		val message = (connector.getRecentMessageReadResult("!a:example.org", 10) as Success)
			.messages.single()

		assertEquals(ConnectorMessageType.PHOTO, thread.latestMessageType)
		assertEquals(ConnectorMessageType.PHOTO, message.type)
		assertTrue(message.isHighlighted)
	}

	@Test
	fun `getRecentMessageReadResult maps sender display name, ID fallback, and outgoing null`() {
		val incomingWithName = MatrixMessageSnapshot(
			eventId = "\$1:example.org",
			senderId = "@alice:example.org",
			bodyText = "msg1",
			originServerTimestampSeconds = 10L,
			isOutgoing = false,
			senderDisplayName = "Alice Wonderland",
		)
		val incomingWithoutName = MatrixMessageSnapshot(
			eventId = "\$2:example.org",
			senderId = "@bob:example.org",
			bodyText = "msg2",
			originServerTimestampSeconds = 20L,
			isOutgoing = false,
			senderDisplayName = null,
		)
		val incomingWithBlankName = MatrixMessageSnapshot(
			eventId = "\$3:example.org",
			senderId = "@charlie:example.org",
			bodyText = "msg3",
			originServerTimestampSeconds = 30L,
			isOutgoing = false,
			senderDisplayName = "   ",
		)
		val outgoingWithName = MatrixMessageSnapshot(
			eventId = "\$4:example.org",
			senderId = "@self:example.org",
			bodyText = "msg4",
			originServerTimestampSeconds = 40L,
			isOutgoing = true,
			senderDisplayName = "My Display Name",
		)
		val outgoingWithoutName = MatrixMessageSnapshot(
			eventId = "\$5:example.org",
			senderId = "@self:example.org",
			bodyText = "msg5",
			originServerTimestampSeconds = 50L,
			isOutgoing = true,
			senderDisplayName = null,
		)

		val connector = connector(
			messageSnapshotClient = FakeMessageSnapshotClient(
				listOf(
					incomingWithName,
					incomingWithoutName,
					incomingWithBlankName,
					outgoingWithName,
					outgoingWithoutName,
				),
			),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val result = connector.getRecentMessageReadResult("!room:example.org", 10) as Success
		val messages = result.messages
		assertEquals(5, messages.size)

		// 1. Display name used when present
		assertEquals("Alice Wonderland", messages[0].sender)
		assertEquals("Alice Wonderland", messages[0].senderLabel)

		// 2. Sender ID fallback when display name is null
		assertEquals("@bob:example.org", messages[1].sender)
		assertEquals("@bob:example.org", messages[1].senderLabel)

		// 3. Sender ID fallback when display name is blank
		assertEquals("@charlie:example.org", messages[2].sender)
		assertEquals("@charlie:example.org", messages[2].senderLabel)

		// 4. Outgoing messages always have null sender even if display name is set
		assertNull(messages[3].sender)
		assertNull(messages[3].senderLabel)

		// 5. Outgoing messages have null sender when display name is null
		assertNull(messages[4].sender)
		assertNull(messages[4].senderLabel)

		assertEquals(
			listOf("@alice:example.org", "@bob:example.org", "@charlie:example.org", null, null),
			messages.map { it.senderId },
		)
	}

	@Test
	fun `getRecentMessageReadResult passes isEmote and preserves sender for emote`() {
		val incomingEmote = MatrixMessageSnapshot(
			eventId = "\$1:example.org",
			senderId = "@alice:example.org",
			bodyText = "waves",
			originServerTimestampSeconds = 10L,
			isOutgoing = false,
			senderDisplayName = "Alice",
			isEmote = true,
		)
		val outgoingEmote = MatrixMessageSnapshot(
			eventId = "\$2:example.org",
			senderId = "@self:example.org",
			bodyText = "smiles",
			originServerTimestampSeconds = 20L,
			isOutgoing = true,
			senderDisplayName = "Self",
			isEmote = true,
		)

		val connector = connector(
			messageSnapshotClient = FakeMessageSnapshotClient(listOf(incomingEmote, outgoingEmote)),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val result = connector.getRecentMessageReadResult("!room:example.org", 10) as Success
		val messages = result.messages
		assertEquals(2, messages.size)

		assertTrue(messages[0].isEmote)
		assertEquals("Alice", messages[0].sender)

		assertTrue(messages[1].isEmote)
		assertEquals("Self", messages[1].sender)
	}

	@Test
	fun `getRecentThreads fails closed without querying rooms or messages when not authorized`() {
		val roomSnapshotClient = FakeRoomSnapshotClient(
			listOf(MatrixRoomSnapshot("!a:example.org", "Alpha")),
		)
		val messageSnapshotClient = FakeMessageSnapshotClient(emptyList())
		val connector = connector(
			roomSnapshotClient = roomSnapshotClient,
			messageSnapshotClient = messageSnapshotClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.HOMESERVER_ENTRY),
		)

		val threads = connector.getRecentThreads(10)

		assertEquals(emptyList<Any>(), threads)
		assertEquals(null, roomSnapshotClient.lastRequestedLimit)
		assertEquals(null, messageSnapshotClient.lastRequestedRoomId)
	}

	@Test
	fun `getRecentThreads includes invitations without querying messages`() {
		val roomSnapshotClient = FakeRoomSnapshotClient(
			snapshots = listOf(MatrixRoomSnapshot("!joined:example.org", "Joined Room")),
			invitedSnapshots = listOf(
				MatrixRoomSnapshot(
					"!invited:example.org",
					"Invited Room",
					topic = "Safe room topic",
					isDirect = true,
					isInvited = true,
				),
			),
		)
		val messageSnapshotClient = FakeMessageSnapshotClient(
			listOf(
				MatrixMessageSnapshot(
					eventId = "\$m1:example.org",
					senderId = "@alice:example.org",
					bodyText = "Joined room latest message",
					originServerTimestampSeconds = 100L,
					isOutgoing = false,
				),
			),
		)
		val connector = connector(
			roomSnapshotClient = roomSnapshotClient,
			messageSnapshotClient = messageSnapshotClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val threads = connector.getRecentThreads(10)

		assertEquals(2, threads.size)
		val invitedThread = threads.first { it.threadId == "!invited:example.org" }
		assertEquals(true, invitedThread.isDirect)
		assertEquals("Invited Room", invitedThread.title)
		assertEquals("Safe room topic", invitedThread.latestMessageText)
		assertEquals(0, invitedThread.latestActivityDateSeconds)
		assertEquals(true, invitedThread.isInvited)
		assertEquals(null, invitedThread.unreadCount)
		assertEquals(null, invitedThread.isMarkedUnread)
		assertEquals("Safe room topic", invitedThread.topic)

		val joinedThread = threads.first { it.threadId == "!joined:example.org" }
		assertEquals(false, joinedThread.isInvited)
		assertEquals("Joined room latest message", joinedThread.latestMessageText)
		assertEquals(100, joinedThread.latestActivityDateSeconds)

		// Message reading was queried for joined room, but not for invited room
		assertEquals("!joined:example.org", messageSnapshotClient.lastRequestedRoomId)
	}

	@Test
	fun `getRecentThreads deduplicates invitations if reported in both joined and invited`() {
		val roomSnapshotClient = FakeRoomSnapshotClient(
			snapshots = listOf(MatrixRoomSnapshot("!room:example.org", "Joined Version")),
			invitedSnapshots = listOf(
				MatrixRoomSnapshot("!room:example.org", "Invited Version", isInvited = true),
			),
		)
		val connector = connector(
			roomSnapshotClient = roomSnapshotClient,
			messageSnapshotClient = FakeMessageSnapshotClient(emptyList()),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val threads = connector.getRecentThreads(10)

		assertEquals(1, threads.size)
		assertEquals("!room:example.org", threads.single().threadId)
	}

	@Test
	fun `getRecentThreads returns joined rooms even when there are limit invitations`() {
		val limit = 5
		val joinedSnapshots = listOf(
			MatrixRoomSnapshot("!joined1:example.org", "Joined Room 1"),
			MatrixRoomSnapshot("!joined2:example.org", "Joined Room 2"),
		)
		val invitedSnapshots = (1..limit).map { i ->
			MatrixRoomSnapshot(
				roomId = "!invited$i:example.org",
				displayName = "Invited Room $i",
				topic = "Topic $i",
				isInvited = true,
			)
		}
		val roomSnapshotClient = FakeRoomSnapshotClient(
			snapshots = joinedSnapshots,
			invitedSnapshots = invitedSnapshots,
		)
		val connector = connector(
			roomSnapshotClient = roomSnapshotClient,
			messageSnapshotClient = FakeMessageSnapshotClient(emptyList()),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val threads = connector.getRecentThreads(limit)

		val returnedJoined = threads.filter { !it.isInvited }
		val returnedInvited = threads.filter { it.isInvited }
		assertEquals(2, returnedJoined.size)
		assertEquals(
			listOf("!joined1:example.org", "!joined2:example.org"),
			returnedJoined.map { it.threadId },
		)
		assertEquals(limit, returnedInvited.size)
	}

	@Test
	fun `getRecentThreads caps invitations separately without truncating joined rooms`() {
		val limit = 20
		val joinedSnapshots = (1..limit).map { i ->
			MatrixRoomSnapshot("!joined$i:example.org", "Joined Room $i")
		}
		val invitedSnapshots = (1..25).map { i ->
			MatrixRoomSnapshot(
				roomId = "!invited$i:example.org",
				displayName = "Spam Invite $i",
				topic = "Topic $i",
				isInvited = true,
			)
		}
		val roomSnapshotClient = FakeRoomSnapshotClient(
			snapshots = joinedSnapshots,
			invitedSnapshots = invitedSnapshots,
		)
		val connector = connector(
			roomSnapshotClient = roomSnapshotClient,
			messageSnapshotClient = FakeMessageSnapshotClient(emptyList()),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
			maxInvitations = 5,
		)

		val threads = connector.getRecentThreads(limit)

		val returnedJoined = threads.filter { !it.isInvited }
		val returnedInvited = threads.filter { it.isInvited }
		assertEquals(20, returnedJoined.size)
		assertEquals(5, returnedInvited.size)
		assertEquals(5, roomSnapshotClient.lastRequestedInvitedLimit)
	}

	@Test
	fun `getRecentMessageReadResult maps snapshots to connector-neutral messages`() {
		val messageSnapshotClient = FakeMessageSnapshotClient(
			listOf(
				MatrixMessageSnapshot(
					eventId = "\$a:example.org",
					senderId = "@alice:example.org",
					bodyText = "hello",
					originServerTimestampSeconds = 42L,
					isOutgoing = true,
					isEdited = true,
					isReply = true,
					reactions = listOf(ConnectorReactionSummary("👍", 2)),
				),
			),
		)
		val connector = connector(
			messageSnapshotClient = messageSnapshotClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val result = connector.getRecentMessageReadResult("!a:example.org", 10)

		assertEquals(
			Success(
				listOf(
					ConnectorMessage(
						source = ConnectorSources.MATRIX,
						threadId = "!a:example.org",
						messageId = "\$a:example.org",
						dateSeconds = 42,
						isOutgoing = true,
						text = "hello",
						sourceMessageOrder = 42L,
						type = ConnectorMessageType.TEXT,
						isEdited = true,
						isReply = true,
						reactions = listOf(ConnectorReactionSummary("👍", 2)),
					),
				),
			),
			result,
		)
		assertEquals("!a:example.org", messageSnapshotClient.lastRequestedRoomId)
		assertEquals(10, messageSnapshotClient.lastRequestedLimit)
	}

	@Test
	fun `getRecentMessageReadResult reports load failed when the message client returns null`() {
		val connector = connector(
			messageSnapshotClient = FakeMessageSnapshotClient(null),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val result = connector.getRecentMessageReadResult("!a:example.org", 10)

		assertEquals(LoadFailed, result)
	}

	@Test
	fun `getRecentMessageReadResult for invited room returns load failed instead of empty success`() {
		val connector = connector(
			messageSnapshotClient = FakeMessageSnapshotClient(null),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val result = connector.getRecentMessageReadResult("!invited:example.org", 10)

		assertEquals(LoadFailed, result)
	}

	@Test
	fun `getRecentMessageReadResult maps receiptState from snapshot`() {
		val messageSnapshotClient = FakeMessageSnapshotClient(
			listOf(
				MatrixMessageSnapshot(
					eventId = "\$read:example.org",
					senderId = "@alice:example.org",
					bodyText = "read message",
					originServerTimestampSeconds = 42L,
					isOutgoing = true,
					receiptState = ConnectorMessageReceiptState.READ,
				),
			),
		)
		val connector = connector(
			messageSnapshotClient = messageSnapshotClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val result = connector.getRecentMessageReadResult("!a:example.org", 10)

		val message = (result as Success).messages.single()
		assertEquals(ConnectorMessageReceiptState.READ, message.receiptState)
	}

	@Test
	fun `getRecentMessageReadResult succeeds with an empty list when the room has no messages`() {
		val connector = connector(
			messageSnapshotClient = FakeMessageSnapshotClient(emptyList()),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val result = connector.getRecentMessageReadResult("!a:example.org", 10)

		assertEquals(Success(emptyList()), result)
	}

	@Test
	fun `getRecentMessageReadResult fails closed without querying messages when not authorized`() {
		val messageSnapshotClient = FakeMessageSnapshotClient(emptyList())
		val connector = connector(
			messageSnapshotClient = messageSnapshotClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.HOMESERVER_ENTRY),
		)

		val result = connector.getRecentMessageReadResult("!a:example.org", 10)

		assertEquals(LoadFailed, result)
		assertEquals(null, messageSnapshotClient.lastRequestedRoomId)
	}

	@Test
	fun `sendText fails closed without invoking the send client when not authorized`() {
		val messageSendClient = FakeMessageSendClient(true)
		val connector = connector(
			messageSendClient = messageSendClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.HOMESERVER_ENTRY),
		)

		val sent = connector.sendText("!a:example.org", "hello")

		assertFalse(sent)
		assertEquals(null, messageSendClient.lastRequestedRoomId)
	}

	@Test
	fun `sendText delegates to the send client and returns its result when authorized`() {
		val messageSendClient = FakeMessageSendClient(true)
		val connector = connector(
			messageSendClient = messageSendClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val sent = connector.sendText("!a:example.org", "hello")

		assertTrue(sent)
		assertEquals("!a:example.org", messageSendClient.lastRequestedRoomId)
		assertEquals("hello", messageSendClient.lastRequestedText)
	}

	@Test
	fun `sendText reports the send client's failure`() {
		val connector = connector(
			messageSendClient = FakeMessageSendClient(false),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		assertFalse(connector.sendText("!a:example.org", "hello"))
	}

	@Test
	fun `sendImage fails closed without invoking the send client when not authorized`() {
		val messageSendClient = FakeMessageSendClient(true)
		val connector = connector(
			messageSendClient = messageSendClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.HOMESERVER_ENTRY),
		)

		val sent = connector.sendImage("!a:example.org", byteArrayOf(1, 2, 3), "image.jpg", "image/jpeg")

		assertFalse(sent)
		assertEquals(null, messageSendClient.lastRequestedRoomId)
	}

	@Test
	fun `sendImage delegates to the send client and returns its result when authorized`() {
		val messageSendClient = FakeMessageSendClient(true)
		val connector = connector(
			messageSendClient = messageSendClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)
		val imageBytes = byteArrayOf(1, 2, 3)

		val sent = connector.sendImage("!a:example.org", imageBytes, "image.jpg", "image/jpeg")

		assertTrue(sent)
		assertEquals("!a:example.org", messageSendClient.lastRequestedRoomId)
		assertEquals(imageBytes, messageSendClient.lastRequestedImageBytes)
		assertEquals("image.jpg", messageSendClient.lastRequestedFileName)
		assertEquals("image/jpeg", messageSendClient.lastRequestedMimeType)
	}

	@Test
	fun `loadThumbnail fails closed without querying snapshot client when not authorized`() {
		val snapshotClient = FakeMessageSnapshotClient(emptyList())
		snapshotClient.thumbnailToReturn = byteArrayOf(1, 2)
		val connector = connector(
			messageSnapshotClient = snapshotClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.HOMESERVER_ENTRY),
		)
		val attachment = ConnectorAttachmentMetadata(uri = "mxc://example.org/1")

		val result = connector.loadThumbnail("!room:example.org", "\$1", attachment, 100, 100)

		assertNull(result)
		assertNull(snapshotClient.lastRequestedAttachment)
	}

	@Test
	fun `loadThumbnail returns null when attachment is null`() {
		val snapshotClient = FakeMessageSnapshotClient(emptyList())
		snapshotClient.thumbnailToReturn = byteArrayOf(1, 2)
		val connector = connector(
			messageSnapshotClient = snapshotClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val result = connector.loadThumbnail(
			"!room:example.org",
			"\$1",
			null as ConnectorAttachmentMetadata?,
			100,
			100,
		)

		assertNull(result)
		assertNull(snapshotClient.lastRequestedAttachment)
	}

	@Test
	fun `loadThumbnail delegates to snapshot client when authorized`() {
		val snapshotClient = FakeMessageSnapshotClient(emptyList())
		val expected = byteArrayOf(1, 2, 3)
		snapshotClient.thumbnailToReturn = expected
		val connector = connector(
			messageSnapshotClient = snapshotClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)
		val attachment = ConnectorAttachmentMetadata(uri = "mxc://example.org/1")

		val result = connector.loadThumbnail("!room:example.org", "\$1", attachment, 100, 100)

		assertArrayEquals(expected, result)
		assertEquals(attachment, snapshotClient.lastRequestedAttachment)
	}

	@Test
	fun `loadThumbnail passes attachment with thumbnail source json to snapshot client`() {
		val snapshotClient = FakeMessageSnapshotClient(emptyList())
		val expected = byteArrayOf(7, 8, 9)
		snapshotClient.thumbnailToReturn = expected
		val connector = connector(
			messageSnapshotClient = snapshotClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)
		val attachment = ConnectorAttachmentMetadata(
			uri = "mxc://example.org/orig",
			mediaSourceJson = "{\"url\":\"mxc://example.org/orig\",\"key\":\"orig_key\"}",
			thumbnailUri = "mxc://example.org/thumb",
			thumbnailSourceJson = "{\"url\":\"mxc://example.org/thumb\",\"key\":\"thumb_key\"}",
		)

		val result = connector.loadThumbnail("!room:example.org", "\$1", attachment, 150, 150)

		assertArrayEquals(expected, result)
		assertEquals(attachment, snapshotClient.lastRequestedAttachment)
		assertEquals(
			"{\"url\":\"mxc://example.org/thumb\",\"key\":\"thumb_key\"}",
			snapshotClient.lastRequestedAttachment?.thumbnailSourceJson,
		)
	}

	@Test
	fun `sendImage reports the send client's failure`() {
		val connector = connector(
			messageSendClient = FakeMessageSendClient(false),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		assertFalse(connector.sendImage("!a:example.org", byteArrayOf(1), "image.jpg", "image/jpeg"))
	}

	@Test
	fun `markThreadRead fails closed without invoking the send client when not authorized`() {
		val messageSendClient = FakeMessageSendClient(true)
		val connector = connector(
			messageSendClient = messageSendClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.HOMESERVER_ENTRY),
		)

		val marked = connector.markThreadRead("!a:example.org")

		assertFalse(marked)
		assertEquals(null, messageSendClient.lastMarkReadRoomId)
	}

	@Test
	fun `markThreadRead delegates to the send client and returns its result when authorized`() {
		val messageSendClient = FakeMessageSendClient(true)
		val connector = connector(
			messageSendClient = messageSendClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val marked = connector.markThreadRead("!a:example.org")

		assertTrue(marked)
		assertEquals("!a:example.org", messageSendClient.lastMarkReadRoomId)
	}

	@Test
	fun `markThreadRead reports the send client's failure`() {
		val connector = connector(
			messageSendClient = FakeMessageSendClient(false),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		assertFalse(connector.markThreadRead("!a:example.org"))
	}

	@Test
	fun `markThreadRead respects authorization revocation`() {
		val messageSendClient = FakeMessageSendClient(true)
		val authSession = FakeMatrixAuthSession(MatrixAuthState.READY)
		val connector = connector(
			messageSendClient = messageSendClient,
			authSession = authSession,
		)

		// Authorized call reaches the fake receipt client
		val markedAuthorized = connector.markThreadRead("!a:example.org")
		assertTrue(markedAuthorized)
		assertEquals("!a:example.org", messageSendClient.lastMarkReadRoomId)

		// Revoke authorization
		authSession.state = MatrixAuthState.HOMESERVER_ENTRY

		// Call through the same connector returns failure and makes no further client call
		val markedRevoked = connector.markThreadRead("!b:example.org")
		assertFalse(markedRevoked)
		// Should still be the old one, verifying no further call
		assertEquals("!a:example.org", messageSendClient.lastMarkReadRoomId)
	}

	@Test
	fun `markThreadRead success does not clear thread unread count until next room snapshot`() {
		var snapshots = listOf(
			MatrixRoomSnapshot("!a:example.org", "Alpha", unreadCount = 4),
		)
		val roomSnapshotClient = object : MatrixRoomSnapshotClient {
			override fun getJoinedRooms(limit: Int): List<MatrixRoomSnapshot> = snapshots
		}
		val messageSendClient = FakeMessageSendClient(true)
		val connector = connector(
			roomSnapshotClient = roomSnapshotClient,
			messageSendClient = messageSendClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val initialThreads = connector.getRecentThreads(10)
		assertEquals(4, initialThreads.single().unreadCount)

		val marked = connector.markThreadRead("!a:example.org")
		assertTrue(marked)

		val threadsAfterMark = connector.getRecentThreads(10)
		assertEquals(4, threadsAfterMark.single().unreadCount)

		snapshots = listOf(
			MatrixRoomSnapshot("!a:example.org", "Alpha", unreadCount = 0),
		)
		val nextThreads = connector.getRecentThreads(10)
		assertEquals(0, nextThreads.single().unreadCount)
	}

	@Test
	fun `markThreadRead failure does not clear thread unread count until next room snapshot`() {
		var snapshots = listOf(
			MatrixRoomSnapshot("!a:example.org", "Alpha", unreadCount = 4),
		)
		val roomSnapshotClient = object : MatrixRoomSnapshotClient {
			override fun getJoinedRooms(limit: Int): List<MatrixRoomSnapshot> = snapshots
		}
		val messageSendClient = FakeMessageSendClient(false)
		val connector = connector(
			roomSnapshotClient = roomSnapshotClient,
			messageSendClient = messageSendClient,
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		val initialThreads = connector.getRecentThreads(10)
		assertEquals(4, initialThreads.single().unreadCount)

		val marked = connector.markThreadRead("!a:example.org")
		assertFalse(marked)

		val threadsAfterMark = connector.getRecentThreads(10)
		assertEquals(4, threadsAfterMark.single().unreadCount)

		snapshots = listOf(
			MatrixRoomSnapshot("!a:example.org", "Alpha", unreadCount = 2),
		)
		val nextThreads = connector.getRecentThreads(10)
		assertEquals(2, nextThreads.single().unreadCount)
	}

	private fun connector(
		roomSnapshotClient: MatrixRoomSnapshotClient = FakeRoomSnapshotClient(emptyList()),
		messageSnapshotClient: MatrixMessageSnapshotClient = FakeMessageSnapshotClient(emptyList()),
		messageSendClient: MatrixMessageSendClient = FakeMessageSendClient(true),
		authSession: MatrixAuthSession,
		clock: Clock = SettableClock(AtomicLong(0L)),
		recentThreadsBudgetMs: Long = MatrixRoomConnector.DEFAULT_RECENT_THREADS_BUDGET_MS,
		maxInvitations: Int = MatrixRoomConnector.DEFAULT_INVITATION_LIMIT,
	): MatrixRoomConnector = MatrixRoomConnector(
		roomSnapshotClient,
		authSession,
		messageSnapshotClient,
		messageSendClient,
		clock,
		recentThreadsBudgetMs,
		fileDownloadClient = null,
		maxInvitations = maxInvitations,
	)

	private class FakeRoomSnapshotClient(
		private val snapshots: List<MatrixRoomSnapshot>,
		private val invitedSnapshots: List<MatrixRoomSnapshot> = emptyList(),
	) : MatrixRoomSnapshotClient {
		override fun getRoomTopic(roomId: String): String? =
			(snapshots + invitedSnapshots).firstOrNull { it.roomId == roomId }?.topic

		override fun getRoomEncryption(roomId: String): Boolean? =
			(snapshots + invitedSnapshots).firstOrNull { it.roomId == roomId }?.isEncrypted

		override fun getRoomMemberCount(roomId: String): Int? =
			(snapshots + invitedSnapshots).firstOrNull { it.roomId == roomId }?.memberCount

		var lastRequestedLimit: Int? = null
			private set
		var lastRequestedInvitedLimit: Int? = null
			private set

		override fun getJoinedRooms(limit: Int): List<MatrixRoomSnapshot> {
			lastRequestedLimit = limit
			return snapshots
		}

		override fun getInvitedRooms(limit: Int): List<MatrixRoomSnapshot> {
			lastRequestedInvitedLimit = limit
			return invitedSnapshots.take(limit.coerceAtLeast(0))
		}
	}

	private class FakeMessageSnapshotClient(private val snapshots: List<MatrixMessageSnapshot>?) :
		MatrixMessageSnapshotClient {
		var lastRequestedRoomId: String? = null
			private set
		var lastRequestedLimit: Int? = null
			private set
		var lastRequestedMediaUrl: String? = null
			private set
		var lastRequestedAttachment: ConnectorAttachmentMetadata? = null
			private set
		var thumbnailToReturn: ByteArray? = null
		var olderPage: MatrixOlderMessagePage? = null

		override fun loadOlderMessages(
			roomId: String,
			beforeMessageId: String,
			limit: Int,
		): MatrixOlderMessagePage? {
			lastRequestedRoomId = roomId
			lastRequestedLimit = limit
			return olderPage
		}

		override fun getRecentMessages(roomId: String, limit: Int): List<MatrixMessageSnapshot>? {
			lastRequestedRoomId = roomId
			lastRequestedLimit = limit
			return snapshots
		}

		override fun getMediaThumbnail(
			attachment: ConnectorAttachmentMetadata,
			width: Int,
			height: Int,
		): ByteArray? {
			lastRequestedAttachment = attachment
			lastRequestedMediaUrl = attachment.uri
			return thumbnailToReturn
		}

		override fun getMediaThumbnail(mediaUrl: String, width: Int, height: Int): ByteArray? {
			lastRequestedMediaUrl = mediaUrl
			return thumbnailToReturn
		}
	}

	/**
	 * Advances [clockMs] by [advanceOnRequestMs]'s value for a room on its [getRecentMessages]
	 * call, simulating a slow or stalled per-room round trip without an actual wait.
	 */
	private class BudgetProbingMessageSnapshotClient(
		private val clockMs: AtomicLong,
		private val advanceOnRequestMs: Map<String, Long>,
	) : MatrixMessageSnapshotClient {
		val requestedRoomIds = mutableListOf<String>()

		override fun getRecentMessages(roomId: String, limit: Int): List<MatrixMessageSnapshot>? {
			requestedRoomIds.add(roomId)
			clockMs.addAndGet(advanceOnRequestMs.getValue(roomId))
			return listOf(
				MatrixMessageSnapshot(
					eventId = "\$event:$roomId",
					senderId = "@alice:example.org",
					bodyText = "reply from $roomId",
					originServerTimestampSeconds = 1L,
					isOutgoing = false,
				),
			)
		}
	}

	@Test
	fun `deleteMessage returns false when not authorized`() {
		val authSession = FakeMatrixAuthSession(MatrixAuthState.CREDENTIAL_ENTRY)
		val messageSendClient = FakeMessageSendClient(true)
		val connector = connector(authSession = authSession, messageSendClient = messageSendClient)

		val sent = connector.deleteMessage("!room:example.org", "\$event")

		assertFalse(sent)
		assertNull(messageSendClient.lastRequestedRoomId)
		assertNull(messageSendClient.lastDeletedEventId)
	}

	@Test
	fun `deleteMessage bridges roomId and eventId to SDK client when authorized`() {
		val authSession = FakeMatrixAuthSession(MatrixAuthState.READY)
		val messageSendClient = FakeMessageSendClient(true)
		val connector = connector(authSession = authSession, messageSendClient = messageSendClient)

		val sent = connector.deleteMessage("!room:example.org", "\$event")

		assertTrue(sent)
		assertEquals("!room:example.org", messageSendClient.lastRequestedRoomId)
		assertEquals("\$event", messageSendClient.lastDeletedEventId)
	}

	@Test
	fun `deleteMessage reports the send client's failure`() {
		val connector = connector(
			messageSendClient = FakeMessageSendClient(false),
			authSession = FakeMatrixAuthSession(MatrixAuthState.READY),
		)

		assertFalse(connector.deleteMessage("!room:example.org", "\$event"))
	}

	@Test
	fun `editTextMessage forwards only authorized non-blank edits and reports failure`() {
		val client = FakeMessageSendClient(true)
		val auth = FakeMatrixAuthSession(MatrixAuthState.CREDENTIAL_ENTRY)
		val connector = connector(authSession = auth, messageSendClient = client)
		assertFalse(connector.editTextMessage("!room:example.org", "\$event", "fixed"))
		auth.state = MatrixAuthState.READY
		assertFalse(connector.editTextMessage("!room:example.org", "\$event", "  "))
		assertNull(client.lastEditedText)

		assertTrue(connector.editTextMessage("!room:example.org", "\$event", "fixed"))
		assertEquals(listOf("!room:example.org", "\$event", "fixed"), client.lastEdit)
		val failing = connector(authSession = auth, messageSendClient = FakeMessageSendClient(false))
		assertFalse(failing.editTextMessage("!room:example.org", "\$event", "fixed"))
	}

	@Test
	fun `sendReaction forwards only authorized non-blank reactions and reports failure`() {
		val client = FakeMessageSendClient(true)
		val auth = FakeMatrixAuthSession(MatrixAuthState.CREDENTIAL_ENTRY)
		val connector = connector(authSession = auth, messageSendClient = client)
		assertFalse(connector.sendReaction("!room:example.org", "\$event", "👍"))
		auth.state = MatrixAuthState.READY
		assertFalse(connector.sendReaction("!room:example.org", "\$event", "  "))
		assertNull(client.lastReactionKey)

		assertTrue(connector.sendReaction("!room:example.org", "\$event", "👍"))
		assertEquals(listOf("!room:example.org", "\$event", "👍"), client.lastReaction)
		val failing = connector(authSession = auth, messageSendClient = FakeMessageSendClient(false))
		assertFalse(failing.sendReaction("!room:example.org", "\$event", "👍"))
	}

	@Test
	fun `removeReaction forwards only authorized non-blank reactions and reports failure`() {
		val client = FakeMessageSendClient(true)
		val auth = FakeMatrixAuthSession(MatrixAuthState.CREDENTIAL_ENTRY)
		val connector = connector(authSession = auth, messageSendClient = client)
		assertFalse(connector.removeReaction("!room:example.org", "\$event", "👍"))
		auth.state = MatrixAuthState.READY
		assertFalse(connector.removeReaction("!room:example.org", "\$event", "  "))
		assertNull(client.lastRemovedReactionKey)

		assertTrue(connector.removeReaction("!room:example.org", "\$event", "👍"))
		assertEquals(listOf("!room:example.org", "\$event", "👍"), client.lastRemovedReaction)
		val failing = connector(authSession = auth, messageSendClient = FakeMessageSendClient(false))
		assertFalse(failing.removeReaction("!room:example.org", "\$event", "👍"))
	}

	private class FakeMessageSendClient(private val result: Boolean) : MatrixMessageSendClient {
		var lastRequestedRoomId: String? = null
			private set
		var lastRequestedText: String? = null
			private set
		var lastRequestedImageBytes: ByteArray? = null
			private set
		var lastRequestedFileName: String? = null
			private set
		var lastRequestedMimeType: String? = null
			private set
		var lastMarkReadRoomId: String? = null
			private set

		var lastDeletedEventId: String? = null
			private set
		var lastEdit: List<String>? = null
			private set
		val lastEditedText get() = lastEdit?.get(2)
		var lastReaction: List<String>? = null
			private set
		val lastReactionKey get() = lastReaction?.get(2)
		var lastRemovedReaction: List<String>? = null
			private set
		val lastRemovedReactionKey get() = lastRemovedReaction?.get(2)

		override fun sendReaction(roomId: String, eventId: String, reaction: String): Boolean {
			lastReaction = listOf(roomId, eventId, reaction)
			return result
		}

		override fun removeReaction(roomId: String, eventId: String, reaction: String): Boolean {
			lastRemovedReaction = listOf(roomId, eventId, reaction)
			return result
		}

		override fun editTextMessage(roomId: String, eventId: String, text: String): Boolean {
			lastEdit = listOf(roomId, eventId, text)
			return result
		}

		override fun sendTextMessage(roomId: String, text: String): Boolean {
			lastRequestedRoomId = roomId
			lastRequestedText = text
			return result
		}

		override fun deleteMessage(roomId: String, eventId: String): Boolean {
			lastRequestedRoomId = roomId
			lastDeletedEventId = eventId
			return result
		}

		override fun sendImageMessage(
			roomId: String,
			imageBytes: ByteArray,
			fileName: String,
			mimeType: String,
		): Boolean {
			lastRequestedRoomId = roomId
			lastRequestedImageBytes = imageBytes
			lastRequestedFileName = fileName
			lastRequestedMimeType = mimeType
			return result
		}

		override fun markRead(roomId: String): Boolean {
			lastMarkReadRoomId = roomId
			return result
		}
	}

	@Test
	fun `expired session fences reads and offers reconnect with navigation context`() {
		val auth = FakeMatrixAuthSession(MatrixAuthState.READY)
		val connector = connector(authSession = auth)

		assertTrue(connector.isAuthorized())
		assertFalse(connector.isSessionExpired())
		assertNull(connector.prepareReconnect(null))

		auth.expireSession()

		assertFalse(connector.isAuthorized())
		assertTrue(connector.isSessionExpired())
		assertEquals(emptyList<Any>(), connector.getRecentThreads(10))
		assertEquals(
			ConnectorMessageReadResult.SessionExpired,
			connector.getRecentMessageReadResult("!room:example", 10),
		)

		val navContext = ConnectorNavigationContext(ConnectorSources.MATRIX, "!room:example", "Room")
		val prepared = connector.prepareReconnect(navContext)!!
		assertEquals(navContext, prepared.navigationContext)
		assertTrue(prepared.reconnect())

		// Successful re-login invalidates the prepared action and restores access.
		auth.errorDetail = NONE
		assertFalse(prepared.reconnect())
		assertTrue(connector.isAuthorized())
	}

	private class FakeMatrixAuthSession(
		var state: MatrixAuthState,
		var errorDetail: MatrixAuthSession.RecoverableErrorDetail = NONE,
	) : MatrixAuthSession {
		override fun getSnapshot(): MatrixAuthSession.Snapshot =
			MatrixAuthSession.Snapshot(state, errorDetail)
		override fun start() {}
		override fun submitHomeserver(homeserverUrl: String) {}
		override fun submitCredentials(username: String, password: String) {}
		override fun logout() {}
		override fun expireSession() {
			errorDetail = MatrixAuthSession.RecoverableErrorDetail.SESSION_EXPIRED
		}
		override fun close() {}
	}
}
