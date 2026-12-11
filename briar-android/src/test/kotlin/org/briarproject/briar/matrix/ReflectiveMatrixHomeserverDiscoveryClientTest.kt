package org.briarproject.briar.matrix

import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.HOMESERVER_DISCOVERY_FAILED
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.INVALID_HOMESERVER
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.NONE
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.SESSION_EXPIRED
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient.DiscoveryResult
import org.briarproject.briar.matrix.MatrixLoginClient.RestoreResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.matrix.rustcomponents.sdk.ClientBuildException
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.ErrorKind
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.Membership
import java.io.File
import java.util.Collections
import java.util.concurrent.TimeUnit

class ReflectiveMatrixHomeserverDiscoveryClientTest {

	@get:Rule
	val testFolder = TemporaryFolder()

	@After
	fun tearDown() {
		FakeMatrixSdkState.reset()
	}

	@Test
	fun `login builds the client under a dispatcher-backed coroutine context`() {
		FakeMatrixSdkState.suspendAsynchronously = true
		FakeMatrixSdkState.buildRequiresDispatcher = true
		val client = newSessionClient()
		assertEquals(
			NONE,
			client.login("https://matrix.example.org", "alice", "password", fakeStoreConfiguration()),
		)
	}

	@Test
	fun `structured rate limits propagate optional login delay`() {
		val client = newSessionClient()
		for (delay in listOf(1500uL, 0uL, null)) {
			FakeMatrixSdkState.loginException = ClientException.MatrixApi(
				ErrorKind.LimitExceeded(delay),
				"M_LIMIT_EXCEEDED",
				"private",
				"private",
			)
			assertEquals(
				org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.RATE_LIMITED,
				client.login("https://matrix.example.org", "alice", "password", null),
			)
			assertEquals(if (delay == 1500uL) 1500L else null, client.loginRetryAfterMs())
		}
	}

	@Test
	fun `restore rate limit retains sidecar and homeserver`() {
		val original = fakeStoreConfiguration()
		val client = newSessionClient()
		assertEquals(NONE, client.login("https://matrix.example.org", "alice", "password", original))
		client.close()
		for ((index, delay) in listOf(2300uL, null).withIndex()) {
			val cold = MatrixStoreConfiguration(
				testFolder.newFolder("limited-$index"),
				original.databaseName,
				original.copyEncryptionKey(),
			)
			original.directory.copyRecursively(cold.directory, overwrite = true)
			FakeMatrixSdkState.restoreSessionException = ClientException.MatrixApi(
				ErrorKind.LimitExceeded(delay),
				"M_LIMIT_EXCEEDED",
				"private",
				"private",
			)
			val result = newSessionClient().restore(cold) as RestoreResult.Failed
			assertEquals(
				org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.RATE_LIMITED,
				result.detail,
			)
			assertEquals("https://matrix.example.org", result.homeserverUrl)
			assertEquals(delay?.toLong(), result.retryAfterMs)
			assertTrue(File(cold.directory, "session").isFile)
		}
	}

	@Test
	fun `login writes an encrypted atomic sidecar with no leftover temp file`() {
		val storeConfiguration = fakeStoreConfiguration()
		val client = newSessionClient()

		val result = client.login("https://matrix.example.org", "alice", "swordfish", storeConfiguration)

		assertEquals(NONE, result)
		val sessionFile = File(storeConfiguration.directory, "session")
		assertTrue(sessionFile.isFile)
		val siblingFiles = storeConfiguration.directory.listFiles().orEmpty().map { it.name }
		assertFalse(
			"no temp file should survive a completed atomic write",
			siblingFiles.any {
				it.startsWith("session-") &&
					it != "session"
			},
		)
		val sidecarBytes = sessionFile.readBytes().toList()
		val plaintextNeedle = "fake-access-token".toByteArray().toList()
		assertFalse(
			"sidecar must not contain the plaintext access token",
			Collections.indexOfSubList(sidecarBytes, plaintextNeedle) >= 0,
		)
	}

