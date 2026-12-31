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
	@Volatile private var onRelease: (() -> Unit)? = null,
) {
	internal val isActive: Boolean
		get() = retained != null || captureDir != null || onRelease != null

	fun release(deleteCapture: Boolean = true) {
		val (current, dir, released) = synchronized(this) {
			Triple(retained, captureDir, onRelease).also {
				retained = null
				captureDir = null
				onRelease = null
			}
		}
		released?.invoke()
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

	@Volatile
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
	private var activeUploadId = 0L
	private val detachedUploadGrants = mutableMapOf<Long, ConnectorImageGrant>()

	fun currentUploadId(): Long = synchronized(this) { activeUploadId }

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

	fun onActivityStarted() = synchronized(this) { preserveCapturesOnClear = false }

	fun clearCaptures() {
		val dirs = synchronized(this) {
			preserveCapturesOnClear = false
			(preservedCaptureDirs + listOfNotNull(captureInProgress)).also {
				captureInProgress = null
				preservedCaptureDirs.clear()
			}
		}
		discardUnconfirmed()
		discardUploadCapture()
		dirs.forEach(ConnectorConversationActivity::deleteRetainedDownloadDir)
	}

	/** Clears room-bound upload/capture state; any in-flight IO still releases its own grant. */
	fun resetForRoomSwitch() {
		val (releaseUpload, dirs) = synchronized(this) {
			preserveCapturesOnClear = false
			val previousUploadId = activeUploadId
			activeUploadId++
			val dirs = (preservedCaptureDirs + listOfNotNull(captureInProgress)).also {
				captureInProgress = null
				preservedCaptureDirs.clear()
			}
			pendingImage = null
			val currentGrant = uploadGrant.also { uploadGrant = null }
			val toRelease = if (uploadInFlight) {
				if (currentGrant != null) detachedUploadGrants[previousUploadId] = currentGrant
				uploadInFlight = false
				null
			} else {
				currentGrant
			}
			if (status.value != Status.IDLE) status.value = Status.IDLE
			toRelease to dirs
		}
		discardUnconfirmed()
		releaseUpload?.release()
		dirs.forEach(ConnectorConversationActivity::deleteRetainedDownloadDir)
	}

	fun restoreCaptures(
		pending: File?,
		unconfirmed: Pair<String, File>?,
		upload: Pair<String, File>?,
	): List<File> = synchronized(this) {
		if (!cleared) {
			if (captureInProgress == null && pending != null) captureInProgress = pending
			if (unconfirmedGrant == null && unconfirmed != null) {
				unconfirmedSelection = unconfirmed.first
				unconfirmedGrant = ConnectorImageGrant(captureDir = unconfirmed.second)
			}
			if (uploadGrant == null && upload != null && pendingImage == upload.first) {
				uploadGrant = ConnectorImageGrant(captureDir = upload.second)
			}
		}
		listOfNotNull(captureInProgress, unconfirmedGrant?.captureDir, uploadGrant?.captureDir)
	}

	fun saveInstanceState(outState: Bundle) = synchronized(this) {
		with(ConnectorConversationActivity) {
			outState.putString(STATE_PENDING_IMAGE, pendingImage)
			outState.putString(STATE_PENDING_CAPTURE, captureInProgress?.name)
			outState.putString(STATE_UNCONFIRMED_CAPTURE, unconfirmedGrant?.captureDir?.name)
			outState.putString(STATE_UPLOAD_CAPTURE, uploadGrant?.captureDir?.name)
			outState.putBoolean(STATE_UPLOAD_IN_FLIGHT, uploadInFlight)
		}
		preserveCapturesOnClear = true
	}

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
			activeUploadId++
			status.value = Status.SENDING
			true
		}
		releaseUnconfirmed?.release()
		releaseUpload?.release()
		return started
	}

	/** Called on the IO thread once reading/uploading the URI has finished. */
	fun finishIo(sent: Boolean, uploadId: Long? = null) =
		finishUpload(sent, updateStatus = false, uploadId = uploadId)

	fun complete(sent: Boolean, uploadId: Long? = null) =
		finishUpload(sent, updateStatus = true, uploadId = uploadId)

	private fun finishUpload(sent: Boolean, updateStatus: Boolean, uploadId: Long?) {
		val (toRelease, deleteCapture) = synchronized(this) {
			if (uploadId != null && uploadId != activeUploadId) {
				return@synchronized detachedUploadGrants.remove(uploadId) to true
			}
			uploadInFlight = false
			if (sent) pendingImage = null
			if (updateStatus) status.value = if (sent) Status.SENT else Status.FAILED
			if (!sent && !cleared) {
				null to true
			} else {
				val delete = sent || !preserveCapturesOnClear
				val current = uploadGrant.also { uploadGrant = null }
				if (!delete) current?.captureDir?.let(preservedCaptureDirs::add)
				current to delete
			}
		}
		toRelease?.release(deleteCapture)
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
			val dirs =
				listOfNotNull(inProgress, releaseUnconfirmed?.captureDir, releaseUpload?.captureDir)
			if (deleteCaptures) deleteCapture = inProgress else preservedCaptureDirs += dirs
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
		uploadGrant?.isActive == true || detachedUploadGrants.values.any { it.isActive }
	}
}
