package org.briarproject.briar.matrix

import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorFileDownloader.DownloadResult
import org.briarproject.briar.api.connector.ConnectorFileDownloader.FailureCause
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Bounded in-flight Matrix media downloader (MX-053b).
 *
 * `Client.getMediaFile` in `sdk-android 26.08.05` buffers the full response body in memory before
 * writing to disk. This helper instead streams directly from the logged-in homeserver's
 * authenticated media endpoint (`/_matrix/client/v1/media/download/{serverName}/{mediaId}`, with a
 * single 404 fallback to `/_matrix/media/v3/download/{serverName}/{mediaId}`), rejecting arbitrary
 * URLs (strict `mxc://` sources only), safely following a bounded number of `307`/`308` redirects
 * per MSC3916 (without HTTPS downgrade or forwarding `Authorization`), pre-checking
 * `Content-Length`, and aborting mid-stream once [maxBytes] is exceeded without leaving partial
 * files behind.
 *
 * Supports both plaintext and Matrix `v2` (`AES-256-CTR` + `SHA-256`) encrypted attachments
 * without buffering the full body in memory.
 */
internal object MatrixBoundedMediaDownloader {

	private const val STREAM_BUFFER_BYTES = 8 * 1024
	private const val MAX_ERROR_BODY_BYTES = 4 * 1024
	private const val MAX_JSON_LENGTH = 32 * 1024
	private const val MAX_JSON_DEPTH = 16
	private const val MAX_REDIRECT_HOPS = 5
	private const val MAX_LOCATION_LENGTH = 8 * 1024
	private const val HTTP_TEMPORARY_REDIRECT = 307
	private const val HTTP_PERMANENT_REDIRECT = 308
	private const val CANCEL_POLL_INTERVAL_MS = 50L
	private const val DEFAULT_IO_TIMEOUT_MS = 30_000L
	private const val DEFAULT_TOTAL_TIMEOUT_MS = 300_000L
	private const val AES_CTR_TRANSFORMATION = "AES/CTR/NoPadding"
	private const val AES_KEY_BYTES = 32
	private const val AES_IV_BYTES = 16
	private const val SHA256_BYTES = 32

	internal data class MxcUri(val serverName: String, val mediaId: String)

	internal class EncryptedMediaSpec(
		val keyBytes: ByteArray,
		val ivBytes: ByteArray,
		val expectedSha256: ByteArray,
	) {
		fun clear() {
			keyBytes.fill(0)
			ivBytes.fill(0)
			expectedSha256.fill(0)
		}
	}

	internal class ParsedMediaSource(val mxcUri: MxcUri, val encrypted: EncryptedMediaSpec? = null) {
		fun clear() {
			encrypted?.clear()
		}
	}