	@Test
	fun `restore after a simulated refresh returns the refreshed token, not the login-time token`() {
		val storeConfiguration = fakeStoreConfiguration()
		val client = newSessionClient()
		assertEquals(
			NONE,
			client.login("https://matrix.example.org", "alice", "swordfish", storeConfiguration),
		)

		val loggedInClient = FakeMatrixSdkState.lastBuiltClient!!
		loggedInClient.simulateTokenRefresh("refreshed-access-token")
		assertEquals(1, FakeMatrixSdkState.tokenRefreshCallCount)

		// Model a cold-process fixture in a path that has never been opened here.
		client.close()
		val coldStore = MatrixStoreConfiguration(
			testFolder.newFolder("cold"),
			storeConfiguration.databaseName,
			storeConfiguration.copyEncryptionKey(),
		)
		storeConfiguration.directory.copyRecursively(coldStore.directory, overwrite = true)
		val freshClient = newSessionClient()
		val restoreResult = freshClient.restore(coldStore)

		assertEquals(RestoreResult.Restored("https://matrix.example.org"), restoreResult)
		assertEquals("refreshed-access-token", FakeMatrixSdkState.lastBuiltClient!!.session().accessToken)
	}

	@Test
	fun `restore rejects a sidecar tampered after encryption instead of trusting it`() {
		val storeConfiguration = fakeStoreConfiguration()
		val client = newSessionClient()
		assertEquals(
			NONE,
			client.login("https://matrix.example.org", "alice", "swordfish", storeConfiguration),
		)
		val sessionFile = File(storeConfiguration.directory, "session")
		val tampered = sessionFile.readBytes()
		tampered[tampered.size - 1] = (tampered[tampered.size - 1] + 1).toByte()
		sessionFile.writeBytes(tampered)

		val freshClient = newSessionClient()
		val restoreResult = freshClient.restore(storeConfiguration)

		assertEquals(RestoreResult.NotFound, restoreResult)
	}

	@Test
	fun `restore against the wrong store key rejects the sidecar instead of using a stale key`() {
		val originalConfiguration = fakeStoreConfiguration()
		val client = newSessionClient()
		assertEquals(
			NONE,
			client.login("https://matrix.example.org", "alice", "swordfish", originalConfiguration),
		)
		val wrongKeyConfiguration = MatrixStoreConfiguration(
			originalConfiguration.directory,
			originalConfiguration.databaseName,
			ByteArray(32) { (it + 1).toByte() },
		)

		val freshClient = newSessionClient()
		val restoreResult = freshClient.restore(wrongKeyConfiguration)

		assertEquals(RestoreResult.NotFound, restoreResult)
	}

	@Test
	fun `direct session delegate maps a missing sidecar to ClientException`() {
		val storeConfiguration = fakeStoreConfiguration()
		val client = newSessionClient()
		assertEquals(
			NONE,
			client.login("https://matrix.example.org", "alice", "swordfish", storeConfiguration),
		)
		val delegate = FakeMatrixSdkState.lastSessionDelegate!!
		assertTrue(File(storeConfiguration.directory, "session").delete())

		assertThrows(ClientException::class.java) {
			delegate.retrieveSessionFromKeychain("@alice:matrix.example.org")
		}
	}

	@Test
	fun `direct session delegate maps a corrupt sidecar to ClientException`() {
		val storeConfiguration = fakeStoreConfiguration()
		val client = newSessionClient()
		assertEquals(
			NONE,
			client.login("https://matrix.example.org", "alice", "swordfish", storeConfiguration),
		)
		val delegate = FakeMatrixSdkState.lastSessionDelegate!!
		val sessionFile = File(storeConfiguration.directory, "session")
		val tampered = sessionFile.readBytes()
		tampered[tampered.size - 1] = (tampered[tampered.size - 1] + 1).toByte()
		sessionFile.writeBytes(tampered)

		assertThrows(ClientException::class.java) {
			delegate.retrieveSessionFromKeychain("@alice:matrix.example.org")
		}
	}

