package org.briarproject.briar.android.connector

import android.content.ContentResolver
import android.net.Uri
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21])
class ConnectorCachedFileCopyTest {
	@Rule @JvmField
	val folder = TemporaryFolder()
	private val resolver = mock(ContentResolver::class.java)
	private val uri = Uri.parse("content://example/document/1")

	@Test
	fun sanitizesSuggestions() {
		assertEquals("report_.pdf", ConnectorCachedFileCopy.suggestedName("../report?.pdf", null))
		assertEquals("file", ConnectorCachedFileCopy.suggestedName("..", null))
		assertEquals("application/pdf", ConnectorCachedFileCopy.mimeType("Application/PDF", "REPORT.PDF"))
		assertEquals("application/octet-stream", ConnectorCachedFileCopy.mimeType("*/*", "unknown"))
	}

	@Test
	fun copiesBytesOnIoExecutor() {
		val source = folder.newFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
		val output = ByteArrayOutputStream()
		`when`(resolver.openOutputStream(uri, "wt")).thenReturn(output)
		val caller = Thread.currentThread()
		val executor = Executors.newSingleThreadExecutor()
		try {
			val completion = CompletableFuture<Pair<ConnectorCachedFileCopy.Result, Boolean>>()
			ConnectorCachedFileCopy.copy(source, uri, resolver, executor) {
				completion.complete(it to (Thread.currentThread() == caller))
			}
			val result = completion.get(5, TimeUnit.SECONDS)
			assertEquals(ConnectorCachedFileCopy.Result.SAVED, result.first)
			assertFalse(result.second)
			assertArrayEquals(byteArrayOf(1, 2, 3), output.toByteArray())
		} finally {
			executor.shutdownNow()
		}
	}

	@Test
	fun reportsMissingSourceAndResolverFailures() {
		val missing = folder.root.resolve("missing")
		var result: ConnectorCachedFileCopy.Result? = null
		ConnectorCachedFileCopy.copy(missing, uri, resolver, Runnable::run) { result = it }
		assertEquals(ConnectorCachedFileCopy.Result.MISSING_SOURCE, result)
		val source = folder.newFile()
		`when`(resolver.openOutputStream(uri, "wt")).thenThrow(FileNotFoundException())
		ConnectorCachedFileCopy.copy(source, uri, resolver, Runnable::run) { result = it }
		assertEquals(ConnectorCachedFileCopy.Result.FAILED, result)
		ConnectorCachedFileCopy.copy(source, Uri.parse("file:///tmp/out"), resolver, Runnable::run) {
			result = it
		}
		assertEquals(ConnectorCachedFileCopy.Result.FAILED, result)
	}
}