	fun download(
		homeserverUrl: String,
		accessToken: String,
		attachment: ConnectorAttachmentMetadata,
		destinationDir: File,
		maxBytes: Long,
		isCurrent: () -> Boolean,
		isCancelled: () -> Boolean,
		onSessionExpired: () -> Unit,
		registerAbortHook: (() -> Unit) -> Unit,
		unregisterAbortHook: (() -> Unit) -> Unit,
		cancelWatcher: ScheduledExecutorService? = null,
		ioTimeoutMs: Long = DEFAULT_IO_TIMEOUT_MS,
		totalTimeoutMs: Long = DEFAULT_TOTAL_TIMEOUT_MS,
	): DownloadResult {
		if (!isCurrent()) return DownloadResult.Failure(FailureCause.LOGGED_OUT)
		if (isCancelled()) return DownloadResult.Failure(FailureCause.CANCELLED)

		val baseUrl = normalizeHomeserverBaseUrl(homeserverUrl)
			?: return DownloadResult.Failure(FailureCause.NETWORK_ERROR)
		if (accessToken.isBlank()) return DownloadResult.Failure(FailureCause.LOGGED_OUT)

		val parsedSource = parseMediaSource(attachment.mediaSourceJson, attachment.uri)
			?: return DownloadResult.Failure(FailureCause.NOT_FOUND)

		val safeFileName = sanitizeAttachmentFileName(attachment.fileName)
		val stagingDir = File(destinationDir, ".staging_${UUID.randomUUID()}")
		var targetFile: File? = null
		val activeConnection = AtomicReference<HttpURLConnection?>()
		val abortHook: () -> Unit = {
			runCatching { activeConnection.get()?.disconnect() }
		}
		registerAbortHook(abortHook)
		val deadlineMs = System.currentTimeMillis() + totalTimeoutMs
		val watcherFuture = cancelWatcher?.let { scheduler ->
			try {
				scheduler.scheduleAtFixedRate(
					{
						if (isCancelled() || !isCurrent() || System.currentTimeMillis() >= deadlineMs) {
							abortHook()
						}
					},
					CANCEL_POLL_INTERVAL_MS,
					CANCEL_POLL_INTERVAL_MS,
					TimeUnit.MILLISECONDS,
				)
			} catch (_: RuntimeException) {
				null
			}
		}

		return try {
			if (!stagingDir.exists() && !stagingDir.mkdirs()) {
				return DownloadResult.Failure(FailureCause.NETWORK_ERROR)
			}
			val tempFile = File(stagingDir, "download.tmp")
			val canonicalDestPath = destinationDir.canonicalPath
			val destPrefix = if (canonicalDestPath.endsWith(File.separator)) {
				canonicalDestPath
			} else {
				canonicalDestPath + File.separator
			}
			if (!tempFile.canonicalPath.startsWith(destPrefix)) {
				return DownloadResult.Failure(FailureCause.NETWORK_ERROR)
			}

			val primaryUrl = buildMediaDownloadUrl(baseUrl, parsedSource.mxcUri, authenticated = true)
			val legacyUrl = buildMediaDownloadUrl(baseUrl, parsedSource.mxcUri, authenticated = false)
			val outcome = executeFetchWithFallback(
				primaryUrl = primaryUrl,
				legacyUrl = legacyUrl,
				accessToken = accessToken,
				tempFile = tempFile,
				maxBytes = maxBytes,
				encrypted = parsedSource.encrypted,
				activeConnection = activeConnection,
				isCurrent = isCurrent,
				isCancelled = isCancelled,
				deadlineMs = deadlineMs,
				ioTimeoutMs = ioTimeoutMs,
				onSessionExpired = onSessionExpired,
			)
			if (outcome != null) {
				deleteQuietly(tempFile)
				return outcome
			}

			if (!isCurrent()) {
				deleteQuietly(tempFile)
				return DownloadResult.Failure(FailureCause.LOGGED_OUT)
			}
			if (isCancelled()) {
				deleteQuietly(tempFile)
				return DownloadResult.Failure(FailureCause.CANCELLED)
			}
			if (!tempFile.exists()) {
				return DownloadResult.Failure(FailureCause.NETWORK_ERROR)
			}
			if (tempFile.length() > maxBytes) {
				deleteQuietly(tempFile)
				return DownloadResult.Failure(FailureCause.OVERSIZE)
			}

			val candidateTarget = File(destinationDir, "${UUID.randomUUID()}_$safeFileName")
			if (!candidateTarget.canonicalPath.startsWith(destPrefix)) {
				deleteQuietly(tempFile)
				return DownloadResult.Failure(FailureCause.NETWORK_ERROR)
			}
			val moved = moveFile(tempFile, candidateTarget)
			if (!moved || !candidateTarget.exists()) {
				deleteQuietly(candidateTarget)
				deleteQuietly(tempFile)
				return DownloadResult.Failure(FailureCause.NETWORK_ERROR)
			}
			targetFile = candidateTarget

			deleteDirectoryQuietly(stagingDir)

			if (!isCurrent()) {
				deleteQuietly(candidateTarget)
				return DownloadResult.Failure(FailureCause.LOGGED_OUT)
			}
			if (isCancelled()) {
				deleteQuietly(candidateTarget)
				return DownloadResult.Failure(FailureCause.CANCELLED)
			}
			if (candidateTarget.length() > maxBytes) {
				deleteQuietly(candidateTarget)
				return DownloadResult.Failure(FailureCause.OVERSIZE)
			}

			DownloadResult.Success(candidateTarget)
		} catch (_: AbortedCancelledException) {
			deleteQuietly(targetFile)
			DownloadResult.Failure(FailureCause.CANCELLED)
		} catch (_: AbortedLoggedOutException) {
			deleteQuietly(targetFile)
			DownloadResult.Failure(FailureCause.LOGGED_OUT)
		} catch (_: AbortedOversizeException) {
			deleteQuietly(targetFile)
			DownloadResult.Failure(FailureCause.OVERSIZE)
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
			deleteQuietly(targetFile)
			DownloadResult.Failure(FailureCause.CANCELLED)
		} catch (_: Exception) {
			deleteQuietly(targetFile)
			when {
				!isCurrent() -> DownloadResult.Failure(FailureCause.LOGGED_OUT)
				isCancelled() -> DownloadResult.Failure(FailureCause.CANCELLED)
				else -> DownloadResult.Failure(FailureCause.NETWORK_ERROR)
			}
		} finally {
			watcherFuture?.cancel(false)
			unregisterAbortHook(abortHook)
			runCatching { activeConnection.getAndSet(null)?.disconnect() }
			parsedSource.clear()
			deleteDirectoryQuietly(stagingDir)
		}
	}

