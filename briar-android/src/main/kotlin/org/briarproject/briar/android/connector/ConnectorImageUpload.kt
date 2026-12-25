package org.briarproject.briar.android.connector

import android.os.Build
import android.os.Bundle
import android.view.inputmethod.InputContentInfo
import androidx.annotation.RequiresApi
import androidx.core.view.ContentInfoCompat
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import org.briarproject.briar.api.connector.ConnectorImageSender
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * Retains [ContentInfoCompat] (keeping the underlying [InputContentInfo] read-URI grant alive on
 * both API 25-30 and API 31+) until released. Holds no Activity or View reference.
 */
internal class ConnectorImageGrant(
	@Volatile private var retained: ContentInfoCompat? = null,
	@Volatile internal var captureDir: File? = null,
) {
	internal val isActive: Boolean
		get() = retained != null || captureDir != null

	fun release(deleteCapture: Boolean = true) {
		val (current, dir) = synchronized(this) {
			(retained to captureDir).also {
				retained = null
				captureDir = null
			}
		}
		if (current != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
			Api25.releasePermission(current.extras)
		}
		if (deleteCapture) dir?.let(ConnectorConversationActivity::deleteRetainedDownloadDir)
	}

	@RequiresApi(Build.VERSION_CODES.N_MR1)
	private object Api25 {
		@Suppress("DEPRECATION")
		fun releasePermission(extras: Bundle?) {
			extras?.getParcelable<InputContentInfo>(EXTRA_INPUT_CONTENT_INFO)?.let { info ->
				runCatching { info.releasePermission() }
			}
		}
	}

	private companion object {
		private const val EXTRA_INPUT_CONTENT_INFO = "androidx.core.view.extra.INPUT_CONTENT_INFO"
	}
}

/** Reads at most the supported image size, even when a provider reports no size or lies about it. */
internal fun sendConnectorImage(
	sender: ConnectorImageSender,
	threadId: String,
	mimeType: String,
	fileName: String,
	openStream: () -> InputStream?,
): Boolean {
	if (!mimeType.startsWith("image/")) return false
	val bytes = openStream()?.use { input ->
		val output = ByteArrayOutputStream()
		val buffer = ByteArray(8192)
		while (true) {
			val count = input.read(buffer)
			if (count < 0) break
			if (count > ConnectorImageSender.MAX_IMAGE_BYTES - output.size()) return false
			output.write(buffer, 0, count)
		}
		output.toByteArray()
	} ?: return false
	if (bytes.isEmpty()) return false
	return sender.sendImage(threadId, bytes, fileName, mimeType)
}

/** Retains a failed selection, an in-flight upload, and any active URI grant across recreation. */
internal class ConnectorImageUploadState : ViewModel() {
	enum class Status { IDLE, SENDING, SENT, FAILED }
	val status = MutableLiveData(Status.IDLE)
	var pendingImage: String? = null
		private set

	private var unconfirmedSelection: String? = null
	private var unconfirmedGrant: ConnectorImageGrant? = null
	private var uploadGrant: ConnectorImageGrant? = null
	private var captureInProgress: File? = null
	private val preservedCaptureDirs = mutableListOf<File>()
	private var preserveCapturesOnClear = false
	private var uploadInFlight = false
	private var cleared = false

	fun holdUnconfirmed(selection: String, grant: ConnectorImageGrant) {
		val previous = synchronized(this) {
			if (cleared) return@synchronized grant
			val old = unconfirmedGrant
			unconfirmedSelection = selection
			unconfirmedGrant = grant
			old
		}
		previous?.release()
	}

	fun discardUnconfirmed() {
		val previous = synchronized(this) {
			val old = unconfirmedGrant
			unconfirmedSelection = null
			unconfirmedGrant = null
			old
		}
		previous?.release()
	}

	fun swapCapture(dir: File?): File? {
		val prev = synchronized(this) {
			if (cleared && dir != null) return dir
			captureInProgress.also { captureInProgress = dir }
		}
		if (dir != null && prev != null && prev != dir) {
			ConnectorConversationActivity.deleteRetainedDownloadDir(prev)
		}
		return prev
	}

	fun isCapturedUpload(uri: String) =
		synchronized(this) { uploadGrant?.captureDir != null && pendingImage == uri }

	fun discardUploadCapture() {
		synchronized(this) {
			uploadGrant?.takeIf { !uploadInFlight && it.captureDir != null }?.also {
				uploadGrant = null
				pendingImage = null
			}
		}?.release()
	}

	fun setPreserveCapturesOnClear(preserve: Boolean) = synchronized(this) {
		preserveCapturesOnClear = preserve
	}

	fun clearCaptures() {
		val dirs = synchronized(this) {
			preserveCapturesOnClear = false
			buildList {
				captureInProgress?.let(::add)
				captureInProgress = null
				addAll(preservedCaptureDirs)
				preservedCaptureDirs.clear()
			}
		}
		discardUnconfirmed()
		discardUploadCapture()
		dirs.forEach(ConnectorConversationActivity::deleteRetainedDownloadDir)
	}

