package org.briarproject.briar.android.connector

import android.content.ContentResolver
import android.net.Uri
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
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

	private class FailingOutput : java.io.OutputStream() {
		override fun write(b: Int) = throw java.io.IOException("disk full")
	}

	@Test
	fun midCopyFailureDeletesPartialDestinationOnce() {
		val source = folder.newFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
		`when`(resolver.openOutputStream(uri, "wt")).thenReturn(FailingOutput())
		var deletes = 0
		var result: ConnectorCachedFileCopy.Result? = null
		ConnectorCachedFileCopy.copy(source, uri, resolver, Runnable::run, { _, _ ->
			deletes++
			true
		}) { result = it }
		assertEquals(ConnectorCachedFileCopy.Result.FAILED, result)
		assertEquals(1, deletes)
	}

	@Test
	fun deleteFailureStillReturnsFailed() {
		val source = folder.newFile().apply { writeBytes(byteArrayOf(1)) }
		`when`(resolver.openOutputStream(uri, "wt")).thenReturn(FailingOutput())
		var result: ConnectorCachedFileCopy.Result? = null
		ConnectorCachedFileCopy.copy(source, uri, resolver, Runnable::run, { _, _ ->
			throw UnsupportedOperationException()
		}) { result = it }
		assertEquals(ConnectorCachedFileCopy.Result.FAILED, result)
		ConnectorCachedFileCopy.copy(source, uri, resolver, Runnable::run, { _, _ -> false }) {
			result =
				it
		}
		assertEquals(ConnectorCachedFileCopy.Result.FAILED, result)
	}

	@Test
	fun successMissingSourceAndOpenFailureNeverDelete() {
		var deletes = 0
		val deleter = { _: ContentResolver, _: Uri ->
			deletes++
			true
		}
		val source = folder.newFile().apply { writeBytes(byteArrayOf(1)) }
		`when`(resolver.openOutputStream(uri, "wt")).thenReturn(ByteArrayOutputStream())
		ConnectorCachedFileCopy.copy(source, uri, resolver, Runnable::run, deleter, {})
		ConnectorCachedFileCopy.copy(
			folder.root.resolve(
				"missing",
			),
			uri,
			resolver,
			Runnable::run,
			deleter,
			{
			},
		)
		`when`(resolver.openOutputStream(uri, "wt")).thenThrow(FileNotFoundException())
		ConnectorCachedFileCopy.copy(source, uri, resolver, Runnable::run, deleter, {})
		assertEquals(0, deletes)
	}

	@Test
	fun rejectedExecutionDeliversFailedWithoutTouchingDestination() {
		val source = folder.newFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
		val rejecting = Executor { throw RejectedExecutionException("shutting down") }
		var deletes = 0
		val results = mutableListOf<ConnectorCachedFileCopy.Result>()
		ConnectorCachedFileCopy.copy(source, uri, resolver, rejecting, { _, _ ->
			deletes++
			true
		}) { results.add(it) }
		assertEquals(listOf(ConnectorCachedFileCopy.Result.FAILED), results)
		assertEquals(0, deletes)
		verifyNoInteractions(resolver)
	}

	@Test
	fun directExecutorCallbackExceptionDoesNotRedeliverFailure() {
		val source = folder.newFile().apply { writeBytes(byteArrayOf(1)) }
		`when`(resolver.openOutputStream(uri, "wt")).thenReturn(ByteArrayOutputStream())
		val results = mutableListOf<ConnectorCachedFileCopy.Result>()
		val error = assertThrows(IllegalStateException::class.java) {
			ConnectorCachedFileCopy.copy(source, uri, resolver, Runnable::run) {
				results.add(it)
				throw IllegalStateException("callback bug")
			}
		}
		assertEquals("callback bug", error.message)
		assertEquals(listOf(ConnectorCachedFileCopy.Result.SAVED), results)
	}
}
