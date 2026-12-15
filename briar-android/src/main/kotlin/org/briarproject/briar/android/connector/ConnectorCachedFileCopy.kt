package org.briarproject.briar.android.connector

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** Primitives for saving an existing cached download. The caller owns the source lifetime. */
internal object ConnectorCachedFileCopy {
	private const val DEFAULT_MIME = "application/octet-stream"
	private val unsafeNameChars = Regex("[:*?\"<>|/\\\\]")

	enum class Result { SAVED, MISSING_SOURCE, FAILED }

	fun mimeType(rawMime: String?, fileName: String?): String {
		val mime = ConnectorFileMetadataFormatter.sanitizeMimeType(rawMime)
		if (mime != null) return mime.lowercase(Locale.ROOT)
		val extension = fileName?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
		return extension?.takeIf { it.isNotEmpty() }
			?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) } ?: DEFAULT_MIME
	}

	fun suggestedName(rawName: String?, mimeType: String?): String {
		val name = ConnectorFileMetadataFormatter.sanitizeFileName(rawName, "")
			.replace(unsafeNameChars, "_")
			.trim { it == '.' || it.isWhitespace() }
		if (name.any { it != '_' && it != '.' && !it.isWhitespace() }) return name
		val mime = ConnectorFileMetadataFormatter.sanitizeMimeType(mimeType)?.lowercase(Locale.ROOT)
		val extension = mime?.takeIf { it != DEFAULT_MIME }
			?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
			?.takeIf { it.matches(Regex("[A-Za-z0-9]{1,10}")) }
		return if (extension == null) "file" else "file.$extension"
	}

	/** The executor must be an IO executor; completion runs there unless execution is rejected. */
	fun copy(
		source: File,
		destination: Uri,
		resolver: ContentResolver,
		ioExecutor: Executor,
		onComplete: (Result) -> Unit,
	) = copy(source, destination, resolver, ioExecutor, DocumentsContract::deleteDocument, onComplete)

	/** Variant with an injectable best-effort deleter for the partially written destination. */
	fun copy(
		source: File,
		destination: Uri,
		resolver: ContentResolver,
		ioExecutor: Executor,
		deleteDocument: (ContentResolver, Uri) -> Boolean,
		onComplete: (Result) -> Unit,
	) {
		val delivered = AtomicBoolean(false)
		try {
			ioExecutor.execute {
				val result = copyOnIoThread(source, destination, resolver, deleteDocument)
				if (delivered.compareAndSet(false, true)) onComplete(result)
			}
		} catch (e: RuntimeException) {
			if (delivered.compareAndSet(false, true)) onComplete(Result.FAILED) else throw e
		}
	}

	private fun copyOnIoThread(
		source: File,
		destination: Uri,
		resolver: ContentResolver,
		deleteDocument: (ContentResolver, Uri) -> Boolean,
	): Result {
		if (destination.scheme != "content") return Result.FAILED
		if (!source.isFile) return Result.MISSING_SOURCE
		var opened = false
		return try {
			source.inputStream().use { input ->
				val output = resolver.openOutputStream(destination, "wt") ?: return Result.FAILED
				opened = true
				output.use { input.copyTo(it) }
			}
			Result.SAVED
		} catch (e: FileNotFoundException) {
			if (opened) discardPartial(destination, resolver, deleteDocument)
			if (!source.isFile) Result.MISSING_SOURCE else Result.FAILED
		} catch (e: IOException) {
			if (opened) discardPartial(destination, resolver, deleteDocument)
			Result.FAILED
		} catch (e: RuntimeException) {
			if (opened) discardPartial(destination, resolver, deleteDocument)
			Result.FAILED
		}
	}

	/** Best effort: providers that cannot delete leave the document in place. */
	private fun discardPartial(
		destination: Uri,
		resolver: ContentResolver,
		deleteDocument: (ContentResolver, Uri) -> Boolean,
	) {
		try {
			deleteDocument(resolver, destination)
		} catch (e: Exception) {
			// Ignored: the save result stays FAILED.
		}
	}
}