	fun restoreCapture(dir: File?) = synchronized(this) {
		if (!cleared && captureInProgress == null && dir != null) captureInProgress = dir
	}

	fun restoreUnconfirmedCapture(selection: String, dir: File) = synchronized(this) {
		if (!cleared && unconfirmedGrant == null) {
			unconfirmedSelection = selection
			unconfirmedGrant = ConnectorImageGrant(captureDir = dir)
		}
	}

	fun restoreUploadCapture(selection: String, dir: File) = synchronized(this) {
		if (!cleared && uploadGrant == null && pendingImage == selection) {
			uploadGrant = ConnectorImageGrant(captureDir = dir)
		}
	}

	fun activeCaptureDirs() = synchronized(this) {
		listOfNotNull(captureInProgress, unconfirmedGrant?.captureDir, uploadGrant?.captureDir)
	}

	fun pendingCaptureName() = synchronized(this) { captureInProgress?.name }

	fun unconfirmedCaptureName() = synchronized(this) { unconfirmedGrant?.captureDir?.name }

	fun uploadCaptureName() = synchronized(this) { uploadGrant?.captureDir?.name }

	fun begin(selection: String, isRetry: Boolean = false): Boolean {
		var releaseUnconfirmed: ConnectorImageGrant? = null
		var releaseUpload: ConnectorImageGrant? = null
		val started = synchronized(this) {
			if (status.value == Status.SENDING || uploadInFlight) return@synchronized false
			if (!isRetry) {
				val promoted = if (unconfirmedSelection == selection) unconfirmedGrant else null
				if (unconfirmedGrant !== promoted) releaseUnconfirmed = unconfirmedGrant
				unconfirmedSelection = null
				unconfirmedGrant = null
				if (uploadGrant !== promoted) releaseUpload = uploadGrant
				uploadGrant = promoted
			}
			pendingImage = selection
			uploadInFlight = true
			status.value = Status.SENDING
			true
		}
		releaseUnconfirmed?.release()
		releaseUpload?.release()
		return started
	}

	/** Called on the IO thread once reading/uploading the URI has finished. */
	fun finishIo(sent: Boolean) {
		val (toRelease, deleteCapture) = synchronized(this) {
			uploadInFlight = false
			releaseUploadLocked(sent)
		}
		toRelease?.release(deleteCapture)
	}

	fun complete(sent: Boolean) {
		val (toRelease, deleteCapture) = synchronized(this) {
			uploadInFlight = false
			if (sent) pendingImage = null
			status.value = if (sent) Status.SENT else Status.FAILED
			releaseUploadLocked(sent)
		}
		toRelease?.release(deleteCapture)
	}

	private fun releaseUploadLocked(sent: Boolean): Pair<ConnectorImageGrant?, Boolean> {
		if (!sent && !cleared) return null to true
		val deleteCapture = sent || !preserveCapturesOnClear
		val current = uploadGrant.also { uploadGrant = null }
		if (!deleteCapture) current?.captureDir?.let(preservedCaptureDirs::add)
		return current to deleteCapture
	}

	public override fun onCleared() {
		var releaseUnconfirmed: ConnectorImageGrant? = null
		var releaseUpload: ConnectorImageGrant? = null
		var deleteCapture: File? = null
		var deleteCaptures = true
		synchronized(this) {
			cleared = true
			deleteCaptures = !preserveCapturesOnClear
			releaseUnconfirmed = unconfirmedGrant.also {
				unconfirmedSelection = null
				unconfirmedGrant = null
			}
			val inProgress = captureInProgress.also { captureInProgress = null }
			if (!uploadInFlight) releaseUpload = uploadGrant.also { uploadGrant = null }
			if (deleteCaptures) {
				deleteCapture = inProgress
			} else {
				listOfNotNull(inProgress, releaseUnconfirmed?.captureDir, releaseUpload?.captureDir)
					.let(preservedCaptureDirs::addAll)
			}
		}
		releaseUnconfirmed?.release(deleteCaptures)
		releaseUpload?.release(deleteCaptures)
		deleteCapture?.let(ConnectorConversationActivity::deleteRetainedDownloadDir)
		super.onCleared()
	}

	/**
	 * Consumes a delivered [Status.SENT] or [Status.FAILED] so it is not replayed as sticky
	 * [androidx.lifecycle.LiveData] to the next observer registered after activity recreation
	 * (e.g. a rotation happening after the send already finished).
	 */
	fun acknowledge() {
		if (status.value != Status.SENDING) status.value = Status.IDLE
	}

	fun restore(selection: String?) {
		if (status.value != Status.IDLE || selection == null) return
		pendingImage = selection
		status.value = Status.FAILED
	}

	internal fun hasActiveUnconfirmedGrant(): Boolean = synchronized(this) {
		unconfirmedGrant?.isActive == true
	}

	internal fun hasActiveUploadGrant(): Boolean = synchronized(this) {
		uploadGrant?.isActive == true
	}
}
