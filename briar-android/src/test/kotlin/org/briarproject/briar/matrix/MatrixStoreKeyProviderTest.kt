package org.briarproject.briar.matrix

import org.briarproject.bramble.api.account.AccountManager
import org.briarproject.bramble.api.crypto.KeyStrengthener
import org.briarproject.bramble.api.crypto.SecretKey
import org.briarproject.bramble.api.db.DatabaseConfig
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.INVALID_CREDENTIALS
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.NONE
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.SESSION_EXPIRED
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient.DiscoveryResult
import org.briarproject.briar.matrix.MatrixAuthSessionImplTest.FakeLoginClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MatrixStoreKeyProviderTest {

	@get:Rule
	val testFolder = TemporaryFolder()

	@Test
	fun testResetsUnmarkedStoreAndReusesStrengthenedKey() {
		val keyDirectory = testFolder.newFolder("key")
		val provider = ProtectedMatrixStoreKeyProvider(
			config(keyDirectory, FakeKeyStrengthener()),
			fakeAccountManager(),
		)
		val storeDirectory = testFolder.newFolder("matrix")
		val staleState = File(storeDirectory, "store/stale").also {
			it.parentFile?.mkdirs()
			it.writeText("stale")
		}

		val firstKey = checkNotNull(provider.getStoreEncryptionKey(storeDirectory))
		val retainedState = File(storeDirectory, "store/retained").also {
			it.parentFile?.mkdirs()
			it.writeText("retained")
		}
		val secondKey = checkNotNull(provider.getStoreEncryptionKey(storeDirectory))

		assertEquals(false, staleState.exists())
		assertEquals(true, retainedState.exists())
		assertEquals(true, provider.isKeyStrengtheningAvailable())
		assertEquals(SecretKey.LENGTH, firstKey.size)
		assertArrayEquals(firstKey, secondKey)
		assertEquals(true, File(keyDirectory, "matrix-sdk-store-key.seed").isFile)
		assertEquals(true, File(keyDirectory, "matrix-sdk-store-key.marker").isFile)
	}

	@Test
	fun testReturnsNoKeyWhenUnmarkedStoreCannotBeReset() {
		val keyDirectory = testFolder.newFolder("failed-reset-key")
		val provider = ProtectedMatrixStoreKeyProvider(
			config(keyDirectory, FakeKeyStrengthener()),
			fakeAccountManager(),
		)
		val storeDirectory = UndeletableDirectory(testFolder.newFolder("failed-reset-store"))
		File(storeDirectory, "stale").writeText("stale")

		assertNull(provider.getStoreEncryptionKey(storeDirectory))
		assertEquals(false, File(keyDirectory, "matrix-sdk-store-key.marker").exists())
	}

	@Test
	fun testBuildsAccountScopedStoreConfigurationWithIsolatedKey() {
		val databaseDirectory = testFolder.newFolder("database")
		val expectedKey = ByteArray(SecretKey.LENGTH) { it.toByte() }
		val sourceKey = expectedKey.copyOf()
		var requestedStoreDirectory: File? = null
		val legacyDir = File(databaseDirectory, "matrix-sdk").also { it.mkdirs() }
		File(legacyDir, "session").writeText("legacy")
		val provider = ProtectedMatrixStoreConfigurationProvider(
			config(databaseDirectory = databaseDirectory),
			fakeAccountManager(),
			keyProvider(sourceKey) { requestedStoreDirectory = it },
		)

		val configuration = checkNotNull(provider.getStoreConfiguration())
		sourceKey[0] = (sourceKey[0].toInt() xor 0x7F).toByte()
		val copiedKey = configuration.copyEncryptionKey()

		assertEquals(File(databaseDirectory, "matrix-sdk"), configuration.directory)
		assertEquals(configuration.directory, requestedStoreDirectory)
		assertEquals("matrix-sdk", configuration.databaseName)
		assertArrayEquals(expectedKey, copiedKey)
		copiedKey[0] = (copiedKey[0].toInt() xor 0x7F).toByte()
		assertArrayEquals(expectedKey, configuration.copyEncryptionKey())
	}

	@Test
	fun testReturnsNoStoreConfigurationWhenProtectedKeyIsUnavailable() {
		val provider = ProtectedMatrixStoreConfigurationProvider(
			config(),
			fakeAccountManager(),
			keyProvider(null),
		)

		assertEquals(null, provider.getStoreConfiguration())
	}

	@Test
	fun testSelectionSurvivesProviderRecreationAndLogoutNeverFallsBackToLegacy() {
		val database = testFolder.newFolder("selection")
		val key = ByteArray(32) { it.toByte() }
		fun provider() = ProtectedMatrixStoreConfigurationProvider(
			config(databaseDirectory = database),
			fakeAccountManager(),
			keyProvider(key),
		)
		val legacy = File(database, "matrix-sdk").also { it.mkdirs() }
		File(legacy, "session").writeText("encrypted legacy session")
		val migrated = checkNotNull(provider().getStoreConfiguration())
		assertEquals(legacy, migrated.directory)
		assertArrayEquals(key, migrated.copyEncryptionKey())
		assertEquals(legacy, provider().getStoreConfiguration()!!.directory)
		provider().invalidateStore()
		assertNull(provider().getStoreConfiguration())
		assertEquals(true, File(legacy, "session").isFile)
		val replacement = provider().newStoreConfiguration()!!
		assertNotEquals(legacy, replacement.directory)
		assertEquals(replacement.directory, provider().getStoreConfiguration()!!.directory)
		val next = provider().newStoreConfiguration()!!
		assertNotEquals(replacement.directory, next.directory)
		assertArrayEquals(key, next.copyEncryptionKey())
	}

	@Test
	fun testLegacyMigrationKeepsProtectedKeyAndEncryptedSessionRestorable() {
		val database = testFolder.newFolder("migration")
		val keys = testFolder.newFolder("migration-keys")
		val config = config(keyDirectory = keys, databaseDirectory = database)
		val account = fakeAccountManager()
		val legacy = File(database, "matrix-sdk")
		val key = ProtectedMatrixStoreKeyProvider(config, account).getStoreEncryptionKey(legacy)!!
		// Generate an encrypted fixture elsewhere so the legacy path models a cold process.
		val fixture = MatrixStoreConfiguration(testFolder.newFolder("fixture"), "matrix-sdk", key)
		val client = ReflectiveMatrixHomeserverDiscoveryClient(
			sessionDelegateFactory = DirectMatrixClientSessionDelegateFactory(),
		)
		assertEquals(
			org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.NONE,
			client.login("https://matrix.example.org", "alice", "password", fixture),
		)
		client.close()
		legacy.mkdirs()
		File(fixture.directory, "session").copyTo(File(legacy, "session"))
		val provider = ProtectedMatrixStoreConfigurationProvider(config, account)
		val migrated = provider.getStoreConfiguration()!!
		assertArrayEquals(key, migrated.copyEncryptionKey())
		assertEquals(
			MatrixLoginClient.RestoreResult.Restored("https://matrix.example.org"),
			client.restore(migrated),
		)
		client.logout()
		provider.invalidateStore()
		assertNull(ProtectedMatrixStoreConfigurationProvider(config, account).getStoreConfiguration())
		assertEquals(false, File(legacy, "session").exists())
		org.matrix.rustcomponents.sdk.FakeMatrixSdkState.reset()
	}

	// Verified: Bypassing pruneOrphanedStores() or deleting the active store correctly fails this test.
	@Test
	fun testOrphanedStoreDirectoriesArePrunedOnColdStart() {
		val database = testFolder.newFolder("database-prune")
		val keyDirectory = testFolder.newFolder("keys-prune")
		val config = config(databaseDirectory = database, keyDirectory = keyDirectory)
		val account = fakeAccountManager()
		val provider = ProtectedMatrixStoreConfigurationProvider(config, account)

		val activeConfig = checkNotNull(provider.newStoreConfiguration())
		val activeStoreName = activeConfig.directory.name
		activeConfig.directory.mkdirs()
		val activeSentinel = File(activeConfig.directory, "active-sentinel")
		activeSentinel.writeText("active")

		val abandonedDir = File(database, "matrix-sdk-00000000-0000-0000-0000-000000000000")
		abandonedDir.mkdirs()
		File(abandonedDir, "some-file").writeText("abandoned")

		val siblingDir = File(database, "non-matrix-sdk")
		siblingDir.mkdirs()
		val siblingSentinel = File(siblingDir, "sibling-file")
		siblingSentinel.writeText("sibling")

		val coldStartProvider = ProtectedMatrixStoreConfigurationProvider(config, account)

		assertEquals(false, abandonedDir.exists())

		val activeConfigOnColdStart = checkNotNull(coldStartProvider.getStoreConfiguration())
		assertEquals(activeStoreName, activeConfigOnColdStart.directory.name)
		assertEquals(true, activeConfigOnColdStart.directory.exists())
		assertEquals("active", File(activeConfigOnColdStart.directory, "active-sentinel").readText())

		assertEquals(true, siblingDir.exists())
		assertEquals("sibling", siblingSentinel.readText())

		val secondColdStartProvider = ProtectedMatrixStoreConfigurationProvider(config, account)
		assertEquals(true, activeConfigOnColdStart.directory.exists())
		assertEquals("active", File(activeConfigOnColdStart.directory, "active-sentinel").readText())
		val secondColdStartConfig = checkNotNull(secondColdStartProvider.getStoreConfiguration())
		assertEquals(activeStoreName, secondColdStartConfig.directory.name)
	}

	@Test
	fun accountChangeDetectedAfterFailedReconnectOrExpiredRestore() {
		val discovery = object : MatrixHomeserverDiscoveryClient {
			override fun discover(serverName: String) = DiscoveryResult.Resolved("https://matrix.example.org")
		}
		fun signIn(client: FakeLoginClient, username: String): MatrixAuthSessionImpl {
			val provider = ProtectedMatrixStoreConfigurationProvider(
				config(), fakeAccountManager(), keyProvider(ByteArray(32)),
			)
			return MatrixAuthSessionImpl(discovery, client, provider).apply {
				start()
				submitHomeserver("matrix.example.org")
				submitCredentials(username, "pass")
				assertEquals(MatrixAuthState.READY, getSnapshot().authState)
			}
		}

		for (username in listOf("alice", "bob")) {
			val client = FakeLoginClient(NONE)
			val first = signIn(client, "alice")
			assertEquals(false, first.getSnapshot().replacedExpiredAccount)
			first.expireSession()
			client.result = INVALID_CREDENTIALS
			first.submitCredentials("alice", "wrong")
			assertEquals(INVALID_CREDENTIALS, first.getSnapshot().errorDetail)
			first.close()

			val next = signIn(FakeLoginClient(NONE), username)
			assertEquals(username != "alice", next.getSnapshot().replacedExpiredAccount)
			next.logout()
		}
		val afterLogout = signIn(FakeLoginClient(NONE), "alice")
		assertEquals(false, afterLogout.getSnapshot().replacedExpiredAccount)
		afterLogout.close()

		val expired = MatrixLoginClient.RestoreResult.Failed(SESSION_EXPIRED, "https://matrix.example.org")
		val replacement = signIn(FakeLoginClient(NONE, expired), "bob")
		assertEquals(true, replacement.getSnapshot().replacedExpiredAccount)
	}

	private fun config(
		keyDirectory: File = testFolder.root,
		strengthener: KeyStrengthener = FakeKeyStrengthener(),
		databaseDirectory: File = testFolder.root,
	) = object : DatabaseConfig {
		override fun getDatabaseDirectory(): File = databaseDirectory
		override fun getDatabaseKeyDirectory(): File = keyDirectory
		override fun getKeyStrengthener(): KeyStrengthener = strengthener
	}

	private fun keyProvider(key: ByteArray?, onStoreDirectory: (File) -> Unit = {}) =
		object : MatrixStoreKeyProvider {
			override fun getStoreEncryptionKey(storeDirectory: File): ByteArray? {
				onStoreDirectory(storeDirectory)
				return key
			}
		}

	@Test
	fun testReturnsNoKeyWithoutDatabaseKey() {
		val provider = ProtectedMatrixStoreKeyProvider(
			config(testFolder.newFolder("key"), FakeKeyStrengthener()),
			fakeAccountManager(null),
		)

		assertNull(provider.getStoreEncryptionKey(testFolder.newFolder("matrix")))
	}

	@Test
	fun testKeyIsBoundToTheDatabaseKey() {
		val keyDirectory = testFolder.newFolder("bound-key")
		val firstProvider = ProtectedMatrixStoreKeyProvider(
			config(keyDirectory, FakeKeyStrengthener()),
			fakeAccountManager(SecretKey(ByteArray(SecretKey.LENGTH))),
		)
		val boundKey = checkNotNull(firstProvider.getStoreEncryptionKey(testFolder.newFolder("matrix1")))

		val secondProvider = ProtectedMatrixStoreKeyProvider(
			config(keyDirectory, FakeKeyStrengthener()),
			fakeAccountManager(SecretKey(ByteArray(SecretKey.LENGTH) { 1 })),
		)
		val differentlyBoundKey =
			checkNotNull(secondProvider.getStoreEncryptionKey(testFolder.newFolder("matrix2")))

		// Same on-disk seed, different account database keys, must not derive the same store key.
		assertNotEquals(boundKey.toList(), differentlyBoundKey.toList())
	}

	private fun fakeAccountManager(databaseKey: SecretKey? = SecretKey(ByteArray(SecretKey.LENGTH))) =
		object : AccountManager {
			override fun hasDatabaseKey() = databaseKey != null
			override fun getDatabaseKey() = databaseKey
			override fun accountExists() = true
			override fun createAccount(name: String, password: String) =
				throw UnsupportedOperationException()
			override fun deleteAccount() = throw UnsupportedOperationException()
			override fun signIn(password: String) = throw UnsupportedOperationException()
			override fun changePassword(oldPassword: String, newPassword: String) =
				throw UnsupportedOperationException()
		}

	private class FakeKeyStrengthener : KeyStrengthener {
		override fun isInitialised(): Boolean = true

		override fun strengthenKey(k: SecretKey): SecretKey = SecretKey(
			k.bytes.mapIndexed { index, byte ->
				(byte.toInt() xor index xor 0x5A).toByte()
			}.toByteArray(),
		)
	}

	private class UndeletableDirectory(directory: File) : File(directory.path) {
		override fun delete(): Boolean = false
	}
}