	private fun executeFetchWithFallback(
		primaryUrl: URL,
		legacyUrl: URL,
		accessToken: String,
		tempFile: File,
		maxBytes: Long,
		encrypted: EncryptedMediaSpec?,
		activeConnection: AtomicReference<HttpURLConnection?>,
		isCurrent: () -> Boolean,
		isCancelled: () -> Boolean,
		deadlineMs: Long,
		ioTimeoutMs: Long,
		onSessionExpired: () -> Unit,
	): DownloadResult.Failure? {
		val first = executeSingleFetch(
			url = primaryUrl,
			accessToken = accessToken,
			tempFile = tempFile,
			maxBytes = maxBytes,
			encrypted = encrypted,
			activeConnection = activeConnection,
			isCurrent = isCurrent,
			isCancelled = isCancelled,
			deadlineMs = deadlineMs,
			ioTimeoutMs = ioTimeoutMs,
			onSessionExpired = onSessionExpired,
		)
		if (first != SingleFetchOutcome.NOT_FOUND) {
			return first.toFailureOrNull()
		}
		deleteQuietly(tempFile)
		val fallback = executeSingleFetch(
			url = legacyUrl,
			accessToken = accessToken,
			tempFile = tempFile,
			maxBytes = maxBytes,
			encrypted = encrypted,
			activeConnection = activeConnection,
			isCurrent = isCurrent,
			isCancelled = isCancelled,
			deadlineMs = deadlineMs,
			ioTimeoutMs = ioTimeoutMs,
			onSessionExpired = onSessionExpired,
		)
		return fallback.toFailureOrNull()
	}

	private enum class SingleFetchOutcome {
		SUCCESS,
		NOT_FOUND,
		REDIRECT_TARGET_NOT_FOUND,
		OVERSIZE,
		LOGGED_OUT,
		CANCELLED,
		NETWORK_ERROR,
		;

		fun toFailureOrNull(): DownloadResult.Failure? = when (this) {
			SUCCESS -> null
			NOT_FOUND, REDIRECT_TARGET_NOT_FOUND -> DownloadResult.Failure(FailureCause.NOT_FOUND)
			OVERSIZE -> DownloadResult.Failure(FailureCause.OVERSIZE)
			LOGGED_OUT -> DownloadResult.Failure(FailureCause.LOGGED_OUT)
			CANCELLED -> DownloadResult.Failure(FailureCause.CANCELLED)
			NETWORK_ERROR -> DownloadResult.Failure(FailureCause.NETWORK_ERROR)
		}
	}

	private fun executeSingleFetch(
		url: URL,
		accessToken: String,
		tempFile: File,
		maxBytes: Long,
		encrypted: EncryptedMediaSpec?,
		activeConnection: AtomicReference<HttpURLConnection?>,
		isCurrent: () -> Boolean,
		isCancelled: () -> Boolean,
		deadlineMs: Long,
		ioTimeoutMs: Long,
		onSessionExpired: () -> Unit,
	): SingleFetchOutcome {
		var currentUrl = url
		var hop = 0
		while (true) {
			checkAbort(isCurrent, isCancelled, deadlineMs)
			val remainingMs = deadlineMs - System.currentTimeMillis()
			if (remainingMs <= 0L) {
				throw IOException("Media download timed out")
			}
			val boundedIoTimeoutMs = ioTimeoutMs.coerceIn(1_000L, 60_000L)
			val timeoutInt = minOf(boundedIoTimeoutMs, remainingMs).coerceAtLeast(1L).toInt()
			val connection = (currentUrl.openConnection() as? HttpURLConnection)
				?: return SingleFetchOutcome.NETWORK_ERROR
			activeConnection.set(connection)
			val nextRedirectUrl: URL? = try {
				connection.requestMethod = "GET"
				connection.instanceFollowRedirects = false
				connection.useCaches = false
				connection.connectTimeout = timeoutInt
				connection.readTimeout = timeoutInt
				if (hop == 0) {
					connection.setRequestProperty("Authorization", "Bearer $accessToken")
				}
				connection.setRequestProperty("Accept-Encoding", "identity")
				connection.setRequestProperty("Connection", "close")

				checkAbort(isCurrent, isCancelled, deadlineMs)
				val statusCode = connection.responseCode
				checkAbort(isCurrent, isCancelled, deadlineMs)

				when (statusCode) {
					HttpURLConnection.HTTP_OK -> {
						// Byte bounds and v2 hashes apply to the raw body, so refuse encoded ones.
						if (!hasOnlyIdentityContentEncoding(connection)) {
							return SingleFetchOutcome.NETWORK_ERROR
						}
						val declaredContentLength = parseValidatedContentLength(connection)
							?: return SingleFetchOutcome.NETWORK_ERROR
						if (declaredContentLength > maxBytes) {
							connection.disconnect()
							return SingleFetchOutcome.OVERSIZE
						}
						val isChunked = connection.getHeaderField("Transfer-Encoding")
							?.lowercase()
							?.contains("chunked") == true
						val expectedLength =
							if (isChunked) null else declaredContentLength.takeIf { it >= 0L }

						streamToFile(
							connection = connection,
							tempFile = tempFile,
							maxBytes = maxBytes,
							expectedLength = expectedLength,
							encrypted = encrypted,
							isCurrent = isCurrent,
							isCancelled = isCancelled,
							deadlineMs = deadlineMs,
						)
						return SingleFetchOutcome.SUCCESS
					}
					HTTP_TEMPORARY_REDIRECT, HTTP_PERMANENT_REDIRECT -> {
						if (hop >= MAX_REDIRECT_HOPS) {
							return SingleFetchOutcome.NETWORK_ERROR
						}
						val rawLocation = extractSingleLocationHeader(connection)
							?: return SingleFetchOutcome.NETWORK_ERROR
						resolveRedirectTarget(currentUrl, rawLocation)
							?: return SingleFetchOutcome.NETWORK_ERROR
					}
					HttpURLConnection.HTTP_NOT_FOUND -> {
						return if (hop == 0) {
							SingleFetchOutcome.NOT_FOUND
						} else {
							SingleFetchOutcome.REDIRECT_TARGET_NOT_FOUND
						}
					}
					HttpURLConnection.HTTP_UNAUTHORIZED -> {
						if (hop == 0) {
							val body = readBoundedErrorText(connection)
							if (isCurrent() && isExpiredTokenBody(body)) {
								onSessionExpired()
								return SingleFetchOutcome.LOGGED_OUT
							}
						}
						return SingleFetchOutcome.NETWORK_ERROR
					}
					else -> return SingleFetchOutcome.NETWORK_ERROR
				}
			} catch (e: AbortedCancelledException) {
				connection.disconnect()
				throw e
			} catch (e: AbortedLoggedOutException) {
				connection.disconnect()
				throw e
			} catch (e: AbortedOversizeException) {
				connection.disconnect()
				throw e
			} finally {
				activeConnection.compareAndSet(connection, null)
				runCatching { connection.disconnect() }
			}

			currentUrl = nextRedirectUrl ?: return SingleFetchOutcome.NETWORK_ERROR
			hop++
		}
	}