	@Test
	fun `compiled client never references java-nio API 26-only Files or Path types`() {
		val classBytes = ReflectiveMatrixHomeserverDiscoveryClient::class.java
			.getResourceAsStream("ReflectiveMatrixHomeserverDiscoveryClient.class")!!
			.use { it.readBytes() }
		// Constant-pool UTF8 entries for referenced class names appear as contiguous ASCII
		// bytes, so a raw substring search over the class file's ISO-8859-1 text is enough to
		// catch a `java.nio.file.Files`/`Path` reference reappearing without needing a class
		// file parser; Harbor's minSdk is 21 and those types are Android API 26+.
		val text = String(classBytes, Charsets.ISO_8859_1)
		assertFalse(
			"must not reference java/nio/file/Files (Android API 26+) on minSdk 21",
			text.contains("java/nio/file/Files"),
		)
		assertFalse(
			"must not reference java/nio/file/Path (Android API 26+) on minSdk 21",
			text.contains("java/nio/file/Path"),
		)
	}

	private fun fakeStoreConfiguration(): MatrixStoreConfiguration = MatrixStoreConfiguration(
		testFolder.newFolder("matrix-sdk"),
		"matrix-sdk",
		ByteArray(32) { it.toByte() },
	)

	private fun newSessionClient(): ReflectiveMatrixHomeserverDiscoveryClient =
		ReflectiveMatrixHomeserverDiscoveryClient(
			sessionDelegateFactory = DirectMatrixClientSessionDelegateFactory(),
		)

	@Test
	fun `synchronous success resolves the SDK homeserver url and closes the client and builders`() {
		FakeMatrixSdkState.homeserverUrlToReturn = "https://matrix.example.org"

		val result = ReflectiveMatrixHomeserverDiscoveryClient().discover("example.org")

		assertEquals(DiscoveryResult.Resolved("https://matrix.example.org"), result)
		assertEquals("example.org", FakeMatrixSdkState.lastServerName)
		assertEquals(true, FakeMatrixSdkState.inMemoryStoreCalled)
		assertEquals(1, FakeMatrixSdkState.clientCloseCount)
		// The initial builder plus the distinct wrappers `serverName()` and
		// `inMemoryStore()` each return: three closeable builders total.
		assertEquals(3, FakeMatrixSdkState.builderCloseCount)
	}

	@Test
	fun `synchronous url discovery uses homeserverUrl directly and resolves`() {
		val result = ReflectiveMatrixHomeserverDiscoveryClient().discover("http://127.0.0.1:8008")

		assertEquals(DiscoveryResult.Resolved("http://127.0.0.1:8008"), result)
		assertEquals("http://127.0.0.1:8008", FakeMatrixSdkState.lastHomeserverUrl)
		assertNull(FakeMatrixSdkState.lastServerName)
		assertEquals(true, FakeMatrixSdkState.inMemoryStoreCalled)
		assertEquals(1, FakeMatrixSdkState.clientCloseCount)
		assertEquals(3, FakeMatrixSdkState.builderCloseCount)
	}

	@Test
	fun `asynchronous success on another thread resolves the url and closes builders`() {
		FakeMatrixSdkState.homeserverUrlToReturn = "https://matrix.example.org"
		FakeMatrixSdkState.suspendAsynchronously = true
		FakeMatrixSdkState.asyncDelayMs = 50L

		val result = ReflectiveMatrixHomeserverDiscoveryClient().discover("example.org")

		assertEquals(DiscoveryResult.Resolved("https://matrix.example.org"), result)
		assertEquals(1, FakeMatrixSdkState.clientCloseCount)
		assertEquals(3, FakeMatrixSdkState.builderCloseCount)
	}

	@Test
	fun `synchronous invalid server name failure maps to invalid homeserver`() {
		FakeMatrixSdkState.failureToThrow = ClientBuildException.InvalidServerName()

		val result = ReflectiveMatrixHomeserverDiscoveryClient().discover("not a server name")

		assertEquals(DiscoveryResult.Failed(INVALID_HOMESERVER), result)
		assertEquals(0, FakeMatrixSdkState.clientCloseCount)
	}

