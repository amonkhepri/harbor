package org.briarproject.briar.matrix

import org.briarproject.bramble.test.SettableClock
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorFileDownloader
import org.briarproject.briar.api.connector.ConnectorFileDownloader.DownloadResult
import org.briarproject.briar.api.connector.ConnectorFileDownloader.FailureCause
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class MatrixFileDownloadTest {

	private lateinit var tempDir: File
	private lateinit var mediaServer: FakeMatrixMediaServer

	@Before
	fun setUp() {
		FakeMatrixSdkState.reset()
		tempDir =
			File(System.getProperty("java.io.tmpdir"), "test_matrix_downloads_" + UUID.randomUUID())
		tempDir.mkdirs()
		mediaServer = FakeMatrixMediaServer()
		mediaServer.start()
	}

	@After
	fun tearDown() {
		mediaServer.close()
		tempDir.deleteRecursively()
		FakeMatrixSdkState.reset()
	}

	private fun loggedInClient(
		homeserverUrl: String = mediaServer.baseUrl,
	): ReflectiveMatrixHomeserverDiscoveryClient {
		val client = ReflectiveMatrixHomeserverDiscoveryClient()
		client.login(homeserverUrl, "alice", "swordfish")
		return client
	}

	@Test
	fun downloadDisposableFileIntoTemporaryStorageSucceeds() {
		val client = loggedInClient()
		mediaServer.setStaticBody("valid file data".toByteArray())

		val attachment = ConnectorAttachmentMetadata(
			fileName = "document.pdf",
			mimeType = "application/pdf",
			size = 15L,
			uri = "mxc://example.org/abc123",
			mediaSourceJson = "{\"url\":\"mxc://example.org/abc123\"}",
		)

		val result = client.downloadFile(attachment, tempDir)
		assertTrue(result is DownloadResult.Success)
		val file = (result as DownloadResult.Success).file
		assertTrue(file.exists())
		assertEquals("valid file data", file.readText())
		assertEquals(tempDir.absolutePath, file.parentFile?.absolutePath)
		assertEquals(0, FakeMatrixSdkState.getMediaFileCallCount)
		val req = mediaServer.recordedRequests.single()
		assertEquals("GET /_matrix/client/v1/media/download/example.org/abc123", req.methodAndPath)
		assertEquals("Bearer fake-access-token", req.headers["authorization"])
		assertEquals("identity", req.headers["accept-encoding"])
	}

	@Test
	fun cancellationLeavesNoPartialAccessibleFile() {
		val client = loggedInClient()
		mediaServer.setStaticBody("partial content".toByteArray())

		val attachment = ConnectorAttachmentMetadata(
			fileName = "cancelled.pdf",
			mimeType = "application/pdf",
			size = 100L,
			uri = "mxc://example.org/cancel",
		)

		val result = client.downloadFile(attachment, tempDir, isCancelled = { true })
		assertEquals(DownloadResult.Failure(FailureCause.CANCELLED), result)
		assertEquals(0, mediaServer.requestCount.get())
		val target = File(tempDir, "cancelled.pdf")
		assertFalse(target.exists())
		val children = tempDir.listFiles() ?: emptyArray()
		assertTrue(children.isEmpty())
	}

	@Test
	fun logoutLeavesNoPartialAccessibleFile() {
		val client = loggedInClient()
		client.logout()

		val attachment = ConnectorAttachmentMetadata(
			fileName = "after_logout.pdf",
			mimeType = "application/pdf",
			size = 100L,
			uri = "mxc://example.org/logout",
		)

		val result = client.downloadFile(attachment, tempDir)
		assertEquals(DownloadResult.Failure(FailureCause.LOGGED_OUT), result)
		assertEquals(0, mediaServer.requestCount.get())
		val target = File(tempDir, "after_logout.pdf")
		assertFalse(target.exists())
	}

	@Test
	fun logoutDuringDownloadAbortsAndLeavesNoPartialAccessibleFile() {
		val client = loggedInClient()
		val requestArrived = CountDownLatch(1)
		val logoutTriggered = CountDownLatch(1)
		mediaServer.handler = { _, out ->
			out.write(
				(
					"HTTP/1.1 200 OK\r\n" +
						"Transfer-Encoding: chunked\r\n" +
						"Connection: close\r\n\r\n"
					).toByteArray(),
			)
			writeChunk(out, "first chunk".toByteArray())
			requestArrived.countDown()
			logoutTriggered.await(5, TimeUnit.SECONDS)
			// Hold socket open briefly so client's logout disconnect unblocks read
			Thread.sleep(500)
		}

		val logoutThread = Thread {
			if (requestArrived.await(5, TimeUnit.SECONDS)) {
				client.logout()
				logoutTriggered.countDown()
			}
		}.apply { start() }

		val attachment = ConnectorAttachmentMetadata(
			fileName = "during_logout.pdf",
			mimeType = "application/pdf",
			size = 100L,
			uri = "mxc://example.org/midlogout",
		)

		val result = client.downloadFile(attachment, tempDir)
		logoutThread.join(5_000)
		assertEquals(DownloadResult.Failure(FailureCause.LOGGED_OUT), result)
		val children = tempDir.listFiles() ?: emptyArray()
		assertTrue(children.isEmpty())
	}

	@Test
	fun cancellationDuringDownloadCleansUpAndReturnsCancelled() {
		val client = loggedInClient()
		val cancelFlag = AtomicBoolean(false)
		val requestArrived = CountDownLatch(1)
		val cancelSet = CountDownLatch(1)
		mediaServer.handler = { _, out ->
			out.write(
				(
					"HTTP/1.1 200 OK\r\n" +
						"Transfer-Encoding: chunked\r\n" +
						"Connection: close\r\n\r\n"
					).toByteArray(),
			)
			writeChunk(out, "first chunk".toByteArray())
			requestArrived.countDown()
			cancelSet.await(5, TimeUnit.SECONDS)
			Thread.sleep(500)
		}

		val cancelThread = Thread {
			if (requestArrived.await(5, TimeUnit.SECONDS)) {
				cancelFlag.set(true)
				cancelSet.countDown()
			}
		}.apply { start() }

		val attachment = ConnectorAttachmentMetadata(
			fileName = "mid_cancel.pdf",
			mimeType = "application/pdf",
			size = 100L,
			uri = "mxc://example.org/midcancel",
		)

		val result = client.downloadFile(attachment, tempDir, isCancelled = { cancelFlag.get() })
		cancelThread.join(5_000)
		assertEquals(DownloadResult.Failure(FailureCause.CANCELLED), result)
		val children = tempDir.listFiles() ?: emptyArray()
		assertTrue(children.isEmpty())
	}

	@Test
	fun hostilePathTraversalFileNameIsSanitizedAndContainedWithinTempDir() {
		val client = loggedInClient()
		mediaServer.setStaticBody("safe data".toByteArray())

		val attachment = ConnectorAttachmentMetadata(
			fileName = "../../hostile.txt",
			mimeType = "text/plain",
			size = 9L,
			uri = "mxc://example.org/hostile",
		)

		val result = client.downloadFile(attachment, tempDir)
		assertTrue(result is DownloadResult.Success)
		val file = (result as DownloadResult.Success).file
		assertTrue(file.canonicalPath.startsWith(tempDir.canonicalPath))
		assertTrue(file.name.endsWith("hostile.txt"))
		assertEquals("safe data", file.readText())
	}

	@Test
	fun hostileAbsolutePathFileNameIsSanitizedAndContainedWithinTempDir() {
		val client = loggedInClient()
		mediaServer.setStaticBody("root data".toByteArray())

		val attachment = ConnectorAttachmentMetadata(
			fileName = "/etc/passwd",
			mimeType = "text/plain",
			size = 9L,
			uri = "mxc://example.org/rootpath",
		)

		val result = client.downloadFile(attachment, tempDir)
		assertTrue(result is DownloadResult.Success)
		val file = (result as DownloadResult.Success).file
		assertTrue(file.canonicalPath.startsWith(tempDir.canonicalPath))
		assertTrue(file.name.endsWith("passwd"))
		assertEquals("root data", file.readText())
	}

	@Test
	fun handleTempDirIsCleanedUpLeavingPersistedFileDirectlyInDestinationDir() {
		val client = loggedInClient()
		mediaServer.setStaticBody("persisted content".toByteArray())

		val attachment = ConnectorAttachmentMetadata(
			fileName = "report.pdf",
			mimeType = "application/pdf",
			size = 17L,
			uri = "mxc://example.org/report",
		)

		val result = client.downloadFile(attachment, tempDir)
		assertTrue(result is DownloadResult.Success)
		val file = (result as DownloadResult.Success).file
		assertTrue(file.exists())
		assertEquals("persisted content", file.readText())
		assertEquals(tempDir.absolutePath, file.parentFile?.absolutePath)

		val files = tempDir.listFiles() ?: emptyArray()
		assertEquals(1, files.size)
		assertEquals(file.absolutePath, files[0].absolutePath)
		assertFalse(files[0].isDirectory)
	}

	@Test
	fun declaredOversizeFailsClosedWithoutCreatingFile() {
		val client = loggedInClient()
		val attachment = ConnectorAttachmentMetadata(
			fileName = "giant.zip",
			mimeType = "application/zip",
			size = ConnectorFileDownloader.MAX_FILE_BYTES + 1L,
			uri = "mxc://example.org/giant",
		)

		val result = client.downloadFile(attachment, tempDir)
		assertEquals(DownloadResult.Failure(FailureCause.OVERSIZE), result)
		assertEquals(0, mediaServer.requestCount.get())
		assertEquals(0, FakeMatrixSdkState.getMediaFileCallCount)
		assertFalse(File(tempDir, "giant.zip").exists())
	}

	@Test
	fun missingOrInvalidSizeOversizeFailsClosedWithoutCreatingFile() {
		val client = loggedInClient()
		val nullSizeAttachment = ConnectorAttachmentMetadata(
			fileName = "unknown.zip",
			mimeType = "application/zip",
			size = null,
			uri = "mxc://example.org/unknown",
		)
		val nullResult = client.downloadFile(nullSizeAttachment, tempDir)
		assertEquals(DownloadResult.Failure(FailureCause.OVERSIZE), nullResult)
		assertEquals(0, mediaServer.requestCount.get())
		assertEquals(0, FakeMatrixSdkState.getMediaFileCallCount)

		val negativeSizeAttachment = ConnectorAttachmentMetadata(
			fileName = "invalid.zip",
			mimeType = "application/zip",
			size = -10L,
			uri = "mxc://example.org/invalid",
		)
		val negResult = client.downloadFile(negativeSizeAttachment, tempDir)
		assertEquals(DownloadResult.Failure(FailureCause.OVERSIZE), negResult)
		assertEquals(0, mediaServer.requestCount.get())
		assertEquals(0, FakeMatrixSdkState.getMediaFileCallCount)
	}

	@Test
	fun logoutCleansUpDestinationDirectory() {
		val client = loggedInClient()
		mediaServer.setStaticBody("disposable".toByteArray())
		val attachment = ConnectorAttachmentMetadata(
			fileName = "disposable.bin",
			mimeType = "application/octet-stream",
			size = 10L,
			uri = "mxc://example.org/disp",
		)
		val result = client.downloadFile(attachment, tempDir)
		assertTrue(result is DownloadResult.Success)
		val file = (result as DownloadResult.Success).file
		assertTrue(file.exists())

		client.logout()
		assertFalse(file.exists())
		assertFalse(tempDir.exists())
	}

	@Test
	fun logoutAfterSessionRestoreCleansUpPersistedAttachmentDirectory() {
		val storeDir = File(tempDir, "store_" + UUID.randomUUID())
		storeDir.mkdirs()
		val store = MatrixStoreConfiguration(storeDir, "matrix-sdk", ByteArray(32) { it.toByte() })
		val client1 = ReflectiveMatrixHomeserverDiscoveryClient()
		assertEquals(
			MatrixAuthSession.RecoverableErrorDetail.NONE,
			client1.login(mediaServer.baseUrl, "alice", "swordfish", store),
		)

		val attachmentDir = File(tempDir, "attachments_" + UUID.randomUUID())
		attachmentDir.mkdirs()
		mediaServer.setStaticBody("persisted attachment data".toByteArray())
		val attachment = ConnectorAttachmentMetadata(
			fileName = "persisted.bin",
			mimeType = "application/octet-stream",
			size = 25L,
			uri = "mxc://example.org/persisted",
		)
		val result = client1.downloadFile(attachment, attachmentDir)
		assertTrue(result is DownloadResult.Success)
		val file = (result as DownloadResult.Success).file
		assertTrue(file.exists())

		// Simulate process death: client1 closed without logout; in-memory sets cleared
		client1.close()

		// A new client in a subsequent process restores the session from a copied cold store
		val coldStoreDir = File(tempDir, "cold_store_" + UUID.randomUUID())
		storeDir.copyRecursively(coldStoreDir, overwrite = true)
		val coldStore =
			MatrixStoreConfiguration(coldStoreDir, store.databaseName, store.copyEncryptionKey())

		val client2 = ReflectiveMatrixHomeserverDiscoveryClient()
		val restoreResult = client2.restore(coldStore)
		assertTrue(
			"Restore failed: $restoreResult",
			restoreResult is MatrixLoginClient.RestoreResult.Restored,
		)

		// Logout in restored session sweeps durably recorded attachment directory
		client2.logout()
		assertFalse(file.exists())
		assertFalse(attachmentDir.exists())
	}

	@Test
	fun mediaSourceStaticMethodsFallbackWorksWithoutCompanion() {
		val client = loggedInClient()
		val createMediaSourceMethod = ReflectiveMatrixHomeserverDiscoveryClient::class.java
			.getDeclaredMethod(
				"createMediaSource",
				Class::class.java,
				String::class.java,
				String::class.java,
			).apply { isAccessible = true }

		val result = createMediaSourceMethod.invoke(
			client,
			Class.forName("org.briarproject.briar.matrix.StaticTestMediaSourceFactoryKt"),
			null,
			"mxc://example.org/static",
		)
		assertEquals("source:mxc://example.org/static", result)
	}

	@Test
	fun downloadedOversizeContentLengthPrecheckAbortsBeforeReadingBody() {
		val client = loggedInClient()
		val declaredOversize = ConnectorFileDownloader.MAX_FILE_BYTES + 1024L
		val serverSentBytes = AtomicLong(0L)
		val serverAborted = AtomicBoolean(false)
		mediaServer.handler = { _, out ->
			out.write(
				(
					"HTTP/1.1 200 OK\r\n" +
						"Content-Length: $declaredOversize\r\n" +
						"Connection: close\r\n\r\n"
					).toByteArray(),
			)
			out.flush()
			val chunk = ByteArray(64 * 1024) { 0x5A }
			try {
				while (serverSentBytes.get() < declaredOversize) {
					val n = minOf(chunk.size.toLong(), declaredOversize - serverSentBytes.get()).toInt()
					out.write(chunk, 0, n)
					out.flush()
					serverSentBytes.addAndGet(n.toLong())
				}
			} catch (_: Exception) {
				serverAborted.set(true)
			}
		}

		val attachment = ConnectorAttachmentMetadata(
			fileName = "oversized.bin",
			mimeType = "application/octet-stream",
			size = 100L, // event understates size
			uri = "mxc://example.org/oversized",
		)

		val result = client.downloadFile(attachment, tempDir)
		assertEquals(DownloadResult.Failure(FailureCause.OVERSIZE), result)
		assertEquals(0, FakeMatrixSdkState.getMediaFileCallCount)
		assertFalse(File(tempDir, "oversized.bin").exists())
		val children = tempDir.listFiles() ?: emptyArray()
		assertTrue(children.isEmpty())
	}

	@Test
	fun understatedSizeChunkedStreamAbortsInFlightAtCapAndLeavesNoPartialFile() {
		val client = loggedInClient()
		val totalPlannedBytes = ConnectorFileDownloader.MAX_FILE_BYTES * 3L // 30 MiB
		val serverBytesWritten = AtomicLong(0L)
		val serverWriteFailed = CountDownLatch(1)
		mediaServer.handler = { _, out ->
			out.write(
				(
					"HTTP/1.1 200 OK\r\n" +
						"Transfer-Encoding: chunked\r\n" +
						"Connection: close\r\n\r\n"
					).toByteArray(),
			)
			out.flush()
			val chunk = ByteArray(64 * 1024) { 0x42 }
			try {
				while (serverBytesWritten.get() < totalPlannedBytes) {
					writeChunk(out, chunk)
					serverBytesWritten.addAndGet(chunk.size.toLong())
				}
				out.write("0\r\n\r\n".toByteArray())
				out.flush()
			} catch (_: Exception) {
				serverWriteFailed.countDown()
			}
		}

		val attachment = ConnectorAttachmentMetadata(
			fileName = "understated_chunked.bin",
			mimeType = "application/octet-stream",
			size = 100L, // event severely understates size
			uri = "mxc://example.org/understated_chunked",
		)

		val result = client.downloadFile(attachment, tempDir)
		assertEquals(DownloadResult.Failure(FailureCause.OVERSIZE), result)
		assertTrue(
			"Server should observe connection abort before sending full 30 MiB",
			serverWriteFailed.await(5, TimeUnit.SECONDS),
		)
		assertTrue(
			"Expected abort well below 30 MiB, but server wrote ${serverBytesWritten.get()} bytes",
			serverBytesWritten.get() < totalPlannedBytes,
		)
		assertEquals(0, FakeMatrixSdkState.getMediaFileCallCount)
		val children = tempDir.listFiles() ?: emptyArray()
		assertTrue("No partial file or staging dir may remain", children.isEmpty())
	}

	@Test
	fun exactBoundarySizeTransferSucceedsWithChunkedAndContentLength() {
		val client = loggedInClient()
		val exactCap = ConnectorFileDownloader.MAX_FILE_BYTES

		// 1. Chunked transfer of exact MAX_FILE_BYTES
		mediaServer.handler = { _, out ->
			out.write(
				(
					"HTTP/1.1 200 OK\r\n" +
						"Transfer-Encoding: chunked\r\n" +
						"Connection: close\r\n\r\n"
					).toByteArray(),
			)
			val chunk = ByteArray(64 * 1024) { 0x33 }
			var sent = 0L
			while (sent < exactCap) {
				val toSend = minOf(chunk.size.toLong(), exactCap - sent).toInt()
				writeChunk(out, chunk, toSend)
				sent += toSend
			}
			out.write("0\r\n\r\n".toByteArray())
			out.flush()
		}
		val chunkedAttachment = ConnectorAttachmentMetadata(
			fileName = "boundary_chunked.bin",
			mimeType = "application/octet-stream",
			size = exactCap,
			uri = "mxc://example.org/boundary_chunked",
		)
		val chunkedResult = client.downloadFile(chunkedAttachment, tempDir)
		assertTrue(chunkedResult is DownloadResult.Success)
		val chunkedFile = (chunkedResult as DownloadResult.Success).file
		assertTrue(chunkedFile.exists())
		assertEquals(exactCap, chunkedFile.length())
		chunkedFile.delete()

		// 2. Content-Length transfer of exact MAX_FILE_BYTES
		mediaServer.handler = { _, out ->
			out.write(
				(
					"HTTP/1.1 200 OK\r\n" +
						"Content-Length: $exactCap\r\n" +
						"Connection: close\r\n\r\n"
					).toByteArray(),
			)
			val chunk = ByteArray(64 * 1024) { 0x44 }
			var sent = 0L
			while (sent < exactCap) {
				val toSend = minOf(chunk.size.toLong(), exactCap - sent).toInt()
				out.write(chunk, 0, toSend)
				sent += toSend
			}
			out.flush()
		}
		val clAttachment = ConnectorAttachmentMetadata(
			fileName = "boundary_cl.bin",
			mimeType = "application/octet-stream",
			size = exactCap,
			uri = "mxc://example.org/boundary_cl",
		)
		val clResult = client.downloadFile(clAttachment, tempDir)
		assertTrue(clResult is DownloadResult.Success)
		val clFile = (clResult as DownloadResult.Success).file
		assertTrue(clFile.exists())
		assertEquals(exactCap, clFile.length())
	}

	@Test
	fun nonMxcAndPathInjectionSourcesAreRejectedWithoutNetworkCall() {
		val client = loggedInClient()
		val badSources = listOf(
			ConnectorAttachmentMetadata(
				fileName = "a.bin",
				size = 10L,
				uri = "${mediaServer.baseUrl}/arbitrary/secret",
			),
			ConnectorAttachmentMetadata(
				fileName = "b.bin",
				size = 10L,
				uri = "https://evil.example/payload",
			),
			ConnectorAttachmentMetadata(
				fileName = "c.bin",
				size = 10L,
				uri = "mxc://example.org/valid",
				mediaSourceJson = "{\"url\":\"${mediaServer.baseUrl}/override\"}",
			),
			ConnectorAttachmentMetadata(
				fileName = "d.bin",
				size = 10L,
				uri = "mxc://example.org/../../admin",
			),
			ConnectorAttachmentMetadata(
				fileName = "e.bin",
				size = 10L,
				uri = "mxc://example.org/id?query=1",
			),
		)

		for (attachment in badSources) {
			val result = client.downloadFile(attachment, tempDir)
			assertEquals(
				"Expected NOT_FOUND for ${attachment.uri} / ${attachment.mediaSourceJson}",
				DownloadResult.Failure(FailureCause.NOT_FOUND),
				result,
			)
		}
		assertEquals(0, mediaServer.requestCount.get())
		assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())
	}

	@Test
	fun redirectIsRefusedAndDoesNotFollowOrLeakToken() {
		val redirectTarget = FakeMatrixMediaServer().also {
			it.start()
			it.setStaticBody("secret".toByteArray())
		}
		try {
			val client = loggedInClient()
			mediaServer.handler = { _, out ->
				out.write(
					(
						"HTTP/1.1 302 Found\r\n" +
							"Location: ${redirectTarget.baseUrl}/stolen\r\n" +
							"Content-Length: 0\r\n" +
							"Connection: close\r\n\r\n"
						).toByteArray(),
				)
				out.flush()
			}
			val attachment = ConnectorAttachmentMetadata(
				fileName = "redir.pdf",
				size = 10L,
				uri = "mxc://example.org/redir",
			)

			val result = client.downloadFile(attachment, tempDir)
			assertEquals(DownloadResult.Failure(FailureCause.NETWORK_ERROR), result)
			assertEquals(0, redirectTarget.requestCount.get())
			assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())
		} finally {
			redirectTarget.close()
		}
	}

	@Test
	fun temporaryAndPermanentRedirectsFollowWithoutLeakingAuthorizationHeader() {
		val redirectTarget = FakeMatrixMediaServer().also {
			it.start()
			it.setStaticBody("redirected media payload".toByteArray())
		}
		try {
			val client = loggedInClient()
			// Multi-hop: 308 relative Location on homeserver -> 307 cross-origin CDN URL with query
			mediaServer.handler = { req, out ->
				if (req.methodAndPath.startsWith("GET /_matrix/client/v1/media/download/")) {
					out.write(
						(
							"HTTP/1.1 308 Permanent Redirect\r\n" +
								"Location: /signed/step1\r\n" +
								"Content-Length: 0\r\n" +
								"Connection: close\r\n\r\n"
							).toByteArray(),
					)
				} else if (req.methodAndPath == "GET /signed/step1") {
					out.write(
						(
							"HTTP/1.1 307 Temporary Redirect\r\n" +
								"Location: ${redirectTarget.baseUrl}/cdn/blob?X-Amz-Signature=abc%2B123\r\n" +
								"Content-Length: 0\r\n" +
								"Connection: close\r\n\r\n"
							).toByteArray(),
					)
				} else {
					out.write(
						"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
					)
				}
				out.flush()
			}

			val attachment = ConnectorAttachmentMetadata(
				fileName = "cdn_file.pdf",
				mimeType = "application/pdf",
				size = 24L,
				uri = "mxc://example.org/cdn123",
			)

			val result = client.downloadFile(attachment, tempDir)
			assertTrue("Expected success but got $result", result is DownloadResult.Success)
			val file = (result as DownloadResult.Success).file
			assertEquals("redirected media payload", file.readText())

			assertEquals(2, mediaServer.recordedRequests.size)
			assertEquals(
				"Bearer fake-access-token",
				mediaServer.recordedRequests[0].headers["authorization"],
			)
			assertEquals("GET /signed/step1", mediaServer.recordedRequests[1].methodAndPath)
			assertFalse(
				"Authorization header must not be sent on relative redirect hop",
				mediaServer.recordedRequests[1].headers.containsKey("authorization"),
			)

			val targetReq = redirectTarget.recordedRequests.single()
			assertEquals("GET /cdn/blob?X-Amz-Signature=abc%2B123", targetReq.methodAndPath)
			assertFalse(
				"Authorization header must not be sent to cross-origin redirect target",
				targetReq.headers.containsKey("authorization"),
			)
			assertEquals("identity", targetReq.headers["accept-encoding"])
		} finally {
			redirectTarget.close()
		}
	}

	@Test
	fun redirectedDownloadEnforcesContentLengthAndStreamingCapWithoutPartialFile() {
		val redirectTarget = FakeMatrixMediaServer().also { it.start() }
		try {
			val client = loggedInClient()
			mediaServer.handler = { _, out ->
				out.write(
					(
						"HTTP/1.1 307 Temporary Redirect\r\n" +
							"Location: ${redirectTarget.baseUrl}/oversize\r\n" +
							"Content-Length: 0\r\n" +
							"Connection: close\r\n\r\n"
						).toByteArray(),
				)
				out.flush()
			}

			// 1. Redirect target declares Content-Length > MAX_FILE_BYTES
			val declaredOversize = ConnectorFileDownloader.MAX_FILE_BYTES + 1024L
			redirectTarget.handler = { _, out ->
				out.write(
					(
						"HTTP/1.1 200 OK\r\n" +
							"Content-Length: $declaredOversize\r\n" +
							"Connection: close\r\n\r\n"
						).toByteArray(),
				)
				out.flush()
			}
			val clAttachment = ConnectorAttachmentMetadata(
				fileName = "redir_cl_oversize.bin",
				size = 100L,
				uri = "mxc://example.org/redir_cl_oversize",
			)
			assertEquals(
				DownloadResult.Failure(FailureCause.OVERSIZE),
				client.downloadFile(clAttachment, tempDir),
			)
			assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())

			// 2. Redirect target streams understated chunked body exceeding MAX_FILE_BYTES
			val totalPlannedBytes = ConnectorFileDownloader.MAX_FILE_BYTES * 3L
			val serverBytesWritten = AtomicLong(0L)
			val serverWriteFailed = CountDownLatch(1)
			redirectTarget.handler = { _, out ->
				out.write(
					(
						"HTTP/1.1 200 OK\r\n" +
							"Transfer-Encoding: chunked\r\n" +
							"Connection: close\r\n\r\n"
						).toByteArray(),
				)
				out.flush()
				val chunk = ByteArray(64 * 1024) { 0x55 }
				try {
					while (serverBytesWritten.get() < totalPlannedBytes) {
						writeChunk(out, chunk)
						serverBytesWritten.addAndGet(chunk.size.toLong())
					}
					out.write("0\r\n\r\n".toByteArray())
					out.flush()
				} catch (_: Exception) {
					serverWriteFailed.countDown()
				}
			}
			val chunkedAttachment = ConnectorAttachmentMetadata(
				fileName = "redir_chunked_oversize.bin",
				size = 100L,
				uri = "mxc://example.org/redir_chunked_oversize",
			)
			assertEquals(
				DownloadResult.Failure(FailureCause.OVERSIZE),
				client.downloadFile(chunkedAttachment, tempDir),
			)
			assertTrue(
				"Redirect target should observe abort before sending full 30 MiB",
				serverWriteFailed.await(5, TimeUnit.SECONDS),
			)
			assertTrue(serverBytesWritten.get() < totalPlannedBytes)
			assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())
		} finally {
			redirectTarget.close()
		}
	}

	@Test
	fun redirectedEncryptedAttachmentDecryptsAndRejectsTamperedCiphertext() {
		val redirectTarget = FakeMatrixMediaServer().also { it.start() }
		try {
			val client = loggedInClient()
			val plaintext = "redirected encrypted attachment body".toByteArray()
			val key = ByteArray(32) { (it + 7).toByte() }
			val iv = ByteArray(16) { if (it < 8) (it + 3).toByte() else 0 }
			val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
				init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
			}
			val ciphertext = cipher.doFinal(plaintext)
			val sha256 = MessageDigest.getInstance("SHA-256").digest(ciphertext)

			val keyB64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(key)
			val ivB64 = Base64.getEncoder().withoutPadding().encodeToString(iv)
			val shaB64 = Base64.getEncoder().withoutPadding().encodeToString(sha256)
			val encryptedJson =
				"""{"url":"mxc://example.org/enc_redir","file":{"url":"mxc://example.org/enc_redir",""" +
					""""key":{"kty":"oct","key_ops":["encrypt","decrypt"],"alg":"A256CTR",""" +
					""""k":"$keyB64Url","ext":true},"iv":"$ivB64",""" +
					""""hashes":{"sha256":"$shaB64"},"v":"v2"}}"""

			mediaServer.handler = { _, out ->
				out.write(
					(
						"HTTP/1.1 307 Temporary Redirect\r\n" +
							"Location: ${redirectTarget.baseUrl}/encrypted_blob\r\n" +
							"Content-Length: 0\r\n" +
							"Connection: close\r\n\r\n"
						).toByteArray(),
				)
				out.flush()
			}
			redirectTarget.setStaticBody(ciphertext)

			val attachment = ConnectorAttachmentMetadata(
				fileName = "redir_secret.txt",
				mimeType = "text/plain",
				size = plaintext.size.toLong(),
				uri = "mxc://example.org/enc_redir",
				mediaSourceJson = encryptedJson,
			)

			val okResult = client.downloadFile(attachment, tempDir)
			assertTrue(okResult is DownloadResult.Success)
			val file = (okResult as DownloadResult.Success).file
			assertEquals("redirected encrypted attachment body", file.readText())
			assertFalse(redirectTarget.recordedRequests.last().headers.containsKey("authorization"))
			file.delete()

			val tampered = ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
			redirectTarget.setStaticBody(tampered)
			assertEquals(
				DownloadResult.Failure(FailureCause.NETWORK_ERROR),
				client.downloadFile(attachment, tempDir),
			)
			assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())
		} finally {
			redirectTarget.close()
		}
	}

	@Test
	fun redirectLoopExceedingMaxHopsFailsClosedWithoutPartialFile() {
		val client = loggedInClient()
		val hopCounter = AtomicInteger(0)
		mediaServer.handler = { _, out ->
			val next = hopCounter.incrementAndGet()
			out.write(
				(
					"HTTP/1.1 307 Temporary Redirect\r\n" +
						"Location: /hop/$next\r\n" +
						"Content-Length: 0\r\n" +
						"Connection: close\r\n\r\n"
					).toByteArray(),
			)
			out.flush()
		}

		val attachment = ConnectorAttachmentMetadata(
			fileName = "loop.bin",
			size = 10L,
			uri = "mxc://example.org/loop",
		)
		assertEquals(
			DownloadResult.Failure(FailureCause.NETWORK_ERROR),
			client.downloadFile(attachment, tempDir),
		)
		assertEquals(6, mediaServer.requestCount.get())
		assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())
	}

	@Test
	fun redirectTarget401DoesNotExpireSessionAnd404DoesNotFallbackToLegacy() {
		val redirectTarget = FakeMatrixMediaServer().also { it.start() }
		try {
			val client = loggedInClient()
			val expiredNotified = AtomicBoolean(false)
			client.setOnSessionExpiredListener { expiredNotified.set(true) }

			mediaServer.handler = { _, out ->
				out.write(
					(
						"HTTP/1.1 307 Temporary Redirect\r\n" +
							"Location: ${redirectTarget.baseUrl}/target\r\n" +
							"Content-Length: 0\r\n" +
							"Connection: close\r\n\r\n"
						).toByteArray(),
				)
				out.flush()
			}
			redirectTarget.handler = { _, out ->
				val body = """{"errcode":"M_UNKNOWN_TOKEN","error":"Expired presigned URL"}""".toByteArray()
				out.write(
					(
						"HTTP/1.1 401 Unauthorized\r\n" +
							"Content-Length: ${body.size}\r\n" +
							"Connection: close\r\n\r\n"
						).toByteArray(),
				)
				out.write(body)
				out.flush()
			}

			val attachment = ConnectorAttachmentMetadata(
				fileName = "target401.bin",
				size = 10L,
				uri = "mxc://example.org/target401",
			)
			assertEquals(
				DownloadResult.Failure(FailureCause.NETWORK_ERROR),
				client.downloadFile(attachment, tempDir),
			)
			assertFalse("401 from redirect target must not expire Matrix session", expiredNotified.get())

			mediaServer.recordedRequests.clear()
			redirectTarget.handler = { _, out ->
				out.write(
					"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
				)
				out.flush()
			}
			assertEquals(
				DownloadResult.Failure(FailureCause.NOT_FOUND),
				client.downloadFile(attachment, tempDir),
			)
			assertEquals(
				"404 from redirect target must not fall back to legacy endpoint",
				1,
				mediaServer.recordedRequests.size,
			)
		} finally {
			redirectTarget.close()
		}
	}

	@Test
	fun redirectResolutionRequiresHttpsAndRejectsDowngradesAndMalformedLocations() {
		val httpsBase = URL("https://matrix.example.org/_matrix/client/v1/media/download/example.org/abc")
		assertEquals(
			"https://cdn.example.net/blobs/abc?sig=a%2Bb",
			invokeResolveRedirectTarget(
				httpsBase,
				"https://cdn.example.net/blobs/abc?sig=a%2Bb",
			)?.toString(),
		)
		assertEquals(
			"https://matrix.example.org/signed/abc?token=1",
			invokeResolveRedirectTarget(
				httpsBase,
				"/signed/abc?token=1",
			)?.toString(),
		)
		assertEquals(
			"https://cdn.example.net/blobs/abc",
			invokeResolveRedirectTarget(
				httpsBase,
				"//cdn.example.net/blobs/abc",
			)?.toString(),
		)
		assertEquals(
			"https://matrix.example.org/_matrix/client/v1/media/download/example.org/abc?sig=1",
			invokeResolveRedirectTarget(
				httpsBase,
				"?sig=1",
			)?.toString(),
		)
		assertEquals(
			"https://cdn.example.net/blobs/abc",
			invokeResolveRedirectTarget(
				httpsBase,
				"https://cdn.example.net/blobs/abc#ignored",
			)?.toString(),
		)
		assertEquals(
			"https://cdn.example.net/blob123",
			invokeResolveRedirectTarget(
				URL("https://cdn.example.net"),
				"blob123",
			)?.toString(),
		)

		// Reject HTTPS downgrades, non-HTTPS schemes, userinfo, and malformed targets
		assertNull(invokeResolveRedirectTarget(httpsBase, "http://cdn.example.net/blob"))
		assertNull(invokeResolveRedirectTarget(httpsBase, "http://127.0.0.1:8080/blob"))
		assertNull(invokeResolveRedirectTarget(httpsBase, "file:///etc/passwd"))
		assertNull(invokeResolveRedirectTarget(httpsBase, "ftp://cdn.example.net/blob"))
		assertNull(invokeResolveRedirectTarget(httpsBase, "https://user:pass@cdn.example.net/blob"))
		assertNull(invokeResolveRedirectTarget(httpsBase, "#onlyfrag"))
		assertNull(invokeResolveRedirectTarget(httpsBase, ""))
		assertNull(invokeResolveRedirectTarget(httpsBase, null))

		// Reject non-loopback HTTP redirects
		val remoteHttpBase =
			URL("http://homeserver.example/_matrix/client/v1/media/download/example.org/abc")
		assertNull(invokeResolveRedirectTarget(remoteHttpBase, "http://cdn.example/blob"))
		val loopbackHttpBase =
			URL("http://127.0.0.1:8080/_matrix/client/v1/media/download/example.org/abc")
		assertNull(invokeResolveRedirectTarget(loopbackHttpBase, "http://evil.example/blob"))

		// End-to-end: 307 to disallowed non-loopback HTTP fails closed with NETWORK_ERROR
		val client = loggedInClient()
		mediaServer.handler = { _, out ->
			out.write(
				(
					"HTTP/1.1 307 Temporary Redirect\r\n" +
						"Location: http://evil.example/payload\r\n" +
						"Content-Length: 0\r\n" +
						"Connection: close\r\n\r\n"
					).toByteArray(),
			)
			out.flush()
		}
		val attachment = ConnectorAttachmentMetadata(
			fileName = "downgrade.bin",
			size = 10L,
			uri = "mxc://example.org/downgrade",
		)
		assertEquals(
			DownloadResult.Failure(FailureCause.NETWORK_ERROR),
			client.downloadFile(attachment, tempDir),
		)
		assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())
	}

	private fun invokeResolveRedirectTarget(currentUrl: URL, location: String?): URL? {
		val clazz = Class.forName("org.briarproject.briar.matrix.MatrixBoundedMediaDownloader")
		val instance = clazz.getField("INSTANCE").get(null)
		val method = clazz.declaredMethods.single { it.name.startsWith("resolveRedirectTarget") }
			.apply { isAccessible = true }
		return method.invoke(instance, currentUrl, location) as URL?
	}

	@Test
	fun cancellationDuringRedirectedDownloadAbortsAndLeavesNoPartialFile() {
		val redirectTarget = FakeMatrixMediaServer().also { it.start() }
		try {
			val client = loggedInClient()
			val cancelFlag = AtomicBoolean(false)
			val requestArrived = CountDownLatch(1)
			val cancelSet = CountDownLatch(1)

			mediaServer.handler = { _, out ->
				out.write(
					(
						"HTTP/1.1 307 Temporary Redirect\r\n" +
							"Location: ${redirectTarget.baseUrl}/slow_blob\r\n" +
							"Content-Length: 0\r\n" +
							"Connection: close\r\n\r\n"
						).toByteArray(),
				)
				out.flush()
			}
			redirectTarget.handler = { _, out ->
				out.write(
					(
						"HTTP/1.1 200 OK\r\n" +
							"Transfer-Encoding: chunked\r\n" +
							"Connection: close\r\n\r\n"
						).toByteArray(),
				)
				writeChunk(out, "partial redirected chunk".toByteArray())
				requestArrived.countDown()
				cancelSet.await(5, TimeUnit.SECONDS)
				Thread.sleep(500)
			}

			val cancelThread = Thread {
				if (requestArrived.await(5, TimeUnit.SECONDS)) {
					cancelFlag.set(true)
					cancelSet.countDown()
				}
			}.apply { start() }

			val attachment = ConnectorAttachmentMetadata(
				fileName = "redir_cancel.pdf",
				size = 100L,
				uri = "mxc://example.org/redir_cancel",
			)
			val result = client.downloadFile(attachment, tempDir, isCancelled = { cancelFlag.get() })
			cancelThread.join(5_000)
			assertEquals(DownloadResult.Failure(FailureCause.CANCELLED), result)
			assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())
		} finally {
			redirectTarget.close()
		}
	}

	@Test
	fun legacyMediaEndpointFallbackUsedOn404FromAuthenticatedEndpoint() {
		val client = loggedInClient()
		mediaServer.handler = { req, out ->
			if (req.methodAndPath.contains("/_matrix/client/v1/media/download/")) {
				out.write(
					(
						"HTTP/1.1 404 Not Found\r\n" +
							"Content-Length: 0\r\n" +
							"Connection: close\r\n\r\n"
						).toByteArray(),
				)
				out.flush()
			} else {
				val body = "legacy payload".toByteArray()
				out.write(
					(
						"HTTP/1.1 200 OK\r\n" +
							"Content-Length: ${body.size}\r\n" +
							"Connection: close\r\n\r\n"
						).toByteArray(),
				)
				out.write(body)
				out.flush()
			}
		}

		val attachment = ConnectorAttachmentMetadata(
			fileName = "legacy.txt",
			size = 14L,
			uri = "mxc://example.org/leg1",
		)
		val result = client.downloadFile(attachment, tempDir)
		assertTrue(result is DownloadResult.Success)
		assertEquals("legacy payload", (result as DownloadResult.Success).file.readText())
		assertEquals(2, mediaServer.recordedRequests.size)
		assertEquals(
			"GET /_matrix/client/v1/media/download/example.org/leg1",
			mediaServer.recordedRequests[0].methodAndPath,
		)
		assertEquals(
			"GET /_matrix/media/v3/download/example.org/leg1",
			mediaServer.recordedRequests[1].methodAndPath,
		)
	}

	@Test
	fun truncatedStreamFailsClosedWithoutLeavingPartialFile() {
		val client = loggedInClient()
		mediaServer.handler = { _, out ->
			out.write(
				(
					"HTTP/1.1 200 OK\r\n" +
						"Content-Length: 1000\r\n" +
						"Connection: close\r\n\r\n"
					).toByteArray(),
			)
			out.write(ByteArray(200) { 0x11 })
			out.flush()
		}
		val attachment = ConnectorAttachmentMetadata(
			fileName = "truncated.bin",
			size = 1000L,
			uri = "mxc://example.org/trunc",
		)

		val result = client.downloadFile(attachment, tempDir)
		assertEquals(DownloadResult.Failure(FailureCause.NETWORK_ERROR), result)
		assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())
	}

	@Test
	fun encryptedMatrixAttachmentDecryptsInFlightAndRejectsTamperedCiphertext() {
		val client = loggedInClient()
		val plaintext = "secret encrypted attachment content".toByteArray()
		val (ciphertext, encryptedJson) = encryptedV2Fixture(plaintext)

		mediaServer.setStaticBody(ciphertext)
		val attachment = ConnectorAttachmentMetadata(
			fileName = "secret.txt",
			mimeType = "text/plain",
			size = plaintext.size.toLong(),
			uri = "mxc://example.org/enc1",
			mediaSourceJson = encryptedJson,
		)

		val okResult = client.downloadFile(attachment, tempDir)
		assertTrue(okResult is DownloadResult.Success)
		val file = (okResult as DownloadResult.Success).file
		assertEquals("secret encrypted attachment content", file.readText())
		file.delete()

		// Tampered ciphertext must fail hash verification and leave no partial file
		val tampered = ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
		mediaServer.setStaticBody(tampered)
		val badResult = client.downloadFile(attachment, tempDir)
		assertEquals(DownloadResult.Failure(FailureCause.NETWORK_ERROR), badResult)
		assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())
	}

	@Test
	fun identityOrAbsentContentEncodingIsAccepted() {
		val client = loggedInClient()
		val accepted = listOf(
			emptyList(),
			listOf("identity"),
			listOf("IDENTITY"),
			listOf("Identity, identity"),
			listOf("identity", "identity"),
		)

		for ((body, attachment) in contentEncodingFixtures()) {
			for (encodings in accepted) {
				setEncodedBody(body, encodings)
				val result = client.downloadFile(attachment, tempDir)
				assertTrue("$encodings", result is DownloadResult.Success)
				val file = (result as DownloadResult.Success).file
				assertEquals("media body", file.readText())
				assertTrue(file.delete())
				assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())
			}
		}
	}

	@Test
	fun nonIdentityOrMalformedContentEncodingFailsClosedWithoutLeftovers() {
		val client = loggedInClient()
		val rejected = listOf(
			listOf("gzip"),
			listOf("br"),
			listOf("identity, gzip"),
			listOf("identity", "br"),
			listOf("gzip", "identity"),
			listOf(""),
			listOf("identity,"),
			listOf("identity;q=1"),
		)

		for ((body, attachment) in contentEncodingFixtures()) {
			for (encodings in rejected) {
				setEncodedBody(body, encodings)
				val requestsBefore = mediaServer.requestCount.get()
				val result = client.downloadFile(attachment, tempDir)
				assertEquals(
					"$encodings",
					DownloadResult.Failure(FailureCause.NETWORK_ERROR),
					result,
				)
				assertEquals(requestsBefore + 1, mediaServer.requestCount.get())
				assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())
			}
		}
	}

	/** Plaintext and encrypted v2 served bodies, both decoding to `media body`. */
	private fun contentEncodingFixtures(): List<Pair<ByteArray, ConnectorAttachmentMetadata>> {
		val plaintext = "media body".toByteArray()
		val (ciphertext, encryptedJson) = encryptedV2Fixture(plaintext)
		val attachment = ConnectorAttachmentMetadata(
			fileName = "encoded.txt",
			size = plaintext.size.toLong(),
			uri = "mxc://example.org/enc1",
		)
		return listOf(
			plaintext to attachment,
			ciphertext to attachment.copy(mediaSourceJson = encryptedJson),
		)
	}

	private fun setEncodedBody(body: ByteArray, encodings: List<String>) {
		val encodingHeaders = encodings.joinToString("") { "Content-Encoding: $it\r\n" }
		mediaServer.handler = { _, out ->
			out.write(
				(
					"HTTP/1.1 200 OK\r\n" +
						encodingHeaders +
						"Content-Length: ${body.size}\r\n" +
						"Connection: close\r\n\r\n"
					).toByteArray(),
			)
			out.write(body)
			out.flush()
		}
	}

	/** Returns the ciphertext and `mxc://example.org/enc1` v2 media source JSON. */
	private fun encryptedV2Fixture(plaintext: ByteArray): Pair<ByteArray, String> {
		val key = ByteArray(32) { (it + 1).toByte() }
		val iv = ByteArray(16) { if (it < 8) (it + 10).toByte() else 0 }
		val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
			init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
		}
		val ciphertext = cipher.doFinal(plaintext)
		val sha256 = MessageDigest.getInstance("SHA-256").digest(ciphertext)

		val keyB64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(key)
		val ivB64 = Base64.getEncoder().withoutPadding().encodeToString(iv)
		val shaB64 = Base64.getEncoder().withoutPadding().encodeToString(sha256)
		val encryptedJson =
			"""{"url":"mxc://example.org/enc1","file":{"url":"mxc://example.org/enc1",""" +
				""""key":{"kty":"oct","key_ops":["encrypt","decrypt"],"alg":"A256CTR",""" +
				""""k":"$keyB64Url","ext":true},"iv":"$ivB64",""" +
				""""hashes":{"sha256":"$shaB64"},"v":"v2"}}"""
		return ciphertext to encryptedJson
	}

	@Test
	fun expiredToken401SignalsSessionExpiredAndLeavesNoPartialFile() {
		val client = loggedInClient()
		val expiredNotified = AtomicBoolean(false)
		client.setOnSessionExpiredListener { expiredNotified.set(true) }
		mediaServer.handler = { _, out ->
			val body = """{"errcode":"M_UNKNOWN_TOKEN","error":"Invalid access token"}""".toByteArray()
			out.write(
				(
					"HTTP/1.1 401 Unauthorized\r\n" +
						"Content-Length: ${body.size}\r\n" +
						"Connection: close\r\n\r\n"
					).toByteArray(),
			)
			out.write(body)
			out.flush()
		}
		val attachment = ConnectorAttachmentMetadata(
			fileName = "expired.pdf",
			size = 100L,
			uri = "mxc://example.org/expired",
		)

		val result = client.downloadFile(attachment, tempDir)
		assertEquals(DownloadResult.Failure(FailureCause.LOGGED_OUT), result)
		assertTrue(expiredNotified.get())
		assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())
	}

	@Test
	fun networkFailureCleansUpAndLeavesNoPartialFile() {
		val client = loggedInClient()
		mediaServer.handler = { _, out ->
			out.write(
				(
					"HTTP/1.1 500 Internal Server Error\r\n" +
						"Content-Length: 0\r\n" +
						"Connection: close\r\n\r\n"
					).toByteArray(),
			)
			out.flush()
		}

		val attachment = ConnectorAttachmentMetadata(
			fileName = "network_fail.pdf",
			mimeType = "application/pdf",
			size = 100L,
			uri = "mxc://example.org/fail",
		)

		val result = client.downloadFile(attachment, tempDir)
		assertEquals(DownloadResult.Failure(FailureCause.NETWORK_ERROR), result)
		assertFalse(File(tempDir, "network_fail.pdf").exists())
		assertTrue((tempDir.listFiles() ?: emptyArray()).isEmpty())
	}

	@Test
	fun connectorDownloadFileRequiresAuthorization() {
		val authSession = FakeMatrixAuthSession(MatrixAuthState.CREDENTIAL_ENTRY)
		val discoveryClient = ReflectiveMatrixHomeserverDiscoveryClient()
		val connector = MatrixRoomConnector(
			roomSnapshotClient = discoveryClient,
			authSession = authSession,
			messageSnapshotClient = discoveryClient,
			messageSendClient = discoveryClient,
			clock = SettableClock(AtomicLong(0L)),
			fileDownloadClient = discoveryClient,
		)

		val attachment = ConnectorAttachmentMetadata(
			fileName = "auth_test.pdf",
			mimeType = "application/pdf",
			size = 100L,
			uri = "mxc://example.org/auth",
		)

		// Not authorized -> LOGGED_OUT
		val unauthResult = connector.downloadFile("!room", "\$msg", attachment, tempDir)
		assertEquals(DownloadResult.Failure(FailureCause.LOGGED_OUT), unauthResult)

		// Authorize and login -> success
		discoveryClient.login(mediaServer.baseUrl, "alice", "swordfish")
		authSession.state = MatrixAuthState.READY
		mediaServer.setStaticBody("authed file".toByteArray())

		val authResult = connector.downloadFile("!room", "\$msg", attachment, tempDir)
		assertTrue(authResult is DownloadResult.Success)
		val file = (authResult as DownloadResult.Success).file
		assertTrue(file.exists())
		assertEquals("authed file", file.readText())
	}

	@Test
	fun sequentialDownloadsInSameDirectoryDoNotTriggerFalseOversize() {
		val client = loggedInClient()
		val sixMib = 6 * 1024 * 1024
		val fiveMib = 5 * 1024 * 1024

		// File 1: 6 MiB (valid, under 10 MiB limit)
		mediaServer.setStaticBody(ByteArray(sixMib) { 1 })
		val attachment1 = ConnectorAttachmentMetadata(
			fileName = "first_6mb.bin",
			mimeType = "application/octet-stream",
			size = sixMib.toLong(),
			uri = "mxc://example.org/first6mb",
		)
		val result1 = client.downloadFile(attachment1, tempDir)
		assertTrue(result1 is DownloadResult.Success)
		val file1 = (result1 as DownloadResult.Success).file
		assertTrue(file1.exists())
		assertEquals(sixMib.toLong(), file1.length())

		// File 2: 5 MiB (valid, under 10 MiB limit; previously would fail because 6MB + 5MB > 10MB)
		mediaServer.setStaticBody(ByteArray(fiveMib) { 2 })
		val attachment2 = ConnectorAttachmentMetadata(
			fileName = "second_5mb.bin",
			mimeType = "application/octet-stream",
			size = fiveMib.toLong(),
			uri = "mxc://example.org/second5mb",
		)
		val result2 = client.downloadFile(attachment2, tempDir)
		assertTrue(result2 is DownloadResult.Success)
		val file2 = (result2 as DownloadResult.Success).file
		assertTrue(file2.exists())
		assertEquals(fiveMib.toLong(), file2.length())

		// Both files exist and neither was corrupted or removed
		assertTrue(file1.exists())
		assertTrue(file2.exists())
	}

	@Test
	fun cancelledDownloadCleansUpOnlyItsOwnStagingDirWithoutAffectingOtherFiles() {
		val client = loggedInClient()
		mediaServer.setStaticBody("file1 data".toByteArray())

		// First file downloads successfully
		val attachment1 = ConnectorAttachmentMetadata(
			fileName = "stable.pdf",
			mimeType = "application/pdf",
			size = 10L,
			uri = "mxc://example.org/stable",
		)
		val result1 = client.downloadFile(attachment1, tempDir)
		assertTrue(result1 is DownloadResult.Success)
		val file1 = (result1 as DownloadResult.Success).file
		assertTrue(file1.exists())

		// Second download is cancelled
		val attachment2 = ConnectorAttachmentMetadata(
			fileName = "cancel_me.pdf",
			mimeType = "application/pdf",
			size = 10L,
			uri = "mxc://example.org/cancel_me",
		)
		val result2 = client.downloadFile(attachment2, tempDir, isCancelled = { true })
		assertEquals(DownloadResult.Failure(FailureCause.CANCELLED), result2)

		// File 1 is still present and intact
		assertTrue(file1.exists())
		assertEquals("file1 data", file1.readText())
	}

	private fun writeChunk(out: OutputStream, bytes: ByteArray, length: Int = bytes.size) {
		out.write("${Integer.toHexString(length)}\r\n".toByteArray())
		out.write(bytes, 0, length)
		out.write("\r\n".toByteArray())
		out.flush()
	}

	private data class RecordedRequest(val methodAndPath: String, val headers: Map<String, String>)

	private class FakeMatrixMediaServer : AutoCloseable {
		private val serverSocket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
		private val running = AtomicBoolean(true)
		private var acceptThread: Thread? = null
		val requestCount = AtomicInteger(0)
		val recordedRequests = CopyOnWriteArrayList<RecordedRequest>()

		@Volatile
		var handler: (RecordedRequest, OutputStream) -> Unit = { _, out ->
			out.write(
				"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
			)
			out.flush()
		}

		val baseUrl: String get() = "http://127.0.0.1:${serverSocket.localPort}"

		fun setStaticBody(body: ByteArray) {
			handler = { _, out ->
				out.write(
					(
						"HTTP/1.1 200 OK\r\n" +
							"Content-Length: ${body.size}\r\n" +
							"Connection: close\r\n\r\n"
						).toByteArray(),
				)
				out.write(body)
				out.flush()
			}
		}

		fun start() {
			acceptThread = Thread({
				while (running.get()) {
					val socket = try {
						serverSocket.accept()
					} catch (_: Exception) {
						break
					}
					Thread({ handleClient(socket) }, "fake-matrix-media-conn").apply {
						isDaemon = true
						start()
					}
				}
			}, "fake-matrix-media-accept").apply {
				isDaemon = true
				start()
			}
		}

		private fun handleClient(socket: Socket) {
			socket.use { s ->
				s.soTimeout = 5_000
				val input = BufferedInputStream(s.getInputStream())
				val requestLine = readLine(input) ?: return
				val parts = requestLine.split(' ')
				val methodAndPath = if (parts.size >= 2) "${parts[0]} ${parts[1]}" else requestLine
				val headers = LinkedHashMap<String, String>()
				while (true) {
					val line = readLine(input) ?: break
					if (line.isEmpty()) break
					val colon = line.indexOf(':')
					if (colon > 0) {
						headers[line.substring(0, colon).trim().lowercase()] =
							line.substring(colon + 1).trim()
					}
				}
				val req = RecordedRequest(methodAndPath, headers)
				requestCount.incrementAndGet()
				recordedRequests.add(req)
				try {
					handler(req, s.getOutputStream())
				} catch (_: Exception) {
				}
			}
		}

		private fun readLine(input: BufferedInputStream): String? {
			val buf = ByteArrayOutputStream()
			var prev = -1
			while (true) {
				val b = input.read()
				if (b == -1) {
					return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
				}
				if (b == '\n'.code) {
					val bytes = buf.toByteArray()
					val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
					return String(bytes, 0, len, Charsets.ISO_8859_1)
				}
				buf.write(b)
				prev = b
			}
		}

		override fun close() {
			running.set(false)
			runCatching { serverSocket.close() }
			acceptThread?.join(1_000)
		}
	}

	private class FakeMatrixAuthSession(var state: MatrixAuthState) : MatrixAuthSession {
		override fun getSnapshot(): MatrixAuthSession.Snapshot =
			MatrixAuthSession.Snapshot(state, MatrixAuthSession.RecoverableErrorDetail.NONE)
		override fun start() {}
		override fun submitHomeserver(homeserverUrl: String) {}
		override fun submitCredentials(username: String, password: String) {}
		override fun logout() {}
		override fun close() {}
	}
}