	/** True if every `Content-Encoding` header is absent or lists only `identity` codings. */
	private fun hasOnlyIdentityContentEncoding(connection: HttpURLConnection): Boolean =
		connection.headerFields.entries
			.filter { it.key.equals("Content-Encoding", ignoreCase = true) }
			.flatMap { it.value }
			.flatMap { it.split(',') }
			.all { it.trim().equals("identity", ignoreCase = true) }

	private fun extractSingleLocationHeader(connection: HttpURLConnection): String? {
		var found: String? = null
		var count = 0
		for ((name, headerValues) in connection.headerFields) {
			if (name != null && name.equals("Location", ignoreCase = true)) {
				for (raw in headerValues) {
					count++
					if (count > 1) return null
					found = raw.trim()
				}
			}
		}
		if (count == 0) {
			found = connection.getHeaderField("Location")?.trim()
		}
		return found?.takeIf { it.isNotEmpty() }
	}

	/**
	 * Resolves a `307`/`308` redirect `Location` against [currentUrl].
	 *
	 * Requires `https` on all remote redirect targets and never permits downgrading from `https`
	 * to `http`. Local loopback `http` -> loopback `http` is permitted only when [currentUrl] is
	 * already a loopback `http` URL (for local development/test servers).
	 */
	internal fun resolveRedirectTarget(currentUrl: URL, rawLocation: String?): URL? {
		val trimmed = rawLocation?.trim() ?: return null
		if (trimmed.isEmpty() || trimmed.length > MAX_LOCATION_LENGTH || trimmed.startsWith("#")) {
			return null
		}
		for (ch in trimmed) {
			if (ch.code <= 0x20 || ch.code >= 0x7F) return null
		}
		val currentUri = try {
			currentUrl.toURI()
		} catch (_: Exception) {
			return null
		}
		val currentScheme = currentUri.scheme?.lowercase() ?: return null
		val currentHost = currentUri.host?.takeIf { it.isNotBlank() } ?: return null
		val currentAuthority = currentUri.rawAuthority?.takeIf { it.isNotBlank() } ?: return null
		val baseUri = if (currentUri.rawPath.isNullOrEmpty()) {
			try {
				URI("$currentScheme://$currentAuthority/")
			} catch (_: Exception) {
				return null
			}
		} else {
			currentUri
		}

		val resolvedUri = try {
			if (trimmed.startsWith("?")) {
				val baseNoQuery = baseUri.toASCIIString().substringBefore('#').substringBefore('?')
				URI(baseNoQuery + trimmed)
			} else {
				baseUri.resolve(URI(trimmed))
			}
		} catch (_: Exception) {
			return null
		}

		val targetScheme = resolvedUri.scheme?.lowercase() ?: return null
		val targetHost = resolvedUri.host?.takeIf { it.isNotBlank() } ?: return null
		if (resolvedUri.rawUserInfo != null || resolvedUri.rawAuthority?.contains('@') == true) {
			return null
		}
		if (resolvedUri.port != -1 && resolvedUri.port !in 1..65535) {
			return null
		}

		val schemeAllowed = when (targetScheme) {
			"https" -> true
			"http" ->
				currentScheme == "http" &&
					isLoopbackHost(currentHost) &&
					isLoopbackHost(targetHost)
			else -> false
		}
		if (!schemeAllowed) return null

		val cleanUrlString = resolvedUri.toASCIIString().substringBefore('#')
		val targetUrl = try {
			URL(cleanUrlString)
		} catch (_: Exception) {
			return null
		}
		if (!targetUrl.protocol.equals(targetScheme, ignoreCase = true)) return null
		if (!targetUrl.host.equals(targetHost, ignoreCase = true)) return null
		return targetUrl
	}

	private fun isLoopbackHost(host: String): Boolean {
		val normalized = host.lowercase()
		return normalized == "127.0.0.1" ||
			normalized == "localhost" ||
			normalized == "::1" ||
			normalized == "[::1]"
	}