	@Test
	fun `asynchronous server unreachable failure maps to discovery failed`() {
		FakeMatrixSdkState.suspendAsynchronously = true
		FakeMatrixSdkState.failAsynchronously = true
		FakeMatrixSdkState.failureToThrow = ClientBuildException.ServerUnreachable()

		val result = ReflectiveMatrixHomeserverDiscoveryClient().discover("unreachable.example.org")

		assertEquals(DiscoveryResult.Failed(HOMESERVER_DISCOVERY_FAILED), result)
		assertEquals(0, FakeMatrixSdkState.clientCloseCount)
	}

	@Test
	fun `blank resolved homeserver url is treated as discovery failed`() {
		FakeMatrixSdkState.homeserverUrlToReturn = ""

		val result = ReflectiveMatrixHomeserverDiscoveryClient().discover("example.org")

		assertEquals(DiscoveryResult.Failed(HOMESERVER_DISCOVERY_FAILED), result)
	}

	@Test
	fun `slow asynchronous build times out as discovery failed instead of hanging`() {
		FakeMatrixSdkState.suspendAsynchronously = true
		FakeMatrixSdkState.asyncDelayMs = 500L

		val result = ReflectiveMatrixHomeserverDiscoveryClient(
			discoveryTimeoutMs = 50L,
		).discover("example.org")

		assertEquals(DiscoveryResult.Failed(HOMESERVER_DISCOVERY_FAILED), result)
	}

	@Test
	fun `client delivered after the adapter times out is still closed`() {
		FakeMatrixSdkState.suspendAsynchronously = true
		FakeMatrixSdkState.asyncDelayMs = 300L
		FakeMatrixSdkState.homeserverUrlToReturn = "https://matrix.example.org"

		val result = ReflectiveMatrixHomeserverDiscoveryClient(
			discoveryTimeoutMs = 50L,
		).discover("example.org")

		assertEquals(DiscoveryResult.Failed(HOMESERVER_DISCOVERY_FAILED), result)
		// The client has not arrived yet at the moment discover() gives up.
		assertEquals(0, FakeMatrixSdkState.clientCloseCount)
		FakeMatrixSdkState.awaitBuilds()
		assertEquals(1, FakeMatrixSdkState.clientCloseCount)
	}

	@Test
	fun `getJoinedRooms returns nothing before a session is retained`() {
		val client = newSessionClient()

		val result = client.getJoinedRooms(10)

		assertEquals(emptyList<Any>(), result)
	}

	@Test
	fun `getJoinedRooms filters spaces and non-joined rooms, sorted by room id`() {
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec(roomId = "!zzz:example.org", displayName = "Zebra"),
			FakeRoomSpec(roomId = "!aaa:example.org", displayName = "Alpha"),
			FakeRoomSpec(roomId = "!space:example.org", displayName = "A Space", isSpace = true),
			FakeRoomSpec(
				roomId = "!left:example.org",
				displayName = "Left Room",
				membership = Membership.LEFT,
			),
			FakeRoomSpec(roomId = "!invited:example.org", membership = Membership.INVITED),
		)

		val result = client.getJoinedRooms(10)

