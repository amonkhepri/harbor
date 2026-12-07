package org.briarproject.briar.matrix

import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.NONE
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient.DiscoveryResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState

class MatrixExplicitJoinTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()

	@After fun reset() {
		client.close()
		FakeMatrixSdkState.reset()
	}

	private fun login() {
		assertEquals(NONE, client.login("https://matrix.example.org", "alice", "password"))
	}

	@Test fun `account session exposes joining only while ready`() {
		val discovery = object : MatrixHomeserverDiscoveryClient {
			override fun discover(serverName: String) =
				DiscoveryResult.Resolved("https://matrix.example.org")
		}
		val session = MatrixAuthSessionImpl(discovery, client)
		assertNull(session.prepareJoinRoom("#disposable:example.org"))
		session.start()
		session.submitHomeserver("example.org")
		session.submitCredentials("alice", "password")
		assertTrue(session.prepareJoinRoom("#disposable:example.org")!!())
		val queued = session.prepareJoinRoom("!other:example.org")!!
		session.logout()
		assertFalse(queued())
		assertNull(session.prepareJoinRoom("#disposable:example.org"))
	}

	@Test fun `alias resolves through SDK and denial retries without exposing server text`() {
		login()
		val join = client.prepareJoinRoom(" #disposable:example.org ")!!
		FakeMatrixSdkState.joinFails = true
		assertFalse(join())
		FakeMatrixSdkState.joinFails = false
		assertTrue(join())
		assertEquals("!resolved:example.org", client.getJoinedRooms(10).single().roomId)
		assertTrue(join())
		assertEquals(2, FakeMatrixSdkState.joinCalls)
	}

	@Test fun `invalid identifiers do not call SDK and queued join cannot cross sessions`() {
		login()
		for (value in listOf("", "room", "https://matrix.to/#/room", "#room", "!a b:server")) {
			assertNull(client.prepareJoinRoom(value))
		}
		val join = client.prepareJoinRoom("!disposable:example.org")!!
		client.logout()
		login()
		assertFalse(join())
		assertEquals(0, FakeMatrixSdkState.joinCalls)
		assertTrue(client.prepareJoinRoom("!disposable:example.org")!!())
	}

	@Test fun `account session exposes direct chat only while ready`() {
		val discovery = object : MatrixHomeserverDiscoveryClient {
			override fun discover(serverName: String) =
				DiscoveryResult.Resolved("https://matrix.example.org")
		}
		val session = MatrixAuthSessionImpl(discovery, client)
		assertNull(session.prepareDirectChat("@bob:example.org"))
		session.start()
		session.submitHomeserver("example.org")
		session.submitCredentials("alice", "password")
		assertEquals("!created:example.org", session.prepareDirectChat("@bob:example.org")!!())
		val queued = session.prepareDirectChat("@carol:example.org")!!
		session.logout()
		assertNull(queued())
		assertNull(session.prepareDirectChat("@bob:example.org"))
	}

	@Test fun `direct chat passes parameters to createRoom via FakeMatrixSdk`() {
		login()
		val direct = client.prepareDirectChat(" @bob:example.org ")!!
		FakeMatrixSdkState.createRoomFails = true
		assertNull(direct.start())
		FakeMatrixSdkState.createRoomFails = false
		val roomId = direct.start()
		assertEquals("!created:example.org", roomId)
		assertEquals(2, FakeMatrixSdkState.createRoomCalls)
		val params = FakeMatrixSdkState.lastCreateRoomParameters
		assertNotNull(params)
		assertEquals(true, params!!.isDirect)
		assertEquals(true, params.isEncrypted)
		assertEquals(listOf("@bob:example.org"), params.invite)
		assertEquals(org.matrix.rustcomponents.sdk.RoomPreset.TRUSTED_PRIVATE_CHAT, params.preset)
		assertTrue(params.visibility is org.matrix.rustcomponents.sdk.RoomVisibility.Private)
		assertEquals("!created:example.org", direct.start())
		assertEquals(2, FakeMatrixSdkState.createRoomCalls)

		FakeMatrixSdkState.roomIdToReturnOnCreate = "!created2:example.org"
		val direct2 = client.prepareDirectChat("@bob:example.org")!!
		val roomId2 = direct2.start()
		assertEquals("!created2:example.org", roomId2)
		assertEquals(3, FakeMatrixSdkState.createRoomCalls)
	}

	@Test fun `invalid user IDs do not call SDK and queued direct chat cannot cross sessions`() {
		login()
		for (value in listOf(
			"",
			"bob",
			"!room:example.org",
			"#alias:example.org",
			"@bob",
			"@bob:",
			"@:example.org",
			"@a b:server",
		)) {
			assertNull(client.prepareDirectChat(value))
		}
		val direct = client.prepareDirectChat("@bob:example.org")!!
		client.logout()
		login()
		assertNull(direct.start())
		assertEquals(0, FakeMatrixSdkState.createRoomCalls)
		assertNotNull(client.prepareDirectChat("@bob:example.org")!!.start())
		assertEquals(1, FakeMatrixSdkState.createRoomCalls)
	}

	@Test fun `direct chat handles expired session on createRoom failure`() {
		val discovery = object : MatrixHomeserverDiscoveryClient {
			override fun discover(serverName: String) =
				DiscoveryResult.Resolved("https://matrix.example.org")
		}
		val session = MatrixAuthSessionImpl(discovery, client)
		session.start()
		session.submitHomeserver("example.org")
		session.submitCredentials("alice", "password")
		assertEquals(MatrixAuthState.READY, session.getSnapshot().authState)

		val direct = session.prepareDirectChat("@bob:example.org")!!
		FakeMatrixSdkState.createRoomError =
			ClientException.Generic("M_UNKNOWN_TOKEN", "session expired")
		assertNull(direct())
		assertEquals(1, FakeMatrixSdkState.createRoomCalls)
		assertEquals(MatrixAuthState.RECOVERABLE_ERROR, session.getSnapshot().authState)
		assertEquals(
			MatrixAuthSession.RecoverableErrorDetail.SESSION_EXPIRED,
			session.getSnapshot().errorDetail,
		)
		assertNull(session.prepareDirectChat("@bob:example.org"))
	}

	@Test fun `direct chat timing out reuses in-flight room creation and avoids duplicate rooms`() {
		val shortTimeoutClient = ReflectiveMatrixHomeserverDiscoveryClient(discoveryTimeoutMs = 50L)
		try {
			assertEquals(NONE, shortTimeoutClient.login("https://matrix.example.org", "alice", "password"))
			var sdkContinuation: kotlin.coroutines.Continuation<String>? = null
			FakeMatrixSdkState.onCreateRoomContinuation = { cont ->
				sdkContinuation = cont
			}
			val direct = shortTimeoutClient.prepareDirectChat("@bob:example.org")!!
			val firstResult = direct.start()
			assertNull(firstResult)
			assertEquals(1, FakeMatrixSdkState.createRoomCalls)
			assertNotNull(sdkContinuation)

			// SDK now completes in background
			sdkContinuation!!.resumeWith(Result.success("!delayed:example.org"))

			val retryDirect = shortTimeoutClient.prepareDirectChat("@bob:example.org")!!
			val retryResult = retryDirect.start()
			assertEquals("!delayed:example.org", retryResult)
			assertEquals(1, FakeMatrixSdkState.createRoomCalls)

			// Consumed attempt is evicted so subsequent chat creations dispatch a fresh call
			FakeMatrixSdkState.onCreateRoomContinuation = null
			FakeMatrixSdkState.roomIdToReturnOnCreate = "!fresh:example.org"
			val freshDirect = shortTimeoutClient.prepareDirectChat("@bob:example.org")!!
			val freshResult = freshDirect.start()
			assertEquals("!fresh:example.org", freshResult)
			assertEquals(2, FakeMatrixSdkState.createRoomCalls)
		} finally {
			shortTimeoutClient.close()
		}
	}

	@Test fun `leaving room evicts direct chat attempts and allows fresh chat`() {
		login()
		val direct = client.prepareDirectChat("@bob:example.org")!!
		val roomId = direct.start()
		assertEquals("!created:example.org", roomId)
		assertEquals(1, FakeMatrixSdkState.createRoomCalls)

		val leave = client.prepareLeave(roomId!!)!!
		assertTrue(leave.leave())

		FakeMatrixSdkState.roomIdToReturnOnCreate = "!fresh2:example.org"
		val nextDirect = client.prepareDirectChat("@bob:example.org")!!
		assertEquals("!fresh2:example.org", nextDirect.start())
		assertEquals(2, FakeMatrixSdkState.createRoomCalls)
	}
}