	private fun streamToFile(
		connection: HttpURLConnection,
		tempFile: File,
		maxBytes: Long,
		expectedLength: Long?,
		encrypted: EncryptedMediaSpec?,
		isCurrent: () -> Boolean,
		isCancelled: () -> Boolean,
		deadlineMs: Long,
	) {
		val cipher = if (encrypted != null) {
			Cipher.getInstance(AES_CTR_TRANSFORMATION).apply {
				init(
					Cipher.DECRYPT_MODE,
					SecretKeySpec(encrypted.keyBytes, "AES"),
					IvParameterSpec(encrypted.ivBytes),
				)
			}
		} else {
			null
		}
		val sha256 = if (encrypted != null) MessageDigest.getInstance("SHA-256") else null

		val input: InputStream = connection.inputStream
		val buffer = ByteArray(STREAM_BUFFER_BYTES)
		var totalBytes = 0L
		var aborted = false
		try {
			FileOutputStream(tempFile).use { output ->
				restrictFilePermissions(tempFile)
				while (true) {
					checkAbort(isCurrent, isCancelled, deadlineMs)
					val remaining = maxBytes - totalBytes
					val toRead = minOf(buffer.size.toLong(), remaining + 1L).toInt()
					val bytesRead = input.read(buffer, 0, toRead)
					if (bytesRead == -1) break
					if (bytesRead == 0) continue
					checkAbort(isCurrent, isCancelled, deadlineMs)
					totalBytes += bytesRead
					if (totalBytes > maxBytes) {
						aborted = true
						connection.disconnect()
						throw AbortedOversizeException()
					}
					if (cipher != null && sha256 != null) {
						sha256.update(buffer, 0, bytesRead)
						val decrypted = cipher.update(buffer, 0, bytesRead)
						if (decrypted != null && decrypted.isNotEmpty()) {
							output.write(decrypted)
						}
					} else {
						output.write(buffer, 0, bytesRead)
					}
				}
				if (cipher != null) {
					val tail = cipher.doFinal()
					if (tail != null && tail.isNotEmpty()) {
						output.write(tail)
					}
				}
				output.flush()
			}
		} catch (e: Throwable) {
			aborted = true
			runCatching { connection.disconnect() }
			deleteQuietly(tempFile)
			throw e
		} finally {
			if (aborted) {
				runCatching { connection.disconnect() }
			}
			runCatching { input.close() }
		}

		if (expectedLength != null && totalBytes != expectedLength) {
			deleteQuietly(tempFile)
			throw IOException("Truncated media stream")
		}
		if (encrypted != null && sha256 != null) {
			val actualHash = sha256.digest()
			if (!MessageDigest.isEqual(actualHash, encrypted.expectedSha256)) {
				deleteQuietly(tempFile)
				throw IOException("Encrypted media hash mismatch")
			}
		}
	}

	/**
	 * Parses all `Content-Length` headers without using API 24+ `getContentLengthLong()`.
	 * Returns `-1L` when no `Content-Length` header is present, a non-negative length when valid,
	 * or `null` when malformed or conflicting headers are present.
	 */
	private fun parseValidatedContentLength(connection: HttpURLConnection): Long? {
		val values = mutableListOf<String>()
		for ((name, headerValues) in connection.headerFields) {
			if (name != null && name.equals("Content-Length", ignoreCase = true)) {
				for (raw in headerValues) {
					raw.split(',').forEach { part ->
						val trimmed = part.trim()
						if (trimmed.isNotEmpty()) values.add(trimmed)
					}
				}
			}
		}
		if (values.isEmpty()) {
			val single = connection.getHeaderField("Content-Length")?.trim()
			if (single.isNullOrEmpty()) return -1L
			values.add(single)
		}
		var parsed: Long? = null
		for (value in values) {
			if (!value.all { it in '0'..'9' }) return null
			val number = value.toLongOrNull() ?: Long.MAX_VALUE
			if (number < 0L) return null
			if (parsed != null && parsed != number) return null
			parsed = number
		}
		return parsed ?: -1L
	}

	private fun readBoundedErrorText(connection: HttpURLConnection): String {
		val errStream = connection.errorStream ?: return ""
		return try {
			errStream.use { stream ->
				val buf = ByteArray(MAX_ERROR_BODY_BYTES)
				var total = 0
				while (total < buf.size) {
					val n = stream.read(buf, total, buf.size - total)
					if (n <= 0) break
					total += n
				}
				String(buf, 0, total, Charsets.UTF_8)
			}
		} catch (_: Exception) {
			""
		}
	}

	private fun isExpiredTokenBody(body: String): Boolean =
		body.contains("M_UNKNOWN_TOKEN") || body.contains("M_MISSING_TOKEN")

	private fun checkAbort(isCurrent: () -> Boolean, isCancelled: () -> Boolean, deadlineMs: Long) {
		if (!isCurrent()) throw AbortedLoggedOutException()
		if (isCancelled() || Thread.currentThread().isInterrupted) {
			if (Thread.currentThread().isInterrupted) throw InterruptedException()
			throw AbortedCancelledException()
		}
		if (System.currentTimeMillis() >= deadlineMs) {
			throw IOException("Media download timed out")
		}
	}