		assertEquals(
			listOf("!aaa:example.org" to "Alpha", "!zzz:example.org" to "Zebra"),
			result.map { it.roomId to it.displayName },
		)
		assertEquals(
			"closes every room handle rooms() returns, not just the kept ones",
			5,
			FakeMatrixSdkState.roomCloseCount,
		)
	}

	@Test
	fun `getInvitedRooms filters spaces and non-invited rooms, sorted by room id`() {
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec(
				roomId = "!zzz:example.org",
				displayName = "Zebra",
				membership = Membership.INVITED,
				topic = "Zebra Topic",
			),
			FakeRoomSpec(
				roomId = "!aaa:example.org",
				displayName = "Alpha",
				membership = Membership.INVITED,
			),
			FakeRoomSpec(
				roomId = "!space:example.org",
				displayName = "A Space",
				isSpace = true,
				membership = Membership.INVITED,
			),
			FakeRoomSpec(roomId = "!joined:example.org", membership = Membership.JOINED),
			FakeRoomSpec(roomId = "!left:example.org", membership = Membership.LEFT),
		)

		val result = client.getInvitedRooms(10)

		assertEquals(
			listOf("!aaa:example.org" to "Alpha", "!zzz:example.org" to "Zebra"),
			result.map { it.roomId to it.displayName },
		)
		assertEquals(true, result[0].isInvited)
		assertEquals(true, result[1].isInvited)
		assertEquals(null, result[0].topic)
		assertEquals("Zebra Topic", result[1].topic)
		assertEquals(null, result[0].unreadCount)
		assertEquals(null, result[1].unreadCount)
		assertEquals(
			"closes every room handle rooms() returns, not just the kept ones",
			5,
			FakeMatrixSdkState.roomCloseCount,
		)
	}

	@Test
	fun `timeline operations for invited room return safe failure without opening timeline`() {
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec(
				roomId = "!invited:example.org",
				displayName = "Invited Room",
				membership = Membership.INVITED,
			),
		)

		val messages = client.getRecentMessages("!invited:example.org", 10)
		assertNull(messages)
		assertEquals(false, client.sendTextMessage("!invited:example.org", "hello"))
		assertEquals(false, client.editTextMessage("!invited:example.org", "\$m1", "edited"))
		assertEquals(false, client.deleteMessage("!invited:example.org", "\$m1"))
		assertEquals(false, client.sendReaction("!invited:example.org", "\$m1", "👍"))
		assertEquals(false, client.removeReaction("!invited:example.org", "\$m1", "👍"))
		assertEquals(false, client.markRead("!invited:example.org"))
		assertEquals(0, FakeMatrixSdkState.timelineCallCount)
	}

	@Test
	fun `getJoinedRooms fails closed and closes every room after a runtime mapping mismatch`() {
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec(roomId = "!before:example.org"),
			FakeRoomSpec(roomId = "!malformed:example.org", malformedRoomId = true),
			FakeRoomSpec(roomId = "!after:example.org"),
		)

		val result = client.getJoinedRooms(10)

		assertEquals(emptyList<Any>(), result)
		assertEquals(3, FakeMatrixSdkState.roomCloseCount)
		assertEquals(
			listOf("!before:example.org", "!malformed:example.org", "!after:example.org"),
			FakeMatrixSdkState.closedRoomHandles,
		)
	}

	@Test
	fun `getJoinedRooms bounds to the requested limit and rejects a negative limit`() {
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec(roomId = "!a:example.org"),
			FakeRoomSpec(roomId = "!b:example.org"),
			FakeRoomSpec(roomId = "!c:example.org"),
		)

		assertEquals(2, client.getJoinedRooms(2).size)
		assertEquals(emptyList<Any>(), client.getJoinedRooms(-1))
	}

	@Test
	fun `getJoinedRooms falls back to the room id when the SDK reports no display name`() {
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn =
			listOf(FakeRoomSpec(roomId = "!noname:example.org", displayName = null))

		val result = client.getJoinedRooms(10)

		assertEquals("!noname:example.org", result.single().displayName)
	}

	@Test
	fun `joined and invited snapshots and room lookup expose canonical alias`() {
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec("!a:example.org", canonicalAlias = "#a:example.org"),
			FakeRoomSpec(
				"!b:example.org",
				membership = Membership.INVITED,
				canonicalAlias = "#b:example.org",
			),
		)
		assertEquals("#a:example.org", client.getJoinedRooms(10).single().canonicalAlias)
		assertEquals("#b:example.org", client.getInvitedRooms(10).single().canonicalAlias)
		val closedBefore = FakeMatrixSdkState.roomCloseCount
		assertEquals("#a:example.org", client.getRoomCanonicalAlias("!a:example.org"))
		assertEquals(closedBefore + 1, FakeMatrixSdkState.roomCloseCount)
		assertNull(client.getRoomCanonicalAlias("!missing:example.org"))
		client.logout()
		assertNull(client.getRoomCanonicalAlias("!a:example.org"))
	}

	@Test
	fun `getJoinedRooms preserves present empty and absent topics`() {
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		for (topic in listOf("Room purpose", "", null)) {
			FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!a:example.org", topic = topic))
			assertEquals(topic, client.getJoinedRooms(10).single().topic)
		}
	}

	@Test
	fun `room snapshots preserve direct group and unavailable flags`() {
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		for (direct in listOf(true, false, null)) {
			for (membership in listOf(Membership.JOINED, Membership.INVITED)) {
				FakeMatrixSdkState.roomsToReturn = listOf(
					FakeRoomSpec("!a:example.org", membership = membership, isDirect = direct),
				)
				val rooms = if (membership == Membership.JOINED) {
					client.getJoinedRooms(10)
				} else {
					client.getInvitedRooms(10)
				}
				assertEquals(direct, rooms.single().isDirect)
			}
		}
	}

	@Test
	fun `encryption flag maps encrypted plain and unknown rooms`() {
		val client = newSessionClient()
		assertNull(client.getRoomEncryption("!a:example.org"))
		client.login("https://matrix.example.org", "alice", "swordfish")
		val expected = mapOf(
			org.matrix.rustcomponents.sdk.EncryptionState.ENCRYPTED to true,
			org.matrix.rustcomponents.sdk.EncryptionState.NOT_ENCRYPTED to false,
			org.matrix.rustcomponents.sdk.EncryptionState.UNKNOWN to null,
		)
		for ((state, flag) in expected) {
			for (membership in listOf(Membership.JOINED, Membership.INVITED)) {
				FakeMatrixSdkState.roomsToReturn = listOf(
					FakeRoomSpec("!a:example.org", membership = membership, encryptionState = state),
				)
				val rooms = if (membership == Membership.JOINED) {
					client.getJoinedRooms(10)
				} else {
					client.getInvitedRooms(10)
				}
				assertEquals(flag, rooms.single().isEncrypted)
			}
			assertEquals(flag, client.getRoomEncryption("!a:example.org"))
		}
		assertNull(client.getRoomEncryption("!missing:example.org"))
	}

	@Test
	fun `getRoomTopic reads only the selected room and releases its handle`() {
		val client = newSessionClient()
		assertNull(client.getRoomTopic("!a:example.org"))
		client.login("https://matrix.example.org", "alice", "swordfish")
		for (topic in listOf("Room purpose", "", null)) {
			FakeMatrixSdkState.roomsToReturn = listOf(
				FakeRoomSpec("!a:example.org", topic = topic),
				FakeRoomSpec("!b:example.org", topic = "Other room"),
			)
			val closedBefore = FakeMatrixSdkState.roomCloseCount
			assertEquals(topic, client.getRoomTopic("!a:example.org"))
			assertEquals(closedBefore + 1, FakeMatrixSdkState.roomCloseCount)
		}
		assertNull(client.getRoomTopic("!missing:example.org"))
		assertEquals(0, FakeMatrixSdkState.roomInfoCallCount)
	}

	@Test
	fun `getJoinedRooms carries unread message count and disposes roomInfo`() {
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec(
				roomId = "!unread:example.org",
				displayName = "Unread Room",
				unreadMessagesCount = 42uL,
			),
			FakeRoomSpec(roomId = "!zero:example.org", displayName = "Zero Room", unreadMessagesCount = 0uL),
			FakeRoomSpec(
				roomId = "!nounread:example.org",
				displayName = "No Unread",
				unreadMessagesCount = null,
			),
		)

		val result = client.getJoinedRooms(10)

		assertEquals(3, result.size)
		assertEquals(42, result.first { it.roomId == "!unread:example.org" }.unreadCount)
		assertEquals(0, result.first { it.roomId == "!zero:example.org" }.unreadCount)
		assertNull(result.first { it.roomId == "!nounread:example.org" }.unreadCount)
		assertEquals(2, FakeMatrixSdkState.roomInfoDestroyCount)
	}

	@Test
	fun `getJoinedRooms leaves unreadCount null when roomInfo throws`() {
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec(
				roomId = "!throwing:example.org",
				displayName = "Throwing Room",
				unreadMessagesCount = 10uL,
			),
		)
		FakeMatrixSdkState.roomInfoFailureToThrow = RuntimeException("SDK error")

		val result = client.getJoinedRooms(10)

		assertEquals(1, result.size)
		assertEquals("Throwing Room", result.single().displayName)
		assertNull(result.single().unreadCount)
	}

	@Test
	fun `getJoinedRooms leaves unreadCount null when raw count has the sign bit set`() {
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec(
				roomId = "!overflow:example.org",
				displayName = "Overflow Room",
				unreadMessagesCount = ULong.MAX_VALUE,
			),
		)

		val result = client.getJoinedRooms(10)

		assertEquals(1, result.size)
		assertNull(result.single().unreadCount)
	}

	@Test
	fun `getRoomMemberCount reads group counts, skips direct rooms, and disposes handles`() {
		val client = newSessionClient()
		assertNull(client.getRoomMemberCount("!group:example.org"))
		assertEquals(0, FakeMatrixSdkState.roomCloseCount)
		assertEquals(0, FakeMatrixSdkState.roomInfoCallCount)

		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec(
				roomId = "!group:example.org",
				isDirect = false,
				joinedMembersCount = 7uL,
			),
			FakeRoomSpec(
				roomId = "!zero:example.org",
				isDirect = false,
				joinedMembersCount = 0uL,
			),
			FakeRoomSpec(
				roomId = "!clamped:example.org",
				isDirect = false,
				joinedMembersCount = Int.MAX_VALUE.toULong() + 10uL,
			),
			FakeRoomSpec(
				roomId = "!overflow:example.org",
				isDirect = false,
				joinedMembersCount = ULong.MAX_VALUE,
			),
			FakeRoomSpec(
				roomId = "!direct:example.org",
				isDirect = true,
				joinedMembersCount = 2uL,
			),
			FakeRoomSpec(
				roomId = "!unknown-direct:example.org",
				isDirect = null,
				joinedMembersCount = 4uL,
			),
		)

		assertEquals(7, client.getRoomMemberCount("!group:example.org"))
		assertEquals(0, client.getRoomMemberCount("!zero:example.org"))
		assertEquals(Int.MAX_VALUE, client.getRoomMemberCount("!clamped:example.org"))
		assertNull(client.getRoomMemberCount("!overflow:example.org"))
		assertEquals(4, FakeMatrixSdkState.roomInfoCallCount)
		assertEquals(4, FakeMatrixSdkState.roomInfoDestroyCount)

		assertNull(client.getRoomMemberCount("!direct:example.org"))
		assertNull(client.getRoomMemberCount("!unknown-direct:example.org"))
		assertNull(client.getRoomMemberCount("!missing:example.org"))
		assertEquals(4, FakeMatrixSdkState.roomInfoCallCount)
		assertEquals(6, FakeMatrixSdkState.roomCloseCount)

		FakeMatrixSdkState.roomInfoFailureToThrow = RuntimeException("SDK error")
		assertNull(client.getRoomMemberCount("!group:example.org"))
		assertEquals(5, FakeMatrixSdkState.roomInfoCallCount)
		assertEquals(4, FakeMatrixSdkState.roomInfoDestroyCount)
		assertEquals(7, FakeMatrixSdkState.roomCloseCount)
	}

	@Test
	fun `joined and invited room snapshots map member count and dispose roomInfo`() {
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec(
				roomId = "!joined-group:example.org",
				unreadMessagesCount = 3uL,
				joinedMembersCount = 5uL,
			),
			FakeRoomSpec(
				roomId = "!joined-clamped:example.org",
				joinedMembersCount = Int.MAX_VALUE.toULong() + 5uL,
			),
			FakeRoomSpec(
				roomId = "!joined-overflow:example.org",
				joinedMembersCount = ULong.MAX_VALUE,
			),
			FakeRoomSpec(
				roomId = "!joined-missing:example.org",
			),
			FakeRoomSpec(
				roomId = "!invited-group:example.org",
				membership = Membership.INVITED,
				joinedMembersCount = 4uL,
			),
			FakeRoomSpec(
				roomId = "!invited-zero:example.org",
				membership = Membership.INVITED,
				joinedMembersCount = 0uL,
			),
			FakeRoomSpec(
				roomId = "!invited-overflow:example.org",
				membership = Membership.INVITED,
				joinedMembersCount = ULong.MAX_VALUE,
			),
			FakeRoomSpec(
				roomId = "!invited-missing:example.org",
				membership = Membership.INVITED,
			),
		)

		val joined = client.getJoinedRooms(10)
		assertEquals(4, joined.size)
		assertEquals(3, joined.first { it.roomId == "!joined-group:example.org" }.unreadCount)
		assertEquals(5, joined.first { it.roomId == "!joined-group:example.org" }.memberCount)
		assertEquals(
			Int.MAX_VALUE,
			joined.first {
				it.roomId == "!joined-clamped:example.org"
			}.memberCount,
		)
		assertNull(joined.first { it.roomId == "!joined-overflow:example.org" }.memberCount)
		assertNull(joined.first { it.roomId == "!joined-missing:example.org" }.memberCount)
		assertEquals(4, FakeMatrixSdkState.roomInfoCallCount)
		assertEquals(3, FakeMatrixSdkState.roomInfoDestroyCount)

		val invited = client.getInvitedRooms(10)
		assertEquals(4, invited.size)
		assertEquals(4, invited.first { it.roomId == "!invited-group:example.org" }.memberCount)
		assertEquals(0, invited.first { it.roomId == "!invited-zero:example.org" }.memberCount)
		assertNull(invited.first { it.roomId == "!invited-overflow:example.org" }.memberCount)
		assertNull(invited.first { it.roomId == "!invited-missing:example.org" }.memberCount)
		assertEquals(8, FakeMatrixSdkState.roomInfoCallCount)
		assertEquals(6, FakeMatrixSdkState.roomInfoDestroyCount)
		assertEquals(16, FakeMatrixSdkState.roomCloseCount)
	}

	@Test
	fun `restore does not delete session file on transient failure`() {
		val storeConfiguration = fakeStoreConfiguration()
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish", storeConfiguration)
		client.close()

		FakeMatrixSdkState.restoreSessionException = RuntimeException("Timeout")

		val coldStore = MatrixStoreConfiguration(
			testFolder.newFolder("cold-transient"),
			storeConfiguration.databaseName,
			storeConfiguration.copyEncryptionKey(),
		)
		storeConfiguration.directory.copyRecursively(coldStore.directory, overwrite = true)

		val freshClient = newSessionClient()
		var expiredSignalled = false
		freshClient.setOnSessionExpiredListener { expiredSignalled = true }
		val restoreResult = freshClient.restore(coldStore)

		assertTrue(
			"Expected Failed result for transient error, got $restoreResult",
			restoreResult is MatrixLoginClient.RestoreResult.Failed,
		)
		assertFalse("Transient failure must not force reconnect", expiredSignalled)
		val file = java.io.File(coldStore.directory, "session")
		assertTrue("Session file should NOT be deleted on transient error", file.exists())
	}

	@Test
	fun `restore with unauthorized error marks session expired and retains homeserver url`() {
		val storeConfiguration = fakeStoreConfiguration()
		val client = newSessionClient()
		client.login("https://matrix.example.org", "alice", "swordfish", storeConfiguration)
		client.close()

		FakeMatrixSdkState.restoreSessionException =
			RuntimeException("M_UNKNOWN_TOKEN: The access token was not recognized")

		val coldStore = MatrixStoreConfiguration(
			testFolder.newFolder("cold-expired"),
			storeConfiguration.databaseName,
			storeConfiguration.copyEncryptionKey(),
		)
		storeConfiguration.directory.copyRecursively(coldStore.directory, overwrite = true)

		val freshClient = newSessionClient()
		var listenerCalled = false
		freshClient.setOnSessionExpiredListener { listenerCalled = true }

		val restoreResult = freshClient.restore(coldStore)

		assertEquals(
			RestoreResult.Failed(SESSION_EXPIRED, "https://matrix.example.org"),
			restoreResult,
		)
		assertTrue(listenerCalled)
	}

	/** Polls until [condition] holds or [timeoutMs] elapses, for asserting on the fake's background completion thread. */
	private fun awaitCondition(timeoutMs: Long, condition: () -> Boolean) {
		val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
		while (!condition() && System.nanoTime() < deadline) Thread.sleep(10L)
	}
}
