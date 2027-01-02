package org.briarproject.briar.matrix

import org.briarproject.briar.api.connector.ConnectorDirectChatStarter.PreparedDirectChat
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.HOMESERVER_DISCOVERY_FAILED
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.INVALID_CREDENTIALS
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.NONE
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient.DiscoveryResult
import org.junit.After
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.ErrorKind
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState

class MatrixAuthSessionImplTest {

	@get:Rule
	val testFolder = TemporaryFolder()

	@After
	fun tearDown() = FakeMatrixSdkState.reset()

	@Test
	fun `resolved homeserver login and logout drive state and close SDK client`() {
		val client = newSessionClient()
		val session = MatrixAuthSessionImpl(client, client)

		session.start()
		assertEquals(MatrixAuthState.HOMESERVER_ENTRY, session.getSnapshot().authState)
		session.submitHomeserver("matrix.invalid")
		assertEquals(MatrixAuthState.CREDENTIAL_ENTRY, session.getSnapshot().authState)
		session.submitCredentials("", "")
		assertEquals(MatrixAuthState.READY, session.getSnapshot().authState)
		assertEquals("@:matrix.example.org", session.getSnapshot().userId)
		assertEquals("https://matrix.example.org", FakeMatrixSdkState.lastHomeserverUrl)
		assertEquals(1, FakeMatrixSdkState.loginCallCount)

		session.logout()

		assertEquals(MatrixAuthState.HOMESERVER_ENTRY, session.getSnapshot().authState)
		assertNull(session.getSnapshot().userId)
		assertEquals(1, FakeMatrixSdkState.logoutCallCount)
		assertEquals(2, FakeMatrixSdkState.clientCloseCount)
	}

	@Test
	fun `rate limited login exposes delay and keeps credentials step`() {
		val client = newSessionClient()
		val session = MatrixAuthSessionImpl(client, client)
		session.start()
		session.submitHomeserver("matrix.invalid")
		FakeMatrixSdkState.loginException = ClientException.MatrixApi(
			ErrorKind.LimitExceeded(2000uL),
			"M_LIMIT_EXCEEDED",
			"private",
			"private",
		)
		session.submitCredentials("alice", "password")
		val snapshot = session.getSnapshot()
		assertEquals(RecoverableErrorDetail.RATE_LIMITED, snapshot.errorDetail)
		assertEquals(2000L, snapshot.retryAfterMs)
		assertEquals("https://matrix.example.org", snapshot.homeserverUrl)
	}

	@Test
	fun `credential failure is recoverable and retains resolved homeserver`() {
		val loginClient = FakeLoginClient(INVALID_CREDENTIALS)
		val session = MatrixAuthSessionImpl(
			FakeDiscoveryClient(DiscoveryResult.Resolved("https://matrix.invalid")),
			loginClient,
		)

		session.start()
		session.submitHomeserver("matrix.invalid")
		session.submitCredentials("", "")

		val snapshot = session.getSnapshot()
		assertEquals(MatrixAuthState.RECOVERABLE_ERROR, snapshot.authState)
		assertEquals(INVALID_CREDENTIALS, snapshot.errorDetail)
		assertEquals("https://matrix.invalid", snapshot.homeserverUrl)
		assertNull(snapshot.userId)
		assertEquals(1, loginClient.loginCount)
	}