	internal fun normalizeHomeserverBaseUrl(rawUrl: String): String? {
		val trimmed = rawUrl.trim()
		if (trimmed.isEmpty()) return null
		val uri = try {
			URI(trimmed)
		} catch (_: Exception) {
			return null
		}
		val scheme = uri.scheme?.lowercase() ?: return null
		if (scheme != "https" && scheme != "http") return null
		if (uri.host.isNullOrBlank()) return null
		if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
		return trimmed.trimEnd('/')
	}

	internal fun buildMediaDownloadUrl(
		normalizedBaseUrl: String,
		mxcUri: MxcUri,
		authenticated: Boolean,
	): URL {
		val prefix = if (authenticated) {
			"/_matrix/client/v1/media/download/"
		} else {
			"/_matrix/media/v3/download/"
		}
		val encodedServer = mxcUri.serverName
			.replace("[", "%5B")
			.replace("]", "%5D")
		return URL("$normalizedBaseUrl$prefix$encodedServer/${mxcUri.mediaId}")
	}

	internal fun parseMxcUri(raw: String?): MxcUri? {
		if (raw.isNullOrBlank()) return null
		val trimmed = raw.trim()
		if (!trimmed.startsWith("mxc://")) return null
		val remainder = trimmed.substring("mxc://".length)
		val slashIdx = remainder.indexOf('/')
		if (slashIdx <= 0 || slashIdx == remainder.length - 1) return null
		if (remainder.indexOf('/', slashIdx + 1) != -1) return null
		val serverName = remainder.substring(0, slashIdx)
		val mediaId = remainder.substring(slashIdx + 1)
		if (!isValidServerName(serverName) || !isValidMediaId(mediaId)) return null
		return MxcUri(serverName, mediaId)
	}

	private fun isValidServerName(serverName: String): Boolean {
		if (serverName.isEmpty() || serverName.length > 255) return false
		if (serverName == "." || serverName == ".." || serverName.contains("..")) return false
		return serverName.all { ch ->
			ch in 'A'..'Z' ||
				ch in 'a'..'z' ||
				ch in '0'..'9' ||
				ch == '.' ||
				ch == '-' ||
				ch == ':' ||
				ch == '[' ||
				ch == ']'
		}
	}

	private fun isValidMediaId(mediaId: String): Boolean {
		if (mediaId.isEmpty() || mediaId.length > 255) return false
		if (mediaId == "." || mediaId == "..") return false
		return mediaId.all { ch ->
			ch in 'A'..'Z' ||
				ch in 'a'..'z' ||
				ch in '0'..'9' ||
				ch == '.' ||
				ch == '_' ||
				ch == '~' ||
				ch == '-'
		}
	}

	internal fun parseMediaSource(mediaSourceJson: String?, mediaUrl: String?): ParsedMediaSource? {
		val fallbackMxc = if (!mediaUrl.isNullOrBlank()) {
			parseMxcUri(mediaUrl) ?: return null
		} else {
			null
		}
		val rawJson = mediaSourceJson?.trim()
		if (rawJson.isNullOrEmpty()) {
			return fallbackMxc?.let { ParsedMediaSource(it) }
		}
		if (rawJson.length > MAX_JSON_LENGTH) return null
		if (rawJson.startsWith("mxc://")) {
			val mxc = parseMxcUri(rawJson) ?: return null
			if (fallbackMxc != null && fallbackMxc != mxc) return null
			return ParsedMediaSource(mxc)
		}
		val parsed = MinimalJsonParser(rawJson).parseValue() ?: return null
		return when (parsed) {
			is String -> {
				val mxc = parseMxcUri(parsed) ?: return null
				if (fallbackMxc != null && fallbackMxc != mxc) return null
				ParsedMediaSource(mxc)
			}
			is Map<*, *> -> parseMediaSourceObject(parsed, fallbackMxc)
			else -> null
		}
	}

	private fun parseMediaSourceObject(obj: Map<*, *>, fallbackMxc: MxcUri?): ParsedMediaSource? {
		val outerUrl = when (val raw = obj["url"]) {
			null -> null
			is String -> parseMxcUri(raw) ?: return null
			else -> return null
		}
		val hasEncryptionIndicator =
			obj["file"] != null ||
				obj["encrypted"] != null ||
				obj["encryption_info"] != null ||
				obj["key"] != null ||
				obj["iv"] != null ||
				obj["hashes"] != null ||
				obj["v"] != null

		if (!hasEncryptionIndicator) {
			val plainCandidate = when (val rawPlain = obj["plain"]) {
				null -> outerUrl
				is String -> parseMxcUri(rawPlain) ?: return null
				else -> return null
			} ?: return null
			if (fallbackMxc != null && fallbackMxc != plainCandidate) return null
			return ParsedMediaSource(plainCandidate)
		}

		val containerRaw = obj["encrypted"]
			?: obj["file"]
			?: obj["encryption_info"]
			?: obj
		val container = containerRaw as? Map<*, *> ?: return null
		val innerUrl = when (val raw = container["url"]) {
			null -> null
			is String -> parseMxcUri(raw) ?: return null
			else -> return null
		}
		if (outerUrl != null && innerUrl != null && outerUrl != innerUrl) return null
		val resolvedMxc = innerUrl ?: outerUrl ?: return null
		if (fallbackMxc != null && fallbackMxc != resolvedMxc) return null

		val encryptedSpec = parseEncryptedMediaSpec(container) ?: return null
		return ParsedMediaSource(resolvedMxc, encryptedSpec)
	}

