package org.briarproject.briar.android.connector

import android.content.ContentResolver
import android.net.Uri
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executor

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

	/** The executor must be an IO executor; completion runs on that executor as well. */
	fun copy(
		source: File,
		destination: Uri,
		resolver: ContentResolver,
		ioExecutor: Executor,
		onComplete: (Result) -> Unit,
	) {
		ioExecutor.execute { onComplete(copyOnIoThread(source, destination, resolver)) }
	}

	private fun copyOnIoThread(source: File, destination: Uri, resolver: ContentResolver): Result {
		if (destination.scheme != "content") return Result.FAILED
		if (!source.isFile) return Result.MISSING_SOURCE
		return try {
			source.inputStream().use { input ->
				val output = resolver.openOutputStream(destination, "wt") ?: return Result.FAILED
				output.use { input.copyTo(it) }
			}
			Result.SAVED
		} catch (e: FileNotFoundException) {
			if (!source.isFile) Result.MISSING_SOURCE else Result.FAILED
		} catch (e: IOException) {
			Result.FAILED
		} catch (e: RuntimeException) {
			Result.FAILED
		}
	}
}