	@Test
	fun `discovery failure stays before credential entry and close ends session`() {
		val loginClient = FakeLoginClient(NONE)
		val session = MatrixAuthSessionImpl(
			FakeDiscoveryClient(DiscoveryResult.Failed(HOMESERVER_DISCOVERY_FAILED)),
			loginClient,
		)

		session.start()
		session.submitHomeserver("matrix.invalid")

		assertEquals(MatrixAuthState.RECOVERABLE_ERROR, session.getSnapshot().authState)
		assertNull(session.getSnapshot().homeserverUrl)
		session.close()
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)
		assertEquals(1, loginClient.closeCount)
	}

	@Test
	fun `successful login persists for restoration in a cold process`() {
		val storeConfiguration = fakeStoreConfiguration()
		val provider = FakeStoreConfigurationProvider(storeConfiguration)
		val client = newSessionClient()
		val session = MatrixAuthSessionImpl(client, client, provider)

		session.start()
		session.submitHomeserver("matrix.invalid")
		session.submitCredentials("alice", "swordfish")
		assertEquals(MatrixAuthState.READY, session.getSnapshot().authState)
		session.close()
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)

		val freshClient = newSessionClient()
		// Isolated fixture models a new process; a retired live path cannot be reopened.
		val coldStore = MatrixStoreConfiguration(
			testFolder.newFolder("cold"),
			storeConfiguration.databaseName,
			storeConfiguration.copyEncryptionKey(),
		)
		storeConfiguration.directory.copyRecursively(coldStore.directory, overwrite = true)
		val freshSession =
			MatrixAuthSessionImpl(freshClient, freshClient, FakeStoreConfigurationProvider(coldStore))
		freshSession.start()

		val snapshot = freshSession.getSnapshot()
		assertEquals(MatrixAuthState.READY, snapshot.authState)
		assertEquals("https://matrix.example.org", snapshot.homeserverUrl)
		assertEquals("@alice:matrix.example.org", snapshot.userId)
	}

	@Test
	fun `logout invalidates the persisted session for a fresh instance`() {
		val storeConfiguration = fakeStoreConfiguration()
		val provider = FakeStoreConfigurationProvider(storeConfiguration)
		val client = newSessionClient()
		val session = MatrixAuthSessionImpl(client, client, provider)
		session.start()
		session.submitHomeserver("matrix.invalid")
		session.submitCredentials("alice", "swordfish")

		session.logout()
		assertEquals(MatrixAuthState.HOMESERVER_ENTRY, session.getSnapshot().authState)

		val freshClient = newSessionClient()
		val freshSession = MatrixAuthSessionImpl(freshClient, freshClient, provider)
		freshSession.start()

		assertEquals(MatrixAuthState.HOMESERVER_ENTRY, freshSession.getSnapshot().authState)
	}

	@Test
	fun `close never persists nor clears a session so a fresh instance stays at homeserver entry`() {
		val storeConfiguration = fakeStoreConfiguration()
		val provider = FakeStoreConfigurationProvider(storeConfiguration)
		val client = newSessionClient()
		val session = MatrixAuthSessionImpl(client, client, provider)

		session.start()
		session.close()

		val freshSession = MatrixAuthSessionImpl(client, client, provider)
		freshSession.start()

		assertEquals(MatrixAuthState.HOMESERVER_ENTRY, freshSession.getSnapshot().authState)
	}

	@Test
	fun `rapid close event during start does not leave lingering client or revive session`() {
		val loginClient = FakeLoginClient(NONE)
		val session =
			MatrixAuthSessionImpl(FakeDiscoveryClient(DiscoveryResult.Resolved("url")), loginClient)
		
		session.close()
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)
		
		// If start is called after close, it must not proceed.
		session.start()
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)
	}

	@Test
	fun `logout after close does not revive session`() {
		val loginClient = FakeLoginClient(NONE)
		val session =
			MatrixAuthSessionImpl(FakeDiscoveryClient(DiscoveryResult.Resolved("url")), loginClient)
		
		session.close()
		session.logout()
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)
	}

	@Test
	fun `rapid close event during start prevents lingering client and session revival`() {
		val loginClient = FakeLoginClient(NONE)
		val session =
			MatrixAuthSessionImpl(FakeDiscoveryClient(DiscoveryResult.Resolved("url")), loginClient)
		
		session.close()
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)
		
		// Start after close should return immediately without calling restore
		session.start()
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)
	}

	@Test
	fun `rapid logout calls after close do not revive session to homeserver entry`() {
		val storeConfiguration = fakeStoreConfiguration()
		val provider = FakeStoreConfigurationProvider(storeConfiguration)
		val client = newSessionClient()
		val session = MatrixAuthSessionImpl(client, client, provider)
		
		session.close()
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)
		
		// Logout after close should return immediately
		session.logout()
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)
	}

	@Test
	fun `rapid logout and login cycles maintain consistent state`() {
		val loginClient = FakeLoginClient(NONE)
		val session =
			MatrixAuthSessionImpl(
				FakeDiscoveryClient(DiscoveryResult.Resolved("https://matrix.example.org")),
				loginClient,
			)
		
		session.start()
		
		for (i in 1..3) {
			session.submitHomeserver("matrix.example.org")
			assertEquals(MatrixAuthState.CREDENTIAL_ENTRY, session.getSnapshot().authState)
			
			session.submitCredentials("user", "pass")
			assertEquals(MatrixAuthState.READY, session.getSnapshot().authState)
			
			// rapid logout
			session.logout()
			assertEquals(MatrixAuthState.HOMESERVER_ENTRY, session.getSnapshot().authState)
			
			// Ensure the underlying client received the close/logout calls in order
			// Each cycle does 1 login, 1 logout, and 1 close from the logout block
			assertEquals(i, loginClient.loginCount)
			assertEquals(i, loginClient.closeCount)
		}
		
		session.close()
	}

	@Test
	fun `concurrent auth requests execute safely and maintain correct state`() {
		val loginClient = FakeLoginClient(NONE)
		val session =
			MatrixAuthSessionImpl(
				FakeDiscoveryClient(DiscoveryResult.Resolved("https://matrix.example.org")),
				loginClient,
			)
		
		session.start()
		session.submitHomeserver("matrix.example.org")
		
		val latch = CountDownLatch(1)
		val threadCount = 10
		val threads = (0 until threadCount).map {
			Thread {
				latch.await()
				// All threads try to submit credentials simultaneously
				session.submitCredentials("user", "pass")
			}
		}
		
		threads.forEach { it.start() }
		latch.countDown()
		threads.forEach { it.join() }
		
		// Only one login should succeed and transition state, others return early
		assertEquals(MatrixAuthState.READY, session.getSnapshot().authState)
		assertEquals(1, loginClient.loginCount)
		
		session.logout()
		session.close()
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)
	}

	@Test
	fun `client expiry signal exposes reconnect state and re-login restores ready`() {
		val loginClient = FakeLoginClient(NONE)
		val session = MatrixAuthSessionImpl(
			FakeDiscoveryClient(DiscoveryResult.Resolved("https://matrix.example.org")),
			loginClient,
		)

		session.start()
		session.submitHomeserver("matrix.example.org")
		session.submitCredentials("user", "pass")
		assertEquals(MatrixAuthState.READY, session.getSnapshot().authState)
		assertEquals("@user:matrix.example.org", session.getSnapshot().userId)

		loginClient.triggerSessionExpired()
		val snapshot = session.getSnapshot()
		assertEquals(MatrixAuthState.RECOVERABLE_ERROR, snapshot.authState)
		assertNull(snapshot.userId)
		assertEquals(RecoverableErrorDetail.SESSION_EXPIRED, snapshot.errorDetail)
		assertEquals("https://matrix.example.org", snapshot.homeserverUrl)

		// Reconnect: credentials can be re-submitted against the retained homeserver.
		session.submitCredentials("user", "pass")
		assertEquals(MatrixAuthState.READY, session.getSnapshot().authState)
		assertEquals(NONE, session.getSnapshot().errorDetail)
		assertEquals(2, loginClient.loginCount)
	}

	@Test
	fun `credentials immediately after expiry reconnect to retained homeserver`() {
		val loginClient = FakeLoginClient(NONE)
		val session = MatrixAuthSessionImpl(
			FakeDiscoveryClient(DiscoveryResult.Resolved("https://matrix.example.org")),
			loginClient,
		)
		session.start()
		session.submitHomeserver("matrix.example.org")
		session.submitCredentials("user", "pass")

		loginClient.triggerSessionExpired()
		session.submitCredentials("user", "pass")

		assertEquals(2, loginClient.loginCount)
		assertEquals("https://matrix.example.org", loginClient.lastHomeserverUrl)
		assertEquals(MatrixAuthState.READY, session.getSnapshot().authState)
		assertEquals(NONE, session.getSnapshot().errorDetail)
	}

	@Test
	fun `homeserver submission immediately after expiry retains reconnect state`() {
		val discovery = FakeDiscoveryClient(DiscoveryResult.Resolved("https://matrix.example.org"))
		val loginClient = FakeLoginClient(NONE)
		val session = MatrixAuthSessionImpl(discovery, loginClient)
		session.start()
		session.submitHomeserver("matrix.example.org")
		session.submitCredentials("user", "pass")

		loginClient.triggerSessionExpired()
		session.submitHomeserver("other.example.org")

		val snapshot = session.getSnapshot()
		assertEquals(MatrixAuthState.RECOVERABLE_ERROR, snapshot.authState)
		assertEquals(RecoverableErrorDetail.SESSION_EXPIRED, snapshot.errorDetail)
		assertEquals("https://matrix.example.org", snapshot.homeserverUrl)
		assertEquals(1, discovery.discoveryCount)
	}

	@Test
	fun `change homeserver leaves credential steps and accepts a second homeserver`() {
		val discovery = FakeDiscoveryClient(DiscoveryResult.Resolved("https://matrix.example.org"))
		val loginClient = FakeLoginClient(INVALID_CREDENTIALS)
		val session = MatrixAuthSessionImpl(discovery, loginClient)
		session.start()
		session.submitHomeserver("matrix.example.org")

		for (failLogin in listOf(false, true)) {
			if (failLogin) session.submitCredentials("user", "pass")
			session.changeHomeserver()

			val snapshot = session.getSnapshot()
			assertEquals(MatrixAuthState.HOMESERVER_ENTRY, snapshot.authState)
			assertEquals(NONE, snapshot.errorDetail)
			assertNull(snapshot.homeserverUrl)
			session.submitHomeserver("other.example.org")
			assertEquals(MatrixAuthState.CREDENTIAL_ENTRY, session.getSnapshot().authState)
		}
		assertEquals(3, discovery.discoveryCount)
		assertEquals(0, loginClient.closeCount)
	}

	@Test
	fun `change homeserver after expiry keeps the persisted store`() {
		val storeConfiguration = fakeStoreConfiguration()
		val provider = FakeStoreConfigurationProvider(storeConfiguration)
		val loginClient = FakeLoginClient(NONE)
		val session = MatrixAuthSessionImpl(
			FakeDiscoveryClient(DiscoveryResult.Resolved("https://matrix.example.org")),
			loginClient,
			provider,
		)
		session.start()
		session.submitHomeserver("matrix.example.org")
		session.submitCredentials("user", "pass")
		loginClient.triggerSessionExpired()

		session.changeHomeserver()

		assertEquals(MatrixAuthState.HOMESERVER_ENTRY, session.getSnapshot().authState)
		assertEquals(storeConfiguration, provider.getStoreConfiguration())
		assertEquals(0, loginClient.closeCount)
	}

	@Test
	fun `change homeserver is ignored when ready or closed`() {
		val session = MatrixAuthSessionImpl(
			FakeDiscoveryClient(DiscoveryResult.Resolved("https://matrix.example.org")),
			FakeLoginClient(NONE),
		)
		session.start()
		session.submitHomeserver("matrix.example.org")
		session.submitCredentials("user", "pass")
		session.changeHomeserver()
		assertEquals(MatrixAuthState.READY, session.getSnapshot().authState)

		session.close()
		session.changeHomeserver()
		assertEquals(MatrixAuthState.CLOSED, session.getSnapshot().authState)
	}

	@Test
	fun `credentials submitted while ready are ignored`() {
		val loginClient = FakeLoginClient(NONE)
		val session = MatrixAuthSessionImpl(
			FakeDiscoveryClient(DiscoveryResult.Resolved("https://matrix.example.org")),
			loginClient,
		)
		session.start()
		session.submitHomeserver("matrix.example.org")
		session.submitCredentials("user", "pass")

		session.submitCredentials("other", "pass")

		assertEquals(1, loginClient.loginCount)
		assertEquals(MatrixAuthState.READY, session.getSnapshot().authState)
		assertEquals("@user:matrix.example.org", session.getSnapshot().userId)
	}

	@Test
	fun `user ID is kept out of the snapshot string form`() {
		val loginClient = FakeLoginClient(NONE)
		val session = MatrixAuthSessionImpl(
			FakeDiscoveryClient(DiscoveryResult.Resolved("https://matrix.example.org")),
			loginClient,
		)
		session.start()
		session.submitHomeserver("matrix.example.org")
		session.submitCredentials("user", "pass")

		val text = session.getSnapshot().toString()
		assertEquals(false, text.contains("@user:matrix.example.org"))
		assertEquals(false, text.contains("user"))
	}

	@Test
	fun `prepared actions fail closed after session loss or rotation`() {
		for (transition in listOf("expiry", "logout", "close", "relogin")) {
			val client = FakeLoginClient(NONE)
			val session = MatrixAuthSessionImpl(
				FakeDiscoveryClient(DiscoveryResult.Resolved("https://matrix.example.org")),
				client,
			)
			session.start()
			session.submitHomeserver("matrix.example.org")
			session.submitCredentials("user", "pass")
			val join = requireNotNull(session.prepareJoinRoom("room"))
			val direct = requireNotNull(session.prepareDirectChat("user"))
			when (transition) {
				"expiry" -> session.expireSession()
				"logout" -> session.logout()
				"close" -> session.close()
				"relogin" -> {
					session.logout()
					session.submitHomeserver("matrix.example.org")
					session.submitCredentials("user", "pass")
				}
			}
			assertEquals(transition, false, join())
			assertNull(transition, direct())
			assertEquals(transition, 0, client.joinCount)
			assertEquals(transition, 0, client.directCount)
		}
	}

	@Test
	fun `prepared actions delegate only while current`() {
		val client = FakeLoginClient(NONE)
		val session = MatrixAuthSessionImpl(
			FakeDiscoveryClient(DiscoveryResult.Resolved("https://matrix.example.org")),
			client,
		)
		session.start()
		session.submitHomeserver("matrix.example.org")
		session.submitCredentials("user", "pass")
		val join = requireNotNull(session.prepareJoinRoom("room"))
		val direct = requireNotNull(session.prepareDirectChat("user"))
		assertEquals(true, join())
		assertEquals("room", direct())
		client.directCurrent = false
		assertNull(direct())
		assertEquals(1, client.joinCount)
		assertEquals(1, client.directCount)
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

	private class FakeStoreConfigurationProvider(
		private var configuration: MatrixStoreConfiguration?,
	) : MatrixStoreConfigurationProvider {
		override fun getStoreConfiguration(): MatrixStoreConfiguration? = configuration
		override fun invalidateStore() {
			configuration = null
		}
	}

	private class FakeDiscoveryClient(private val result: DiscoveryResult) :
		MatrixHomeserverDiscoveryClient {
		var discoveryCount = 0
		override fun discover(serverName: String): DiscoveryResult = result.also { discoveryCount++ }
	}

	internal class FakeLoginClient(
		var result: RecoverableErrorDetail,
		private val restoreResult: MatrixLoginClient.RestoreResult = MatrixLoginClient.RestoreResult.NotFound,
	) :
		MatrixLoginClient,
		MatrixRoomSnapshotClient {
		var joinCount = 0
		var directCount = 0
		var directCurrent = true
		override fun getJoinedRooms(limit: Int) = emptyList<MatrixRoomSnapshot>()
		override fun prepareJoinRoom(identifier: String): () -> Boolean = {
			joinCount++
			true
		}
		override fun prepareDirectChat(userId: String): PreparedDirectChat = object : PreparedDirectChat {
			override fun isCurrent() = directCurrent
			override fun start(): String {
				directCount++
				return "room"
			}
		}
		var loginCount = 0
		var lastHomeserverUrl: String? = null
		var closeCount = 0
		private var lastUsername: String? = null
		private var sessionExpiredListener: (() -> Unit)? = null

		override fun setOnSessionExpiredListener(listener: (() -> Unit)?) {
			sessionExpiredListener = listener
		}

		fun triggerSessionExpired() {
			sessionExpiredListener?.invoke()
		}

		override fun login(
			homeserverUrl: String,
			username: String,
			password: String,
			storeConfiguration: MatrixStoreConfiguration?,
		) = result.also {
			loginCount++
			lastHomeserverUrl = homeserverUrl
			lastUsername = username
		}
		override fun restore(storeConfiguration: MatrixStoreConfiguration) = restoreResult
		override fun currentUserId(): String? = lastUsername?.let { "@$it:matrix.example.org" }
		override fun logout() = Unit
		override fun close() {
			closeCount++
		}
	}
}