	private fun parseEncryptedMediaSpec(container: Map<*, *>): EncryptedMediaSpec? {
		val v2Nested = container["v2"] as? Map<*, *>
		val version = container["v"] as? String
		if (v2Nested == null && version != "v2") return null

		val keyContainer = v2Nested ?: container
		val keyObj = keyContainer["key"] as? Map<*, *> ?: return null
		if (keyObj["kty"] != "oct" || keyObj["alg"] != "A256CTR") return null
		val rawKey = keyObj["k"] as? String ?: return null
		val rawIv = keyContainer["iv"] as? String ?: return null
		val hashesObj = container["hashes"] as? Map<*, *> ?: return null
		val rawSha256 = hashesObj["sha256"] as? String ?: return null

		val keyBytes = decodeBase64(rawKey, urlSafe = true) ?: return null
		val ivBytes = decodeBase64(rawIv, urlSafe = false) ?: run {
			keyBytes.fill(0)
			return null
		}
		val sha256Bytes = decodeBase64(rawSha256, urlSafe = false) ?: run {
			keyBytes.fill(0)
			ivBytes.fill(0)
			return null
		}
		if (keyBytes.size != AES_KEY_BYTES ||
			ivBytes.size != AES_IV_BYTES ||
			sha256Bytes.size != SHA256_BYTES
		) {
			keyBytes.fill(0)
			ivBytes.fill(0)
			sha256Bytes.fill(0)
			return null
		}
		return EncryptedMediaSpec(keyBytes, ivBytes, sha256Bytes)
	}

	/**
	 * MinSdk-21-safe Base64 / Base64url decoder supporting both unpadded (Matrix spec) and
	 * standard `=`-padded inputs without referencing API 26+ `java.util.Base64`.
	 */
	internal fun decodeBase64(input: String, urlSafe: Boolean): ByteArray? {
		val trimmed = input.trim()
		if (trimmed.isEmpty()) return null
		val unpadded = trimmed.trimEnd('=')
		val padding = trimmed.length - unpadded.length
		if (padding > 2) return null
		if (padding > 0 && trimmed.length % 4 != 0) return null
		val mod = unpadded.length % 4
		if (mod == 1) return null

		val outLen = (unpadded.length * 3) / 4
		val out = ByteArray(outLen)
		var outIdx = 0
		var i = 0
		while (i < unpadded.length) {
			val c0 = decodeBase64Char(unpadded[i], urlSafe)
			val c1 = if (i + 1 < unpadded.length) decodeBase64Char(unpadded[i + 1], urlSafe) else -1
			if (c0 < 0 || c1 < 0) return null
			val c2 = if (i + 2 < unpadded.length) decodeBase64Char(unpadded[i + 2], urlSafe) else -2
			val c3 = if (i + 3 < unpadded.length) decodeBase64Char(unpadded[i + 3], urlSafe) else -2
			if (c2 == -1 || c3 == -1) return null

			val b0 = (c0 shl 2) or (c1 shr 4)
			out[outIdx++] = b0.toByte()
			if (c2 >= 0) {
				val b1 = ((c1 and 0x0F) shl 4) or (c2 shr 2)
				out[outIdx++] = b1.toByte()
				if (c3 >= 0) {
					val b2 = ((c2 and 0x03) shl 6) or c3
					out[outIdx++] = b2.toByte()
				}
			}
			i += 4
		}
		return out
	}

	private fun decodeBase64Char(ch: Char, urlSafe: Boolean): Int = when (ch) {
		in 'A'..'Z' -> ch - 'A'
		in 'a'..'z' -> ch - 'a' + 26
		in '0'..'9' -> ch - '0' + 52
		'+' -> if (urlSafe) -1 else 62
		'/' -> if (urlSafe) -1 else 63
		'-' -> if (urlSafe) 62 else -1
		'_' -> if (urlSafe) 63 else -1
		else -> -1
	}

	private fun restrictFilePermissions(file: File) {
		try {
			file.setReadable(false, false)
			file.setWritable(false, false)
			file.setReadable(true, true)
			file.setWritable(true, true)
		} catch (_: Exception) {}
	}

	private fun moveFile(source: File, target: File): Boolean {
		if (source.renameTo(target)) return true
		return try {
			source.copyTo(target, overwrite = false)
			source.delete()
			true
		} catch (_: Exception) {
			deleteQuietly(target)
			false
		}
	}

	private fun deleteQuietly(file: File?) {
		if (file == null) return
		try {
			if (file.exists()) file.delete()
		} catch (_: Exception) {}
	}

	private fun deleteDirectoryQuietly(dir: File?) {
		if (dir == null) return
		try {
			if (dir.exists()) dir.deleteRecursively()
		} catch (_: Exception) {}
	}

	private class AbortedCancelledException : Exception()
	private class AbortedLoggedOutException : Exception()
	private class AbortedOversizeException : Exception()

	private class MinimalJsonParser(private val text: String) {
		private var pos = 0

		fun parseValue(): Any? {
			val value = try {
				readValue(0)
			} catch (_: JsonParseFailure) {
				return null
			}
			skipWhitespace()
			return if (pos == text.length) value else null
		}

		private fun readValue(depth: Int): Any? {
			if (depth > MAX_JSON_DEPTH) throw JsonParseFailure()
			skipWhitespace()
			if (pos >= text.length) throw JsonParseFailure()
			return when (text[pos]) {
				'{' -> readObject(depth + 1)
				'[' -> readArray(depth + 1)
				'"' -> readString()
				't' -> readLiteral("true", true)
				'f' -> readLiteral("false", false)
				'n' -> readLiteral("null", null)
				'-', in '0'..'9' -> readNumber()
				else -> throw JsonParseFailure()
			}
		}

		private fun readObject(depth: Int): Map<String, Any?> {
			pos++ // '{'
			skipWhitespace()
			val map = LinkedHashMap<String, Any?>()
			if (pos < text.length && text[pos] == '}') {
				pos++
				return map
			}
			while (true) {
				skipWhitespace()
				if (pos >= text.length || text[pos] != '"') throw JsonParseFailure()
				val key = readString()
				skipWhitespace()
				if (pos >= text.length || text[pos] != ':') throw JsonParseFailure()
				pos++
				map[key] = readValue(depth)
				skipWhitespace()
				if (pos >= text.length) throw JsonParseFailure()
				when (text[pos]) {
					',' -> pos++
					'}' -> {
						pos++
						return map
					}
					else -> throw JsonParseFailure()
				}
			}
		}

		private fun readArray(depth: Int): List<Any?> {
			pos++ // '['
			skipWhitespace()
			val list = ArrayList<Any?>()
			if (pos < text.length && text[pos] == ']') {
				pos++
				return list
			}
			while (true) {
				list.add(readValue(depth))
				skipWhitespace()
				if (pos >= text.length) throw JsonParseFailure()
				when (text[pos]) {
					',' -> pos++
					']' -> {
						pos++
						return list
					}
					else -> throw JsonParseFailure()
				}
			}
		}

		private fun readString(): String {
			pos++ // '"'
			val sb = StringBuilder()
			while (pos < text.length) {
				val ch = text[pos++]
				when (ch) {
					'"' -> return sb.toString()
					'\\' -> {
						if (pos >= text.length) throw JsonParseFailure()
						when (val esc = text[pos++]) {
							'"', '\\', '/' -> sb.append(esc)
							'b' -> sb.append('\b')
							'f' -> sb.append('\u000C')
							'n' -> sb.append('\n')
							'r' -> sb.append('\r')
							't' -> sb.append('\t')
							'u' -> {
								if (pos + 4 > text.length) throw JsonParseFailure()
								val hex = text.substring(pos, pos + 4)
								val code = hex.toIntOrNull(16) ?: throw JsonParseFailure()
								sb.append(code.toChar())
								pos += 4
							}
							else -> throw JsonParseFailure()
						}
					}
					else -> {
						if (ch.code < 0x20) throw JsonParseFailure()
						sb.append(ch)
					}
				}
			}
			throw JsonParseFailure()
		}

		private fun readLiteral(literal: String, value: Any?): Any? {
			if (!text.startsWith(literal, pos)) throw JsonParseFailure()
			pos += literal.length
			return value
		}

		private fun readNumber(): Number {
			val start = pos
			if (text[pos] == '-') pos++
			if (pos >= text.length) throw JsonParseFailure()
			if (text[pos] == '0') {
				pos++
			} else if (text[pos] in '1'..'9') {
				while (pos < text.length && text[pos] in '0'..'9') pos++
			} else {
				throw JsonParseFailure()
			}
			var isFloat = false
			if (pos < text.length && text[pos] == '.') {
				isFloat = true
				pos++
				if (pos >= text.length || text[pos] !in '0'..'9') throw JsonParseFailure()
				while (pos < text.length && text[pos] in '0'..'9') pos++
			}
			if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
				isFloat = true
				pos++
				if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
				if (pos >= text.length || text[pos] !in '0'..'9') throw JsonParseFailure()
				while (pos < text.length && text[pos] in '0'..'9') pos++
			}
			val raw = text.substring(start, pos)
			return if (isFloat) {
				raw.toDoubleOrNull() ?: throw JsonParseFailure()
			} else {
				raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: throw JsonParseFailure()
			}
		}

		private fun skipWhitespace() {
			while (pos < text.length) {
				when (text[pos]) {
					' ', '\t', '\r', '\n' -> pos++
					else -> return
				}
			}
		}

		private class JsonParseFailure : Exception()
	}
}
