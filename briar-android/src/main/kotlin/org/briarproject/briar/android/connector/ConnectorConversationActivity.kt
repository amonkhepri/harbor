package org.briarproject.briar.android.connector

import android.Manifest
import android.app.DatePickerDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.os.PersistableBundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputFilter
import android.text.Selection
import android.text.InputType
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.format.Formatter
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.DragEvent
import android.view.Gravity
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.CheckedTextView
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.ActionBar
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.text.BidiFormatter
import androidx.core.widget.TextViewCompat
import androidx.exifinterface.media.ExifInterface
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import org.briarproject.bramble.api.lifecycle.IoExecutor
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.activity.ActivityComponent
import org.briarproject.briar.android.activity.BriarActivity
import org.briarproject.briar.android.connector.ConnectorConversationAvailabilityState.ACCOUNT_UNAVAILABLE
import org.briarproject.briar.android.connector.ConnectorConversationAvailabilityState.DISABLED
import org.briarproject.briar.android.connector.ConnectorConversationAvailabilityState.EMPTY
import org.briarproject.briar.android.connector.ConnectorConversationAvailabilityState.LOAD_FAILED
import org.briarproject.briar.android.connector.ConnectorConversationAvailabilityState.LOADING
import org.briarproject.briar.android.connector.ConnectorConversationAvailabilityState.SESSION_EXPIRED
import org.briarproject.briar.android.connector.ConnectorForwardTargetPicker.ForwardFilters
import org.briarproject.briar.android.contact.MATRIX_ROOM_ACTION_PREFIX
import org.briarproject.briar.android.contact.normalizeMatrixUserId
import org.briarproject.briar.android.matrix.MatrixSetupActivity
import org.briarproject.briar.android.matrix.isRoomJoinDestination
import org.briarproject.briar.android.matrix.isSafeText
import org.briarproject.briar.android.matrix.isDirectChatUserId
import org.briarproject.briar.android.matrix.signedInUserId
import org.briarproject.briar.android.widget.LinkDialogFragment
import org.briarproject.briar.android.navdrawer.NavDrawerActivity
import org.briarproject.briar.android.util.ActivityLaunchers.GetImageAdvanced
import org.briarproject.briar.android.util.ActivityLaunchers.OpenImageDocumentAdvanced
import org.briarproject.briar.android.util.BriarSnackbarBuilder
import org.briarproject.briar.android.util.UiUtils.formatDate
import org.briarproject.briar.android.util.UiUtils.formatDateAbsolute
import org.briarproject.briar.android.util.UiUtils.formatDateFull
import org.briarproject.briar.android.util.UiUtils.launchActivityToOpenFile
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorFileDownloader
import org.briarproject.briar.api.connector.ConnectorFileDownloader.FailureCause
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.briarproject.briar.api.connector.ConnectorThumbnailLoader
import org.briarproject.briar.api.matrix.MatrixAuthSession
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Calendar
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipFile
import org.briarproject.briar.api.connector.ConnectorImageSender
import org.briarproject.briar.api.connector.ConnectorMessageDeleter
import org.briarproject.briar.api.connector.ConnectorMessageReporter
import org.briarproject.briar.api.connector.ConnectorMessageReporter.ReportResult
import org.briarproject.briar.api.connector.ConnectorMessageEditor
import org.briarproject.briar.api.connector.ConnectorPollResponder
import org.briarproject.briar.api.connector.ConnectorReactionRemover
import org.briarproject.briar.api.connector.ConnectorReactionSender
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorOlderMessageLoader
import org.briarproject.briar.api.connector.ConnectorOlderMessageReadResult
import org.briarproject.briar.api.connector.ConnectorNavigationContext
import org.briarproject.briar.api.connector.ConnectorReadMarker
import org.briarproject.briar.api.connector.ConnectorReconnectAction
import org.briarproject.briar.api.connector.ConnectorRoomInviter
import org.briarproject.briar.api.connector.ConnectorRoomInviter.InviteResult
import org.briarproject.briar.api.connector.ConnectorRoomRenamer
import org.briarproject.briar.api.connector.ConnectorRoomRenamer.RenameResult
import org.briarproject.briar.api.connector.ConnectorRoomLeaver
import org.briarproject.briar.api.connector.ConnectorRoomTopicEditor
import org.briarproject.briar.api.connector.ConnectorRoomMemberBanner
import org.briarproject.briar.api.connector.ConnectorRoomMemberRemover
import org.briarproject.briar.api.connector.ConnectorRoomMemberRemover.RemoveResult
import org.briarproject.briar.api.connector.ConnectorPinnedMessages
import org.briarproject.briar.api.connector.ConnectorPinnedMessages.PinResult
import org.briarproject.briar.api.connector.ConnectorRoomSuccessor
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership
import org.briarproject.briar.api.connector.ConnectorRoomMembers.PreparedMembers
import org.briarproject.briar.api.connector.ConnectorUserIgnorer
import org.briarproject.briar.api.connector.ConnectorUserIgnorer.IgnoreResult
import org.briarproject.briar.api.connector.ConnectorRoomNotifications
import org.briarproject.briar.api.connector.ConnectorRoomObserver
import org.briarproject.briar.api.connector.ConnectorTypingObserver
import org.briarproject.briar.api.connector.ConnectorUnreadMarker
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorEmoteSender
import org.briarproject.briar.api.connector.ConnectorReplySender
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.nullsafety.MethodsNotNullByDefault
import org.briarproject.nullsafety.ParametersNotNullByDefault
import javax.inject.Inject

// A restored layoutManagerState that the async submitList callback has not
// consumed yet still holds the original scroll position. The layout manager
// has no pending state or children at that point, so its own
// onSaveInstanceState() would return an invalid anchor and overwrite it on a
// consecutive configuration change. Prefer the unconsumed restored state.
internal fun layoutManagerStateToSave(
	pendingRestoreState: Parcelable?,
	currentLayoutManagerState: Parcelable?,
): Parcelable? = pendingRestoreState ?: currentLayoutManagerState

internal fun replyTargetRowIndex(
	rows: List<ConnectorConversationRow>,
	reply: ConnectorConversationMessageItem,
	eventId: String,
): Int = rows.indexOfFirst { row ->
	val target = (row as? ConnectorConversationRow.Message)?.item
	target != null &&
		target.connectorSource == reply.connectorSource &&
		target.connectorThreadId == reply.connectorThreadId &&
		target.connectorMessageId == eventId &&
		target.localEchoStatus == null &&
		target.type != ConnectorMessageType.DELETED
}

internal fun loadedDayPicker(
	context: android.content.Context,
	rows: () -> List<ConnectorConversationRow>,
	scrollTo: (Int) -> Unit,
): DatePickerDialog? {
	val days = rows().filterIsInstance<ConnectorConversationRow.DaySeparator>()
	if (days.isEmpty()) return null
	val earliest = days.minOf { it.dayStartMillis }
	val latest = days.maxOf { it.dayStartMillis }
	val date = Calendar.getInstance().apply { timeInMillis = latest }
	return DatePickerDialog(
		context,
		{ _, year, month, day ->
			date.clear()
			date.set(year, month, day)
			// History may have been prepended while the picker was open.
			val current = rows()
			val divider = current.indexOf(ConnectorConversationRow.DaySeparator(date.timeInMillis))
			val position = if (divider < 0) {
				null
			} else {
				(divider + 1 until current.size).firstOrNull {
					current[it] is ConnectorConversationRow.Message
				}
			}
			if (position == null) {
				Toast.makeText(context, R.string.connector_no_loaded_messages_on_day, Toast.LENGTH_SHORT).show()
			} else {
				scrollTo(position)
			}
		},
		date.get(Calendar.YEAR),
		date.get(Calendar.MONTH),
		date.get(Calendar.DAY_OF_MONTH),
	).apply {
		datePicker.minDate = earliest
		datePicker.maxDate = latest
	}
}

internal fun isLoadedMention(item: ConnectorConversationMessageItem): Boolean =
	item.isHighlighted &&
		!item.isOutgoing &&
		item.type != ConnectorMessageType.DELETED &&
		item.localEchoStatus == null

internal data class LoadedMentionTarget(
	val stableId: String,
	val rowIndex: Int,
	val wrapped: Boolean,
)

internal fun nextLoadedMention(
	rows: List<ConnectorConversationRow>,
	currentMentionId: String?,
): LoadedMentionTarget? {
	val mentions = rows.mapIndexedNotNull { index, row ->
		val item = (row as? ConnectorConversationRow.Message)?.item
		if (item != null && isLoadedMention(item)) item.stableId to index else null
	}
	if (mentions.isEmpty()) return null
	val currentIndex = if (currentMentionId == null) {
		-1
	} else {
		mentions.indexOfFirst { (id, _) -> id == currentMentionId }
	}
	val wrapped = currentIndex >= 0 && currentIndex + 1 >= mentions.size
	val nextIndex = if (currentIndex < 0 || wrapped) 0 else currentIndex + 1
	val (stableId, rowIndex) = mentions[nextIndex]
	return LoadedMentionTarget(stableId, rowIndex, wrapped)
}

internal fun downloadFailureMessageRes(cause: FailureCause?): Int = when (cause) {
	FailureCause.LOGGED_OUT -> R.string.connector_file_download_failed_logged_out
	FailureCause.NETWORK_ERROR -> R.string.connector_file_download_failed_network
	FailureCause.NOT_FOUND -> R.string.connector_file_download_failed_not_found
	FailureCause.OVERSIZE -> R.string.connector_file_download_failed_oversize
	FailureCause.CANCELLED, null -> R.string.connector_file_download_failed
}

internal fun cachedDownloadedBytes(item: ConnectorConversationMessageItem): Long =
	item.downloadedFile?.takeIf { it.isFile }?.length() ?: 0L

/** Largest cached file first; equal sizes keep their listed order. */
internal fun sortDownloadedFiles(
	items: List<ConnectorConversationMessageItem>,
	largestFirst: Boolean,
): List<ConnectorConversationMessageItem> = if (largestFirst) {
	// Reads each length once, so a file changing mid-sort cannot break the comparison.
	items.map { it to cachedDownloadedBytes(it) }
		.sortedByDescending { it.second }
		.map { it.first }
} else {
	items
}

/** Choices of the Downloaded files type filter. */
internal enum class DownloadedFileKind(val label: Int) {
	ALL(R.string.matrix_downloaded_kind_all),
	IMAGES(R.string.matrix_downloaded_kind_images),
	OTHER(R.string.matrix_downloaded_kind_other),
	;

	fun matchesItem(item: ConnectorConversationMessageItem): Boolean =
		if (item.type == ConnectorMessageType.PHOTO) {
			this != OTHER
		} else {
			matches(item.attachment?.mimeType)
		}

	/** Goes by the declared type only; a missing or malformed one counts as Other. */
	fun matches(mimeType: String?): Boolean {
		if (this == ALL) return true
		val image = ConnectorFileMetadataFormatter.sanitizeMimeType(mimeType)
			?.startsWith("image/", ignoreCase = true) == true
		return image == (this == IMAGES)
	}
}

internal fun loadedDownloadedFiles(
	messages: List<ConnectorConversationMessageItem>,
	threadId: String,
): List<ConnectorConversationMessageItem> = messages
	.asReversed()
	.filter { item ->
		item.connectorSource == ConnectorSources.MATRIX &&
			item.connectorThreadId == threadId &&
			item.localEchoStatus == null &&
			(item.type == ConnectorMessageType.FILE || item.type == ConnectorMessageType.PHOTO) &&
			item.downloadState == ConnectorDownloadState.DOWNLOADED &&
			item.downloadedFile?.isFile == true
	}

/** What the Downloaded files list shows; kept only in instance state. */
private data class DownloadsView(
	val filter: String = "",
	val kind: DownloadedFileKind = DownloadedFileKind.ALL,
	val largestFirst: Boolean = false,
)

private val QUOTE_LINE_BREAK = Regex("\\r\\n|[\\r\\n\\u0085\\u2028\\u2029]")

internal fun canCopyAsQuote(item: ConnectorConversationMessageItem): Boolean =
	item.connectorSource == ConnectorSources.MATRIX &&
		!item.isOutgoing &&
		item.localEchoStatus == null &&
		item.type == ConnectorMessageType.TEXT &&
		item.text.isNotBlank()

/** Sent or received Matrix text; local echoes and deleted rows have nothing to share. */
internal fun canShareText(item: ConnectorConversationMessageItem): Boolean =
	item.connectorSource == ConnectorSources.MATRIX &&
		item.localEchoStatus == null &&
		item.type == ConnectorMessageType.TEXT &&
		item.text.isNotBlank()

internal const val COPY_SEVERAL_MAX_MESSAGES = 50
internal const val COPY_SEVERAL_MAX_CHARS = 100_000

private fun canCopyInBatch(item: ConnectorConversationMessageItem, room: String): Boolean =
	canShareText(item) && item.connectorThreadId == room && item.membershipChange == null

internal fun formatPlainQuotation(item: ConnectorConversationMessageItem): String? {
	if (!canCopyAsQuote(item)) return null
	val author = ConnectorConversationActivity.normalizeHeaderText(item.sender)
	val quotedLines = item.text
		.split(QUOTE_LINE_BREAK)
		.map { line -> if (line.isEmpty()) ">" else "> $line" }
	return if (author != null) {
		(listOf("> $author:") + quotedLines).joinToString("\n")
	} else {
		quotedLines.joinToString("\n")
	}
}

internal fun shouldShowJumpToLatest(lastVisibleItemPosition: Int, itemCount: Int): Boolean {
	if (itemCount <= 0 || lastVisibleItemPosition < 0) return false
	return lastVisibleItemPosition < itemCount - 1
}

/**
 * Ids of incoming messages that [next] appends after the newest message already in [previous].
 * Older pages sit before that message and edits keep their id, so neither is reported.
 */
internal fun newIncomingMessageIds(
	previous: List<ConnectorConversationMessageItem>,
	next: List<ConnectorConversationMessageItem>,
): List<String> {
	if (previous.isEmpty()) return emptyList()
	val known = previous.mapTo(HashSet()) { it.stableId }
	// Local echoes can sort after messages that arrive later, so they do not mark the end.
	val lastKnown = next.indexOfLast { it.localEchoStatus == null && it.stableId in known }
	val newest = previous.maxOf { it.dateMillis }
	return next.filterIndexed { index, item ->
		item.stableId !in known &&
			!item.isOutgoing &&
			item.localEchoStatus == null &&
			item.type != ConnectorMessageType.DELETED &&
			item.type.isMessage &&
			// Without any overlap the whole recent window moved on, so compare dates.
			if (lastKnown >= 0) index > lastKnown else item.dateMillis > newest
	}.map { it.stableId }
}

internal class ConnectorConversationLoadOwner {
	private val generation = AtomicLong()

	fun begin(): Long = generation.incrementAndGet()

	fun owns(loadGeneration: Long): Boolean = generation.get() == loadGeneration

	fun invalidate() {
		generation.incrementAndGet()
	}
}

internal class ConnectorConversationRetryOwner {
	private val generations = ConcurrentHashMap<String, Long>()
	private val invalidated = AtomicBoolean(false)

	fun begin(echoId: String): Long {
		if (invalidated.get()) return -1L
		return generations.compute(echoId) { _, cur -> (cur ?: 0L) + 1L } ?: -1L
	}

	fun owns(echoId: String, gen: Long): Boolean =
		!invalidated.get() && gen != -1L && generations[echoId] == gen

	fun clear(echoId: String) {
		generations.remove(echoId)
	}
	fun invalidate() {
		invalidated.set(true)
		generations.clear()
	}
}

/**
 * Timeline for one connector-neutral thread (MX-012), read-only unless the connector also
 * implements [ConnectorTextSender] (MX-013), in which case a compose bar is shown for sending
 * into the open thread, and/or [ConnectorImageSender] (MX-014), in which case an attach-image
 * button next to the compose bar launches the system image picker and sends the chosen image. The
 * Telegram source built this screen first; it is now chosen at runtime via [SOURCE_ID] so a Matrix
 * inbox row reuses the same rendering, pagination and availability-state handling instead of
 * duplicating a Matrix-only Activity. When the connector also implements [ConnectorReadMarker]
 * (MX-019), opening this screen marks the thread read once, and a periodic/manual refresh that
 * loads at least one message marks it read again.
 */
@MethodsNotNullByDefault
@ParametersNotNullByDefault
class ConnectorConversationActivity : BriarActivity() {

	companion object {
		private val REMOVE_TEXT = ExpelText(
			R.string.matrix_member_remove_action,
			R.string.matrix_member_remove_confirm,
			R.string.matrix_member_removed,
			R.string.matrix_member_remove_forbidden,
			R.string.matrix_member_remove_offline,
			R.string.matrix_member_remove_failed,
			R.string.matrix_member_remove_session_lost,
		)
		private val BAN_TEXT = ExpelText(
			R.string.matrix_member_ban_action,
			R.string.matrix_member_ban_confirm,
			R.string.matrix_member_banned,
			R.string.matrix_member_ban_forbidden,
			R.string.matrix_member_ban_offline,
			R.string.matrix_member_ban_failed,
			R.string.matrix_member_ban_session_lost,
		)

		internal val READ_MARKER_LOG: java.util.logging.Logger =
			java.util.logging.Logger.getLogger(ConnectorConversationActivity::class.java.name)
		const val SOURCE_ID = "connector.SOURCE_ID"
		const val THREAD_ID = "connector.THREAD_ID"
		const val THREAD_TITLE = "connector.THREAD_TITLE"

		fun intent(
			context: Context,
			sourceId: String,
			threadId: String,
			threadTitle: String? = null,
		): Intent = Intent(context, ConnectorConversationActivity::class.java).apply {
			putExtra(SOURCE_ID, sourceId)
			putExtra(THREAD_ID, threadId)
			if (threadTitle != null) putExtra(THREAD_TITLE, threadTitle)
		}

		internal const val ATTACHMENTS_DIR_NAME = "matrix_attachments"
		internal const val DEFAULT_MIME_TYPE = "application/octet-stream"
		private val activeProcessDownloadDirs = Collections.synchronizedSet(LinkedHashSet<File>())

		internal fun isDownloadSizeBlocked(sizeBytes: Long?): Boolean =
			sizeBytes == null || sizeBytes <= 0L || sizeBytes > ConnectorFileDownloader.MAX_FILE_BYTES

		private val EXECUTABLE_EXTENSIONS = setOf(
			"apk", "dex", "so", "sh", "exe", "bat", "bin", "jar", "class", "cmd", "vbs",
		)
		private val EXECUTABLE_MIME_TYPES = setOf(
			"application/vnd.android.package-archive",
			"application/x-executable",
			"application/x-sharedlib",
			"application/x-sh",
			"application/x-shellscript",
			"application/x-msdos-program",
			"application/x-msdownload",
			"*/*",
		)

		internal fun isExecutable(mimeType: String?, extension: String): Boolean {
			if (extension in EXECUTABLE_EXTENSIONS) return true
			if (mimeType != null && mimeType.lowercase(Locale.ROOT) in EXECUTABLE_MIME_TYPES) return true
			return false
		}

		internal fun isExecutable(file: File?, mimeType: String?, extension: String): Boolean {
			if (isExecutable(mimeType, extension)) return true
			if (file != null && file.exists() && file.isFile) {
				return isExecutableFile(file)
			}
			return false
		}

		private fun isZipExecutable(file: File): Boolean {
			return try {
				ZipFile(file).use { zip ->
					if (zip.getEntry("AndroidManifest.xml") != null ||
						zip.getEntry("classes.dex") != null
					) {
						return true
					}
					val entries = zip.entries()
					var count = 0
					while (entries.hasMoreElements()) {
						val entry = entries.nextElement()
						val name = entry.name.lowercase(Locale.ROOT)
						if (name == "androidmanifest.xml" ||
							name.endsWith("/androidmanifest.xml") ||
							name == "classes.dex" ||
							name.endsWith("/classes.dex") ||
							(name.startsWith("classes") && name.endsWith(".dex"))
						) {
							return true
						}
						count++
						if (count >= 10_000) {
							return true
						}
					}
					false
				}
			} catch (ignored: Exception) {
				// An archive that cannot be inspected fails closed, like the oversized-entry case.
				true
			}
		}

		private fun isExecutableFile(file: File): Boolean {
			if (!file.exists() || !file.isFile || file.length() == 0L) return false
			try {
				FileInputStream(file).use { fis ->
					val header = ByteArray(4)
					val bytesRead = fis.read(header)
					if (bytesRead < 2) return false

					// Shebang script: #!
					if (header[0] == 0x23.toByte() && header[1] == 0x21.toByte()) return true

					// Windows DOS/PE executable: MZ
					if (header[0] == 0x4d.toByte() && header[1] == 0x5a.toByte()) return true

					if (bytesRead >= 4) {
						// ELF binary (.so, Linux/Android executable): \x7fELF
						if (header[0] == 0x7f.toByte() &&
							header[1] == 0x45.toByte() &&
							header[2] == 0x4c.toByte() &&
							header[3] == 0x46.toByte()
						) {
							return true
						}

						// Dalvik / Android DEX: "dex\n" (0x64, 0x65, 0x78, 0x0a)
						if (header[0] == 0x64.toByte() &&
							header[1] == 0x65.toByte() &&
							header[2] == 0x78.toByte() &&
							header[3] == 0x0a.toByte()
						) {
							return true
						}

						// Java bytecode: 0xCAFEBABE
						if (header[0] == 0xca.toByte() &&
							header[1] == 0xfe.toByte() &&
							header[2] == 0xba.toByte() &&
							header[3] == 0xbe.toByte()
						) {
							return true
						}

						// ZIP container (PK\x03\x04, PK\x05\x06, PK\x07\x08) -> inspect for AndroidManifest.xml / classes.dex
						if (header[0] == 0x50.toByte() && header[1] == 0x4b.toByte()) {
							return isZipExecutable(file)
						}
					}
				}
			} catch (ignored: Exception) {}
			return false
		}

		/** Holds the one copied image, which must outlive the conversation it came from. */
		internal fun clipboardDir(cacheDir: File) =
			File(File(cacheDir, ATTACHMENTS_DIR_NAME), CLIPBOARD_DIR_NAME)

		/**
		 * Sweeps [cacheDir]/matrix_attachments of any directories whose in-memory state was lost
		 * (e.g. from an earlier killed process, unhandled teardown, or orphaned downloads).
		 */
		internal fun sweepOrphanedDownloads(cacheDir: File) {
			try {
				val attachmentsRoot = File(cacheDir, ATTACHMENTS_DIR_NAME)
				if (!attachmentsRoot.exists()) return
				val active = synchronized(activeProcessDownloadDirs) {
					HashSet(activeProcessDownloadDirs)
				}
				attachmentsRoot.listFiles()?.forEach { fileOrDir ->
					if (fileOrDir !in active && fileOrDir != clipboardDir(cacheDir)) {
						fileOrDir.deleteRecursively()
					}
				}
			} catch (ignored: Exception) {}
		}

		internal fun deleteRetainedDownloadDir(dir: File) {
			activeProcessDownloadDirs.remove(dir)
			runCatching { dir.deleteRecursively() }
		}

		internal fun retainCaptureDir(dir: File) = activeProcessDownloadDirs.add(dir)

		internal const val STATE_PENDING_CAPTURE = "pendingCapture"
		internal const val STATE_UNCONFIRMED_CAPTURE = "unconfirmedCapture"
		internal const val STATE_UPLOAD_CAPTURE = "uploadCapture"
		internal const val STATE_UPLOAD_IN_FLIGHT = "uploadInFlight"
		private const val CAPTURE_DIR_PREFIX = "capture-"
		private const val CLIPBOARD_DIR_NAME = "clipboard"
		private const val VIDEO_NAME = "video.mp4"
		private const val CAPTURE_FILE_NAME = "photo.jpg"

		private const val MESSAGE_LIMIT = 50
		internal const val ROOM_MEMBERS_PAGE_SIZE = 50
		private const val REFRESH_INTERVAL_MS = 15_000L
		internal const val TYPING_EXPIRY_MS = 5_000L
		private const val STATE_ACCOUNT_GENERATION = "accountGeneration"
		private const val STATE_LAYOUT_MANAGER = "layoutManager"
		private const val DEFAULT_IMAGE_FILE_EXTENSION = "jpg"
		private const val STATE_UNSEEN_MESSAGES = "unseenMessageIds"
		private const val MAX_UNSEEN_COUNT = 99
		internal const val STATE_PENDING_IMAGE = "pendingImage"
		private const val STATE_FIND_VISIBLE = "findVisible"
		private const val STATE_FIND_DATE_RANGE = "findDateRange"
		private const val STATE_UNREAD_CAPTURED = "unreadCaptured"
		private const val STATE_UNREAD_ANCHOR = "unreadAnchor"
		private const val STATE_REPLY_TO_ID = "replyToId"
		private const val STATE_REPLY_PREVIEW = "replyPreview"
		private const val STATE_REPLY_AUTHOR = "replyAuthor"
		private const val STATE_LAST_MENTION_ID = "lastMentionId"
		private const val PREF_EXACT_TIMES = "connector.EXACT_TIMES"
		private const val STATE_MEMBERS_ROOM = "membersRoom"
		private const val STATE_PINNED_ROOM = "pinnedRoom"
		internal const val MAX_PINNED_ROWS = 50
		private const val STATE_MEMBERS_FILTER = "membersFilter"
		private const val STATE_MEMBERS_STATUS = "membersStatus"
		private const val STATE_MEMBERS_SERVER = "membersServer"
		private const val STATE_COPY_ROOM = "copySeveralRoom"
		private const val STATE_COPY_IDS = "copySeveralIds"
		private const val STATE_DOWNLOADS_ROOM = "downloadsRoom"
		private const val STATE_ALIAS_ROOM = "aliasRoom"
		private const val STATE_ROOM_ALIAS = "roomAlias"
		private const val STATE_DOWNLOADS_FILTER = "downloadsFilter"
		private const val STATE_DOWNLOADS_KIND = "downloadsKind"
		private const val STATE_DOWNLOADS_LARGEST = "downloadsLargestFirst"
		private val MEMBER_SERVER_PATTERN = Regex(
			"(\\[[0-9A-Fa-f:.]+]|[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?" +
				"(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*)(?::([0-9]{1,5}))?",
		)
		private const val STATE_FORWARD_MESSAGE_ID = "forwardMessageId"
		private const val STATE_FORWARD_QUERY = "forwardQuery"
		private const val STATE_FORWARD_SERVER = "forwardServer"
		private const val STATE_FORWARD_DIRECT = "forwardDirect"
		private const val STATE_FORWARD_ENCRYPTED_ONLY = "forwardEncryptedOnly"
		private const val STATE_FORWARD_SORT_BY_NAME = "forwardSortByName"

		private fun emptyTextForState(state: ConnectorConversationAvailabilityState): Int = when (state) {
			LOADING ->
				R.string.connector_conversation_loading
			DISABLED ->
				R.string.connector_conversation_disabled
			ACCOUNT_UNAVAILABLE ->
				R.string.connector_conversation_account_unavailable
			SESSION_EXPIRED ->
				R.string.connector_conversation_session_expired
			LOAD_FAILED ->
				R.string.connector_conversation_load_failed
			EMPTY ->
				R.string.connector_conversation_empty
		}

		private fun isManualRefreshAction(itemId: Int): Boolean =
			itemId == R.id.action_refresh_connector_conversation

		private fun isFindAction(itemId: Int): Boolean = itemId == R.id.action_find_connector_conversation

		private fun shouldShowFindAction(sourceId: String?): Boolean =
			sourceId == ConnectorSources.MATRIX_ID

		private fun shouldShowManualRefreshAction(
			connectorEnabled: Boolean,
			threadId: String,
			state: ConnectorConversationMessageListState,
		): Boolean = connectorEnabled && hasValidThreadId(threadId) && !state.isLoading

		private fun hasValidThreadId(threadId: String): Boolean = threadId.isNotEmpty()

		private fun shouldShowComposeBar(
			connectorEnabled: Boolean,
			authorized: Boolean,
			threadId: String,
			textSender: ConnectorTextSender?,
		): Boolean = textSender != null && connectorEnabled && authorized && hasValidThreadId(threadId)

		private fun shouldShowAttachButton(
			connectorEnabled: Boolean,
			authorized: Boolean,
			threadId: String,
			imageSender: ConnectorImageSender?,
		): Boolean = imageSender != null && connectorEnabled && authorized && hasValidThreadId(threadId)

		internal fun roomShareIntent(roomId: String, alias: String?): Intent =
			Intent(Intent.ACTION_SEND).setType("text/plain")
				.putExtra(Intent.EXTRA_TEXT, roomLink(roomId, alias))

		private fun roomLink(roomId: String, alias: String?): String {
			val target = alias?.takeIf {
				it.startsWith("#") &&
					it.indexOf(':') > 1 &&
					it.substringAfter(':').matches(
						Regex("(?:[A-Za-z0-9.-]+|\\[[0-9A-Fa-f:.]+\\])(?::[0-9]+)?"),
					) &&
					it.none { c ->
						c.isWhitespace() ||
							Character.isISOControl(c) ||
							Character.getType(c) == Character.FORMAT.toInt()
					}
			} ?: roomId
			return "https://matrix.to/#/${Uri.encode(target)}"
		}

		internal fun bindFindInputs(
			findBar: View,
			findQuery: EditText,
			findSender: EditText?,
			findWholeWord: CompoundButton? = null,
			findLinksOnly: CompoundButton? = null,
			findMatchCase: CompoundButton? = null,
			findAttachmentSuffix: EditText? = null,
			findOutgoingOnly: CompoundButton? = null,
			findAcrossLines: CompoundButton? = null,
			onChanged: () -> Unit,
		) {
			val findWatcher = object : TextWatcher {
				override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
				override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
				override fun afterTextChanged(s: Editable?) {
					if (findBar.visibility == View.VISIBLE) onChanged()
				}
			}
			findQuery.addTextChangedListener(findWatcher)
			findSender?.addTextChangedListener(findWatcher)
			findAttachmentSuffix?.addTextChangedListener(findWatcher)
			val checkedChangeListener = CompoundButton.OnCheckedChangeListener { _, _ ->
				if (findBar.visibility == View.VISIBLE) onChanged()
			}
			findWholeWord?.setOnCheckedChangeListener(checkedChangeListener)
			findLinksOnly?.setOnCheckedChangeListener(checkedChangeListener)
			findMatchCase?.setOnCheckedChangeListener(checkedChangeListener)
			findOutgoingOnly?.setOnCheckedChangeListener(checkedChangeListener)
			findAcrossLines?.setOnCheckedChangeListener(checkedChangeListener)
		}

		internal fun bindTopic(
			actionBar: ActionBar?,
			topic: String?,
			encryptionLabel: String? = null,
			memberLabel: String? = null,
			canonicalAlias: String? = null,
		) {
			val alias = topicSubtitle(canonicalAlias)?.takeIf { it != actionBar?.title?.toString() }
			actionBar?.subtitle = listOfNotNull(alias, encryptionLabel, memberLabel, topicSubtitle(topic))
				.joinToString(" · ").ifEmpty { null }
		}

		/** String resource for the room's encryption state, or null when it is unknown. */
		internal fun encryptionLabelRes(isEncrypted: Boolean?): Int? = when (isEncrypted) {
			true -> R.string.connector_conversation_encrypted
			false -> R.string.connector_conversation_not_encrypted
			null -> null
		}

		internal fun normalizeHeaderText(topic: String?): String? {
			val text = StringBuilder()
			var index = 0
			while (topic != null && index < topic.length) {
				val point = topic.codePointAt(index)
				index += Character.charCount(point)
				when {
					Character.isWhitespace(point) || Character.isSpaceChar(point) -> {
						if (text.isNotEmpty() && text.last() != ' ') text.append(' ')
					}
					Character.getType(point).toByte() !in
						listOf(Character.CONTROL, Character.FORMAT, Character.SURROGATE) ->
						text.appendCodePoint(point)
				}
			}
			return text.toString().trim().takeIf { it.isNotEmpty() }
		}

		private fun boundFindText(text: String, maxCp: Int): String =
			text.takeIf { it.codePointCount(0, it.length) <= maxCp }
				?: (text.substring(0, text.offsetByCodePoints(0, maxCp - 1)).trimEnd() + "…")

		private fun boundFindExcerpt(raw: String, range: IntRange?): String {
			fun cp(s: String) = s.codePointCount(0, s.length)
			val body = normalizeHeaderText(raw).orEmpty()
			val total = cp(body)
			if (total <= 80 || range == null) return boundFindText(body, 80)
			val hitCp = cp(normalizeHeaderText(raw.take(range.first)).orEmpty())
			val matchCp = cp(normalizeHeaderText(raw.substring(range)).orEmpty()).coerceAtMost(78)
			if (hitCp + matchCp < 79) return boundFindText(body, 80)
			val to = (hitCp - (78 - matchCp) / 2).coerceIn(1, total - 78) + 78
			val start = to - if (to == total) 79 else 78
			val slice = body.substring(body.offsetByCodePoints(0, start), body.offsetByCodePoints(0, to))
			return "…${slice.trim()}" + if (to < total) "…" else ""
		}

		internal fun topicSubtitle(topic: String?): String? {
			val normalized = normalizeHeaderText(topic) ?: return null
			return if (normalized.codePointCount(0, normalized.length) > 120) {
				normalized.substring(0, normalized.offsetByCodePoints(0, 119)).trimEnd() + "…"
			} else {
				normalized
			}
		}

		internal fun titleText(title: String?, fallback: String): String {
			if (title == null) return fallback
			var index = 0
			while (index < title.length) {
				// Walk code points so visible supplementary-plane emoji stay intact.
				val codePoint = title.codePointAt(index)
				val type = Character.getType(codePoint).toByte()
				if (!Character.isWhitespace(codePoint) &&
					!Character.isSpaceChar(codePoint) &&
					type != Character.FORMAT &&
					type != Character.CONTROL &&
					type != Character.SURROGATE
				) {
					return title
				}
				index += Character.charCount(codePoint)
			}
			return fallback
		}
	}

	private val adapter =
		ConnectorConversationAdapter(
			::onDeleteMessageClicked,
			::onRetrySendClicked,
			::onFileClicked,
			onReplyPreviewClicked = ::onReplyPreviewClicked,
			onCopyClicked = ::onCopyMessageClicked,
			onForwardClicked = ::onForwardMessageClicked,
		).apply { onThreadLabelClicked = ::showThreadRoot }
	private val activeDownloads = ConcurrentHashMap<String, AtomicBoolean>()
	private val downloadDirs = ConcurrentHashMap<String, File>()
	internal val ownedDownloadDirs = Collections.synchronizedSet(LinkedHashSet<File>())

	private var pendingDownloads: DownloadsView? = null

	private var copySelection = linkedSetOf<String>()
	private var pendingCopy: List<String>? = null
	internal var activeCopyDialog: AlertDialog? = null
	private var copySeveralItem: MenuItem? = null
	private var restoredRows = emptyList<ConnectorConversationMessageItem>() // Until a load.
	private val replyAuthors = HashMap<String?, String>()
	private var ignoreObservation: AutoCloseable? = null

	@Inject
	lateinit var connectorRegistry: ConnectorRegistry

	@Inject
	@field:IoExecutor
	lateinit var ioExecutor: Executor

	@Inject
	lateinit var matrixAuthSession: MatrixAuthSession

	private lateinit var list: BriarRecyclerView
	private lateinit var jumpToLatestButton: View
	private lateinit var jumpToLatestCount: TextView
	private val unseenMessageIds = LinkedHashSet<String>()
	private var timelineDiffPending = false
	private var pendingFindId: String? = null
	private lateinit var layoutManager: LinearLayoutManager
	private var layoutManagerState: Parcelable? = null
	private var connector: ReadOnlyConnector? = null
	private var textSender: ConnectorTextSender? = null
	private var replySender: ConnectorReplySender? = null
	private var reactionSender: ConnectorReactionSender? = null
	private var reactionRemover: ConnectorReactionRemover? = null
	private val inFlightReactions = Collections.synchronizedSet(mutableSetOf<String>())
	private var pollResponder: ConnectorPollResponder? = null
	private var activePollDialog: AlertDialog? = null
	private val inFlightPollVotes = Collections.synchronizedSet(mutableSetOf<String>())
	private var replyBar: View? = null
	private var replyPreview: TextView? = null
	private var replyTarget: ConnectorReplyTarget? = null
	private var replyParentNotice: Snackbar? = null

	// The reply whose parent is looked up once an older page has been shown.
	private var pendingReplyJump: ConnectorConversationMessageItem? = null
	private var imageSender: ConnectorImageSender? = null
	private var fileSender: ConnectorFileSender? = null
	private var readMarker: ConnectorReadMarker? = null
	private var thumbnailManager: ConnectorThumbnailManager? = null
	private val readStateLock = Any()
	private val unreadAnchorLock = Any()

	@Volatile private var unreadCaptured = false

	@Volatile private var unreadAnchorId: String? = null
	private val unreadOwner = ConnectorConversationLoadOwner()
	private val leaveOwner = ConnectorConversationLoadOwner()
	private val roomMuteOwner = ConnectorConversationLoadOwner()
	private var leavePending = false

	// Tracked apart from the intent, which onNewIntent() does not replace.
	private var threadTitle: String? = null
	private var roomMutedState: Boolean? = null
		set(value) {
			if (field != value) {
				field = value
				renderSubtitle()
			}
		}
	private var headerDetails: CharSequence? = null
	private var roomMuteReadPending = false
	private var roomMuteWritePending = false
	private var roomMuteSequence = 0

	@Volatile private var unreadPending = false
	private lateinit var fileButton: ImageButton
	private val fileQueue by lazy { ViewModelProvider(this)[DocumentQueue::class.java] }
	private lateinit var fileUpload: ConnectorFileUploadState
	private val fileLauncher =
		registerForActivityResult(ActivityResultContracts.GetMultipleContents(), ::onFilesPicked)
	internal lateinit var saveFile: ConnectorSaveFileState
	internal var saveFileSnackbar: Snackbar? = null
	internal var saveFileContentResolver: ContentResolver? = null
	internal var deleteDownloadedFile: (File) -> Boolean = { it.delete() }
	private val saveFileLauncher = registerForActivityResult(
		ActivityResultContracts.StartActivityForResult(),
		::onSaveDocumentResult,
	)
	private lateinit var sourceName: String
	private var threadId = ""
	private var roomDetailsDialog: AlertDialog? = null
	private var roomLinkDialog: AlertDialog? = null
	private var roomDetailsCopy: RoomDetailsCopy? = null
	private var roomTopic: String? = null
	internal var activeDownloadNoticeDialog: AlertDialog? = null
	private var roomAlias: String? = null
	private lateinit var composeBar: View
	private var mentionBar: ScrollView? = null
	private var mentionSuggestSuppressDepth = 0
	private val mentionLoadOwner = ConnectorConversationLoadOwner()
	private var mentionMembersLoading = false
	private var mentionRoster: Pair<PreparedMembers, List<Pair<Member, String>>>? = null
	private var mentionFailed: Pair<PreparedMembers, Int>? = null
	private val unsynced = mutableMapOf<Pair<String, String>, Long>() // Removed member to expiry.
	private val mentionWatcher = object : android.text.SpanWatcher {
		override fun onSpanAdded(t: Spannable, w: Any, s: Int, e: Int) = onMentionSpan(t, w)
		override fun onSpanRemoved(t: Spannable, w: Any, s: Int, e: Int) = Unit
		override fun onSpanChanged(t: Spannable, w: Any, a: Int, b: Int, c: Int, d: Int) =
			onMentionSpan(t, w)
	}
	private lateinit var composeText: EditText
	private var typing: ConnectorTypingController? = null
	private val draftSource get() = intent?.getStringExtra(SOURCE_ID) ?: connector?.source?.id
	private var accountGeneration: Long? = null
	private var sourceClear: Int? = null

	internal fun restoreAccountGeneration(state: Bundle?): Boolean {
		accountGeneration = state?.takeIf { it.containsKey(STATE_ACCOUNT_GENERATION) }
			?.getLong(STATE_ACCOUNT_GENERATION)
		return !finishIfAccountCleared()
	}

	internal fun saveAccountGeneration(state: Bundle) {
		accountGeneration?.let { state.putLong(STATE_ACCOUNT_GENERATION, it) }
	}

	private fun accountCleared(): Boolean {
		val current = ConnectorDraftStore.lastClear(draftSource)
		if (sourceClear != null) return sourceClear != current
		val generation = ConnectorDraftStore.generation(this, draftSource)
		if (accountGeneration != null && accountGeneration != generation) return true
		accountGeneration = generation
		sourceClear = current
		return false
	}

	private fun finishIfAccountCleared(): Boolean {
		if (!accountCleared()) return false
		finish()
		return true
	}

	private var composerResumed = false
	private lateinit var sendButton: Button
	private lateinit var attachButton: ImageButton
	private var sendInFlight = false
	private var roomGeneration = 0
	private var sendResultSnackbar: Snackbar? = null
	private val draftRestoreListener: (String?) -> Unit = { showRestoredDraft(it) }
	private val pendingUnsent = mutableListOf<ConnectorDraftStore.Unsent>()
	private val unsentListener: (ConnectorDraftStore.Unsent) -> Unit = {
		val source = intent?.getStringExtra(SOURCE_ID) ?: connector?.source?.id
		if (it.sourceId == source && it.threadId == threadId) {
			if (sendInFlight) pendingUnsent.add(it) else mergeUnsent(it)
		}
	}
	private lateinit var imageUpload: ConnectorImageUploadState
	private val composeImageInserter:
		(Uri, ClipDescription, ConnectorImageGrant) -> ConnectorComposeText.ImageInsertResult =
		::onComposeImageInserted
	private lateinit var findBar: View
	private val findBackCallback = object : OnBackPressedCallback(false) {
		override fun handleOnBackPressed() = closeFind()
	}
	private lateinit var findQuery: EditText
	private var findSender: EditText? = null
	private var findAttachmentSuffix: EditText? = null
	private var findWholeWord: CheckBox? = null
	private var findMatchCase: CheckBox? = null
	private var findLinksOnly: CheckBox? = null
	private var findOutgoingOnly: CheckBox? = null
	private var findAcrossLines: CheckBox? = null
	private var findDateRangeRow: View? = null
	private var findFromDate: Button? = null
	private var findToDate: Button? = null
	private var findDateReset: Button? = null
	private var findClear: Button? = null
	private var clearingFind = false
	private var findDateRange = ConnectorSearchDateRange()
	private var findDatePickerDialog: DatePickerDialog? = null
	internal var activeFindResultsDialog: AlertDialog? = null
	private lateinit var findCount: TextView
	private lateinit var findPrevious: ImageButton
	private lateinit var findNext: ImageButton
	private var searchState = ConnectorConversationSearchState()
	private lateinit var findOlder: Button
	private var olderRows = emptyList<ConnectorConversationMessageItem>()

	/** Loaded history including ignored senders' rows, which the older-page cursor needs. */
	private var unfilteredRows = emptyList<ConnectorConversationMessageItem>()
	private var olderLoading = false
	private var olderReachedStart = false
	private var olderGeneration = 0

	// Not restored across recreation: matches MX-015's local-only echo scope boundary.
	private var pendingImageEchoId: String? = null
	private var pendingFileEchoId: String? = null
	private val inFlightRetryIds = mutableSetOf<String>()
	private val retryOwner = ConnectorConversationRetryOwner()

	private val imageContentLauncher = registerForActivityResult(GetImageAdvanced(), ::onImagePicked)
	private val imageDocumentLauncher =
		registerForActivityResult(OpenImageDocumentAdvanced(), ::onImagePicked)
	private val cameraPermissionLauncher =
		registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onCameraPermissionResult)
	private val takePhotoLauncher = registerForActivityResult(
		ActivityResultContracts.StartActivityForResult(),
		::onTakePhotoResult,
	)
	private val videoPermissionLauncher =
		registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onVideoPermission)
	private val videoLauncher = registerForActivityResult(
		ActivityResultContracts.StartActivityForResult(),
		::onVideoResult,
	)
	private val audioLauncher = registerForActivityResult(
		ActivityResultContracts.StartActivityForResult(),
		::onAudioResult,
	)
	internal var activeImageSourceDialog: AlertDialog? = null
	internal var messageState = ConnectorConversationMessageListState()
	private var retryRequested = false
	private val retryCoalescer = ConnectorRoomUpdateCoalescer {
		runOnUiThread {
			if (!isFinishing && !isDestroyed) {
				loadMessages(showLoading = messageState.messages.isEmpty())
			}
		}
	}
	private var loadFailedSnackbar: Snackbar? = null

	@Volatile internal var activeMembersDialog: AlertDialog? = null
	internal var activeInviteDialog: AlertDialog? = null
	internal var activeRenameDialog: AlertDialog? = null
	private val roomRename by lazy { ViewModelProvider(this)[ConnectorRoomRenameState::class.java] }
	private var renamableRoomId: String? = null
	private var storedRoomName = ""
	internal var activeTopicDialog: AlertDialog? = null
	private var editableTopic: Pair<String, String>? = null // Room ID and stored topic.
	internal var activeIgnoreDialog: AlertDialog? = null
	internal var activeRemoveDialog: AlertDialog? = null
	private var activeReactionSendersDialog: AlertDialog? = null
	private var membersSessionValid: (() -> Boolean)? = null
	private var lastLoadFailed = false
	private var roomObserverSubscription: ConnectorRoomObserver.RoomSubscription? = null
	private var roomUpdateCoalescer: ConnectorRoomUpdateCoalescer? = null
	private var observersStarted = false
	private lateinit var typingIndicator: TextView
	private val typingIndicatorHandler = android.os.Handler(android.os.Looper.getMainLooper())
	private val typingExpiryRunnable = Runnable { clearTypingIndicator() }
	private var typingObserverSubscription: ConnectorTypingObserver.TypingSubscription? = null
	private var typingGeneration: Any? = null
	private var automaticRefreshRunning = false
	private var refreshOnForegroundReturn = false
	private val automaticRefresh = Runnable {
		if (!automaticRefreshRunning && !messageState.isLoading) loadMessages(showLoading = false)
	}
	private val loadOwner = ConnectorConversationLoadOwner()

	override fun injectActivity(component: ActivityComponent) {
		component.inject(this)
	}

	internal fun registerTimelineScrollListener(recyclerView: RecyclerView) {
		val label = findViewById<TextView>(R.id.connectorFloatingDate)
		recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
			private var scrolling = false
			private var shownDate: Long? = null

			private fun updateDate() {
				if (label == null) return
				val date = if (scrolling && connector?.source?.id == ConnectorSources.MATRIX_ID) {
					topMessageDate(
						adapter.currentList,
						layoutManager.findFirstVisibleItemPosition(),
						layoutManager.findLastVisibleItemPosition(),
					)
				} else {
					null
				}
				if (date == shownDate) return
				shownDate = date
				if (date != null) label.bindTimelineDate(date, System.currentTimeMillis())
				label.visibility = if (date == null) View.GONE else View.VISIBLE
			}

			override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
				scrolling = newState != RecyclerView.SCROLL_STATE_IDLE
				updateDate()
				if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
					val inputMethodManager = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
					inputMethodManager.hideSoftInputFromWindow(composeText.windowToken, 0)
				}
			}

			override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
				super.onScrolled(recyclerView, dx, dy)
				updateDate()
				updateJumpToLatestVisibility()
			}
		})
	}

	override fun onCreate(state: Bundle?) {
		super.onCreate(state)
		if (!restoreAccountGeneration(state)) return
		onBackPressedDispatcher.addCallback(this, findBackCallback)
		imageUpload = ViewModelProvider(this)[ConnectorImageUploadState::class.java]
		val missingRestoredCapture = restorePhotoCapture(state)
		sweepOrphanedDownloads(cacheDir)
		setContentView(R.layout.activity_connector_conversation)

		val sourceId = intent.getStringExtra(SOURCE_ID)
		threadId = intent.getStringExtra(THREAD_ID) ?: ""
		unreadCaptured = state?.getBoolean(STATE_UNREAD_CAPTURED) == true
		unreadAnchorId = state?.getString(STATE_UNREAD_ANCHOR)
		lastMentionId = state?.getString(STATE_LAST_MENTION_ID)
		connector = connectorRegistry.connectors.firstOrNull { it.source.id == sourceId }
		applyExactTimesChoice()
		configureDecryptionRetry()
		textSender = connector as? ConnectorTextSender
		replySender = (connector as? ConnectorReplySender)?.takeIf { textSender != null }
		if (replySender != null) adapter.onReplyClicked = ::onReplyClicked
		reactionSender = connector as? ConnectorReactionSender
		reactionRemover = connector as? ConnectorReactionRemover
		if (reactionSender != null || reactionRemover != null) adapter.onReactClicked = ::onReactClicked
		bindReactionChipActions()
		bindPollVoteAction()
		adapter.editsOwnText = connector is ConnectorMessageEditor
		if (connector?.source?.id == ConnectorSources.MATRIX_ID && textSender != null) {
			adapter.onForwardClicked = ::onForwardMessageClicked
		} else {
			adapter.onForwardClicked = null
		}
		adapter.onSaveCopyClicked =
			if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onSaveCopyClicked else null
		adapter.onCopyQuoteClicked =
			if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onCopyQuoteClicked else null
		adapter.onCopyFileNameClicked =
			if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onCopyFileNameClicked else null
		adapter.onShareTextClicked =
			if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onShareTextClicked else null
		adapter.onShareFileClicked =
			if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onShareFileClicked else null
		adapter.onCopyMessageLinkClicked =
			if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onCopyMessageLinkClicked else null
		adapter.onRemoveFailedClicked = ::onRemoveFailedClicked
		adapter.pinChoice = ::pinChoice
		adapter.onPinClicked = ::confirmPinMessage
		bindReportAction()
		bindDirectChatAction()
		bindShowSenderMemberAction()
		adapter.onFindFromSenderClicked =
			if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onFindFromSenderClicked else null
		imageSender = connector as? ConnectorImageSender
		fileSender = connector as? ConnectorFileSender
		readMarker = connector as? ConnectorReadMarker
		val thumbnailLoader = connector as? ConnectorThumbnailLoader
		if (thumbnailLoader != null) {
			val manager = ConnectorThumbnailManager(thumbnailLoader, ioExecutor)
			thumbnailManager = manager
			adapter.thumbnailManager = manager
		}
		fileUpload = ViewModelProvider(this)[ConnectorFileUploadState::class.java]
		saveFile = ViewModelProvider(this)[ConnectorSaveFileState::class.java]
		saveFile.result.observe(this, ::onSaveFileResult)
		sourceName = connector?.source?.displayName
			?: getString(R.string.connector_conversation_label)
		threadTitle = intent.getStringExtra(THREAD_TITLE)
		val title = titleText(
			threadTitle,
			getString(R.string.connector_conversation_title, sourceName),
		)

		supportActionBar?.apply {
			setDisplayHomeAsUpEnabled(true)
			this.title = title
			subtitle = null
		}

		list = findViewById(R.id.connectorConversationList)
		roomRename.outcome.observe(this, ::onRoomRenamed)
		roomRename.topicOutcome.observe(this, ::onTopicSaved)
		layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
		list.setLayoutManager(layoutManager)
		list.setAdapter(adapter)
		list.findViewById<View>(R.id.emptyAction)?.setOnClickListener { retryRefresh() }
		jumpToLatestButton = findViewById(R.id.connectorConversationJumpToLatest)
		jumpToLatestCount = findViewById(R.id.connectorConversationJumpToLatestCount)
		state?.getStringArrayList(STATE_UNSEEN_MESSAGES)?.let(unseenMessageIds::addAll)
		jumpToLatestButton.setOnClickListener {
			val lastIndex = adapter.itemCount - 1
			if (lastIndex >= 0) {
				list.scrollToPosition(lastIndex)
				jumpToLatestButton.visibility = View.GONE
				jumpToLatestCount.visibility = View.GONE
			}
		}
		registerTimelineScrollListener(list.recyclerView)
		ConnectorSwipeReply(adapter, ::canSelectReply, ::selectReplyTarget).attach(list.recyclerView)
		typingIndicator = findViewById(R.id.connectorConversationTypingIndicator)

		findBar = findViewById(R.id.connectorConversationFindBar)
		findQuery = findViewById(R.id.connectorConversationFindQuery)
		findSender = findViewById(R.id.connectorConversationFindSender)
		findAttachmentSuffix = findViewById(R.id.connectorConversationFindAttachmentSuffix)
		findWholeWord = findViewById(R.id.connectorConversationFindWholeWord)
		findMatchCase = findViewById(R.id.connectorConversationFindMatchCase)
		findLinksOnly = findViewById(R.id.connectorConversationFindLinksOnly)
		findOutgoingOnly = findViewById(R.id.connectorConversationFindOutgoingOnly)
		findAcrossLines = findViewById(R.id.connectorConversationFindAcrossLines)
		findDateRangeRow = findViewById(R.id.connectorConversationFindDateRange)
		findFromDate = findViewById(R.id.connectorConversationFindFromDate)
		findToDate = findViewById(R.id.connectorConversationFindToDate)
		findDateReset = findViewById(R.id.connectorConversationFindDateReset)
		bindFindDateControls()
		findClear = findViewById(R.id.connectorConversationFindClear)
		findClear?.setOnClickListener { clearFindFilters() }
		findCount = findViewById(R.id.connectorConversationFindCount)
		bindFindResultsTrigger()
		findPrevious = findViewById(R.id.connectorConversationFindPrevious)
		findNext = findViewById(R.id.connectorConversationFindNext)
		findOlder = findViewById(R.id.connectorConversationFindOlder)
		findOlder.setOnClickListener { searchOlder() }
		bindFindInputs(
			findBar,
			findQuery,
			findSender,
			findWholeWord,
			findLinksOnly,
			findMatchCase,
			findAttachmentSuffix,
			findOutgoingOnly,
			findAcrossLines,
			::onFindQueryChanged,
		)
		findPrevious.setOnClickListener { navigateFind(forward = false) }
		findNext.setOnClickListener { navigateFind(forward = true) }
		findQuery.setOnEditorActionListener { _, actionId, _ ->
			val isSearch = actionId == EditorInfo.IME_ACTION_SEARCH
			if (isSearch) navigateFind(forward = true)
			isSearch
		}
		// TextView doesn't report every Enter key as an editor action, so take the keys directly.
		// Consuming repeats and key-up too steps once per press and keeps focus here.
		findQuery.setOnKeyListener { _, keyCode, event ->
			val isEnter = keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
			if (isEnter && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
				navigateFind(forward = true)
			}
			isEnter
		}
		// EditText restores its own typed text across recreation by default; restore the find
		// bar's visibility to match so a rotation can't leave that restored query search active
		// but hidden.
		if (state?.getBoolean(STATE_FIND_VISIBLE) == true) {
			findBar.visibility = View.VISIBLE
			findBackCallback.isEnabled = true
			if (connector?.source?.id == ConnectorSources.MATRIX_ID) {
				findDateRange = ConnectorSearchDateRange.fromStateArray(
					state.getIntArray(STATE_FIND_DATE_RANGE),
				)
				if (findDateRange.isActive) onFindQueryChanged()
			}
		}

		composeBar = findViewById(R.id.connectorConversationComposeBar)
		composeText = findViewById(R.id.connectorConversationComposeText)
		composeText.hint = getString(R.string.connector_conversation_compose_hint, sourceName)
		restoreDraft(state)
		composeText.addTextChangedListener(object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
			override fun afterTextChanged(s: Editable?) {
				val w = mentionWatcher
				if (s != null && (s.getSpanStart(w) != 0 || s.getSpanEnd(w) != s.length)) {
					s.setSpan(w, 0, s.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
				}
				if (!sendInFlight) {
					saveDraft()
				}
				updateDiscardDraftItem()
				updateMentionSuggestions()
			}
		})
		val typingSender = connector as? org.briarproject.briar.api.connector.ConnectorTypingSender
		if (typingSender != null) {
			val handler = android.os.Handler(android.os.Looper.getMainLooper())
			typing = ConnectorTypingController(
				{ typingSender.prepareTyping(threadId) },
				{
					composerResumed &&
						composeText.hasFocus() &&
						composeText.hasWindowFocus() &&
						composeText.isEnabled &&
						!sendInFlight &&
						textSender != null &&
						connector?.isEnabled() == true &&
						connector?.isAuthorized() == true &&
						hasValidThreadId(threadId)
				},
				android.os.SystemClock::elapsedRealtime,
				{ task, delay -> handler.postDelayed(task, delay) },
				{ handler.removeCallbacks(it) },
			)
			(composeText as? ConnectorComposeText)?.onUserEdit = { typing?.edited(it) }
			composeText.setOnFocusChangeListener { _, focused -> if (!focused) typing?.stop() }
		}
		sendButton = findViewById(R.id.connectorConversationSendButton)
		sendButton.setOnClickListener { onSendClicked() }
		bindSendShortcut()
		replyBar = findViewById(R.id.connectorConversationReplyBar)
		replyPreview = findViewById(R.id.connectorConversationReplyPreview)
		replyPreview?.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
		findViewById<View>(R.id.connectorConversationReplyCancel).setOnClickListener {
			if (!sendInFlight) setReplyTarget(null)
		}
		val restoredReplyId = state?.getString(STATE_REPLY_TO_ID)
		if (replySender != null && restoredReplyId != null) {
			val preview = state.getString(STATE_REPLY_PREVIEW).orEmpty()
			state.getString(STATE_REPLY_AUTHOR)?.let { replyAuthors[restoredReplyId] = it }
			setReplyTarget(ConnectorReplyTarget(restoredReplyId, preview))
		} else {
			// A stored draft's reply was selected before the reply views were bound.
			setReplyTarget(replyTarget)
		}
		attachButton = findViewById(R.id.connectorConversationAttachButton)
		attachButton.setOnClickListener { onAttachImageClicked() }
		fileButton = findViewById(R.id.connectorConversationFileButton)
		fileButton.setOnClickListener {
			if (!canSendFile() || sendInFlight || !prepareFilePick()) return@setOnClickListener
			try {
				fileLauncher.launch("*/*")
			} catch (e: RuntimeException) {
				fileUpload.choose(false)
				fileUpload.complete(false)
			}
		}
		fileUpload.status.observe(this) { status ->
			if (status == ConnectorFileUploadState.Status.IDLE) fileQueue.batch = null
			sendInFlight = status == ConnectorFileUploadState.Status.PICKING ||
				status == ConnectorFileUploadState.Status.SENDING
			setComposeEnabled(!sendInFlight)
			if (status == ConnectorFileUploadState.Status.SENT ||
				status == ConnectorFileUploadState.Status.FAILED
			) {
				fileQueue.clearVideo()
				completeFileEcho(status == ConnectorFileUploadState.Status.SENT)
				val batch = fileQueue.batch
				if (status == ConnectorFileUploadState.Status.SENT &&
					batch != null &&
					batch.remaining.hasNext()
				) {
					fileUpload.pick(batch.send)
					onFileChosen(batch.remaining.next())
					return@observe
				}
				showFileResult(status == ConnectorFileUploadState.Status.SENT)
				if (status == ConnectorFileUploadState.Status.SENT) loadMessages(showLoading = false)
				fileUpload.acknowledge()
			}
		}
		updateComposeBarVisibility()
		findViewById<View>(android.R.id.content).setOnDragListener(::onConversationDrag)
		composeText.setOnDragListener(::onConversationDrag)
		imageUpload.status.observe(this) { status ->
			when (status) {
				ConnectorImageUploadState.Status.SENDING -> {
					sendInFlight = true
					setComposeEnabled(false)
				}
				ConnectorImageUploadState.Status.SENT -> {
					completeImageEcho(true)
					onSendCompleted(true, false)
					imageUpload.acknowledge()
				}
				ConnectorImageUploadState.Status.FAILED -> {
					completeImageEcho(false)
					onSendCompleted(false, false)
					imageUpload.acknowledge()
				}
				else -> Unit
			}
		}
		if (missingRestoredCapture) showCaptureError(R.string.connector_take_photo_failed)

		pendingForward = state?.getString(STATE_FORWARD_MESSAGE_ID)?.let {
			it to ForwardFilters(
				state.getString(STATE_FORWARD_QUERY).orEmpty(),
				state.getString(STATE_FORWARD_SERVER),
				if (state.containsKey(STATE_FORWARD_DIRECT)) {
					state.getBoolean(STATE_FORWARD_DIRECT)
				} else {
					null
				},
				state.getBoolean(STATE_FORWARD_ENCRYPTED_ONLY, false),
				state.getBoolean(STATE_FORWARD_SORT_BY_NAME, false),
			)
		}
		takeRetainedDownloads()
		// A restored link dialog needs the alias before the room has loaded again.
		roomAlias = state?.takeIf { it.getString(STATE_ALIAS_ROOM) == threadId }
			?.getString(STATE_ROOM_ALIAS)
		observeIgnores()
		// A restored link dialog may hold an ignored sender's URL, and does not say whose it is.
		val ignorer = connector as? ConnectorUserIgnorer
		if (ignorer != null && ignorer.confirmedIgnored()?.isEmpty() != true) dismissLinkDialogs()
		pendingDownloads = state?.takeIf { it.getString(STATE_DOWNLOADS_ROOM) == threadId }?.let {
			val filter = it.getString(STATE_DOWNLOADS_FILTER) ?: return@let null
			val kindName = it.getString(STATE_DOWNLOADS_KIND)
			DownloadsView(
				filter,
				DownloadedFileKind.values().firstOrNull { kind -> kind.name == kindName }
					?: DownloadedFileKind.ALL,
				it.getBoolean(STATE_DOWNLOADS_LARGEST),
			)
		}
		pendingCopy = state?.takeIf { it.getString(STATE_COPY_ROOM) == threadId }
			?.getStringArrayList(STATE_COPY_IDS)
		pinnedRestore = state?.getString(STATE_PINNED_ROOM) == threadId
		loadMessages(isInitialOpen = true)
		refreshRoomMutedState()
		if (state?.getString(STATE_MEMBERS_ROOM) == threadId) {
			val status = state.getString(STATE_MEMBERS_STATUS)
				?.let { name -> MemberStatusFilter.values().firstOrNull { it.name == name } }
				?: MemberStatusFilter.ALL
			val query = state.getString(STATE_MEMBERS_FILTER).orEmpty()
			showRoomMembers(query, status, state.getString(STATE_MEMBERS_SERVER))
		}
	}

	private var decryptionRetryGeneration = 0

	private fun configureDecryptionRetry() {
		val generation = ++decryptionRetryGeneration
		val retry = connector as? org.briarproject.briar.api.connector.ConnectorDecryptionRetry
		adapter.onDecryptClicked = if (retry == null) {
			null
		} else {
			{ item ->
				val sessionId = item.decryptionSessionId
				val requestedThread = threadId
				if (sessionId != null && item.connectorThreadId == requestedThread) {
					fun showResult(accepted: Boolean) {
						if (!isFinishing &&
							!isDestroyed &&
							threadId == requestedThread &&
							generation == decryptionRetryGeneration &&
							connector === retry
						) {
							Toast.makeText(
								this,
								if (accepted) {
									R.string.connector_decrypt_requested
								} else {
									R.string.connector_decrypt_unavailable
								},
								Toast.LENGTH_SHORT,
							).show()
						}
					}

					try {
						ioExecutor.execute {
							val accepted = try {
								retry.retryDecryption(requestedThread, sessionId)
							} catch (_: RuntimeException) {
								false
							}
							runOnUiThread { showResult(accepted) }
						}
					} catch (_: RuntimeException) {
						showResult(false)
					}
				}
			}
		}
	}

	override fun onNewIntent(newIntent: Intent) {
		super.onNewIntent(newIntent)
		if (finishIfAccountCleared()) return
		val newThreadId = newIntent.getStringExtra(THREAD_ID) ?: ""
		val newSourceId = newIntent.getStringExtra(SOURCE_ID)
		val switching = newSourceId != connector?.source?.id || newThreadId != threadId
		if (switching) saveDraft()
		if (switching) pendingUnsent.clear()
		if (newSourceId != draftSource) {
			sourceClear = ConnectorDraftStore.lastClear(newSourceId)
			accountGeneration = ConnectorDraftStore.generation(this, newSourceId)
		}
		intent = newIntent
		if (switching) {
			roomGeneration++
			sendResultSnackbar?.dismiss()
			sendResultSnackbar = null
			pendingImageEchoId = null
			activeImageSourceDialog?.dismiss()
			activeImageSourceDialog = null
			activePinRoomDialog?.dismiss()
			activePinRoomDialog = null
			if (::imageUpload.isInitialized) imageUpload.resetForRoomSwitch()
			fileQueue.clearVideo()
			fileQueue.generation++
			fileQueue.batch = null
			pendingFileEchoId = null
			fileUpload.discard()
			fileUpload.choose(false)
			discardUnconfirmedAttachment()
			setReplyTarget(null)
			sendInFlight = false
			stopRoomObserver()
			stopTypingObserver()
			dayPicker?.dismiss()
			dayPicker = null
			lastMentionId = null
			activeMembersDialog?.dismiss()
			activeMembersDialog = null
			dismissPinnedMessages()
			dropPinActions()
			dropRoomSuccessor()
			resetMentionSuggest()
			activePollDialog?.dismiss()
			activeReactionSendersDialog?.dismiss()
			activeReactionSendersDialog = null
			activeForwardDialog?.dismiss()
			activeForwardDialog = null
			pendingForward = null
			forwardLookup = null
			forwardFailedSnackbar?.dismiss()
			forwardFailedSnackbar = null
			editFailedSnackbar?.dismiss()
			editFailedSnackbar = null
			deleteFailedSnackbar?.dismiss()
			deleteFailedSnackbar = null
			reactionFailedSnackbar?.dismiss()
			reactionFailedSnackbar = null
			resetActiveDownloads()
			dismissDownloadFailedSnackbar()
			activeDownloadNoticeDialog?.dismiss()
			activeDownloadNoticeDialog = null
			activeDownloadedFilesDialog?.dismiss()
			activeDownloadedFilesDialog = null
			pendingDownloads = null
			dismissCopySeveral()
			restoredRows = emptyList()
			replyAuthors.clear()
			activeDiscardDraftDialog?.dismiss()
			activeDiscardDraftDialog = null
			resetRoomMuteState()
			renamableRoomId = null
			activeRenameDialog?.dismiss()
			activeTopicDialog?.dismiss()
			closeFind()
			synchronized(unreadAnchorLock) {
				loadOwner.invalidate()
				unreadCaptured = false
				unreadAnchorId = null
			}
			olderGeneration++
			olderLoading = false
			olderReachedStart = false
			olderRows = emptyList()
			unfilteredRows = emptyList()
			replyParentNotice?.dismiss()
			pendingReplyJump = null
			threadId = newThreadId
			roomAlias = null
			headerDetails = null
			supportActionBar?.subtitle = null
			bindRoomDetails(null, null, roomId = "")
			connector = connectorRegistry.connectors.firstOrNull { it.source.id == newSourceId }
			observeIgnores()
			restoreDraft(null)
			applyExactTimesChoice()
			configureDecryptionRetry()
			textSender = connector as? ConnectorTextSender
			replySender = (connector as? ConnectorReplySender)?.takeIf { textSender != null }
			adapter.onReplyClicked = if (replySender != null) ::onReplyClicked else null
			reactionSender = connector as? ConnectorReactionSender
			reactionRemover = connector as? ConnectorReactionRemover
			adapter.onReactClicked =
				if (reactionSender != null || reactionRemover != null) ::onReactClicked else null
			bindReactionChipActions()
			bindPollVoteAction()
			adapter.editsOwnText = connector is ConnectorMessageEditor
			if (connector?.source?.id == ConnectorSources.MATRIX_ID && textSender != null) {
				adapter.onForwardClicked = ::onForwardMessageClicked
			} else {
				adapter.onForwardClicked = null
			}
			adapter.onSaveCopyClicked =
				if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onSaveCopyClicked else null
			adapter.onCopyQuoteClicked =
				if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onCopyQuoteClicked else null
			adapter.onCopyFileNameClicked =
				if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onCopyFileNameClicked else null
			adapter.onShareTextClicked =
				if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onShareTextClicked else null
			adapter.onShareFileClicked =
				if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onShareFileClicked else null
			adapter.onCopyMessageLinkClicked =
				if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onCopyMessageLinkClicked else null
			bindDirectChatAction()
			bindShowSenderMemberAction()
			bindReportAction()
			adapter.onFindFromSenderClicked =
				if (connector?.source?.id == ConnectorSources.MATRIX_ID) ::onFindFromSenderClicked else null
			imageSender = connector as? ConnectorImageSender
			fileSender = connector as? ConnectorFileSender
			readMarker = connector as? ConnectorReadMarker
			sourceName = connector?.source?.displayName
				?: getString(R.string.connector_conversation_label)
			threadTitle = newIntent.getStringExtra(THREAD_TITLE)
			val title = titleText(
				threadTitle,
				getString(R.string.connector_conversation_title, sourceName),
			)
			supportActionBar?.title = title
			retryOwner.invalidate()
			unseenMessageIds.clear()
			updateComposeBarVisibility()
			if (::composeText.isInitialized) setComposeEnabled(!sendInFlight)
			submitMessageState(ConnectorConversationMessageListState())
			loadMessages(isInitialOpen = true)
			invalidateOptionsMenu()
			refreshRoomMutedState()
			if (observersStarted) {
				startRoomObserver()
				startTypingObserver()
			}
		}
	}

	private fun applyExactTimesChoice() {
		// Default preferences are cleared when the account is deleted.
		adapter.showExactTimes = connector?.source?.id == ConnectorSources.MATRIX_ID &&
			PreferenceManager.getDefaultSharedPreferences(this).getBoolean(PREF_EXACT_TIMES, false)
	}

	private var jumpToDayItem: MenuItem? = null
	private var jumpToUnreadItem: MenuItem? = null
	private var jumpToMentionItem: MenuItem? = null
	private var downloadedFilesItem: MenuItem? = null
	private var exactTimesItem: MenuItem? = null
	private var quickMuteItem: MenuItem? = null
	private var dayPicker: DatePickerDialog? = null
	private var lastMentionId: String? = null
	internal var activeDownloadedFilesDialog: AlertDialog? = null
	private var discardDraftItem: MenuItem? = null
	internal var activeDiscardDraftDialog: AlertDialog? = null
	private var pinnedMessagesItem: MenuItem? = null
	internal var activePinnedDialog: AlertDialog? = null
	private var pinnedShown = emptyList<ConnectorConversationMessageItem>()
	private var pinnedRequested = false
	private var pinnedRestore = false
	private var pinnedGeneration = 0
	private var pinAccess:
		Pair<ConnectorPinnedMessages.PreparedPinned, ConnectorPinnedMessages.PinState>? =
		null
	private var pinReadGeneration = 0
	private var successorGeneration = 0
	private var successorOpenGeneration = 0
	private val pinWrites = HashSet<String>()
	internal var activePinMessageDialog: AlertDialog? = null
	private var pinRoomItem: MenuItem? = null
	internal var activePinRoomDialog: AlertDialog? = null

	override fun onCreateOptionsMenu(menu: Menu): Boolean {
		menuInflater.inflate(R.menu.connector_conversation_actions, menu)
		jumpToDayItem = menu.add(R.string.connector_jump_to_day).setOnMenuItemClickListener {
			dayPicker = loadedDayPicker(this, { adapter.currentList }) { list.scrollToPosition(it) }
			dayPicker?.show()
			true
		}
		jumpToUnreadItem = menu.add(R.string.connector_jump_to_first_unread).setOnMenuItemClickListener {
			val divider = adapter.currentList.indexOf(ConnectorConversationRow.NewMessages)
			if (divider >= 0) layoutManager.scrollToPositionWithOffset(divider, 0)
			true
		}
		jumpToMentionItem = menu.add(R.string.connector_jump_to_mention).setOnMenuItemClickListener {
			jumpToNextMention()
			true
		}
		copySeveralItem = menu.add(R.string.matrix_copy_several)
			.setOnMenuItemClickListener {
				showCopySeveral()
				true
			}
		downloadedFilesItem = menu.add(R.string.connector_downloaded_files)
			.setOnMenuItemClickListener {
				showDownloadedFiles()
				true
			}
		pinnedMessagesItem = menu.add(R.string.matrix_pinned_messages).setOnMenuItemClickListener {
			showPinnedMessages()
			true
		}
		exactTimesItem = menu.add(R.string.connector_show_exact_times)
			.setCheckable(true)
			.setOnMenuItemClickListener {
				adapter.showExactTimes = !adapter.showExactTimes
				it.isChecked = adapter.showExactTimes
				PreferenceManager.getDefaultSharedPreferences(this).edit()
					.putBoolean(PREF_EXACT_TIMES, adapter.showExactTimes)
					.apply()
				true
			}
		quickMuteItem = menu.add(R.string.connector_room_mute)
			.setOnMenuItemClickListener {
				toggleQuickRoomMute()
				true
			}
		discardDraftItem = menu.add(R.string.connector_discard_draft)
			.setOnMenuItemClickListener {
				confirmDiscardDraft()
				true
			}
		pinRoomItem = menu.add(R.string.connector_pin_room)
			.setOnMenuItemClickListener {
				confirmPinRoom()
				true
			}
		return super.onCreateOptionsMenu(menu)
	}

	private fun canPinRoom(): Boolean = connector?.source?.id == ConnectorSources.MATRIX_ID &&
		connector?.isEnabled() == true &&
		connector?.isAuthorized() == true &&
		hasValidThreadId(threadId)

	private fun confirmPinRoom() {
		// A menu left open across a room switch or sign-out must not pin a stale room.
		if (!canPinRoom()) return
		val room = threadId
		val name = topicSubtitle(threadTitle) ?: room
		activePinRoomDialog?.dismiss()
		activePinRoomDialog = MaterialAlertDialogBuilder(this, R.style.BriarDialogTheme)
			.setTitle(R.string.connector_pin_room)
			.setMessage(getString(R.string.connector_pin_room_message, name))
			.setPositiveButton(R.string.connector_pin_room_confirm) { _, _ ->
				if (threadId == room &&
					canPinRoom() &&
					!ConnectorRoomShortcut.request(this, room, name)
				) {
					Toast.makeText(this, R.string.connector_pin_room_failed, Toast.LENGTH_LONG).show()
				}
			}
			.setNegativeButton(R.string.cancel, null)
			.show()
	}

	private fun canDiscardDraft(): Boolean = connector?.source?.id == ConnectorSources.MATRIX_ID &&
		hasValidThreadId(threadId) &&
		!sendInFlight &&
		::composeText.isInitialized &&
		composeText.length() > 0

	private fun updateDiscardDraftItem() {
		discardDraftItem?.isVisible = canDiscardDraft()
	}

	private fun confirmDiscardDraft() {
		if (!canDiscardDraft() ||
			isFinishing ||
			isDestroyed ||
			activeDiscardDraftDialog?.isShowing == true
		) {
			return
		}
		// Room switches dismiss this dialog, so confirming only affects the room it was opened in.
		activeDiscardDraftDialog = AlertDialog.Builder(this, R.style.BriarDialogTheme)
			.setTitle(R.string.connector_discard_draft_title)
			.setMessage(R.string.connector_discard_draft_message)
			.setPositiveButton(R.string.connector_discard_draft_confirm) { _, _ ->
				if (canDiscardDraft()) {
					setReplyTarget(null)
					composeText.setText("")
					saveDraft()
					updateDiscardDraftItem()
				}
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	internal fun jumpToNextMention(
		rows: List<ConnectorConversationRow> = adapter.currentList,
		scrollTo: (Int) -> Unit = { if (::list.isInitialized) list.scrollToPosition(it) },
	): LoadedMentionTarget? {
		if (isFinishing || isDestroyed || connector?.source?.id != ConnectorSources.MATRIX_ID) {
			return null
		}
		val target = nextLoadedMention(rows, lastMentionId)
		if (target == null) {
			lastMentionId = null
			Toast.makeText(this, R.string.connector_no_loaded_mentions, Toast.LENGTH_SHORT).show()
			return null
		}
		lastMentionId = target.stableId
		scrollTo(target.rowIndex)
		if (target.wrapped) {
			Toast.makeText(this, R.string.connector_jump_to_mention_wrapped, Toast.LENGTH_SHORT)
				.show()
		}
		return target
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		saveAccountGeneration(outState)
		val stateToSave =
			layoutManagerStateToSave(layoutManagerState, layoutManager.onSaveInstanceState())
		outState.putParcelable(STATE_LAYOUT_MANAGER, stateToSave)
		imageUpload.saveInstanceState(outState)
		outState.putString(STATE_ALIAS_ROOM, threadId)
		outState.putString(STATE_ROOM_ALIAS, roomAlias)
		outState.putStringArrayList(STATE_UNSEEN_MESSAGES, ArrayList(unseenMessageIds))
		val findVisible = findBar.visibility == View.VISIBLE
		outState.putBoolean(STATE_FIND_VISIBLE, findVisible)
		if (findVisible && findDateRange.isActive) {
			outState.putIntArray(STATE_FIND_DATE_RANGE, findDateRange.toStateArray())
		}
		outState.putBoolean(STATE_UNREAD_CAPTURED, unreadCaptured)
		outState.putString(STATE_UNREAD_ANCHOR, unreadAnchorId)
		outState.putString(STATE_LAST_MENTION_ID, lastMentionId)
		if (activePinnedDialog != null || pinnedRequested || pinnedRestore) {
			outState.putString(STATE_PINNED_ROOM, threadId)
		}
		activeMembersDialog?.takeIf { it.isShowing && membersSessionValid?.invoke() == true }?.let {
			outState.putString(STATE_MEMBERS_ROOM, threadId)
			val membersView = MemberListView.findIn(it)
			outState.putString(STATE_MEMBERS_FILTER, membersView?.filter?.text?.toString())
			outState.putString(STATE_MEMBERS_STATUS, membersView?.statusFilter?.name)
			outState.putString(STATE_MEMBERS_SERVER, membersView?.serverFilter)
		}
		// Only the list has a filter field, so a Remove all confirmation is not reopened.
		val openHeader = activeDownloadedFilesDialog?.takeIf { it.isShowing }
			?.findViewById<EditText>(android.R.id.edit)?.tag as? DownloadedFilesHeader
		(openHeader?.shownView() ?: pendingDownloads)?.let {
			outState.putString(STATE_DOWNLOADS_ROOM, threadId)
			outState.putString(STATE_DOWNLOADS_FILTER, it.filter)
			outState.putString(STATE_DOWNLOADS_KIND, it.kind.name)
			outState.putBoolean(STATE_DOWNLOADS_LARGEST, it.largestFirst)
		}
		val copying = if (activeCopyDialog?.isShowing == true) copySelection else pendingCopy
		copying?.let {
			outState.putString(STATE_COPY_ROOM, threadId)
			outState.putStringArrayList(STATE_COPY_IDS, ArrayList(it))
		}
		// Only the source message and filters survive, never a chosen target or confirmation.
		val openForward = activeForwardDialog?.takeIf { it.isShowing }
		val forward = if (openForward == null) {
			forwardLookup ?: pendingForward
		} else {
			forwardMessageId?.let {
				it to (ConnectorForwardTargetPicker.currentFilters(openForward) ?: forwardFilters)
			}
		}
		forward?.let { (messageId, filters) ->
			outState.putString(STATE_FORWARD_MESSAGE_ID, messageId)
			outState.putString(STATE_FORWARD_QUERY, filters.query)
			outState.putString(STATE_FORWARD_SERVER, filters.server)
			filters.direct?.let { outState.putBoolean(STATE_FORWARD_DIRECT, it) }
			outState.putBoolean(STATE_FORWARD_ENCRYPTED_ONLY, filters.encryptedOnly)
			outState.putBoolean(STATE_FORWARD_SORT_BY_NAME, filters.sortByName)
		}
		replyTarget?.let {
			outState.putString(STATE_REPLY_TO_ID, it.messageId)
			outState.putString(STATE_REPLY_PREVIEW, it.preview)
			outState.putString(STATE_REPLY_AUTHOR, replyAuthors[it.messageId])
		}
	}

	override fun onRestoreInstanceState(savedInstanceState: Bundle) {
		// View state can be older than the stored draft, and the watcher saves over the draft.
		val sourceId = draftSource
		val draft = ConnectorDraftStore.getDraft(sourceId, threadId)
		val reply = ConnectorDraftStore.getReply(sourceId, threadId)
		withoutMentionSuggest { super.onRestoreInstanceState(savedInstanceState) }
		layoutManagerState = savedInstanceState.getParcelable(STATE_LAYOUT_MANAGER)
		if (draft != null && draft != composeText.text?.toString()) {
			setReplyTarget(reply)
			saveCurrentDraft(draft, reply)
			restoreDraft(null)
		}
	}

	override fun onStart() {
		super.onStart()
		if (::imageUpload.isInitialized) imageUpload.onActivityStarted()
		observersStarted = true
		list.startPeriodicUpdate(REFRESH_INTERVAL_MS, automaticRefresh)
		startRoomObserver()
		startTypingObserver()
	}

	internal fun resetActiveDownloads() {
		if (activeDownloads.isNotEmpty()) {
			var updated = messageState
			for (echoId in activeDownloads.keys) {
				updated = updated.updateDownloadState(echoId, ConnectorDownloadState.IDLE, null)
			}
			activeDownloads.values.forEach { it.set(true) }
			activeDownloads.clear()
			submitMessageState(updated)
		}
	}

	override fun onStop() {
		observersStarted = false
		markBackgrounded()
		stopRoomObserver()
		stopTypingObserver()
		list.stopPeriodicUpdate()
		resetActiveDownloads()
		super.onStop()
	}

	internal fun markBackgrounded() {
		refreshOnForegroundReturn = true
	}

	internal fun consumeForegroundReturn(): Boolean =
		refreshOnForegroundReturn.also { refreshOnForegroundReturn = false }

	override fun onResume() {
		super.onResume()
		composerResumed = true
		reloadOnResume()
	}

	internal fun reloadOnResume() {
		if (finishIfAccountCleared()) return
		showRestoredDraft()
		val returningFromBackground = consumeForegroundReturn()
		if (connector?.isSessionExpired() == false &&
			(returningFromBackground || messageState.visibleStatusText != null)
		) {
			// The room observer swallows its initial diff, so history that arrived while
			// stopped is only picked up by an explicit reload on foreground return.
			loadMessages(showLoading = false)
			if (returningFromBackground) refreshRoomMutedState()
		}
	}

	override fun onPause() {
		composerResumed = false
		typing?.stop()
		hideMentionSuggestions()
		saveDraft()
		super.onPause()
	}

	/** Fills an idle composer that is empty or shows the [replaced] draft (MX-277). */
	private fun showRestoredDraft(replaced: String? = null) {
		if (!::composeText.isInitialized || sendInFlight) return
		val sourceId = draftSource
		val own = ConnectorDraftStore.getDraft(sourceId, threadId)
		val shown = composeText.text?.toString().orEmpty()
		if (shown.isEmpty() || (own != null && shown == replaced)) restoreDraft(null)
	}

	private fun mergeUnsent(unsent: ConnectorDraftStore.Unsent) {
		if (!::composeText.isInitialized) return
		if (composeText.length() == 0) return restoreDraft(null)
		if (unsent.reply != null && replyTarget == null) setReplyTarget(unsent.reply)
		withoutMentionSuggest {
			if (unsent.first) {
				composeText.text?.insert(0, "${unsent.text}\n")
			} else {
				composeText.append("\n${unsent.text}")
			}
		}
	}

	internal fun restoreDraft(state: Bundle?) {
		if (accountCleared()) return
		ConnectorDraftStore.addRestoreListener(draftRestoreListener)
		ConnectorDraftStore.mergeListeners.add(unsentListener)
		if (state == null && ::composeText.isInitialized) {
			val sourceId = draftSource
			// Read before replacing the text, since the watcher saves even an empty edit.
			val draft = ConnectorDraftStore.getDraft(sourceId, threadId).orEmpty()
			val reply = ConnectorDraftStore.getReply(sourceId, threadId)
			// Restored text brings its reply; an empty composer otherwise keeps its selection.
			if (draft.isNotEmpty() && (reply != null || composeText.length() > 0)) {
				setReplyTarget(reply)
			}
			withoutMentionSuggest {
				composeText.setText(draft)
				composeText.setSelection(composeText.length())
			}
		}
	}

	internal fun saveDraft() {
		if (::composeText.isInitialized && !sendInFlight) {
			saveCurrentDraft(composeText.text?.toString(), replyTarget)
		}
	}

	// Account cleanup runs on the setup executor. Keep the check and both writes atomic.
	private fun saveCurrentDraft(text: String?, reply: ConnectorReplyTarget?) {
		synchronized(ConnectorDraftStore) {
			if (accountCleared()) return
			ConnectorDraftStore.setDraft(draftSource, threadId, text)
			ConnectorDraftStore.setReply(draftSource, threadId, reply)
		}
	}

	override fun onWindowFocusChanged(hasFocus: Boolean) {
		super.onWindowFocusChanged(hasFocus)
		if (!hasFocus) typing?.stop()
	}

	override fun onPrepareOptionsMenu(menu: Menu): Boolean {
		menu.findItem(R.id.action_share_connector_room)?.isVisible =
			connector?.source?.id == ConnectorSources.MATRIX_ID &&
			hasValidThreadId(threadId)
		menu.findItem(R.id.action_leave_connector_room)?.apply {
			isVisible = canLeaveRoom()
			isEnabled = canLeaveRoom() && !leavePending
		}
		menu.findItem(R.id.action_rename_connector_room)?.apply {
			isVisible = canRenameRoom()
			isEnabled = !roomRename.pending
		}
		menu.findItem(R.id.action_mark_unread_connector_conversation)?.apply {
			isVisible = canMarkUnread()
			isEnabled = !unreadPending
		}
		menu.findItem(R.id.action_connector_room_members)?.isVisible = canViewRoomMembers()
		menu.findItem(R.id.action_connector_notifications)?.isVisible =
			connector is org.briarproject.briar.api.connector.ConnectorRoomNotifications &&
			connector?.isAuthorized() == true
		menu.findItem(R.id.action_refresh_connector_conversation)?.isVisible =
			shouldShowManualRefreshAction(
				connector?.isEnabled() == true,
				threadId,
				messageState,
			)
		menu.findItem(R.id.action_find_connector_conversation)?.isVisible =
			shouldShowFindAction(connector?.source?.id)
		menu.findItem(R.id.action_load_earlier_connector_conversation)?.apply {
			isVisible = connector?.source?.id == ConnectorSources.MATRIX_ID &&
				connector is ConnectorOlderMessageLoader
			isEnabled = canLoadOlder()
		}
		jumpToDayItem?.isVisible = connector?.source?.id == ConnectorSources.MATRIX_ID &&
			messageState.messages.any { it.dateMillis > 0 }
		jumpToUnreadItem?.isVisible = connector?.source?.id == ConnectorSources.MATRIX_ID &&
			messageState.messages.any { it.stableId == unreadAnchorId }
		jumpToMentionItem?.isVisible = connector?.source?.id == ConnectorSources.MATRIX_ID &&
			messageState.messages.any(::isLoadedMention)
		copySeveralItem?.isVisible = connector?.source?.id == ConnectorSources.MATRIX_ID &&
			messageState.messages.any { canCopyInBatch(it, threadId) }
		downloadedFilesItem?.isVisible = connector?.source?.id == ConnectorSources.MATRIX_ID &&
			connector?.isEnabled() == true &&
			hasValidThreadId(threadId) &&
			loadedDownloadedFiles(messageState.messages, threadId).isNotEmpty()
		pinnedMessagesItem?.isVisible = canListPinnedMessages()
		exactTimesItem?.isVisible = connector?.source?.id == ConnectorSources.MATRIX_ID
		exactTimesItem?.isChecked = adapter.showExactTimes
		updateDiscardDraftItem()
		pinRoomItem?.isVisible = canPinRoom() && ConnectorRoomShortcut.isSupported(this)
		val canQuickMute = canQuickMuteRoom()
		if (!canQuickMute) {
			roomMutedState = null
		} else if (quickMuteItem != null &&
			roomMutedState == null &&
			!roomMuteReadPending &&
			!roomMuteWritePending
		) {
			refreshRoomMutedState()
		}
		val confirmedMuted = if (canQuickMute) roomMutedState else null
		quickMuteItem?.apply {
			isVisible = confirmedMuted != null
			isEnabled = confirmedMuted != null && !roomMuteWritePending
			if (confirmedMuted != null) {
				val label = if (confirmedMuted) R.string.connector_room_unmute else R.string.connector_room_mute
				setTitle(label)
			}
		}
		return super.onPrepareOptionsMenu(menu)
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean {
		val itemId = item.itemId
		if (itemId == R.id.action_share_connector_room &&
			connector?.source?.id == ConnectorSources.MATRIX_ID &&
			hasValidThreadId(threadId)
		) {
			try {
				startActivity(Intent.createChooser(roomShareIntent(threadId, roomAlias), null))
			} catch (e: ActivityNotFoundException) {
				BriarSnackbarBuilder()
					.make(list, R.string.error_start_activity, Snackbar.LENGTH_SHORT)
					.show()
			}
			return true
		}
		if (itemId == R.id.action_connector_room_members) {
			showRoomMembers()
			return true
		}
		if (itemId == R.id.action_connector_notifications) {
			showRoomNotifications()
			return true
		}
		if (itemId == R.id.action_leave_connector_room) {
			confirmLeaveRoom()
			return true
		}
		if (itemId == R.id.action_rename_connector_room) {
			roomRename.baseline = storedRoomName
			showRoomRename(storedRoomName)
			return true
		}
		if (itemId == R.id.action_mark_unread_connector_conversation) {
			markUnreadAndClose()
			return true
		}
		if (itemId == R.id.action_load_earlier_connector_conversation) {
			loadEarlier()
			return true
		}
		if (itemId == android.R.id.home) {
			// Up still leaves the conversation even while the find bar is open.
			findBackCallback.isEnabled = false
			onBackPressed()
			return true
		} else if (isManualRefreshAction(itemId)) {
			retryRefresh()
			return true
		} else if (isFindAction(itemId)) {
			toggleFind()
			return true
		}
		return super.onOptionsItemSelected(item)
	}

	private fun canListPinnedMessages(): Boolean = connector is ConnectorPinnedMessages &&
		connector?.source?.id == ConnectorSources.MATRIX_ID &&
		connector?.isAuthorized() == true &&
		hasValidThreadId(threadId)

	/** Reads the pinned IDs off the main thread, then lists the ones that are already loaded. */
	internal fun showPinnedMessages() {
		val owner = connector ?: return
		if (!canListPinnedMessages() || pinnedRequested || activePinnedDialog != null) return
		val room = threadId
		val prepared = (owner as ConnectorPinnedMessages).preparePinnedMessages(room) ?: return
		val generation = ++pinnedGeneration
		pinnedRequested = true
		fun finish(ids: List<String>?) = runOnUiThread {
			if (generation != pinnedGeneration || isDestroyed) return@runOnUiThread
			pinnedRequested = false
			if (connector !== owner || threadId != room || !prepared.isCurrent()) {
				return@runOnUiThread
			}
			when {
				ids == null -> showPinnedToast(R.string.matrix_pinned_unavailable)
				else -> showPinnedDialog(ids, prepared)
			}
		}
		try {
			ioExecutor.execute {
				finish(runCatching { prepared.pinnedMessageIds() }.getOrNull())
			}
		} catch (_: RuntimeException) {
			finish(null)
		}
	}

	private fun showPinnedDialog(
		ids: List<String>,
		prepared: ConnectorPinnedMessages.PreparedPinned,
	) {
		val owner = connector
		val room = threadId
		fun mine(item: ConnectorConversationMessageItem) = item.localEchoStatus == null &&
			item.connectorSource == owner?.source &&
			item.connectorThreadId == room &&
			item.type.isMessage
		val shown = messageState.messages.filter(::mine).associateBy { it.connectorMessageId }
		// Loaded rows that the ignore list hides are neither listed nor counted as not loaded.
		val loaded = unfilteredRows.filter(::mine).map { it.connectorMessageId }.toHashSet()
		val listed = ids.mapNotNull { shown[it] }
		val rows = listed.take(MAX_PINNED_ROWS)
		val notLoaded = ids.count { it !in shown && it !in loaded }
		val notListed = listed.size - rows.size
		val notes = listOfNotNull(
			notListed.takeIf { it > 0 }?.let {
				resources.getQuantityString(R.plurals.matrix_pinned_not_listed, it, it)
			},
			notLoaded.takeIf { it > 0 }?.let {
				resources.getQuantityString(R.plurals.matrix_pinned_not_loaded, it, it)
			},
		)
		val labels = rows.map(::formatPinnedLabel) + notes
		val builder = AlertDialog.Builder(this, R.style.BriarDialogTheme)
			.setTitle(R.string.matrix_pinned_messages)
			.setNegativeButton(R.string.close, null)
		if (labels.isEmpty()) {
			builder.setMessage(R.string.matrix_pinned_none)
		} else {
			val adapter = object : ArrayAdapter<String>(
				builder.context,
				android.R.layout.simple_list_item_1,
				labels,
			) {
				override fun areAllItemsEnabled() = false
				override fun isEnabled(position: Int) = position < rows.size
			}
			builder.setAdapter(adapter) { _, i ->
				val row = rows.getOrNull(i) ?: return@setAdapter
				if (connector === owner && threadId == room && prepared.isCurrent()) {
					jumpToPinned(row.connectorMessageId)
				}
			}
		}
		val dialog = builder.create()
		dialog.setOnDismissListener {
			if (activePinnedDialog === dialog) activePinnedDialog = null
		}
		pinnedShown = rows
		activePinnedDialog = dialog
		dialog.show()
	}

	private fun formatPinnedLabel(item: ConnectorConversationMessageItem): String {
		val bidi = BidiFormatter.getInstance()
		val raw = if (item.isOutgoing) getString(R.string.you) else normalizeHeaderText(item.sender)
		val sender = (raw ?: normalizeHeaderText(item.senderId))
			?.let { bidi.unicodeWrap(boundFindText(it, 40)) }
		val body = when (item.type) {
			ConnectorMessageType.DELETED -> getString(R.string.connector_message_deleted)
			ConnectorMessageType.UNDECRYPTABLE -> getString(R.string.connector_message_undecryptable)
			ConnectorMessageType.PHOTO -> getString(R.string.connector_message_photo)
			ConnectorMessageType.STICKER -> getString(R.string.connector_message_sticker)
			ConnectorMessageType.FILE -> downloadedFileName(item)
			ConnectorMessageType.POLL -> item.text.takeIf { it.isNotBlank() }
				?.let { getString(R.string.connector_message_poll_row, it) }
				?: getString(R.string.connector_message_poll)
			else -> item.withLocationLabel(resources).text
		}
		val excerpt = bidi.unicodeWrap(boundFindExcerpt(body, null))
		return listOfNotNull(sender, excerpt).joinToString("\n")
	}

	private fun jumpToPinned(messageId: String) {
		val index = adapter.currentList.indexOfFirst {
			(it as? ConnectorConversationRow.Message)?.item?.connectorMessageId == messageId
		}
		if (index >= 0) {
			layoutManager.scrollToPositionWithOffset(index, 0)
		} else {
			showPinnedToast(R.string.matrix_pinned_gone)
		}
	}

	private fun showPinnedToast(message: Int) =
		Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

	/** Drops an open list and any read in flight. */
	private fun dismissPinnedMessages() {
		pinnedGeneration++
		pinnedRequested = false
		pinnedRestore = false
		activePinnedDialog?.dismiss()
		activePinnedDialog = null
	}

	/** Re-reads permission and pins off the main thread; the latest read wins. */
	private fun refreshPinAccess() {
		val owner = connector
		if (owner !is ConnectorPinnedMessages || !canListPinnedMessages()) return dropPinActions()
		val prepared = owner.preparePinnedMessages(threadId) ?: return dropPinActions()
		val room = threadId
		val generation = ++pinReadGeneration
		fun finish(state: ConnectorPinnedMessages.PinState?) = runOnUiThread {
			if (generation != pinReadGeneration || isDestroyed) return@runOnUiThread
			pinAccess = state
				?.takeIf { connector === owner && threadId == room && prepared.isCurrent() }
				?.let { prepared to it }
		}
		try {
			ioExecutor.execute { finish(runCatching { prepared.pinState() }.getOrNull()) }
		} catch (_: RuntimeException) {
			finish(null)
		}
	}

	/** Reads the replacement off the main thread. [open] acts on what that fresh read says. */
	private fun refreshRoomSuccessor(open: Boolean = false) {
		val owner = connector
		val room = threadId
		val prepared = (owner as? ConnectorRoomSuccessor)?.prepareRoomSuccessor(room)
			?: return hideRoomSuccessor()
		val generation = ++successorGeneration
		// Counted apart, so that a timeline refresh does not discard a tap still being read.
		val openGeneration = if (open) ++successorOpenGeneration else 0
		fun finish(successor: ConnectorRoomSuccessor.Successor?) = runOnUiThread {
			val latest = generation == successorGeneration
			val opening = open && openGeneration == successorOpenGeneration
			if (!latest && !opening || isDestroyed) return@runOnUiThread
			if (connector !== owner || threadId != room || !prepared.isCurrent()) {
				return@runOnUiThread hideRoomSuccessor()
			}
			if (latest) showRoomSuccessor(successor?.takeIf { it.roomId != room })
			// A late result must not start an activity over whatever replaced this one.
			if (opening && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
				successor?.let(::openRoomSuccessor)
			}
		}
		try {
			ioExecutor.execute { finish(runCatching { prepared.successor() }.getOrNull()) }
		} catch (_: RuntimeException) {
			finish(null)
		}
	}

	private fun showRoomSuccessor(successor: ConnectorRoomSuccessor.Successor?) {
		if (successor == null) return hideRoomSuccessor()
		val openable = isOpenableSuccessor(successor)
		findViewById<View>(R.id.connectorConversationSuccessorBar).visibility = View.VISIBLE
		findViewById<TextView>(R.id.connectorConversationSuccessorText).setText(
			if (openable) {
				R.string.matrix_room_replaced
			} else {
				R.string.matrix_room_replaced_unavailable
			},
		)
		findViewById<Button>(R.id.connectorConversationSuccessorAction).apply {
			visibility = if (openable) View.VISIBLE else View.GONE
			setText(
				if (successor.joined) {
					R.string.matrix_room_replaced_open
				} else {
					R.string.matrix_join_room
				},
			)
			setOnClickListener { refreshRoomSuccessor(open = true) }
		}
	}

	/** Joining needs a server name, which newer room IDs lack. Opening a joined room does not. */
	private fun isOpenableSuccessor(successor: ConnectorRoomSuccessor.Successor): Boolean {
		val id = successor.roomId
		return id.length <= 255 &&
			id.length > 1 &&
			id.startsWith('!') &&
			isSafeText(id) &&
			id.none(Char::isWhitespace) &&
			(successor.joined || isRoomJoinDestination(id))
	}

	private fun openRoomSuccessor(successor: ConnectorRoomSuccessor.Successor) {
		val sourceId = connector?.source?.id ?: return
		if (!isOpenableSuccessor(successor)) return
		startActivity(
			if (successor.joined) {
				ConnectorConversationActivity.intent(this, sourceId, successor.roomId)
			} else {
				// Setup only fills in the ID; joining still takes a tap and a confirmation.
				MatrixSetupActivity.identifierIntent(this, successor.roomId)
			},
		)
	}

	/** For a room switch or session loss, which also cancel a pending open. */
	private fun dropRoomSuccessor() {
		successorOpenGeneration++
		hideRoomSuccessor()
	}

	private fun hideRoomSuccessor() {
		successorGeneration++
		findViewById<View>(R.id.connectorConversationSuccessorBar)?.visibility = View.GONE
	}

	private fun dropPinActions() {
		pinReadGeneration++
		pinAccess = null
		activePinMessageDialog?.dismiss()
		activePinMessageDialog = null
	}

	/** True offers Pin, false offers Unpin. A deleted message can only be unpinned. */
	private fun pinChoice(item: ConnectorConversationMessageItem): Boolean? {
		val (prepared, state) = pinAccess ?: return null
		val id = item.connectorMessageId
		if (!state.canPin ||
			!prepared.isCurrent() ||
			item.connectorThreadId != threadId ||
			item.localEchoStatus != null ||
			!id.startsWith("$") ||
			id in pinWrites
		) {
			return null
		}
		val pin = id !in state.pinnedIds
		return pin.takeUnless { it && item.type == ConnectorMessageType.DELETED }
	}

	private fun confirmPinMessage(item: ConnectorConversationMessageItem, pin: Boolean) {
		val prepared = pinAccess?.first ?: return showPinnedToast(R.string.matrix_pin_session_lost)
		if (isFinishing || isDestroyed || item.connectorThreadId != threadId) return
		activePinMessageDialog?.dismiss()
		activePinMessageDialog = AlertDialog.Builder(this, R.style.BriarDialogTheme)
			.setMessage(if (pin) R.string.matrix_pin_confirm else R.string.matrix_unpin_confirm)
			.setNegativeButton(R.string.cancel, null)
			.setPositiveButton(
				if (pin) R.string.matrix_pin_message else R.string.matrix_unpin_message,
			) { _, _ ->
				writePin(prepared, item.connectorThreadId, item.connectorMessageId, pin)
			}
			.show()
	}

	private fun writePin(
		prepared: ConnectorPinnedMessages.PreparedPinned,
		room: String,
		messageId: String,
		pin: Boolean,
	) {
		if (threadId != room || !prepared.isCurrent()) {
			return showPinnedToast(R.string.matrix_pin_session_lost)
		}
		val deleted = messageState.messages.any {
			it.connectorMessageId == messageId && it.type == ConnectorMessageType.DELETED
		}
		if (pin && deleted) return showPinnedToast(R.string.matrix_pin_deleted)
		if (!pinWrites.add(messageId)) return
		fun finish(result: PinResult) = runOnUiThread {
			pinWrites.remove(messageId)
			showPinnedToast(
				when (result) {
					PinResult.CHANGED -> R.string.matrix_pin_done
					PinResult.UNCHANGED -> R.string.matrix_pin_unchanged
					PinResult.FORBIDDEN -> R.string.matrix_pin_forbidden
					PinResult.FAILED -> R.string.matrix_pin_failed
					PinResult.SESSION_LOST -> R.string.matrix_pin_session_lost
				},
			)
			if (!isDestroyed && threadId == room) refreshPinAccess()
		}
		val write = Runnable {
			finish(runCatching { prepared.setPinned(messageId, pin) }.getOrDefault(PinResult.FAILED))
		}
		if (runCatching { ioExecutor.execute(write) }.isFailure) finish(PinResult.FAILED)
	}

	private fun canViewRoomMembers(): Boolean = connector is ConnectorRoomMembers &&
		connector?.source?.id == ConnectorSources.MATRIX_ID &&
		connector?.isEnabled() == true &&
		connector?.isAuthorized() == true &&
		hasValidThreadId(threadId)

	internal enum class MemberStatusFilter(val membership: Membership?, val labelRes: Int) {
		ALL(null, R.string.matrix_room_members_filter_all),
		JOINED(Membership.JOINED, R.string.matrix_room_members_filter_joined),
		INVITED(Membership.INVITED, R.string.matrix_room_members_filter_invited),
	}

	internal data class RoomMemberRow(val member: ConnectorRoomMembers.Member, val label: CharSequence)

	internal fun bindMemberFilter(
		content: MemberListView,
		page: ConnectorRoomMembers.MemberPage,
		ownUserId: String? = null,
		ignoredUsers: Set<String> = emptySet(),
	) {
		val memberServers = page.members.map { canonicalMemberServer(it.userId) }
		val servers = memberServers.filterNotNull().distinct().sorted()
		fun render() = renderRoomMembers(content, page, memberServers, ownUserId, ignoredUsers)
		content.bindServerOptions(servers, if (page.members.isEmpty()) null else ::render)
		render()
		val vis = if (page.members.isNotEmpty()) View.VISIBLE else View.GONE
		content.filter.visibility = vis
		content.count.visibility = vis
		content.statusBar.visibility = vis
		if (page.members.isEmpty()) {
			content.setFilterWatcher(null)
			content.setStatusFilterListener(null)
			return
		}
		content.setFilterWatcher(
			object : TextWatcher {
				override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
				override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
				override fun afterTextChanged(s: Editable?) = render()
			},
		)
		content.setStatusFilterListener(::render)
	}

	private fun renderRoomMembers(
		content: MemberListView,
		page: ConnectorRoomMembers.MemberPage,
		memberServers: List<String?>,
		ownUserId: String?,
		ignoredUsers: Set<String> = emptySet(),
	) {
		if (page.members.isEmpty()) {
			content.showStatus(getString(R.string.connector_room_members_empty))
			return
		}
		val query = content.filter.text.toString().trim()
		val statusFilter = content.statusFilter
		val serverFilter = content.serverFilter
		val matches = page.members.filterIndexed { index, member ->
			(statusFilter.membership == null || member.membership == statusFilter.membership) &&
				(serverFilter == null || memberServers[index] == serverFilter) &&
				(
					member.label.contains(query, ignoreCase = true) ||
						member.userId.contains(query, ignoreCase = true)
					)
		}
		content.count.text =
			getString(R.string.connector_room_members_filter_count, matches.size, page.members.size)
		if (matches.isEmpty()) {
			content.showStatus(getString(R.string.connector_room_members_no_matches))
			return
		}
		val labels = page.members.groupingBy { it.label.trim().lowercase(Locale.ROOT) }.eachCount()
		val ownNormalized = canonicalMemberUserId(ownUserId)?.let(::normalizeMatrixUserId)
		val rows = matches.sortedWith(
			compareBy<ConnectorRoomMembers.Member>(
				{ if (it.membership == ConnectorRoomMembers.Membership.JOINED) 0 else 1 },
				{ it.label.lowercase(Locale.ROOT) },
				{ it.userId },
			),
		).map { member ->
			val duplicate = labels.getValue(member.label.trim().lowercase(Locale.ROOT)) > 1
			val baseLabel = if (member.label != member.userId && (duplicate || query.isNotEmpty())) {
				getString(R.string.connector_room_member_with_id, member.label, member.userId)
			} else {
				member.label
			}
			val withStatus = when (member.membership) {
				ConnectorRoomMembers.Membership.JOINED -> baseLabel
				ConnectorRoomMembers.Membership.INVITED ->
					getString(R.string.connector_room_member_invited, baseLabel)
			}
			val normalized = canonicalMemberUserId(member.userId)?.let(::normalizeMatrixUserId)
			val withIgnored = normalized?.takeIf { it in ignoredUsers }
				?.let { getString(R.string.matrix_member_ignored_tag, withStatus) } ?: withStatus
			val isOwn = member.userId == ownUserId || (normalized != null && normalized == ownNormalized)
			val marked = if (isOwn) {
				getString(R.string.connector_room_member_you, withIgnored)
			} else {
				withIgnored
			}
			val flag = duplicate && member.label.isNotBlank() && member.label != member.userId
			RoomMemberRow(member, if (flag) flagDuplicateName(marked, member.userId) else marked)
		}
		val filtered =
			query.isNotEmpty() || statusFilter != MemberStatusFilter.ALL || serverFilter != null
		val header = R.string.connector_room_members_loaded_only
			.takeIf { filtered }
			?.let(::getString)
		val footer = page.members.size
			.takeIf { !filtered && page.hasMore }
			?.let { getString(R.string.connector_room_members_truncated, it) }
		content.showMembers(rows, header, footer)
	}

	/** Marks a row whose display name is shared, bolding the ID that tells the members apart. */
	private fun flagDuplicateName(row: String, userId: String): CharSequence {
		val flagged = SpannableString(getString(R.string.matrix_member_duplicate_name, row))
		val start = flagged.lastIndexOf(userId)
		if (start >= 0) {
			val end = start + userId.length
			flagged.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
		}
		return flagged
	}

	internal fun canonicalMemberUserId(userId: String?): String? {
		val trimmed = userId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
		if (trimmed.any {
				it.isWhitespace() ||
					Character.isISOControl(it) ||
					Character.getType(it) == Character.FORMAT.toInt()
			}
		) {
			return null
		}
		val colon = trimmed.indexOf(':')
		return trimmed.takeIf { it.startsWith("@") && colon in 2 until it.lastIndex }
	}

	internal fun canonicalMemberServer(userId: String?): String? {
		val server = canonicalMemberUserId(userId)?.substringAfter(':') ?: return null
		val match = MEMBER_SERVER_PATTERN.matchEntire(server) ?: return null
		val port = match.groupValues[2]
		val portOk = port.isEmpty() || (!port.startsWith('0') && port.toIntOrNull() in 1..65535)
		val hostOk = match.groupValues[1].any(Char::isLetterOrDigit)
		return server.lowercase(Locale.ROOT).takeIf { portOk && hostOk }
	}

	internal fun copyRoomMemberId(userId: String, sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
		if (isFinishing || isDestroyed) return false
		if (connector?.let { it.source.id != ConnectorSources.MATRIX_ID } == true) return false
		val canonical = canonicalMemberUserId(userId) ?: return false
		val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
		val clip = ClipData.newPlainText(getString(R.string.connector_room_member_copy_id), canonical)
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
			clip.description.extras = PersistableBundle().apply {
				putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
			}
		}
		clipboard.setPrimaryClip(clip)
		if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
			Toast.makeText(this, R.string.connector_room_member_id_copied, Toast.LENGTH_SHORT).show()
		}
		return true
	}

	private fun canMentionMember(): Boolean = ::composeBar.isInitialized &&
		composeBar.visibility == View.VISIBLE &&
		composeText.isEnabled &&
		!sendInFlight &&
		canViewRoomMembers()

	private fun showMentionPicker(members: List<Member>, insert: (List<String>) -> Unit): AlertDialog {
		val choices = members.filter { it.membership == Membership.JOINED }
			.mapNotNull { member -> canonicalMemberUserId(member.userId)?.let { it to member.label } }
			.distinctBy { it.first }
			.sortedBy { it.second.lowercase(Locale.ROOT) }
		val labels = choices.map { (id, name) ->
			if (name == id) id else getString(R.string.connector_room_member_with_id, name, id)
		}
		val selected = linkedSetOf<String>()
		val picker = AlertDialog.Builder(this)
			.setTitle(R.string.matrix_mention_limit)
			.setMultiChoiceItems(labels.toTypedArray(), null) { dialog, index, checked ->
				val picker = dialog as AlertDialog
				val id = choices[index].first
				when {
					!checked -> selected.remove(id)
					selected.size < 5 -> selected.add(id)
					else -> picker.listView.setItemChecked(index, false)
				}
				picker.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = selected.isNotEmpty()
			}
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.matrix_insert_mentions) { _, _ ->
				if (selected.isNotEmpty()) insert(selected.toList())
			}
			.show()
		picker.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = false
		return picker
	}

	/** Types the member's Matrix ID over the composer selection, spaced from adjacent words. */
	private fun mentionRoomMember(userId: String, replaceRange: IntRange? = null) {
		val text = composeText.text ?: return
		val first = replaceRange?.first ?: composeText.selectionStart
		val second = replaceRange?.last ?: composeText.selectionEnd
		val start = if (first < 0 || second < 0) text.length else minOf(first, second)
		val end = if (first < 0 || second < 0) text.length else maxOf(first, second)
		val before = if (start > 0 && !text[start - 1].isWhitespace()) " " else ""
		val after = if (end < text.length && text[end].isWhitespace()) "" else " "
		val mention = before + userId + after
		withoutMentionSuggest {
			composeText.requestFocus()
			text.replace(start, end, mention)
			composeText.setSelection(start + mention.length)
		}
	}

	private inline fun withoutMentionSuggest(block: () -> Unit) {
		hideMentionSuggestions()
		mentionSuggestSuppressDepth++
		try {
			block()
		} finally {
			mentionSuggestSuppressDepth--
		}
	}

	private fun onMentionSpan(text: Spannable, what: Any) {
		val sel = what === Selection.SELECTION_START || what === Selection.SELECTION_END
		if (text !== composeText.text || !sel || mentionSuggestSuppressDepth != 0) return
		if (text.getSpanFlags(what) and Spanned.SPAN_INTERMEDIATE != 0) return
		val active = mentionBar?.visibility == View.VISIBLE
		if (active || mentionRoster != null || mentionFailed != null) updateMentionSuggestions(false)
	}

	private fun hideMentionSuggestions(clearFailed: Boolean = false) {
		if (clearFailed) mentionFailed = null
		(mentionBar?.getChildAt(0) as? ViewGroup)?.removeAllViews()
		mentionBar?.visibility = View.GONE
	}

	private fun resetMentionSuggest() {
		mentionLoadOwner.invalidate()
		mentionMembersLoading = false
		mentionRoster = null
		hideMentionSuggestions(clearFailed = true)
	}

	private fun activeMentionRange(): IntRange? {
		val ok = mentionSuggestSuppressDepth == 0 && !isFinishing && !isDestroyed && canMentionMember()
		val text = composeText.text?.takeIf { ok } ?: return null
		val end = composeText.selectionStart
		if (end != composeText.selectionEnd || end !in 1..text.length) return null
		if (end < text.length && !text[end].isWhitespace()) return null
		var start = end
		while (start > 0 && !text[start - 1].isWhitespace()) start--
		val valid = start < end && text[start] == '@' && '@' !in text.subSequence(start + 1, end)
		return if (valid) start..end else null
	}

	private fun hidden(room: String, userId: String) =
		(unsynced[room to userId] ?: 0) > android.os.SystemClock.elapsedRealtime()

	private fun updateMentionSuggestions(allowLoad: Boolean = true) {
		val range = activeMentionRange() ?: return hideMentionSuggestions(clearFailed = true)
		mentionRoster?.let { (prepared, all) ->
			val members = all.filterNot { hidden(threadId, it.first.userId) }
			when {
				!prepared.isCurrent() -> resetMentionSuggest()
				members.isEmpty() -> return hideMentionSuggestions()
				else -> return renderMentionSuggestions(members, range)
			}
		}
		mentionFailed?.let { (prepared, failedStart) ->
			if (prepared.isCurrent() && failedStart == range.first) return hideMentionSuggestions()
			mentionFailed = null
		}
		if (allowLoad && !mentionMembersLoading) loadMentionMembersOnce(range.first)
	}

	private fun loadMentionMembersOnce(tokenStart: Int) {
		val owner = connector
		val room = threadId
		val prepared = (owner as? ConnectorRoomMembers)?.prepareRoomMembers(room)
			?: return hideMentionSuggestions()
		val gen = mentionLoadOwner.begin()
		mentionMembersLoading = true
		fun finish(members: List<Pair<Member, String>>?) = runOnUiThread {
			val stale = !mentionLoadOwner.owns(gen) || isFinishing || isDestroyed
			if (stale || connector !== owner || threadId != room) return@runOnUiThread
			mentionMembersLoading = false
			if (!prepared.isCurrent()) return@runOnUiThread resetMentionSuggest()
			if (members == null) {
				if (activeMentionRange()?.first == tokenStart) mentionFailed = prepared to tokenStart
				return@runOnUiThread hideMentionSuggestions()
			}
			mentionFailed = null
			mentionRoster = prepared to members
			updateMentionSuggestions(allowLoad = false)
		}
		runCatching {
			ioExecutor.execute {
				val order = compareBy<Pair<Member, String>>(
					{ it.first.membership != Membership.JOINED },
					{ it.first.label.lowercase(Locale.ROOT) },
					{ it.second },
				)
				val members = prepared.takeIf { mentionLoadOwner.owns(gen) && it.isCurrent() }
					?.let { runCatching { it.loadMembers(ROOM_MEMBERS_PAGE_SIZE) }.getOrNull() }
					?.members?.mapNotNull { m -> canonicalMemberUserId(m.userId)?.let { m to it } }
				finish(members?.sortedWith(order)?.distinctBy { it.second })
			}
		}.onFailure { finish(null) }
	}

	private fun renderMentionSuggestions(members: List<Pair<Member, String>>, at: IntRange) {
		fun prefixOf(r: IntRange) =
			composeText.text?.subSequence(r.first + 1, r.last)?.toString().orEmpty()
		val prefix = prefixOf(at)
		val matches = members.filter { (m, id) ->
			m.label.startsWith(prefix, true) || id.removePrefix("@").startsWith(prefix, true)
		}.take(5)
		if (matches.isEmpty()) return hideMentionSuggestions()
		val scroll = mentionBar ?: (list.parent as? FrameLayout)?.let { c ->
			ScrollView(this).apply {
				id = R.id.connectorConversationMentionSuggestions
				setBackgroundResource(R.color.card_background)
				contentDescription = getString(R.string.connector_mention_suggestions)
				isClickable = true
				elevation = 16 * resources.displayMetrics.density
				addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL })
				c.addView(this, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
			}.also { mentionBar = it }
		} ?: return
		val listView = scroll.getChildAt(0) as? LinearLayout ?: return
		val counts = members.groupingBy { it.first.label.lowercase(Locale.ROOT) }.eachCount()
		listView.removeAllViews()
		val pad = (8 * resources.displayMetrics.density).toInt()
		val bg = TypedValue()
		val hasBg = theme.resolveAttribute(android.R.attr.selectableItemBackground, bg, true)
		val withIdRes = R.string.connector_room_member_with_id
		val invitedRes = R.string.connector_room_member_invited
		for ((m, id) in matches) {
			val dup = counts.getValue(m.label.lowercase(Locale.ROOT)) > 1
			val showId = m.label != id && (dup || !m.label.startsWith(prefix, true))
			val base = if (showId) getString(withIdRes, m.label, id) else m.label
			val label = if (m.membership == Membership.INVITED) getString(invitedRes, base) else base
			TextView(this).apply {
				text = label
				gravity = Gravity.CENTER_VERTICAL
				minHeight = (pad * 5.5f).toInt()
				setPadding(pad * 2, pad, pad * 2, pad)
				contentDescription = getString(R.string.connector_mention_suggest_insert, label)
				if (hasBg) setBackgroundResource(bg.resourceId)
				setOnClickListener {
					val r = activeMentionRange()?.takeIf {
						it == at && mentionRoster?.first?.isCurrent() == true && prefixOf(it) == prefix
					}
					if (r != null) mentionRoomMember(id, r) else updateMentionSuggestions(false)
				}
			}.also(listView::addView)
		}
		scroll.visibility = View.VISIBLE
		scroll.scrollTo(0, 0)
	}

	internal class MemberListView(context: Context) : LinearLayout(context) {
		companion object {
			internal fun findIn(dialog: AlertDialog): MemberListView? {
				var current = dialog.findViewById<View>(android.R.id.text1)?.parent
				while (current != null) {
					if (current is MemberListView) return current
					current = current.parent
				}
				return null
			}
		}

		val filter = EditText(context).apply {
			setHint(R.string.connector_room_members_filter)
			isSingleLine = true
			// Without this the keyboard may offer Next instead of Done.
			imeOptions = EditorInfo.IME_ACTION_DONE
			isSaveEnabled = false
			visibility = View.GONE
		}
		val count = TextView(context).apply {
			visibility = View.GONE
			accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
		}
		private val statusGroup = RadioGroup(context).apply {
			orientation = HORIZONTAL
			contentDescription = context.getString(R.string.matrix_room_members_filter_status)
		}
		val statusButtons = MemberStatusFilter.values().associateWith { filter ->
			RadioButton(context).apply {
				id = View.generateViewId()
				setText(filter.labelRes)
				isSaveEnabled = false
			}
		}
		val statusBar = HorizontalScrollView(context).apply {
			isHorizontalScrollBarEnabled = false
			visibility = View.GONE
			addView(statusGroup)
		}
		val serverSpinner = Spinner(context).apply {
			id = View.generateViewId()
			prompt = context.getString(R.string.matrix_room_members_filter_server)
			minimumHeight = (48 * resources.displayMetrics.density).toInt()
			isSaveEnabled = false
		}
		val serverLabel = TextView(context).apply {
			setText(R.string.matrix_room_members_filter_server)
			labelFor = serverSpinner.id
		}
		val serverBar = LinearLayout(context).apply {
			orientation = VERTICAL
			visibility = View.GONE
			addView(serverLabel, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
			addView(serverSpinner, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
		}
		var serverFilter: String? = null
			private set
		val results = TextView(context).apply { id = android.R.id.text1 }
		val memberRows = LinearLayout(context).apply {
			orientation = VERTICAL
			visibility = View.GONE
		}
		val footer = TextView(context).apply { visibility = View.GONE }
		val invite = Button(context).apply {
			setText(R.string.matrix_room_invite_action)
			visibility = View.GONE
		}
		val findMessages = Button(context).apply {
			setText(R.string.connector_room_member_find_messages)
			visibility = View.GONE
		}
		val mentionSeveral = Button(context).apply {
			setText(R.string.matrix_mention_several)
			visibility = View.GONE
		}
		val mention = Button(context).apply {
			setText(R.string.connector_room_member_mention)
			visibility = View.GONE
		}
		val copyLink = Button(context).apply {
			setText(R.string.connector_link_inspect_copy)
			visibility = View.GONE
		}
		val shareLink = Button(context).apply {
			setText(R.string.matrix_member_share_link)
			visibility = View.GONE
		}
		val directChat = Button(context).apply {
			setText(R.string.connector_room_member_direct_chat)
			visibility = View.GONE
		}
		val ignore = Button(context).apply { visibility = View.GONE }
		val remove = Button(context).apply {
			setText(R.string.matrix_member_remove_action)
			visibility = View.GONE
		}
		val ban = Button(context).apply {
			setText(R.string.matrix_member_ban_action)
			visibility = View.GONE
		}
		val scroll = ScrollView(context)
		private val scrollContent = LinearLayout(context).apply { orientation = VERTICAL }
		private var filterWatcher: TextWatcher? = null
		private var displayedRows = emptyList<RoomMemberRow>()
		var onSelectionChanged: ((ConnectorRoomMembers.Member?) -> Unit)? = null
		var selectedMember: ConnectorRoomMembers.Member? = null
			private set

		init {
			orientation = VERTICAL
			val density = resources.displayMetrics.density
			val margin = (24 * density).toInt()
			setPadding(margin, margin / 2, margin, 0)
			val filterRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
			filterRow.addView(filter, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
			filterRow.addView(
				count,
				LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
					marginStart = (8 * density).toInt()
				},
			)
			addView(filterRow, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
			val statusGap = (8 * density).toInt()
			statusButtons.values.forEachIndexed { index, button ->
				val params = RadioGroup.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
				if (index > 0) params.marginStart = statusGap
				statusGroup.addView(button, params)
			}
			statusGroup.check(statusButtons.getValue(MemberStatusFilter.ALL).id)
			scrollContent.addView(statusBar, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
			scrollContent.addView(serverBar, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
			scrollContent.addView(results, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
			scrollContent.addView(memberRows, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
			scrollContent.addView(
				footer,
				LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
					topMargin = (12 * density).toInt()
				},
			)
			scroll.addView(scrollContent, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
			addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
			val actions = LinearLayout(context).apply {
				addView(invite)
				addView(copyLink)
				addView(shareLink)
				addView(findMessages)
				addView(mention)
				addView(mentionSeveral)
				addView(directChat)
				addView(ignore)
				addView(remove)
				addView(ban)
			}
			addView(
				HorizontalScrollView(context).apply { addView(actions) },
				LayoutParams.MATCH_PARENT,
				LayoutParams.WRAP_CONTENT,
			)
		}

		val statusFilter: MemberStatusFilter
			get() = statusButtons.entries.firstOrNull { (_, button) ->
				button.id == statusGroup.checkedRadioButtonId
			}?.key ?: MemberStatusFilter.ALL

		fun setStatusFilter(filter: MemberStatusFilter) {
			val targetId = statusButtons.getValue(filter).id
			if (statusGroup.checkedRadioButtonId != targetId) statusGroup.check(targetId)
		}

		fun setStatusFilterListener(listener: (() -> Unit)?) {
			statusGroup.setOnCheckedChangeListener(
				listener?.let { onChange -> RadioGroup.OnCheckedChangeListener { _, _ -> onChange() } },
			)
		}

		fun setInitialServerFilter(server: String?) {
			serverFilter = server
		}

		private fun selectServer(next: String?, notify: () -> Unit) {
			if (next == serverFilter) return
			serverFilter = next
			notify()
		}

		fun bindServerOptions(servers: List<String>, onChanged: (() -> Unit)?) {
			serverSpinner.onItemSelectedListener = null
			val offered = if (servers.size > 1) servers else emptyList()
			serverFilter = serverFilter?.takeIf { it in offered }
			if (offered.isEmpty()) {
				serverBar.visibility = View.GONE
				serverSpinner.adapter = null
				return
			}
			val items = listOf(context.getString(R.string.matrix_room_members_all_servers)) + offered
			val adapter = ArrayAdapter(context, android.R.layout.simple_list_item_1, items)
			adapter.setDropDownViewResource(android.R.layout.simple_list_item_activated_1)
			serverSpinner.adapter = adapter
			serverSpinner.setSelection(serverFilter?.let { offered.indexOf(it) + 1 } ?: 0, false)
			serverBar.visibility = View.VISIBLE
			serverSpinner.onItemSelectedListener = onChanged?.let { notify ->
				object : AdapterView.OnItemSelectedListener {
					override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) =
						selectServer(offered.getOrNull(pos - 1), notify)

					override fun onNothingSelected(p: AdapterView<*>?) = selectServer(null, notify)
				}
			}
		}

		fun setFilterWatcher(watcher: TextWatcher?) {
			filterWatcher?.let { filter.removeTextChangedListener(it) }
			filterWatcher = watcher
			watcher?.let { filter.addTextChangedListener(it) }
		}

		fun showStatus(text: CharSequence) {
			setOptionalText(results, text)
			displayedRows = emptyList()
			memberRows.removeAllViews()
			memberRows.visibility = View.GONE
			setOptionalText(footer, null)
			updateSelection(null)
			scroll.scrollTo(0, 0)
		}

		fun showMembers(rows: List<RoomMemberRow>, headerText: String?, footerText: String?) {
			setOptionalText(results, headerText)
			val preserved = selectedMember?.let { current ->
				rows.firstOrNull { it.member == current }?.member
			}
			displayedRows = rows
			memberRows.removeAllViews()
			memberRows.visibility = View.VISIBLE
			val density = resources.displayMetrics.density
			val minRowHeight = (48 * density).toInt()
			val verticalPadding = (8 * density).toInt()
			for (row in rows) {
				val itemView = CheckedTextView(context).apply {
					text = row.label
					tag = row.member.userId
					isClickable = true
					isFocusable = true
					gravity = Gravity.CENTER_VERTICAL
					minHeight = minRowHeight
					setPadding(0, verticalPadding, 0, verticalPadding)
					setCheckMarkDrawable(resolveDrawable(android.R.attr.listChoiceIndicatorSingle))
					resolveDrawable(android.R.attr.selectableItemBackground)?.let { background = it }
					setOnClickListener {
						if (displayedRows.any { it.member == row.member }) updateSelection(row.member)
					}
				}
				val item = withRole(itemView, row.member.role)
				memberRows.addView(item, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
			}
			setOptionalText(footer, footerText)
			updateSelection(preserved)
			scroll.scrollTo(0, 0)
		}

		/**
		 * Shows a privileged role under the name, within that member's item. Every row is spoken
		 * role first, so that no display name can pass for a role.
		 */
		private fun withRole(row: CheckedTextView, role: ConnectorRoomMembers.Role): View {
			val (spoken, shown) = when (role) {
				ConnectorRoomMembers.Role.ADMIN ->
					R.string.matrix_member_spoken_admin to R.string.matrix_member_role_admin
				ConnectorRoomMembers.Role.MODERATOR ->
					R.string.matrix_member_spoken_moderator to R.string.matrix_member_role_moderator
				ConnectorRoomMembers.Role.MEMBER -> R.string.matrix_member_spoken_member to null
			}
			row.contentDescription = context.getString(spoken, row.text)
			if (shown == null) return row
			val verticalPadding = row.paddingBottom
			row.gravity = Gravity.BOTTOM
			row.setPadding(0, verticalPadding, 0, 0)
			val caption = TextView(context).apply {
				setText(shown)
				textSize = 12f
				setTypeface(typeface, Typeface.BOLD)
				setPadding(0, 0, 0, verticalPadding)
				importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
			}
			return LinearLayout(context).apply {
				orientation = VERTICAL
				addView(row, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
				addView(caption, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
				// A tap on the role selects the member too, and press feedback covers the whole item.
				val feedback = row.background
				row.background = null // First, as this clears the drawable's callback.
				background = feedback
				setAddStatesFromChildren(true)
				setOnClickListener { row.performClick() }
				isFocusable = false
				importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
			}
		}

		/** The selectable row of each member, whether or not it has a role under it. */
		private fun rowViews() = (0 until memberRows.childCount).map {
			val item = memberRows.getChildAt(it)
			item as? CheckedTextView ?: (item as LinearLayout).getChildAt(0) as CheckedTextView
		}

		val hasOnlyMember: Boolean
			get() = displayedRows.size == 1

		fun selectOnlyMember() {
			displayedRows.singleOrNull()?.let { updateSelection(it.member) }
		}

		fun renderedText(): String {
			if (memberRows.visibility != View.VISIBLE || memberRows.childCount == 0) {
				return results.text.toString()
			}
			val lines = rowViews().joinToString("\n") { it.text.toString() }
			return when {
				results.visibility == View.VISIBLE && results.text.isNotEmpty() -> "${results.text}\n$lines"
				footer.visibility == View.VISIBLE && footer.text.isNotEmpty() -> "$lines\n\n${footer.text}"
				else -> lines
			}
		}

		private fun setOptionalText(view: TextView, text: CharSequence?) {
			view.text = text ?: ""
			view.visibility = if (text != null) View.VISIBLE else View.GONE
		}

		private fun updateSelection(member: ConnectorRoomMembers.Member?) {
			selectedMember = member
			rowViews().forEachIndexed { index, rowView ->
				val checked = displayedRows.getOrNull(index)?.member == member
				rowView.isChecked = checked
				rowView.isSelected = checked
				rowView.setTypeface(null, if (checked) Typeface.BOLD else Typeface.NORMAL)
			}
			onSelectionChanged?.invoke(selectedMember)
		}

		private fun resolveDrawable(attr: Int) = context.obtainStyledAttributes(intArrayOf(attr)).run {
			try {
				getDrawable(0)
			} finally {
				recycle()
			}
		}
	}

	internal fun showRoomMembers(
		initialFilter: String = "",
		initialStatus: MemberStatusFilter = MemberStatusFilter.ALL,
		initialServer: String? = null,
	) {
		val active = connector as? ConnectorRoomMembers ?: return
		if (!canViewRoomMembers() ||
			isFinishing ||
			isDestroyed ||
			activeMembersDialog?.isShowing == true
		) {
			return
		}
		val room = threadId
		val owner = connector
		val prepared = active.prepareRoomMembers(room) ?: return
		val preparedInvite = (owner as? ConnectorRoomInviter)?.prepareRoomInvite(room)
		val preparedIgnore = (owner as? ConnectorUserIgnorer)?.prepareUserIgnore()
		val removal = (owner as? ConnectorRoomMemberRemover)?.prepareMemberRemoval(room)
		val banning = (owner as? ConnectorRoomMemberBanner)?.prepareMemberBan(room)
		val cancelled = AtomicBoolean(false)
		val requestId = AtomicLong(0)
		val builder = AlertDialog.Builder(this)
		val content = MemberListView(builder.context)
		content.filter.setText(initialFilter)
		content.filter.setSelection(content.filter.length())
		content.setStatusFilter(initialStatus)
		content.setInitialServerFilter(initialServer)
		val dialog = builder
			.setView(content)
			.setTitle(R.string.connector_room_members)
			.setPositiveButton(R.string.connector_room_members_retry, null)
			.setNeutralButton(R.string.connector_room_member_copy_id, null)
			.setNegativeButton(android.R.string.cancel, null)
			.create()
		activeMembersDialog = dialog
		var mentionPicker: AlertDialog? = null
		var loadedPage: ConnectorRoomMembers.MemberPage? = null
		var loadedIgnored: Set<String>? = null
		var invitePending = false
		var ignorePending = false
		var removable = false
		var bannable = false
		var removePending = false
		var ownUserId: String? = null
		fun directChatUserId(member: ConnectorRoomMembers.Member?): String? =
			canonicalMemberUserId(member?.userId)?.takeIf { it != ownUserId }
		fun ignoreTargetId(member: Member?): String? =
			canonicalMemberUserId(member?.userId)?.let(::normalizeMatrixUserId)
				?.takeIf { it != canonicalMemberUserId(ownUserId)?.let(::normalizeMatrixUserId) }
		fun memberLink(member: ConnectorRoomMembers.Member?): String? {
			val id = canonicalMemberUserId(member?.userId) ?: return null
			val link = "https://matrix.to/#/${Uri.encode(id)}"
			return link.takeIf { ConnectorMessageLinks.matrixToIdentifier(it) == id }
		}
		fun updateMemberActions(selected: ConnectorRoomMembers.Member?) {
			val loadedMembers = loadedPage?.members?.isNotEmpty() == true
			val canInvite = loadedPage != null && preparedInvite != null
			content.invite.visibility = if (canInvite) View.VISIBLE else View.GONE
			content.invite.isEnabled = canInvite && !invitePending
			content.findMessages.visibility = if (loadedMembers) View.VISIBLE else View.GONE
			content.findMessages.isEnabled = loadedMembers && selected != null
			val mentionable = loadedMembers && canMentionMember()
			content.mention.visibility = if (mentionable) View.VISIBLE else View.GONE
			content.mentionSeveral.visibility = content.mention.visibility
			content.mention.isEnabled = mentionable &&
				selected != null &&
				canonicalMemberUserId(selected.userId) != null
			content.directChat.visibility = if (loadedMembers) View.VISIBLE else View.GONE
			content.directChat.isEnabled = loadedMembers && directChatUserId(selected) != null
			val hasIgnore = loadedMembers && preparedIgnore != null
			val target = ignoreTargetId(selected)
			val isIgnored = target != null && loadedIgnored?.contains(target) == true
			content.ignore.setText(
				if (isIgnored) R.string.matrix_unignore_action else R.string.matrix_ignore_action,
			)
			content.ignore.visibility = if (hasIgnore) View.VISIBLE else View.GONE
			content.ignore.isEnabled = hasIgnore && loadedIgnored != null && !ignorePending && target != null
			content.remove.visibility = if (loadedMembers && removable) View.VISIBLE else View.GONE
			content.remove.isEnabled =
				!removePending &&
				ownUserId != null &&
				ignoreTargetId(selected) != null
			content.ban.visibility = if (loadedMembers && bannable) View.VISIBLE else View.GONE
			content.ban.isEnabled = content.remove.isEnabled
			content.copyLink.visibility = if (loadedMembers) View.VISIBLE else View.GONE
			content.copyLink.isEnabled = loadedMembers && memberLink(selected) != null
			content.shareLink.visibility = content.copyLink.visibility
			content.shareLink.isEnabled = content.copyLink.isEnabled
			val copyButton = dialog.getButton(DialogInterface.BUTTON_NEUTRAL) ?: return
			copyButton.visibility = if (loadedMembers) View.VISIBLE else View.GONE
			copyButton.isEnabled = loadedMembers &&
				selected != null &&
				canonicalMemberUserId(selected.userId) != null
		}
		content.onSelectionChanged = ::updateMemberActions
		dialog.setOnCancelListener { cancelled.set(true) }
		dialog.setOnDismissListener {
			cancelled.set(true)
			mentionPicker?.dismiss()
			activeInviteDialog?.dismiss()
			activeIgnoreDialog?.dismiss()
			activeRemoveDialog?.dismiss()
			if (activeMembersDialog === dialog) activeMembersDialog = null
		}
		fun isSessionValid() = connector === owner &&
			threadId == room &&
			prepared.isCurrent() &&
			preparedInvite?.isCurrent() != false &&
			preparedIgnore?.isCurrent() != false
		membersSessionValid = ::isSessionValid
		fun load() {
			val req = requestId.incrementAndGet()
			loadedPage = null
			loadedIgnored = null
			val retryButton = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
			retryButton?.visibility = View.GONE
			retryButton?.isEnabled = false
			content.showStatus(getString(R.string.connector_room_members_loading))
			fun complete(page: ConnectorRoomMembers.MemberPage?, ignored: Set<String>?) {
				runOnUiThread {
					if (cancelled.get() ||
						isFinishing ||
						isDestroyed ||
						!dialog.isShowing ||
						requestId.get() != req
					) {
						return@runOnUiThread
					}
					if (!isSessionValid()) {
						dialog.dismiss()
						return@runOnUiThread
					}
					val shown =
						page?.copy(members = page.members.filterNot { hidden(room, it.userId) })
					loadedPage = shown
					loadedIgnored = ignored
					if (shown == null) {
						content.showStatus(getString(R.string.connector_room_members_failed))
						retryButton?.visibility = View.VISIBLE
						retryButton?.isEnabled = true
					} else {
						bindMemberFilter(content, shown, ownUserId, ignored.orEmpty())
						retryButton?.visibility = View.GONE
						retryButton?.isEnabled = false
					}
				}
			}
			val task = Runnable {
				if (cancelled.get() || activeMembersDialog !== dialog || requestId.get() != req) {
					return@Runnable
				}
				if (!prepared.isCurrent()) {
					runOnUiThread {
						if (!cancelled.get() && !isFinishing && !isDestroyed && dialog.isShowing) {
							dialog.dismiss()
						}
					}
					return@Runnable
				}
				val page = try {
					if (::matrixAuthSession.isInitialized) {
						ownUserId = signedInUserId(matrixAuthSession.getSnapshot())
					}
					prepared.loadMembers(ROOM_MEMBERS_PAGE_SIZE)
				} catch (_: RuntimeException) {
					null
				}
				val ignored = page?.let { preparedIgnore?.takeIf { it.isCurrent() } }
					?.let { runCatching { it.ignoredUsers() }.getOrNull() }
				removable = page != null && runCatching { removal?.canRemove() }.getOrNull() == true
				bannable = page != null && runCatching { banning?.canBan() }.getOrNull() == true
				complete(page, ignored)
			}
			try {
				ioExecutor.execute(task)
			} catch (_: RuntimeException) {
				complete(null, null)
			}
		}
		dialog.show()
		fun onAction(block: () -> Unit) {
			if (cancelled.get() || isFinishing || isDestroyed || !dialog.isShowing) return
			if (!isSessionValid()) {
				dialog.dismiss()
				return
			}
			block()
		}
		dialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.setOnClickListener {
			onAction { content.selectedMember?.let { copyRoomMemberId(it.userId) } }
		}
		dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener { onAction(::load) }
		content.copyLink.setOnClickListener {
			onAction {
				val link = memberLink(content.selectedMember) ?: return@onAction
				val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
					?: return@onAction
				clipboard.copySensitiveText(link)
				if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
					Toast.makeText(this, R.string.connector_link_copied_toast, Toast.LENGTH_SHORT).show()
				}
			}
		}
		content.shareLink.setOnClickListener {
			onAction {
				val link = memberLink(content.selectedMember) ?: return@onAction
				val send = Intent(Intent.ACTION_SEND).setType("text/plain")
					.putExtra(Intent.EXTRA_TEXT, link)
				try {
					startActivity(Intent.createChooser(send, null))
				} catch (e: ActivityNotFoundException) {
					Toast.makeText(this, R.string.error_start_activity, Toast.LENGTH_SHORT).show()
				}
			}
		}
		content.findMessages.setOnClickListener {
			onAction {
				content.selectedMember?.let {
					dialog.dismiss()
					findMessagesFrom(it.label)
				}
			}
		}
		content.mentionSeveral.setOnClickListener {
			onAction {
				val page = loadedPage ?: return@onAction
				if (!canMentionMember()) return@onAction
				mentionPicker = showMentionPicker(page.members) { ids ->
					onAction {
						if (loadedPage === page && canMentionMember()) {
							dialog.dismiss()
							mentionRoomMember(ids.joinToString(" "))
						}
					}
				}
			}
		}
		content.mention.setOnClickListener {
			onAction {
				val userId = canonicalMemberUserId(content.selectedMember?.userId)
				if (userId != null && canMentionMember()) {
					dialog.dismiss()
					mentionRoomMember(userId)
				}
			}
		}
		// Done and Enter select the only shown member; they never run a member action.
		content.filter.setOnEditorActionListener { _, actionId, _ ->
			if (actionId == EditorInfo.IME_ACTION_DONE && content.hasOnlyMember) {
				onAction(content::selectOnlyMember)
			}
			false // Done still closes the keyboard, which can cover the member actions.
		}
		content.filter.setOnKeyListener { _, keyCode, event ->
			val isEnter = keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
			val consumes = isEnter && content.hasOnlyMember
			if (consumes && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
				onAction(content::selectOnlyMember)
			}
			consumes
		}
		content.invite.setOnClickListener {
			onAction {
				val inviter = preparedInvite?.takeUnless { invitePending } ?: return@onAction
				openRoomInvite(inviter, loadedPage?.members.orEmpty(), ownUserId) { busy, invited ->
					invitePending = busy
					val back = invited?.let(::normalizeMatrixUserId)
					unsynced.keys.removeAll { it.first == room && normalizeMatrixUserId(it.second) == back }
					if (invited != null && !cancelled.get() && dialog.isShowing && isSessionValid()) load()
					if (dialog.isShowing) updateMemberActions(content.selectedMember)
				}
			}
		}
		content.directChat.setOnClickListener {
			onAction {
				val userId = directChatUserId(content.selectedMember)
				if (userId != null) {
					dialog.dismiss()
					startActivity(MatrixSetupActivity.directChatIntent(this, userId))
				}
			}
		}
		content.ignore.setOnClickListener {
			onAction {
				val ignorer = preparedIgnore?.takeUnless { ignorePending } ?: return@onAction
				val target = ignoreTargetId(content.selectedMember) ?: return@onAction
				val ignoredSet = loadedIgnored ?: return@onAction
				openMemberIgnoreConfirm(ignorer, target, target in ignoredSet) { busy, refresh ->
					ignorePending = busy
					if (refresh && !cancelled.get() && dialog.isShowing && isSessionValid()) load()
					if (!refresh && dialog.isShowing) updateMemberActions(content.selectedMember)
				}
			}
		}
		fun confirmExpulsion(ban: Boolean) = onAction {
			if (removePending) return@onAction
			val member = content.selectedMember ?: return@onAction
			if (ownUserId == null || ignoreTargetId(member) == null) return@onAction
			val onState = { busy: Boolean, result: RemoveResult? ->
				removePending = busy
				val expiry = android.os.SystemClock.elapsedRealtime() + 60_000 // Sync catch-up.
				if (result == RemoveResult.REMOVED) unsynced[room to member.userId] = expiry
				val stale = result == RemoveResult.REMOVED || result == RemoveResult.NOT_MEMBER
				if (stale) resetMentionSuggest()
				if (stale && !cancelled.get() && dialog.isShowing && isSessionValid()) load()
				if (!stale && dialog.isShowing) updateMemberActions(content.selectedMember)
			}
			if (ban) {
				val banner = banning ?: return@onAction
				openMemberExpelConfirm(BAN_TEXT, member, banner::isCurrent, banner::ban, onState)
			} else {
				val remover = removal ?: return@onAction
				openMemberExpelConfirm(REMOVE_TEXT, member, remover::isCurrent, remover::remove, onState)
			}
		}
		content.remove.setOnClickListener { confirmExpulsion(false) }
		content.ban.setOnClickListener { confirmExpulsion(true) }
		load()
	}

	private class ExpelText(
		val action: Int,
		val confirm: Int,
		val done: Int,
		val forbidden: Int,
		val offline: Int,
		val failed: Int,
		val sessionLost: Int,
	)

	private fun openMemberExpelConfirm(
		text: ExpelText,
		member: Member,
		isCurrent: () -> Boolean,
		expel: (String) -> RemoveResult,
		onState: (Boolean, RemoveResult?) -> Unit,
	) {
		val (room, owner) = threadId to connector
		val name = listOf(member.label, member.userId).distinct().joinToString(" · ")
		val roomName = supportActionBar?.title?.toString().orEmpty()
		fun active() = !isFinishing && !isDestroyed && connector === owner && threadId == room
		fun toast(res: Int) = Toast.makeText(this, getString(res, name), Toast.LENGTH_LONG).show()
		fun onSessionLost() {
			activeMembersDialog?.dismiss()
			if (active()) toast(text.sessionLost)
		}
		fun finish(result: RemoveResult) = runOnUiThread {
			if (!active()) return@runOnUiThread
			if (result == RemoveResult.SESSION_LOST || !isCurrent()) {
				return@runOnUiThread onSessionLost()
			}
			toast(
				when (result) {
					RemoveResult.REMOVED -> text.done
					RemoveResult.NOT_MEMBER -> R.string.matrix_member_remove_not_member
					RemoveResult.FORBIDDEN -> text.forbidden
					RemoveResult.OFFLINE -> text.offline
					else -> text.failed
				},
			)
			onState(false, result)
		}
		val confirm = AlertDialog.Builder(this)
			.setTitle(text.action)
			.setMessage(getString(text.confirm, name, roomName))
			.setPositiveButton(text.action, null)
			.setNegativeButton(android.R.string.cancel, null)
			.create()
		activeRemoveDialog?.dismiss()
		activeRemoveDialog = confirm
		confirm.show()
		confirm.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
			confirm.dismiss()
			if (!active() || membersSessionValid?.invoke() != true) return@setOnClickListener onSessionLost()
			onState(true, null)
			fun run() = runCatching { expel(member.userId) }.getOrDefault(RemoveResult.FAILED)
			if (runCatching { ioExecutor.execute { finish(run()) } }.isFailure) finish(RemoveResult.FAILED)
		}
	}

	private fun confirmedIgnored() = (connector as? ConnectorUserIgnorer)?.confirmedIgnored().orEmpty()

	/** For content captured before a slower step; its sender may have been ignored since. */
	private fun isIgnored(item: ConnectorConversationMessageItem) =
		item.senderId?.let(::normalizeMatrixUserId) in confirmedIgnored()

	private fun observeIgnores() {
		ignoreObservation?.close()
		ignoreObservation = (connector as? ConnectorUserIgnorer)
			?.observeIgnored { runOnUiThread(::applyIgnoreChange) }
	}

	/** Drops ignored senders' rows, and quotes that are theirs or cannot be attributed. */
	private fun visible(
		rows: List<ConnectorConversationMessageItem>,
	): List<ConnectorConversationMessageItem> {
		val gone = confirmedIgnored()
		if (gone.isEmpty()) return rows
		val kept = rows.filterNot { it.senderId?.let(::normalizeMatrixUserId) in gone }
		return kept.map { row ->
			val quote = row.replyReference ?: return@map row
			val author = replyAuthors[quote.eventId]
			if (author != null && author !in gone) return@map row
			row.copy(replyReference = quote.copy(preview = null))
		}
	}

	internal fun applyIgnoreChange() {
		if (isDestroyed) return
		dismissFindResultsDialog()
		dismissPinnedMessages()
		activeDownloadedFilesDialog?.dismiss()
		activeForwardDialog?.dismiss()
		activeCopyDialog?.dismiss()
		activePollDialog?.dismiss()
		activeReactionSendersDialog?.dismiss()
		activeDownloadNoticeDialog?.dismiss()
		adapter.dismissMessageViews()
		dismissLinkDialogs()
		val delete = supportFragmentManager.findFragmentByTag(ConnectorDeleteMessageDialogFragment.TAG)
		(delete as? DialogFragment)?.dismissAllowingStateLoss()
		setReplyTarget(replyTarget)
		submitMessageState(messageState)
		// An unignore needs the hidden rows back; a first load reads the list itself.
		if (!messageState.isLoading) loadMessages(showLoading = false)
	}

	private fun dismissLinkDialogs() =
		supportFragmentManager.fragments.filterIsInstance<LinkDialogFragment>()
			.forEach { it.dismissAllowingStateLoss() }

	private fun openMemberIgnoreConfirm(
		ignorer: ConnectorUserIgnorer.PreparedUserIgnore,
		target: String,
		unignore: Boolean,
		onState: (Boolean, Boolean) -> Unit,
	) {
		val (room, owner) = threadId to connector
		fun active() = !isFinishing && !isDestroyed && connector === owner && threadId == room
		fun onSessionLost() {
			activeMembersDialog?.dismiss()
			if (active()) Toast.makeText(this, R.string.matrix_ignore_lost_toast, Toast.LENGTH_LONG).show()
		}
		fun finish(res: IgnoreResult) = runOnUiThread {
			if (!active()) return@runOnUiThread
			if (res == IgnoreResult.SESSION_LOST ||
				!ignorer.isCurrent()
			) {
				return@runOnUiThread onSessionLost()
			}
			val changed = res == IgnoreResult.IGNORED || res == IgnoreResult.UNIGNORED
			val refresh = changed || res == IgnoreResult.ALREADY_IGNORED || res == IgnoreResult.NOT_IGNORED
			val msgRes = when (res) {
				IgnoreResult.IGNORED -> R.string.matrix_ignored_toast
				IgnoreResult.UNIGNORED -> R.string.matrix_unignored_toast
				IgnoreResult.ALREADY_IGNORED -> R.string.matrix_already_ignored_toast
				IgnoreResult.NOT_IGNORED -> R.string.matrix_not_ignored_toast
				IgnoreResult.OWN_ACCOUNT -> R.string.matrix_ignore_own_toast
				IgnoreResult.OFFLINE -> R.string.matrix_ignore_offline_toast
				else -> R.string.matrix_ignore_failed_toast
			}
			val msg = if (refresh) getString(msgRes, target) else getString(msgRes)
			Toast.makeText(this, msg, if (changed) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
			onState(false, refresh)
		}
		val title = if (unignore) R.string.matrix_unignore_title else R.string.matrix_ignore_title
		val msgRes = if (unignore) R.string.matrix_unignore_msg else R.string.matrix_ignore_msg
		val pos = if (unignore) R.string.matrix_unignore_action else R.string.matrix_ignore_action
		val d = AlertDialog.Builder(this).setTitle(title).setMessage(getString(msgRes, target))
			.setPositiveButton(pos, null).setNegativeButton(android.R.string.cancel, null).create()
		d.setOnDismissListener { if (activeIgnoreDialog === d) activeIgnoreDialog = null }
		activeIgnoreDialog?.dismiss()
		activeIgnoreDialog = d
		d.show()
		d.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
			d.dismiss()
			if (!active() || membersSessionValid?.invoke() != true) return@setOnClickListener onSessionLost()
			onState(true, false)
			val task = Runnable {
				val res = runCatching {
					when {
						!ignorer.isCurrent() -> IgnoreResult.SESSION_LOST
						unignore -> ignorer.unignoreUser(target)
						else -> ignorer.ignoreUser(target)
					}
				}.getOrDefault(IgnoreResult.FAILED)
				finish(res)
			}
			if (runCatching { ioExecutor.execute(task) }.isFailure) finish(IgnoreResult.FAILED)
		}
	}

	private fun openRoomInvite(
		inviter: ConnectorRoomInviter.PreparedInvite,
		members: List<Member>,
		ownUserId: String?,
		onState: (Boolean, String?) -> Unit,
	) {
		val room = threadId
		val owner = connector
		fun active() = !isFinishing && !isDestroyed && connector === owner && threadId == room
		fun norm(id: String?) = canonicalMemberUserId(id)?.let {
			"${it.substringBefore(':')}:${it.substringAfter(':').lowercase(Locale.ROOT)}"
		}
		fun show(b: AlertDialog.Builder, pos: Int, view: View? = null, onPos: (AlertDialog) -> Unit) {
			val d = b.setPositiveButton(pos, null).setNegativeButton(android.R.string.cancel, null).create()
			val pad = (24 * resources.displayMetrics.density).toInt()
			if (view != null) d.setView(view, pad, pad / 2, pad, 0)
			d.setOnDismissListener { if (activeInviteDialog === d) activeInviteDialog = null }
			activeInviteDialog?.dismiss()
			activeInviteDialog = d
			d.show()
			d.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener { onPos(d) }
		}
		fun onSessionLost() {
			activeMembersDialog?.dismiss()
			if (!active()) return
			Toast.makeText(this, R.string.matrix_room_invite_session_lost, Toast.LENGTH_LONG).show()
		}
		fun finish(target: String, res: InviteResult) = runOnUiThread {
			if (!active()) return@runOnUiThread
			val lost = res == InviteResult.SESSION_LOST || !inviter.isCurrent()
			if (lost) return@runOnUiThread onSessionLost()
			val ok = res == InviteResult.INVITED
			if (ok) mentionRoster = null
			val msg = when (res) {
				InviteResult.INVITED -> getString(R.string.matrix_room_invite_sent, target)
				InviteResult.ALREADY_MEMBER -> getString(R.string.matrix_room_invite_already_member)
				InviteResult.ALREADY_INVITED -> getString(R.string.matrix_room_invite_already_invited)
				InviteResult.FORBIDDEN -> getString(R.string.matrix_room_invite_forbidden)
				InviteResult.OFFLINE -> getString(R.string.matrix_room_invite_offline)
				else -> getString(R.string.matrix_room_invite_failed)
			}
			Toast.makeText(this, msg, if (ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
			onState(false, target.takeIf { ok })
		}
		val input = EditText(this).apply {
			id = android.R.id.edit
			setHint(R.string.matrix_room_invite_hint)
			isSingleLine = true
			imeOptions = EditorInfo.IME_ACTION_DONE
			isSaveEnabled = false
		}
		fun submit(d: AlertDialog) {
			if (!d.isShowing || !active()) return
			if (membersSessionValid?.invoke() != true) return onSessionLost()
			val target = norm(input.text.toString())
				?.takeIf { '\uFFFD' !in it && canonicalMemberServer(it) != null }
			val existing = target?.let { k -> members.firstOrNull { norm(it.userId) == k } }
			val err = when {
				target == null -> R.string.matrix_room_invite_invalid_id
				existing?.membership == Membership.INVITED -> R.string.matrix_room_invite_already_invited
				existing != null || target == norm(ownUserId) -> R.string.matrix_room_invite_already_member
				else -> null
			}
			if (err != null) return run { input.error = getString(err) }
			d.dismiss()
			val name = topicSubtitle(threadTitle) ?: room
			val confirm = AlertDialog.Builder(this).setTitle(R.string.matrix_room_invite_confirm_title)
				.setMessage(getString(R.string.matrix_room_invite_confirm_message, target!!, name))
			show(confirm, R.string.matrix_room_invite_confirm) { cd ->
				cd.dismiss()
				if (!active() || membersSessionValid?.invoke() != true) return@show onSessionLost()
				onState(true, null)
				val run = Runnable {
					val r = runCatching {
						if (inviter.isCurrent()) inviter.invite(target) else InviteResult.SESSION_LOST
					}.getOrDefault(InviteResult.FAILED)
					finish(target, r)
				}
				if (runCatching { ioExecutor.execute(run) }.isFailure) finish(target, InviteResult.FAILED)
			}
		}
		val b = AlertDialog.Builder(this).setTitle(R.string.matrix_room_invite_title)
		show(b, R.string.matrix_room_invite_continue, input, ::submit)
		input.setOnEditorActionListener { _, actionId, _ ->
			actionId == EditorInfo.IME_ACTION_DONE && activeInviteDialog?.let(::submit) != null
		}
	}

	private fun canRenameRoom(): Boolean = renamableRoomId == threadId &&
		connector is ConnectorRoomRenamer &&
		connector?.isEnabled() == true &&
		connector?.isAuthorized() == true

	// Runs on ioExecutor.
	private fun checkRoomRename(owner: ReadOnlyConnector, room: String) {
		if (owner !is ConnectorRoomRenamer) return
		val name = owner.prepareRoomRename(room)?.currentName()
		runOnUiThread {
			if (isFinishing || isDestroyed || connector !== owner || threadId != room) return@runOnUiThread
			val changed = (renamableRoomId == room) != (name != null)
			renamableRoomId = room.takeIf { name != null }
			if (changed) invalidateOptionsMenu()
			storedRoomName = name ?: return@runOnUiThread
			val draft = roomRename.draft?.takeIf { it.first == room } ?: return@runOnUiThread
			roomRename.draft = null
			showRoomRename(draft.second)
		}
	}

	private fun showRoomRename(initial: String) {
		if (!canRenameRoom() || roomRename.pending || isFinishing || isDestroyed) return
		val owner = connector ?: return
		val room = threadId
		// Bound to the session that opened the dialog, not the one that confirms it.
		val prepared = (owner as ConnectorRoomRenamer).prepareRoomRename(room) ?: return
		val input = EditText(this).apply {
			id = android.R.id.edit
			isSingleLine = true
			isSaveEnabled = false
			setText(initial)
			setSelection(text.length)
		}
		val dialog = AlertDialog.Builder(this)
			.setTitle(R.string.connector_rename_room)
			.setPositiveButton(R.string.connector_rename_room, null)
			.setNegativeButton(android.R.string.cancel, null)
			.create()
		val pad = (24 * resources.displayMetrics.density).toInt()
		dialog.setView(input, pad, pad / 2, pad, 0)
		dialog.setOnDismissListener {
			if (activeRenameDialog === dialog) activeRenameDialog = null
		}
		fun submit() {
			if (!dialog.isShowing || connector !== owner || threadId != room) return
			if (input.text.toString() == roomRename.baseline) return dialog.dismiss()
			val name = ConnectorRoomRenamer.normalizeName(input.text.toString())
			if (name == null) {
				input.error = getString(R.string.connector_rename_room_invalid)
				return
			}
			dialog.dismiss()
			val state = roomRename
			state.pending = true
			invalidateOptionsMenu()
			val run = Runnable {
				val result = prepared.rename(name)
				state.outcome.postValue(ConnectorRoomRenameState.Outcome(room, name, result))
			}
			if (runCatching { ioExecutor.execute(run) }.isFailure) {
				onRoomRenamed(ConnectorRoomRenameState.Outcome(room, name, RenameResult.FAILED))
			}
		}
		activeRenameDialog = dialog
		dialog.show()
		dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { submit() }
	}

	private fun onRoomRenamed(outcome: ConnectorRoomRenameState.Outcome?) {
		if (outcome == null) return
		roomRename.outcome.value = null
		roomRename.pending = false
		invalidateOptionsMenu()
		if (outcome.roomId != threadId) return
		if (outcome.result == RenameResult.RENAMED) {
			threadTitle = outcome.name
			storedRoomName = outcome.name
			intent.putExtra(THREAD_TITLE, outcome.name)
			supportActionBar?.title = titleText(outcome.name, outcome.name)
		}
		val message = when (outcome.result) {
			RenameResult.RENAMED -> R.string.connector_rename_room_done
			RenameResult.FORBIDDEN -> R.string.connector_rename_room_forbidden
			RenameResult.OFFLINE -> R.string.matrix_room_invite_offline
			RenameResult.SESSION_LOST -> R.string.matrix_room_invite_session_lost
			RenameResult.FAILED -> R.string.connector_rename_room_failed
		}
		Toast.makeText(this, message, Toast.LENGTH_LONG).show()
	}

	private fun canEditTopic(): Boolean = editableTopic?.first == threadId &&
		!roomRename.topicPending &&
		connector is ConnectorRoomTopicEditor &&
		connector?.isEnabled() == true &&
		connector?.isAuthorized() == true

	// Runs on ioExecutor.
	private fun checkTopicEdit(owner: ReadOnlyConnector, room: String) {
		if (owner !is ConnectorRoomTopicEditor) return
		val topic = owner.prepareTopicEdit(room)?.currentTopic()
		runOnUiThread {
			if (isFinishing || isDestroyed || connector !== owner || threadId != room) return@runOnUiThread
			editableTopic = topic?.let { room to it }
			val draft = roomRename.topicDraft?.takeIf { it.first == room && topic != null }
				?: return@runOnUiThread
			roomRename.topicDraft = null
			showTopicEdit(draft.second, roomRename.topicBaseline)
		}
	}

	private fun showTopicEdit(initial: String, baseline: String = initial) {
		if (!canEditTopic() || isFinishing || isDestroyed) return
		val owner = connector ?: return
		val room = threadId
		val prepared = (owner as ConnectorRoomTopicEditor).prepareTopicEdit(room) ?: return
		roomRename.topicBaseline = baseline
		val input = EditText(this).apply {
			id = android.R.id.edit
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
				InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
			minLines = 3
			maxLines = 8
			isSaveEnabled = false
			setText(initial)
			setSelection(text.length)
		}
		val dialog = AlertDialog.Builder(this)
			.setTitle(R.string.connector_edit_topic)
			.setPositiveButton(android.R.string.ok, null)
			.setNegativeButton(android.R.string.cancel, null)
			.create()
		val pad = (24 * resources.displayMetrics.density).toInt()
		dialog.setView(input, pad, pad / 2, pad, 0)
		dialog.setOnDismissListener {
			if (activeTopicDialog === dialog) activeTopicDialog = null
		}
		fun submit() {
			if (!dialog.isShowing || connector !== owner || threadId != room) return
			val typed = input.text.toString()
			val topic = ConnectorRoomTopicEditor.normalizeTopic(typed)
			if (typed == baseline) return dialog.dismiss()
			if (topic == null) {
				input.error = getString(R.string.connector_edit_topic_too_long)
				return
			}
			if (topic == ConnectorRoomTopicEditor.normalizeTopic(baseline)) return dialog.dismiss()
			dialog.dismiss()
			val state = roomRename
			state.topicPending = true
			val run = Runnable {
				val result = prepared.setTopic(topic)
				state.topicOutcome.postValue(ConnectorRoomRenameState.Outcome(room, topic, result))
			}
			if (runCatching { ioExecutor.execute(run) }.isFailure) {
				onTopicSaved(ConnectorRoomRenameState.Outcome(room, topic, RenameResult.FAILED))
			}
		}
		activeTopicDialog = dialog
		dialog.show()
		dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { submit() }
	}

	private fun onTopicSaved(outcome: ConnectorRoomRenameState.Outcome?) {
		if (outcome == null) return
		roomRename.topicOutcome.value = null
		roomRename.topicPending = false
		if (outcome.roomId != threadId) return
		if (outcome.result == RenameResult.RENAMED) {
			editableTopic = outcome.roomId to outcome.name
			bindRoomDetails(outcome.name, roomAlias)
		}
		val message = when (outcome.result) {
			RenameResult.RENAMED -> R.string.connector_edit_topic_done
			RenameResult.FORBIDDEN -> R.string.connector_edit_topic_forbidden
			RenameResult.OFFLINE -> R.string.matrix_room_invite_offline
			RenameResult.SESSION_LOST -> R.string.matrix_room_invite_session_lost
			RenameResult.FAILED -> R.string.connector_edit_topic_failed
		}
		Toast.makeText(this, message, Toast.LENGTH_LONG).show()
	}

	private fun showRoomNotifications() {
		val active = connector as?
			org.briarproject.briar.api.connector.ConnectorRoomNotifications ?: return
		val room = threadId
		val owner = connector
		val prepared = active.prepareRoomNotifications(room) ?: return
		val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
			.setTitle(R.string.connector_room_notifications)
			.setMessage(R.string.connector_conversation_loading)
			.setPositiveButton(R.string.connector_room_mute, null)
			.setNegativeButton(android.R.string.cancel, null)
			.create()
		var confirmed: Boolean? = null
		fun current() = !isFinishing &&
			!isDestroyed &&
			connector === owner &&
			threadId == room &&
			prepared.isCurrent()
		fun finish(result: Boolean?, sequence: Int, written: Boolean) {
			if (!current()) return
			if (result != null) {
				confirmed = result
				// The write may outlive the dialog, but must not replace a newer operation.
				if (sequence == roomMuteSequence && !roomMuteWritePending && canQuickMuteRoom()) {
					if (written) roomMuteSequence++
					roomMuteOwner.begin()
					roomMuteReadPending = false
					val changed = roomMutedState != result
					roomMutedState = result
					if (changed) invalidateOptionsMenu()
				}
			}
			if (!dialog.isShowing) return
			dialog.setMessage(
				getString(
					when (confirmed) {
						true -> R.string.connector_room_muted
						false -> R.string.connector_room_unmuted
						null -> R.string.connector_room_notifications_failed
					},
				),
			)
			val button = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
			button.setText(
				when (confirmed) {
					true -> R.string.connector_room_unmute
					false -> R.string.connector_room_mute
					null -> R.string.connector_conversation_refresh
				},
			)
			button.isEnabled = true
			if (result == null) {
				android.widget.Toast.makeText(
					this,
					R.string.connector_room_notifications_failed,
					android.widget.Toast.LENGTH_LONG,
				).show()
			}
		}
		fun load(update: Boolean?) {
			dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).isEnabled = false
			val sequence = if (update == null) roomMuteSequence else ++roomMuteSequence
			try {
				ioExecutor.execute {
					val result = try {
						if (!prepared.isCurrent()) {
							null
						} else if (update == null) {
							prepared.readMuted()
						} else {
							prepared.setMuted(update)
						}
					} catch (_: RuntimeException) {
						null
					}
					runOnUiThread { finish(result, sequence, update != null) }
				}
			} catch (_: RuntimeException) {
				finish(null, sequence, false)
			}
		}
		dialog.show()
		dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
			load(confirmed?.not())
		}
		load(null)
	}

	private fun renderSubtitle() {
		val muted = if (roomMutedState == true && canQuickMuteRoom()) {
			getString(R.string.connector_room_muted_header)
		} else {
			null
		}
		supportActionBar?.subtitle =
			listOfNotNull(muted, headerDetails).joinToString(" · ").ifEmpty { null }
	}

	private fun resetRoomMuteState() {
		roomMuteOwner.invalidate()
		roomMutedState = null
		roomMuteReadPending = false
		roomMuteWritePending = false
	}

	private fun canQuickMuteRoom(): Boolean = connector is ConnectorRoomNotifications &&
		connector?.source?.id == ConnectorSources.MATRIX_ID &&
		connector?.isEnabled() == true &&
		connector?.isAuthorized() == true &&
		hasValidThreadId(threadId)

	private fun runRoomMuteOp(
		prepared: ConnectorRoomNotifications.PreparedNotifications,
		owner: ReadOnlyConnector,
		room: String,
		op: () -> Boolean?,
		finish: (Boolean?, Boolean) -> Unit,
	) {
		val generation = roomMuteOwner.begin()
		fun deliver(result: Boolean?, sessionCurrent: Boolean) {
			if (roomMuteOwner.owns(generation) &&
				connector === owner &&
				threadId == room &&
				!isFinishing &&
				!isDestroyed
			) {
				finish(result, sessionCurrent)
			}
		}
		try {
			ioExecutor.execute {
				if (!roomMuteOwner.owns(generation)) return@execute
				val current = owner.isEnabled() && owner.isAuthorized() && prepared.isCurrent()
				val result = if (current) {
					try {
						op()
					} catch (_: RuntimeException) {
						null
					}
				} else {
					null
				}
				val stillCurrent = current && prepared.isCurrent()
				runOnUiThread { deliver(result, stillCurrent) }
			}
		} catch (_: RuntimeException) {
			deliver(null, prepared.isCurrent())
		}
	}

	private fun canStartRoomMuteOp(): Boolean =
		::ioExecutor.isInitialized && canQuickMuteRoom() && !isFinishing && !isDestroyed

	internal fun refreshRoomMutedState() {
		if (roomMuteReadPending || roomMuteWritePending || !canStartRoomMuteOp()) return
		val owner = connector ?: return
		val active = owner as? ConnectorRoomNotifications ?: return
		val room = threadId
		val prepared = active.prepareRoomNotifications(room)?.takeIf { it.isCurrent() } ?: return
		roomMuteReadPending = true
		runRoomMuteOp(prepared, owner, room, prepared::readMuted) { result, sessionCurrent ->
			roomMuteReadPending = false
			val previous = roomMutedState
			roomMutedState = if (sessionCurrent && owner.isEnabled() && owner.isAuthorized()) {
				result
			} else {
				null
			}
			if (roomMutedState != previous) invalidateOptionsMenu()
		}
	}

	internal fun toggleQuickRoomMute() {
		val currentMuted = roomMutedState ?: return
		if (roomMuteWritePending || !canStartRoomMuteOp()) return
		val owner = connector ?: return
		val active = owner as? ConnectorRoomNotifications ?: return
		val room = threadId
		val targetMuted = !currentMuted
		val prepared = active.prepareRoomNotifications(room)
		if (prepared == null) {
			Toast.makeText(this, R.string.connector_room_notifications_failed, Toast.LENGTH_LONG).show()
			return
		}
		if (!prepared.isCurrent()) {
			roomMutedState = null
			invalidateOptionsMenu()
			return
		}
		roomMuteReadPending = false
		roomMuteWritePending = true
		roomMuteSequence++
		invalidateOptionsMenu()
		runRoomMuteOp(prepared, owner, room, { prepared.setMuted(targetMuted) }) { result, current ->
			roomMuteWritePending = false
			if (!current || !owner.isEnabled() || !owner.isAuthorized()) {
				roomMutedState = null
				invalidateOptionsMenu()
				return@runRoomMuteOp
			}
			if (result != null) roomMutedState = result
			invalidateOptionsMenu()
			val acknowledged = result == targetMuted
			val messageRes = if (acknowledged) {
				if (targetMuted) R.string.connector_room_muted else R.string.connector_room_unmuted
			} else {
				R.string.connector_room_notifications_failed
			}
			Toast.makeText(
				this,
				messageRes,
				if (acknowledged) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
			).show()
		}
	}

	internal fun retryRefresh() {
		retryRequested = true
		retryCoalescer.onUpdate()
	}

	override fun onDestroy() {
		ignoreObservation?.close()
		ConnectorDraftStore.removeRestoreListener(draftRestoreListener)
		ConnectorDraftStore.mergeListeners.remove(unsentListener)
		roomDetailsDialog?.dismiss()
		roomLinkDialog?.dismiss()
		olderGeneration++
		stopRoomObserver()
		stopTypingObserver()
		retryCoalescer.cancel()
		resetActiveDownloads()
		if (isChangingConfigurations) retainDownloads()
		clearOwnedDownloads()
		dayPicker?.dismiss()
		dayPicker = null
		findDatePickerDialog?.dismiss()
		findDatePickerDialog = null
		dismissFindResultsDialog()
		dismissPinnedMessages()
		dropPinActions()
		activeMembersDialog?.dismiss()
		activeMembersDialog = null
		activeRenameDialog?.let {
			if (isChangingConfigurations) {
				roomRename.draft = threadId to it.findViewById<EditText>(android.R.id.edit)!!.text.toString()
			}
			it.dismiss()
		}
		activeTopicDialog?.let {
			if (isChangingConfigurations) {
				val typed = it.findViewById<EditText>(android.R.id.edit)!!.text.toString()
				roomRename.topicDraft = threadId to typed
			}
			it.dismiss()
		}
		resetMentionSuggest()
		activePollDialog?.dismiss()
		activeReactionSendersDialog?.dismiss()
		activeReactionSendersDialog = null
		activeForwardDialog?.dismiss()
		activeForwardDialog = null
		activeDownloadNoticeDialog?.dismiss()
		activeDownloadNoticeDialog = null
		activeDownloadedFilesDialog?.dismiss()
		activeDownloadedFilesDialog = null
		activeDiscardDraftDialog?.dismiss()
		activeDiscardDraftDialog = null
		dismissCopySeveral()
		activeImageSourceDialog?.dismiss()
		activeImageSourceDialog = null
		if (isFinishing && ::imageUpload.isInitialized) imageUpload.clearCaptures()
		sendResultSnackbar?.dismiss()
		sendResultSnackbar = null
		forwardFailedSnackbar?.dismiss()
		forwardFailedSnackbar = null
		editFailedSnackbar?.dismiss()
		editFailedSnackbar = null
		deleteFailedSnackbar?.dismiss()
		deleteFailedSnackbar = null
		reactionFailedSnackbar?.dismiss()
		reactionFailedSnackbar = null
		saveFileSnackbar?.dismiss()
		saveFileSnackbar = null
		dismissDownloadFailedSnackbar()
		loadFailedSnackbar?.dismiss()
		loadFailedSnackbar = null
		lastLoadFailed = false
		typing?.stop()
		leaveOwner.invalidate()
		unreadOwner.invalidate()
		resetRoomMuteState()
		activePinRoomDialog?.dismiss()
		activePinRoomDialog = null
		synchronized(unreadAnchorLock) { loadOwner.invalidate() }
		retryOwner.invalidate()
		inFlightRetryIds.clear()
		thumbnailManager?.clear()
		thumbnailManager = null
		super.onDestroy()
	}

	private fun isNotificationIntent(intent: Intent?): Boolean =
		intent?.action?.startsWith(MATRIX_ROOM_ACTION_PREFIX) == true

	internal fun fallbackToInbox() {
		if (isFinishing || isDestroyed) return
		val fallback = Intent(this, NavDrawerActivity::class.java).apply {
			flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
		}
		startActivity(fallback)
		finish()
	}

	private fun loadMessages(showLoading: Boolean = true, isInitialOpen: Boolean = false) {
		automaticRefreshRunning = !showLoading
		val loadGeneration = synchronized(unreadAnchorLock) { loadOwner.begin() }
		val activeConnector = connector
		val roomId = threadId
		if (activeConnector == null || !hasValidThreadId(roomId)) {
			if (isInitialOpen && isNotificationIntent(intent)) {
				fallbackToInbox()
				return
			}
			showMessages(loadGeneration, ConnectorConversationMessageListState(), LOAD_FAILED)
			return
		}
		if (showLoading && messageState.messages.isEmpty()) {
			submitMessageState(
				messageState.copy(
					emptyText = getString(emptyTextForState(LOADING), sourceName),
					isLoading = true,
				),
			)
		}
		val load = Runnable {
			if (!loadOwner.owns(loadGeneration)) {
				roomUpdateCoalescer?.onRefreshCompleted()
				retryCoalescer.onRefreshCompleted()
				return@Runnable
			}
			try {
				if (!activeConnector.isEnabled() || !activeConnector.isAuthorized()) {
					if (isInitialOpen && isNotificationIntent(intent)) {
						runOnUiThread { fallbackToInbox() }
						return@Runnable
					}
					val availability = if (!activeConnector.isEnabled()) {
						DISABLED
					} else if (activeConnector.isSessionExpired()) {
						SESSION_EXPIRED
					} else {
						ACCOUNT_UNAVAILABLE
					}
					showMessages(
						loadGeneration,
						ConnectorConversationMessageListState(),
						availability,
					)
					return@Runnable
				}
				if (!loadOwner.owns(loadGeneration)) {
					roomUpdateCoalescer?.onRefreshCompleted()
					retryCoalescer.onRefreshCompleted()
					return@Runnable
				}
				val ignorer = activeConnector as? ConnectorUserIgnorer
				val prepared = ignorer?.prepareUserIgnore()
				val unknown = prepared != null &&
					prepared.ignoredUsers() == null &&
					ignorer.confirmedIgnored() == null
				val result = if (unknown && activeConnector.isSessionExpired()) {
					ConnectorMessageReadResult.SessionExpired
				} else if (unknown) {
					ConnectorMessageReadResult.LoadFailed
				} else {
					activeConnector.getRecentMessageReadResult(threadId, MESSAGE_LIMIT)
				}
				when (result) {
					is ConnectorMessageReadResult.Success -> {
						val state = ConnectorConversationMessageListState(
							ConnectorConversationMessageItem.fromMessages(result.messages),
						)
						captureUnreadAnchor(activeConnector, loadGeneration, roomId, state.messages)
						val topic = try {
							activeConnector.getThreadTopic(threadId)
						} catch (e: RuntimeException) {
							null
						}
						val isEncrypted = try {
							activeConnector.getThreadEncryption(threadId)
						} catch (e: RuntimeException) {
							READ_MARKER_LOG.warning("Loading a connector room encryption state failed")
							null
						}
						val memberCount = try {
							activeConnector.getThreadMemberCount(threadId)
						} catch (e: RuntimeException) {
							null
						}
						val alias = try {
							activeConnector.getThreadCanonicalAlias(threadId)
						} catch (e: RuntimeException) {
							null
						}
						showMessages(loadGeneration, state, EMPTY, topic, isEncrypted, memberCount, alias)
						checkRoomRename(activeConnector, roomId)
						checkTopicEdit(activeConnector, roomId)
						if (isInitialOpen || result.messages.isNotEmpty()) {
							markThreadRead(loadGeneration)
						}
					}
					ConnectorMessageReadResult.SessionExpired -> {
						if (isInitialOpen && isNotificationIntent(intent)) {
							runOnUiThread { fallbackToInbox() }
							return@Runnable
						}
						showMessages(
							loadGeneration,
							ConnectorConversationMessageListState(),
							SESSION_EXPIRED,
						)
					}
					ConnectorMessageReadResult.LoadFailed -> {
						if (isInitialOpen && isNotificationIntent(intent)) {
							runOnUiThread { fallbackToInbox() }
							return@Runnable
						}
						showMessages(
							loadGeneration,
							ConnectorConversationMessageListState(),
							LOAD_FAILED,
						)
					}
				}
			} catch (e: RuntimeException) {
				if (isInitialOpen && isNotificationIntent(intent)) {
					runOnUiThread { fallbackToInbox() }
					return@Runnable
				}
				showMessages(
					loadGeneration,
					ConnectorConversationMessageListState(),
					LOAD_FAILED,
				)
			}
		}
		try {
			ioExecutor.execute(load)
		} catch (_: RuntimeException) {
			if (isInitialOpen && isNotificationIntent(intent)) {
				fallbackToInbox()
			} else {
				showMessages(loadGeneration, ConnectorConversationMessageListState(), LOAD_FAILED)
			}
		}
	}

	private fun captureUnreadAnchor(
		activeConnector: org.briarproject.briar.api.connector.ReadOnlyConnector,
		generation: Long,
		roomId: String,
		messages: List<ConnectorConversationMessageItem>,
	) {
		if (unreadCaptured || !loadOwner.owns(generation)) return
		val count = if (activeConnector.source.id == ConnectorSources.MATRIX_ID) {
			try {
				activeConnector.getThreadUnreadCount(roomId)
			} catch (e: RuntimeException) {
				null
			}
		} else {
			null
		}
		synchronized(unreadAnchorLock) {
			if (unreadCaptured || !loadOwner.owns(generation)) return
			unreadAnchorId = unreadAnchor(messages, count)
			unreadCaptured = true
		}
	}

	// Runs on ioExecutor, already inside loadMessages' load block. Re-checks loadOwner so a
	// stale/cancelled load (e.g. the activity moved to a different thread) cannot still mark a
	// room read after this screen no longer owns it.
	private fun markThreadRead(loadGeneration: Long) {
		val marker = readMarker ?: return
		synchronized(readStateLock) {
			if (unreadPending || !loadOwner.owns(loadGeneration)) return
			// A failure leaves the room unread; the next open/refresh calls this again, so no
			// retry loop is needed. The message is deliberately content-free.
			val marked = try {
				marker.markThreadRead(threadId)
			} catch (e: RuntimeException) {
				false
			}
			if (!marked) READ_MARKER_LOG.warning("Marking a connector conversation read failed")
		}
	}

	private fun canLeaveRoom(): Boolean = connector is ConnectorRoomLeaver &&
		connector?.source?.id == ConnectorSources.MATRIX_ID &&
		connector?.isEnabled() == true &&
		connector?.isAuthorized() == true &&
		hasValidThreadId(threadId)

	private fun confirmLeaveRoom() {
		if (leavePending ||
			!canLeaveRoom() ||
			isFinishing ||
			isDestroyed ||
			supportFragmentManager.isStateSaved ||
			supportFragmentManager.findFragmentByTag(ConnectorLeaveRoomDialogFragment.TAG) != null
		) {
			return
		}
		val roomName = topicSubtitle(threadTitle) ?: threadId
		ConnectorLeaveRoomDialogFragment.newInstance(threadId, roomName)
			.showNow(supportFragmentManager, ConnectorLeaveRoomDialogFragment.TAG)
	}

	internal fun confirmLeaveRoom(confirmedThreadId: String) {
		if (leavePending ||
			confirmedThreadId != threadId ||
			!canLeaveRoom() ||
			isFinishing ||
			isDestroyed
		) {
			return
		}
		val active = connector ?: return
		val room = confirmedThreadId
		val prepared = (active as ConnectorRoomLeaver).prepareLeave(room)
		val generation = leaveOwner.begin()
		fun current() = leaveOwner.owns(generation) &&
			connector === active &&
			threadId == room &&
			!isFinishing &&
			!isDestroyed &&
			active.isAuthorized() &&
			prepared?.isCurrent() != false
		if (!leavePending && current()) {
			leavePending = true
			invalidateOptionsMenu()
			fun complete(success: Boolean) {
				if (!current()) return
				leavePending = false
				invalidateOptionsMenu()
				if (success) {
					ConnectorDraftStore.clearDraft(
						intent?.getStringExtra(SOURCE_ID) ?: connector?.source?.id,
						room,
					)
					// finish() triggers onPause(), whose saveDraft() would otherwise
					// resurrect the just-cleared draft from the still-populated field.
					if (::composeText.isInitialized) composeText.setText("")
					// ContactListFragment.onStart reloads the unified inbox on return.
					finish()
				} else {
					BriarSnackbarBuilder()
						.setAction(R.string.connector_leave_room_retry) { confirmLeaveRoom() }
						.make(list, R.string.connector_leave_room_failed, Snackbar.LENGTH_LONG)
						.show()
				}
			}
			try {
				ioExecutor.execute {
					if (!current()) return@execute
					val success = try {
						prepared?.leave() == true
					} catch (e: RuntimeException) {
						false
					}
					runOnUiThread { complete(success) }
				}
			} catch (_: RuntimeException) {
				complete(false)
			}
		}
	}

	private fun canMarkUnread(): Boolean = connector is ConnectorUnreadMarker &&
		connector?.isEnabled() == true &&
		connector?.isAuthorized() == true &&
		hasValidThreadId(threadId)

	private fun markUnreadAndClose() {
		if (unreadPending || !canMarkUnread()) return
		val activeConnector = connector ?: return
		val room = threadId
		val prepared = (activeConnector as ConnectorUnreadMarker).prepareMarkUnread(room)
		val generation = unreadOwner.begin()
		unreadPending = true
		invalidateOptionsMenu()
		fun complete(success: Boolean) {
			if (!unreadOwner.owns(generation) ||
				threadId != room ||
				isFinishing ||
				isDestroyed ||
				!activeConnector.isAuthorized() ||
				prepared?.isCurrent() == false
			) {
				return
			}
			if (success) {
				finish()
			} else {
				unreadPending = false
				invalidateOptionsMenu()
				BriarSnackbarBuilder().make(
					list,
					R.string.connector_mark_unread_failed,
					Snackbar.LENGTH_LONG,
				).show()
			}
		}
		try {
			ioExecutor.execute {
				// Only background work takes this lock: finish an active read before setting unread.
				val success = synchronized(readStateLock) {
					if (!unreadOwner.owns(generation) ||
						threadId != room ||
						!activeConnector.isAuthorized()
					) {
						return@execute
					}
					try {
						prepared?.markUnread() == true
					} catch (e: RuntimeException) {
						false
					}
				}
				runOnUiThread { complete(success) }
			}
		} catch (_: RuntimeException) {
			complete(false)
		}
	}

	private class RoomDetailsCopy(val text: String, val toastRes: Int)

	internal fun copyRoomIdentifier(sdkInt: Int = Build.VERSION.SDK_INT) {
		if (isFinishing || isDestroyed) return
		val copy = roomDetailsCopy ?: return
		val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
		val label = getString(R.string.connector_room_details)
		clipboard.setPrimaryClip(ClipData.newPlainText(label, copy.text))
		if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
			Toast.makeText(this, copy.toastRes, Toast.LENGTH_SHORT).show()
		}
	}

	internal fun copyRoomTopic(sdkInt: Int = Build.VERSION.SDK_INT) {
		if (isFinishing || isDestroyed) return
		val topic = roomTopic ?: return
		val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
		val label = getString(R.string.connector_room_details)
		clipboard.setPrimaryClip(ClipData.newPlainText(label, topic))
		if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
			Toast.makeText(this, R.string.connector_room_topic_copied, Toast.LENGTH_SHORT).show()
		}
	}

	internal fun bindRoomDetails(topic: String?, canonicalAlias: String?, roomId: String = threadId) {
		val header = findViewById<View>(androidx.appcompat.R.id.action_bar) ?: return
		val alias = normalizeHeaderText(canonicalAlias)
		val description = topic?.replace("\r\n", "\n")?.replace('\r', '\n')
			?.replace(Regex("[\\p{Cc}\\p{Cf}\\p{Cs}&&[^\\n\\t]]"), "")
			?.trim()?.takeIf { it.isNotEmpty() }
		roomTopic = description
		val matrixRoomId = roomId.takeIf {
			connector?.source?.id == ConnectorSources.MATRIX_ID && hasValidThreadId(it)
		}
		val identifiers = listOfNotNull(
			alias?.let { getString(R.string.connector_room_alias, it) },
			matrixRoomId?.let { getString(R.string.connector_room_id, it) },
		).joinToString("\n").takeIf { it.isNotEmpty() }
		val message = listOfNotNull(identifiers, description).joinToString("\n\n")
		roomDetailsCopy = matrixRoomId?.let { id ->
			if (alias != null) {
				RoomDetailsCopy(alias, R.string.connector_room_alias_copied)
			} else {
				RoomDetailsCopy(id, R.string.connector_room_id_copied)
			}
		}
		if (message.isEmpty()) {
			roomDetailsDialog?.dismiss()
			roomDetailsDialog = null
			roomLinkDialog?.dismiss()
			header.setOnClickListener(null)
			header.isClickable = false
			return
		}
		roomDetailsDialog?.let { showRoomDetailsMessage(it, message, description) }
		header.setOnClickListener {
			if (isFinishing || isDestroyed) return@setOnClickListener
			if (roomDetailsDialog?.isShowing == true) return@setOnClickListener
			val editable = canEditTopic()
			val dialog = AlertDialog.Builder(this)
				.setTitle(R.string.connector_room_details)
				.setMessage(message)
				.setPositiveButton(
					if (editable) R.string.connector_edit_topic else android.R.string.ok,
				) { _, _ -> editableTopic?.takeIf { editable }?.let { showTopicEdit(it.second) } }
				.setNegativeButton(R.string.connector_room_copy_topic) { _, _ -> copyRoomTopic() }
				.apply {
					if (roomDetailsCopy != null) {
						setNeutralButton(R.string.connector_room_copy) { _, _ -> copyRoomIdentifier() }
					}
				}
				.show()
			showRoomDetailsMessage(dialog, message, description)
			roomDetailsDialog = dialog
			dialog.setOnDismissListener {
				if (roomDetailsDialog === dialog) roomDetailsDialog = null
			}
		}
	}

	/** Links only the topic, so that room identifiers stay plain text. */
	private fun showRoomDetailsMessage(dialog: AlertDialog, message: String, topic: String?) {
		dialog.getButton(DialogInterface.BUTTON_NEGATIVE)?.visibility =
			if (topic == null) View.GONE else View.VISIBLE
		val view = dialog.findViewById<TextView>(android.R.id.message) ?: return
		if (topic == null || !ConnectorMessageLinks.hasWebLink(topic)) {
			view.text = message
			view.movementMethod = null
			return
		}
		view.text = topic
		ConnectorMessageLinks.linkify(view, null, ::showRoomLinkInspection)
		view.text = SpannableStringBuilder(message.removeSuffix(topic)).append(view.text)
	}

	private fun showRoomLinkInspection(url: String) {
		if (isFinishing || isDestroyed) return
		val dialog = AlertDialog.Builder(this, R.style.BriarDialogTheme)
			.setTitle(R.string.connector_link_inspect_title)
			.setMessage(url)
			.setPositiveButton(R.string.connector_link_inspect_copy) { _, _ ->
				ConnectorConversationAdapter.copyLinkToClipboard(this, url)
			}
			.setNeutralButton(R.string.connector_link_inspect_open) { _, _ ->
				roomDetailsDialog?.findViewById<TextView>(android.R.id.message)
					?.let { ConnectorMessageLinks.showLinkDialog(it, url) }
			}
			.setNegativeButton(R.string.close, null)
			.show()
		dialog.findViewById<TextView>(android.R.id.message)?.apply {
			typeface = Typeface.MONOSPACE
			setTextIsSelectable(true)
		}
		roomLinkDialog = dialog
	}

	private fun showMessages(
		loadGeneration: Long,
		state: ConnectorConversationMessageListState,
		availabilityState: ConnectorConversationAvailabilityState,
		topic: String? = null,
		isEncrypted: Boolean? = null,
		memberCount: Int? = null,
		canonicalAlias: String? = null,
	) {
		runOnUiThread {
			try {
				if (!loadOwner.owns(loadGeneration)) return@runOnUiThread
				if (availabilityState == EMPTY) roomAlias = canonicalAlias
				if (connector?.source?.id == ConnectorSources.MATRIX_ID) {
					bindRoomDetails(topic, canonicalAlias)
				}
				bindTopic(
					supportActionBar,
					topic,
					encryptionLabelRes(isEncrypted)?.let(::getString),
					memberCount?.takeIf { it > 0 }?.let {
						resources.getQuantityString(R.plurals.connector_conversation_members, it, it)
					},
					canonicalAlias,
				)
				headerDetails = supportActionBar?.subtitle
				renderSubtitle()
				automaticRefreshRunning = false
				val next = if (availabilityState == EMPTY) {
					for (item in state.messages) {
						if (item.type == ConnectorMessageType.DELETED) {
							clearMessageDownload(item.stableId)
						}
					}
					// Retained history and downloads wait until the room returns messages again.
					if (state.messages.isNotEmpty() && restoredRows.isNotEmpty()) {
						messageState = messageState.copy(messages = restoredRows)
						olderRows = restoredRows
						restoredRows = emptyList()
					}
					val serverRows = mergeOlderRows(olderRows, state.messages)
					if (olderRows.isNotEmpty()) olderRows = serverRows
					unfilteredRows = serverRows
					messageState.reconcile(serverRows).copy(isLoading = false)
				} else {
					state
				}
				val nextState = next.withAvailabilityState(
					availabilityState,
					if (availabilityState == EMPTY) next else messageState,
					getString(emptyTextForState(availabilityState), sourceName),
				)
				submitMessageState(nextState)
				if (availabilityState == SESSION_EXPIRED) {
					dismissPinnedMessages()
					dropPinActions()
					dropRoomSuccessor()
				} else {
					refreshPinAccess()
					refreshRoomSuccessor()
				}
				if (availabilityState == EMPTY && pinnedRestore) {
					pinnedRestore = false
					showPinnedMessages()
				}
				// A failed load keeps the request so that a retry can still find the message.
				if (availabilityState != LOAD_FAILED) restoreForwardPicker(messageState.messages)
				if (availabilityState == EMPTY) {
					if (state.messages.isNotEmpty()) restoreDownloadedFiles()
					if (state.messages.isNotEmpty()) pendingCopy?.let { showCopySeveral(it) }
				} else if (availabilityState != LOAD_FAILED) {
					// The session ended, so no history may return with a later one.
					olderRows = emptyList()
					unfilteredRows = emptyList()
					olderReachedStart = false
					olderGeneration++ // Late older pages and downloads are discarded.
					olderLoading = false
					updateOlderUi()
					resetActiveDownloads()
					activeDownloadedFilesDialog?.dismiss()
					loadedDownloadedFiles(restoredRows + messageState.messages, threadId)
						.forEach { clearMissingCachedDownload(it.stableId) }
					restoredRows = emptyList()
					pendingDownloads = null
					dismissCopySeveral()
				}
				if (availabilityState == SESSION_EXPIRED) {
					lastLoadFailed = false
					retryRequested = false
					loadFailedSnackbar?.dismiss()
					loadFailedSnackbar = null
					list.setEmptyAction(R.string.connector_reconnect)
					list.setEmptyActionListener { launchReconnect() }
				} else if (availabilityState == LOAD_FAILED) {
					showLoadFailedFeedback(nextState.messages.isEmpty())
				} else {
					lastLoadFailed = false
					retryRequested = false
					loadFailedSnackbar?.dismiss()
					loadFailedSnackbar = null
					list.setEmptyAction("")
					list.setEmptyActionListener(null)
				}
			} finally {
				roomUpdateCoalescer?.onRefreshCompleted()
				retryCoalescer.onRefreshCompleted()
			}
		}
	}

	private fun showLoadFailedFeedback(isEmpty: Boolean) {
		if (isEmpty) {
			list.setEmptyAction(R.string.connector_conversation_retry_refresh)
		}
		val text = getString(R.string.connector_conversation_load_failed, sourceName)
		val shouldShowSnackbar = retryRequested || !lastLoadFailed
		lastLoadFailed = true
		retryRequested = false
		if (shouldShowSnackbar) {
			loadFailedSnackbar?.dismiss()
			loadFailedSnackbar = BriarSnackbarBuilder()
				.setAction(R.string.connector_conversation_retry_refresh) { retryRefresh() }
				.make(list, text, Snackbar.LENGTH_LONG)
				.also { it.show() }
		}
	}

	private fun launchReconnect() {
		val activeConnector = connector ?: return
		val reconnectAction = activeConnector as? ConnectorReconnectAction
		val navContext = ConnectorNavigationContext(
			source = activeConnector.source,
			threadId = threadId,
			threadTitle = intent.getStringExtra(THREAD_TITLE),
		)
		val prepared = reconnectAction?.prepareReconnect(navContext)
		if (prepared?.reconnect() != true) {
			// Session already restored elsewhere; just refresh this thread.
			loadMessages(showLoading = false)
			return
		}
		if (activeConnector.source.id == ConnectorSources.MATRIX_ID) {
			startActivity(Intent(this, MatrixSetupActivity::class.java))
		}
	}

	internal fun getLoadFailedSnackbar(): Snackbar? = loadFailedSnackbar

	internal fun startRoomObserver() {
		sweepOrphanedDownloads(cacheDir)
		val observer = connector as? ConnectorRoomObserver ?: return
		if (!hasValidThreadId(threadId)) return
		stopRoomObserver()
		val room = threadId
		lateinit var coalescer: ConnectorRoomUpdateCoalescer
		coalescer = ConnectorRoomUpdateCoalescer {
			runOnUiThread {
				val stillObserving = synchronized(this) { roomUpdateCoalescer === coalescer }
				if (stillObserving && !isFinishing && !isDestroyed) {
					loadMessages(showLoading = false)
				}
			}
		}
		synchronized(this) { roomUpdateCoalescer = coalescer }
		try {
			ioExecutor.execute {
				val sub = observer.observeRoom(room) {
					coalescer.onUpdate()
				}
				synchronized(this) {
					if (roomUpdateCoalescer === coalescer) {
						roomObserverSubscription = sub
					} else {
						sub?.cancel()
					}
				}
			}
		} catch (_: RuntimeException) {
			synchronized(this) {
				if (roomUpdateCoalescer === coalescer) {
					coalescer.cancel()
					roomUpdateCoalescer = null
				}
			}
		}
	}

	internal fun stopRoomObserver() {
		synchronized(this) {
			roomUpdateCoalescer?.cancel()
			roomUpdateCoalescer = null
			roomObserverSubscription?.cancel()
			roomObserverSubscription = null
		}
	}

	internal fun getTypingIndicator(): TextView = typingIndicator

	internal fun startTypingObserver() {
		val observer = connector as? ConnectorTypingObserver ?: return
		if (!hasValidThreadId(threadId)) return
		stopTypingObserver()
		val room = threadId
		val generation = Any()
		synchronized(this) {
			typingGeneration = generation
		}
		try {
			ioExecutor.execute {
				val sub = observer.observeTyping(room) { isTyping ->
					runOnUiThread {
						if (!isFinishing && !isDestroyed) {
							updateTypingIndicator(generation, isTyping)
						}
					}
				}
				synchronized(this) {
					if (typingGeneration === generation && threadId == room) {
						typingObserverSubscription = sub
					} else {
						sub?.cancel()
					}
				}
			}
		} catch (_: RuntimeException) {
			synchronized(this) {
				if (typingGeneration === generation) {
					typingGeneration = null
				}
			}
		}
	}

	internal fun stopTypingObserver() {
		synchronized(this) {
			typingGeneration = null
			typingObserverSubscription?.cancel()
			typingObserverSubscription = null
		}
		clearTypingIndicator()
	}

	internal fun updateTypingIndicator(generation: Any, isTyping: Boolean) {
		val stillObserving = synchronized(this) { typingGeneration === generation }
		if (!stillObserving) return
		if (isFinishing || isDestroyed) {
			clearTypingIndicator()
			return
		}
		typingIndicatorHandler.removeCallbacks(typingExpiryRunnable)
		if (isTyping) {
			typingIndicator.visibility = View.VISIBLE
			typingIndicatorHandler.postDelayed(typingExpiryRunnable, TYPING_EXPIRY_MS)
		} else {
			typingIndicator.visibility = View.GONE
		}
	}

	internal fun clearTypingIndicator() {
		typingIndicatorHandler.removeCallbacks(typingExpiryRunnable)
		if (::typingIndicator.isInitialized) {
			typingIndicator.visibility = View.GONE
		}
	}

	private fun updateJumpToLatestVisibility() {
		if (!::jumpToLatestButton.isInitialized) return
		val lastVisible = layoutManager.findLastVisibleItemPosition()
		val show = shouldShowJumpToLatest(lastVisible, adapter.itemCount)
		jumpToLatestButton.visibility = if (show) View.VISIBLE else View.GONE
		// Until the diff lands and is laid out, positions still describe the old rows.
		val stale = timelineDiffPending || list.recyclerView.hasPendingAdapterUpdates()
		if (!stale && !show && lastVisible >= 0) unseenMessageIds.clear()
		updateJumpToLatestCount(show)
	}

	private fun updateJumpToLatestCount(buttonShown: Boolean) {
		val count = unseenMessageIds.size
		val text = if (count > MAX_UNSEEN_COUNT) "$MAX_UNSEEN_COUNT+" else count.toString()
		jumpToLatestCount.text = text
		jumpToLatestCount.visibility = if (buttonShown && count > 0) View.VISIBLE else View.GONE
		jumpToLatestButton.contentDescription = when {
			count == 0 -> getString(R.string.connector_conversation_jump_to_latest)
			count > MAX_UNSEEN_COUNT ->
				getString(R.string.connector_jump_to_latest_many, MAX_UNSEEN_COUNT)
			else -> resources.getQuantityString(R.plurals.connector_jump_to_latest_new, count, count)
		}
	}

	private fun submitMessageState(
		incoming: ConnectorConversationMessageListState,
		scrollToMatch: Boolean = false,
	) {
		// Authors are learned before filtering, for reply targets and quotes.
		for (row in incoming.messages) {
			replyAuthors[row.connectorMessageId] =
				row.senderId?.let(::normalizeMatrixUserId).orEmpty()
		}
		val state = incoming.copy(messages = visible(incoming.messages))
		list.setEmptyText(state.emptyText)
		val rows = state.messages.toTimelineRows(unreadAnchorId = unreadAnchorId)
		val previousStatus = messageState.visibleStatusText
		unseenMessageIds.addAll(newIncomingMessageIds(messageState.messages, state.messages))
		messageState = state
		if (activePinnedDialog != null) {
			val now = state.messages.associateBy { it.stableId }
			if (pinnedShown.any { row ->
					val next = now[row.stableId]
					next == null || next.type != row.type || next.text != row.text
				}
			) {
				dismissPinnedMessages()
			}
		}
		timelineDiffPending = true
		searchState = searchState.withMessages(state.messages)
		adapter.submitList(rows) {
			timelineDiffPending = false
			if (!state.isLoading) list.showData()
			val savedLayoutManagerState = layoutManagerState
			val target = pendingFindId
			pendingFindId = null
			if (target != null && target == searchState.selectedId && canUseMatrixFind()) {
				layoutManagerState = null
				list.scrollToPosition(searchState.selectedRowIndex(rows))
			} else if (savedLayoutManagerState != null) {
				// Restore the scroll position from before a config change instead of
				// jumping to the end now that the async adapter update has landed.
				layoutManager.onRestoreInstanceState(savedLayoutManagerState)
				layoutManagerState = null
			} else if (scrollToMatch && searchState.selectedId != null) {
				scrollToSelectedMatch()
			} else if (!list.recyclerView.canScrollVertically(1)) {
				list.scrollToPosition(rows.lastIndex)
			}
			pendingReplyJump?.let {
				pendingReplyJump = null
				jumpToReplyParent(it)
			}
			updateJumpToLatestVisibility()
			list.recyclerView.post { updateJumpToLatestVisibility() }
		}
		if (state.isLoading && state.messages.isEmpty()) list.showProgressBar()
		state.visibleStatusText?.takeIf {
			it != previousStatus &&
				it != getString(R.string.connector_conversation_load_failed, sourceName)
		}?.let {
			BriarSnackbarBuilder()
				.make(list, it, Snackbar.LENGTH_LONG)
				.show()
		}
		updateFindUi()
		reconcileReplyTarget(state.messages)
		replyTarget?.let(::setReplyTarget) // The ignore list or the author may now be known.
		invalidateOptionsMenu()
		updateComposeBarVisibility()
	}

	private fun canUseMatrixFind(): Boolean = !isFinishing &&
		!isDestroyed &&
		::findBar.isInitialized &&
		findBar.visibility == View.VISIBLE &&
		connector?.source?.id == ConnectorSources.MATRIX_ID

	internal fun bindFindResultsTrigger() {
		findCount.minHeight = (48 * resources.displayMetrics.density).toInt()
		findCount.setOnClickListener { showFindResultsDialog() }
		findCount.isClickable = false
	}

	internal fun showFindResultsDialog(): AlertDialog? {
		val owner = connector.takeIf { canUseMatrixFind() } ?: return null
		val room = threadId
		val ids = searchState.matchIds.toHashSet()
		val shown = messageState.messages.filter {
			it.connectorSource == owner.source && it.connectorThreadId == room && it.stableId in ids
		}.ifEmpty { return null }
		dismissFindResultsDialog()
		val labels = shown.map(::formatFindResultLabel).toTypedArray()
		val checked = shown.indexOfFirst { it.stableId == searchState.selectedId }
		lateinit var dialog: AlertDialog
		dialog = AlertDialog.Builder(this, R.style.BriarDialogTheme)
			.setTitle(getString(R.string.connector_conversation_find_results_title, shown.size))
			.setSingleChoiceItems(labels, checked) { _, i ->
				if (activeFindResultsDialog !== dialog) return@setSingleChoiceItems
				dismissFindResultsDialog()
				shown.getOrNull(i)?.let { selectFindResult(it.stableId, room, owner) }
			}.setNegativeButton(R.string.close, null).create()
		dialog.setOnDismissListener {
			if (activeFindResultsDialog === dialog) activeFindResultsDialog = null
		}
		return dialog.also { activeFindResultsDialog = it }.apply { show() }
	}

	private fun dismissFindResultsDialog() {
		activeFindResultsDialog?.also { activeFindResultsDialog = null }?.dismiss()
	}

	private fun selectFindResult(stableId: String, room: String, owner: ReadOnlyConnector) {
		if (!canUseMatrixFind() || connector !== owner || threadId != room) return
		if (stableId !in searchState.matchIds) {
			val missing = R.string.connector_conversation_find_result_missing
			Toast.makeText(this, missing, Toast.LENGTH_SHORT).show()
			return
		}
		searchState = searchState.copy(selectedId = stableId)
		updateFindUi()
		if (timelineDiffPending) pendingFindId = stableId else scrollToSelectedMatch()
	}

	private fun formatFindResultLabel(item: ConnectorConversationMessageItem): String {
		val bidi = BidiFormatter.getInstance()
		val raw = if (item.isOutgoing) getString(R.string.you) else normalizeHeaderText(item.sender)
		val sender = (raw ?: normalizeHeaderText(item.senderId))
			?.let { bidi.unicodeWrap(boundFindText(it, 40)) }
		val time = item.dateMillis.takeIf { it > 0L }
			?.let { bidi.unicodeWrap(formatDateAbsolute(this, it)) }
		val header = listOfNotNull(sender, time)
			.reduceOrNull { a, b -> getString(R.string.connector_file_details, a, b) }
		val rawBody = when (item.type) {
			ConnectorMessageType.FILE -> downloadedFileName(item)
			ConnectorMessageType.POLL -> item.pollSearchText()
			else -> item.withLocationLabel(resources).text
		}
		val excerpt = bidi.unicodeWrap(boundFindExcerpt(rawBody, searchState.matchRangeIn(rawBody)))
		return listOfNotNull(header, excerpt).joinToString("\n")
	}

	internal fun bindFindDateControls() {
		findFromDate?.setOnClickListener { showFindDatePicker(isEnd = false) }
		findToDate?.setOnClickListener { showFindDatePicker(isEnd = true) }
		findDateReset?.setOnClickListener { resetFindDateRange() }
	}

	internal fun showFindDatePicker(isEnd: Boolean): DatePickerDialog? {
		if (!canUseMatrixFind()) return null
		val dayStarts = messageState.messages.mapNotNull { msg ->
			msg.dateMillis.takeIf {
				it > 0L && msg.type.isMessage
			}?.let { ConnectorSearchDate.fromMillis(it).toDayStartMillis() }
		}
		if (dayStarts.isEmpty()) return null
		val earliest = dayStarts.min()
		val latest = dayStarts.max()
		val current = if (isEnd) findDateRange.end else findDateRange.start
		val initial = ConnectorSearchDate.fromMillis(
			current?.toDayStartMillis()?.coerceIn(earliest, latest) ?: if (isEnd) latest else earliest,
		)
		val activeRoom = threadId
		val activeConnector = connector
		val dialog = DatePickerDialog(
			this,
			{ _, year, month, day ->
				if (canUseMatrixFind() && connector === activeConnector && threadId == activeRoom) {
					findDateRange = findDateRange.withBound(ConnectorSearchDate(year, month, day), isEnd)
					onFindQueryChanged()
				}
			},
			initial.year,
			initial.month,
			initial.dayOfMonth,
		).apply {
			datePicker.minDate = earliest
			datePicker.maxDate = latest
		}
		findDatePickerDialog?.dismiss()
		findDatePickerDialog = dialog
		dialog.setOnDismissListener { if (findDatePickerDialog === dialog) findDatePickerDialog = null }
		dialog.show()
		return dialog
	}

	internal fun resetFindDateRange() {
		if (!findDateRange.isActive) return
		findDateRange = ConnectorSearchDateRange()
		if (findBar.visibility == View.VISIBLE) onFindQueryChanged() else updateFindUi()
	}

	private fun onFindQueryChanged() {
		if (clearingFind) return
		val isMatrix = connector?.source?.id == ConnectorSources.MATRIX_ID
		searchState = searchState.withQuery(
			findQuery.text.toString(),
			messageState.messages,
			if (isMatrix) findSender?.text?.toString().orEmpty().trim() else "",
			isMatrix && findWholeWord?.isChecked == true,
			isMatrix && findLinksOnly?.isChecked == true,
			if (isMatrix) findDateRange else ConnectorSearchDateRange(),
			matchCase = isMatrix && findMatchCase?.isChecked == true,
			attachmentSuffix = if (isMatrix) findAttachmentSuffix?.text?.toString().orEmpty() else "",
			outgoingOnly = isMatrix && findOutgoingOnly?.isChecked == true,
			acrossLines = isMatrix && findAcrossLines?.isChecked == true,
		)
		updateFindUi()
		scrollToSelectedMatch()
	}

	private fun navigateFind(forward: Boolean) {
		val wrapped = searchState.wraps(forward)
		searchState = if (forward) searchState.next() else searchState.previous()
		updateFindUi()
		scrollToSelectedMatch()
		if (wrapped) {
			val notice = if (forward) {
				R.string.connector_find_wrapped_to_first
			} else {
				R.string.connector_find_wrapped_to_last
			}
			Toast.makeText(this, notice, Toast.LENGTH_SHORT).show()
		}
	}

	private fun closeFind() {
		// Hide first so none of the input resets search with a partially cleared filter.
		findBar.visibility = View.GONE
		findBackCallback.isEnabled = false
		findDatePickerDialog?.dismiss()
		findDatePickerDialog = null
		dismissFindResultsDialog()
		searchState = ConnectorConversationSearchState()
		resetFindInputs()
		updateFindUi()
	}

	private fun clearFindFilters() {
		// Search once after every input is reset, never with a partially cleared filter.
		clearingFind = true
		resetFindInputs()
		clearingFind = false
		onFindQueryChanged()
		findQuery.requestFocus()
	}

	private fun resetFindInputs() {
		findDateRange = ConnectorSearchDateRange()
		findQuery.setText("")
		findSender?.setText("")
		findAttachmentSuffix?.setText("")
		findWholeWord?.isChecked = false
		findMatchCase?.isChecked = false
		findLinksOnly?.isChecked = false
		findOutgoingOnly?.isChecked = false
		findAcrossLines?.isChecked = false
	}

	/** Starts a fresh find over loaded messages, using the name that timeline rows show. */
	private fun findMessagesFrom(label: String) {
		closeFind()
		toggleFind()
		findSender?.setText(label)
	}

	private fun onFindFromSenderClicked(item: ConnectorConversationMessageItem) {
		// A menu left open across a room switch must not search the new room.
		if (item.connectorThreadId != threadId || item.connectorSource != connector?.source) return
		findMessagesFrom(item.sender ?: return)
	}

	internal fun bindDirectChatAction() {
		adapter.onStartDirectChatClicked = if (BuildConfig.MATRIX_CONNECTOR_ENABLED &&
			connector?.source?.id == ConnectorSources.MATRIX_ID
		) {
			::onStartDirectChatClicked
		} else {
			null
		}
	}

	private fun onStartDirectChatClicked(item: ConnectorConversationMessageItem) {
		// A menu left open across a room switch must not act for the previous room.
		if (isFinishing ||
			isDestroyed ||
			item.connectorThreadId != threadId ||
			item.connectorSource != connector?.source
		) {
			return
		}
		val userId = item.senderId?.takeIf(::isDirectChatUserId) ?: return
		startActivity(MatrixSetupActivity.directChatIntent(this, userId))
	}

	private fun bindShowSenderMemberAction() {
		adapter.onShowSenderMemberClicked = if (connector is ConnectorRoomMembers &&
			connector?.source?.id == ConnectorSources.MATRIX_ID
		) {
			::onShowSenderMemberClicked
		} else {
			null
		}
	}

	private fun onShowSenderMemberClicked(item: ConnectorConversationMessageItem) {
		// A menu left open across a room switch must not act for the previous room.
		if (item.connectorThreadId != threadId || item.connectorSource != connector?.source) return
		showRoomMembers(canonicalMemberUserId(item.senderId) ?: return)
	}

	private fun toggleFind() {
		if (findBar.visibility == View.VISIBLE) {
			closeFind()
		} else {
			findBar.visibility = View.VISIBLE
			findBackCallback.isEnabled = true
			updateFindUi()
			findQuery.requestFocus()
		}
	}

	private var heldShortcutKey = KeyEvent.KEYCODE_UNKNOWN

	override fun dispatchKeyEvent(event: KeyEvent): Boolean =
		handleShortcut(event) || super.dispatchKeyEvent(event)

	/**
	 * Ctrl+F opens or focuses find, Escape closes it, and F3 / Shift+F3 step through matches
	 * while find is open. Ctrl+Down presses a shown jump-to-latest button. The rest of a handled
	 * press is consumed too, so a held key cannot type into find, repeat steps, or fall back to
	 * Back and leave the conversation.
	 */
	private fun handleShortcut(event: KeyEvent): Boolean {
		val key = event.keyCode
		if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) {
			val held = key == heldShortcutKey
			if (held && event.action == KeyEvent.ACTION_UP) heldShortcutKey = KeyEvent.KEYCODE_UNKNOWN
			return held
		}
		if (key == heldShortcutKey) heldShortcutKey = KeyEvent.KEYCODE_UNKNOWN
		val findVisible = findBar.visibility == View.VISIBLE
		val isFind = key == KeyEvent.KEYCODE_F && event.hasModifiers(KeyEvent.META_CTRL_ON)
		val isClose = key == KeyEvent.KEYCODE_ESCAPE && event.hasNoModifiers()
		val isLatest = key == KeyEvent.KEYCODE_DPAD_DOWN &&
			event.hasModifiers(KeyEvent.META_CTRL_ON)
		val isStep = key == KeyEvent.KEYCODE_F3 &&
			(event.hasNoModifiers() || event.hasModifiers(KeyEvent.META_SHIFT_ON))
		when {
			isFind && shouldShowFindAction(connector?.source?.id) ->
				if (findVisible) findQuery.requestFocus() else toggleFind()
			isClose && findVisible -> closeFind()
			isStep && findVisible -> navigateFind(forward = event.hasNoModifiers())
			isLatest && jumpToLatestButton.visibility == View.VISIBLE ->
				jumpToLatestButton.performClick()
			else -> return false
		}
		heldShortcutKey = key
		return true
	}

	/** Mirrors [handleShortcut] and [bindSendShortcut], so only keys that would act are listed. */
	@RequiresApi(Build.VERSION_CODES.N)
	override fun onProvideKeyboardShortcuts(
		data: MutableList<KeyboardShortcutGroup>,
		menu: Menu?,
		deviceId: Int,
	) {
		super.onProvideKeyboardShortcuts(data, menu, deviceId)
		if (!::composeText.isInitialized) return
		val items = mutableListOf<KeyboardShortcutInfo>()
		fun add(label: Int, key: Int, modifiers: Int = 0) =
			items.add(KeyboardShortcutInfo(getString(label), key, modifiers))
		val ctrl = KeyEvent.META_CTRL_ON
		val findVisible = findBar.visibility == View.VISIBLE
		if (shouldShowFindAction(connector?.source?.id)) {
			add(R.string.connector_conversation_find, KeyEvent.KEYCODE_F, ctrl)
		}
		if (findVisible) {
			add(R.string.connector_conversation_find_next, KeyEvent.KEYCODE_F3)
			add(
				R.string.connector_conversation_find_previous,
				KeyEvent.KEYCODE_F3,
				KeyEvent.META_SHIFT_ON,
			)
			add(R.string.matrix_conversation_close_find, KeyEvent.KEYCODE_ESCAPE)
		}
		if (jumpToLatestButton.visibility == View.VISIBLE) {
			add(R.string.connector_conversation_jump_to_latest, KeyEvent.KEYCODE_DPAD_DOWN, ctrl)
		}
		// A send or upload disables the composer, so its key listener does not run.
		if (composeBar.visibility == View.VISIBLE && composeText.isEnabled && !sendInFlight) {
			add(R.string.connector_conversation_send, KeyEvent.KEYCODE_ENTER, ctrl)
			if (lastReplyableMessage() != null) {
				add(R.string.connector_conversation_reply, KeyEvent.KEYCODE_DPAD_UP, ctrl)
			}
			if (composeText.length() == 0 &&
				connector is ConnectorMessageEditor &&
				lastEditableMessage() != null
			) {
				add(R.string.connector_conversation_edit, KeyEvent.KEYCODE_DPAD_UP)
			}
			// While find is open, Escape closes it before the composer sees the key.
			if (!findVisible && replyTarget != null) {
				add(R.string.connector_conversation_cancel_reply, KeyEvent.KEYCODE_ESCAPE)
			}
		}
		if (items.isNotEmpty()) {
			data.add(KeyboardShortcutGroup(getString(R.string.matrix_conversation_shortcuts), items))
		}
	}

	private fun olderAnchor(): ConnectorConversationMessageItem? =
		(unfilteredRows + messageState.messages).firstOrNull {
			it.localEchoStatus == null &&
				it.connectorThreadId == threadId &&
				it.connectorSource == connector?.source
		}

	private fun canLoadOlder(): Boolean = !olderLoading && !olderReachedStart && olderAnchor() != null

	private fun searchOlder() {
		if (searchState.isActive) loadOlderPage(scrollToMatch = true)
	}

	private fun loadEarlier() {
		if (connector?.source?.id == ConnectorSources.MATRIX_ID) {
			loadOlderPage(scrollToMatch = false)
		}
	}

	/** Find and the menu share this, so only one older page is ever in flight. */
	private fun loadOlderPage(
		scrollToMatch: Boolean,
		replyToJump: ConnectorConversationMessageItem? = null,
	) {
		val loader = connector as? ConnectorOlderMessageLoader ?: return
		val anchor = olderAnchor() ?: return
		if (!canLoadOlder()) return
		olderLoading = true
		val generation = ++olderGeneration
		val room = threadId
		updateOlderUi()
		val loadOlder = Runnable {
			val result = try {
				loader.loadOlderMessages(room, anchor.connectorMessageId, MESSAGE_LIMIT)
			} catch (e: RuntimeException) {
				ConnectorOlderMessageReadResult.LoadFailed
			}
			runOnUiThread {
				if (generation != olderGeneration || isFinishing || isDestroyed) return@runOnUiThread
				olderLoading = false
				when (result) {
					is ConnectorOlderMessageReadResult.Success -> {
						olderReachedStart = result.reachedStart
						val page = ConnectorConversationMessageItem.fromMessages(result.messages)
						val shown = messageState.messages.filter { it.localEchoStatus == null }
						val current = shown.associateBy { it.stableId }
						val loaded = unfilteredRows.ifEmpty { shown }.map { current[it.stableId] ?: it }
						olderRows = mergeOlderRows(page, loaded)
						unfilteredRows = olderRows
						pendingReplyJump = replyToJump
						submitMessageState(
							messageState.copy(
								messages = mergeOlderRows(page, messageState.messages),
							),
							scrollToMatch = scrollToMatch,
						)
						if (result.reachedStart && replyToJump == null) {
							showOlderFeedback(R.string.connector_search_older_end)
						}
					}
					ConnectorOlderMessageReadResult.LoadFailed ->
						showOlderFeedback(R.string.connector_search_older_failed)
					ConnectorOlderMessageReadResult.SessionExpired ->
						showOlderFeedback(R.string.connector_search_older_expired)
				}
				updateOlderUi()
			}
		}
		try {
			ioExecutor.execute(loadOlder)
		} catch (_: RuntimeException) {
			if (generation != olderGeneration || isFinishing || isDestroyed) return
			olderLoading = false
			showOlderFeedback(R.string.connector_search_older_failed)
			updateOlderUi()
		}
	}

	private fun updateOlderUi() {
		updateFindUi()
		invalidateOptionsMenu()
	}

	private fun showOlderFeedback(message: Int) {
		BriarSnackbarBuilder().make(list, getString(message), Snackbar.LENGTH_LONG).show()
	}

	private fun updateFindUi() {
		val isMatrix = connector?.source?.id == ConnectorSources.MATRIX_ID
		findSender?.visibility = if (isMatrix) View.VISIBLE else View.GONE
		findAttachmentSuffix?.visibility = if (isMatrix) View.VISIBLE else View.GONE
		findWholeWord?.visibility = if (isMatrix) View.VISIBLE else View.GONE
		findMatchCase?.visibility = if (isMatrix) View.VISIBLE else View.GONE
		findLinksOnly?.visibility = if (isMatrix) View.VISIBLE else View.GONE
		findOutgoingOnly?.visibility = if (isMatrix) View.VISIBLE else View.GONE
		findAcrossLines?.visibility = if (isMatrix) View.VISIBLE else View.GONE
		findDateRangeRow?.visibility = if (isMatrix) View.VISIBLE else View.GONE
		val hasLoadedDates = isMatrix && messageState.messages.any { it.dateMillis > 0L }
		fun bindDate(button: Button?, date: ConnectorSearchDate?, empty: Int, value: Int) {
			button ?: return
			button.isEnabled = hasLoadedDates
			button.text = date?.let { getString(value, formatDateFull(this, it.toDayStartMillis())) }
				?: getString(empty)
		}
		bindDate(
			findFromDate,
			findDateRange.start,
			R.string.connector_conversation_find_from_date,
			R.string.connector_conversation_find_from_date_value,
		)
		bindDate(
			findToDate,
			findDateRange.end,
			R.string.connector_conversation_find_to_date,
			R.string.connector_conversation_find_to_date_value,
		)
		val hasDateRange = isMatrix && findDateRange.isActive
		findDateReset?.visibility = if (hasDateRange) View.VISIBLE else View.GONE
		findDateReset?.isEnabled = hasDateRange
		findClear?.isEnabled = findDateRange.isActive ||
			listOf(findQuery, findSender, findAttachmentSuffix).any { !it?.text.isNullOrEmpty() } ||
			listOf(findWholeWord, findMatchCase, findLinksOnly, findOutgoingOnly, findAcrossLines)
				.any { it?.isChecked == true }
		val countText = when {
			!searchState.isActive -> ""
			searchState.matchCount == 0 -> getString(R.string.connector_conversation_find_no_matches)
			else -> getString(
				R.string.connector_conversation_find_count,
				searchState.selectedIndex + 1,
				searchState.matchCount,
			)
		}
		// The count is a live region: rewriting unchanged text can announce it again.
		if (findCount.text.toString() != countText) findCount.text = countText
		val canList = canUseMatrixFind() && searchState.matchCount > 0
		findCount.isClickable = canList
		findCount.isFocusable = canList
		val mask = Paint.UNDERLINE_TEXT_FLAG
		findCount.paintFlags = (findCount.paintFlags and mask.inv()) or if (canList) mask else 0
		val idx = searchState.selectedIndex.coerceAtLeast(0) + 1
		val descId = R.string.connector_conversation_find_list_description
		val countDesc = if (canList) getString(descId, idx, searchState.matchCount) else null
		if (findCount.contentDescription != countDesc) findCount.contentDescription = countDesc
		if (::findOlder.isInitialized) {
			findOlder.visibility = if (connector is ConnectorOlderMessageLoader) View.VISIBLE else View.GONE
			findOlder.isEnabled = searchState.isActive && canLoadOlder()
		}
		findPrevious.isEnabled = searchState.matchCount > 0
		findNext.isEnabled = searchState.matchCount > 0
		adapter.searchHighlight = searchState.highlight(messageState.messages)
		if (!canList) dismissFindResultsDialog()
	}

	private fun scrollToSelectedMatch() {
		// Adapter positions include day separators, so map through the same row list.
		val index = searchState.selectedRowIndex(
			messageState.messages.toTimelineRows(unreadAnchorId = unreadAnchorId),
		)
		if (index >= 0) list.scrollToPosition(index)
	}

	private fun updateComposeBarVisibility() {
		val enabled = connector?.isEnabled() == true
		val authorized = connector?.isAuthorized() == true
		fileButton.visibility = if (canSendFile()) View.VISIBLE else View.GONE
		val visible = shouldShowComposeBar(enabled, authorized, threadId, textSender)
		composeBar.visibility = if (visible) View.VISIBLE else View.GONE
		if (!visible) hideMentionSuggestions()
		replyBar?.visibility = if (visible && replyTarget != null) View.VISIBLE else View.GONE
		attachButton.visibility =
			if (shouldShowAttachButton(
					enabled,
					authorized,
					threadId,
					imageSender,
				)
			) {
				View.VISIBLE
			} else {
				View.GONE
			}
		(composeText as? ConnectorComposeText)?.onImageInserted =
			if (visible && attachButton.visibility == View.VISIBLE) composeImageInserter else null
		(composeText as? ConnectorComposeText)?.onDocumentPasted =
			if (visible && canSendFile()) ::onComposeDocumentPasted else null
	}

	/**
	 * Ctrl+Enter sends, Escape cancels a reply, Up edits the last eligible message and Ctrl+Up
	 * replies to the newest eligible incoming message.
	 */
	internal fun bindSendShortcut() {
		var escapeHeld = false
		composeText.setOnKeyListener { _, keyCode, event ->
			if (keyCode == KeyEvent.KEYCODE_DPAD_UP &&
				event.action == KeyEvent.ACTION_DOWN &&
				event.repeatCount == 0 &&
				event.hasNoModifiers() &&
				composeText.length() == 0 &&
				connector is ConnectorMessageEditor &&
				!supportFragmentManager.isStateSaved
			) {
				val target = lastEditableMessage() ?: return@setOnKeyListener false
				showEditDialog(target)
				return@setOnKeyListener true
			}
			if (keyCode == KeyEvent.KEYCODE_DPAD_UP && event.hasModifiers(KeyEvent.META_CTRL_ON)) {
				val target = lastReplyableMessage() ?: return@setOnKeyListener false
				if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
					selectReplyTarget(target)
				}
				return@setOnKeyListener true
			}
			if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
				if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
					escapeHeld = event.hasNoModifiers() && replyTarget != null && !sendInFlight
					if (escapeHeld) setReplyTarget(null)
				}
				val handled = escapeHeld
				if (event.action == KeyEvent.ACTION_UP) escapeHeld = false
				return@setOnKeyListener handled
			}
			val isEnter = keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
			val isShortcut = isEnter && event.isCtrlPressed
			if (isShortcut && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
				onSendClicked()
			}
			isShortcut
		}
	}

	private fun lastEditableMessage() = messageState.messages.lastOrNull {
		it.connectorThreadId == threadId &&
			it.isOutgoing &&
			it.localEchoStatus == null &&
			it.type == ConnectorMessageType.TEXT &&
			!it.isLocation
	}

	private fun lastReplyableMessage() =
		messageState.messages.lastOrNull { !it.isOutgoing && canSelectReply(it) }

	private fun onSendClicked() {
		if (finishIfAccountCleared()) return
		val sender = textSender ?: return
		if (sendInFlight) return
		val composed = composeText.text?.toString().orEmpty()
		// Only the composer reads "/me "; forwarded and other relayed text stays literal (MX-466).
		val emotes = sender is ConnectorEmoteSender
		val isEmote = emotes && composed.startsWith("/me ") && composed.drop(4).isNotBlank()
		val text = when {
			isEmote -> composed.drop(4)
			emotes && (composed.startsWith("//me ") || composed.trimEnd() == "//me") ->
				composed.drop(1)
			else -> composed
		}.trim()
		if (text.isEmpty()) return
		sendInFlight = true
		setComposeEnabled(false)
		val sourceId = draftSource
		ConnectorDraftStore.clearDraft(sourceId, threadId)
		val sendNumber = ConnectorDraftStore.nextSend()
		val owner = connector
		val target = replyTarget
		val replyToId = target?.messageId
		submitMessageState(
			messageState.beginTextSend(
				connector!!.source,
				threadId,
				text,
				replyToMessageId = replyToId,
				isEmote = isEmote,
			),
		)
		val echoId = messageState.localEchoes.last().item.stableId
		val activeThreadId = threadId
		val reply = replySender
		val generation = roomGeneration

		// The composer is gone, so keep failed text for the next visit to this room (MX-277).
		fun keepUnsentText() {
			if (owner?.isEnabled() == true && owner.isAuthorized()) {
				ConnectorDraftStore
					.restoreUnsentDraft(sourceId, activeThreadId, composed, sendNumber, target)
			}
		}

		fun switchedRoom() =
			generation != roomGeneration || connector !== owner || threadId != activeThreadId

		try {
			ioExecutor.execute {
				val sent =
					sendTextOrReply(sender, reply, activeThreadId, replyToId, text, isEmote)
				runOnUiThread {
					if (isFinishing || isDestroyed || switchedRoom()) {
						if (!sent) keepUnsentText()
						return@runOnUiThread
					}
					submitMessageState(messageState.completeSend(echoId, sent))
					// A failed send keeps the composed text, so it also keeps the selected reply.
					if (sent && replyTarget == target) setReplyTarget(null)
					onSendCompleted(sent, clearComposeText = true)
				}
			}
		} catch (_: RuntimeException) {
			val switched = switchedRoom()
			if (isFinishing || isDestroyed || switched) {
				if (!switched) sendInFlight = false
				keepUnsentText()
				return
			}
			submitMessageState(messageState.completeSend(echoId, false))
			onSendCompleted(false, clearComposeText = true)
		}
	}

	/** Sends a reply when [replyToId] is set, otherwise ordinary text (MX-057). */
	private fun sendTextOrReply(
		sender: ConnectorTextSender,
		reply: ConnectorReplySender?,
		threadId: String,
		replyToId: String?,
		text: String,
		isEmote: Boolean,
	): Boolean = try {
		when {
			isEmote -> (sender as? ConnectorEmoteSender)
				?.sendEmote(threadId, replyToId, text) == true
			replyToId == null -> sender.sendText(threadId, text)
			reply == null -> false
			else -> reply.sendReply(threadId, replyToId, text)
		}
	} catch (e: RuntimeException) {
		false
	}

	private fun onReplyPreviewClicked(item: ConnectorConversationMessageItem) {
		val eventId = item.replyReference?.eventId ?: return
		// A parent that is loaded but deleted would not be helped by an older page.
		val offerOlder = connector?.source?.id == ConnectorSources.MATRIX_ID &&
			connector is ConnectorOlderMessageLoader &&
			canLoadOlder() &&
			messageState.messages.none { it.connectorMessageId == eventId }
		jumpToReplyParent(item, offerOlder)
	}

	private fun jumpToReplyParent(
		item: ConnectorConversationMessageItem,
		offerOlder: Boolean = false,
	) {
		val eventId = item.replyReference?.eventId ?: return
		val index = replyTargetRowIndex(adapter.currentList, item, eventId)
		if (index >= 0) {
			list.scrollToPosition(index)
			return
		}
		val builder = BriarSnackbarBuilder()
		if (offerOlder) {
			builder.setAction(R.string.connector_reply_load_earlier) {
				if (item.connectorThreadId == threadId) {
					loadOlderPage(scrollToMatch = false, replyToJump = item)
				}
			}
		}
		val text = getString(R.string.connector_reply_original_unavailable)
		replyParentNotice = builder.make(list, text, Snackbar.LENGTH_LONG).also { it.show() }
	}

	/** Scrolls to the thread's first message if it is loaded; never fetches history. */
	private fun showThreadRoot(item: ConnectorConversationMessageItem) {
		val rootId = item.threadRootId ?: return
		val index = replyTargetRowIndex(adapter.currentList, item, rootId)
		if (index >= 0) {
			list.scrollToPosition(index)
		} else {
			Toast.makeText(this, R.string.connector_thread_root_unavailable, Toast.LENGTH_SHORT)
				.show()
		}
	}

	/** The event that [url] points at, if it is an event link into the open Matrix room. */
	internal fun linkedEventId(url: String): String? {
		if (connector?.source?.id != ConnectorSources.MATRIX_ID) return null
		val (room, eventId) = ConnectorMessageLinks.matrixToEvent(url) ?: return null
		return eventId.takeIf { room == threadId || room == roomAlias }
	}

	/** Scrolls to the linked message if it is loaded; never pages or changes room. */
	internal fun showLinkedMessage(url: String) {
		if (isFinishing || isDestroyed) return
		// The open room may have changed while the link dialog was up.
		val eventId = linkedEventId(url) ?: return
		val index = adapter.currentList.indexOfFirst { row ->
			val item = (row as? ConnectorConversationRow.Message)?.item
			item != null &&
				item.connectorThreadId == threadId &&
				item.connectorMessageId == eventId &&
				item.localEchoStatus == null
		}
		if (index < 0) {
			Toast.makeText(this, R.string.connector_linked_message_not_loaded, Toast.LENGTH_SHORT)
				.show()
			return
		}
		// A link in the room topic is opened from dialogs that would cover the message.
		roomLinkDialog?.dismiss()
		roomDetailsDialog?.dismiss()
		list.scrollToPosition(index)
	}

	private fun onReplyClicked(item: ConnectorConversationMessageItem) {
		selectReplyTarget(item)
	}

	private fun canSelectReply(item: ConnectorConversationMessageItem): Boolean {
		if (isFinishing || isDestroyed) return false
		if (!::composeBar.isInitialized || !::composeText.isInitialized) return false
		val activeConnector = connector ?: return false
		return replySender != null &&
			!sendInFlight &&
			composeBar.visibility == View.VISIBLE &&
			activeConnector.isEnabled() &&
			activeConnector.isAuthorized() &&
			item.connectorSource == activeConnector.source &&
			item.connectorThreadId == threadId &&
			ConnectorReplyTarget.canReplyTo(item)
	}

	internal fun selectReplyTarget(item: ConnectorConversationMessageItem) {
		if (!canSelectReply(item)) return
		val resolved = messageState.messages.firstOrNull {
			it.localEchoStatus == null &&
				it.connectorSource == item.connectorSource &&
				it.connectorThreadId == item.connectorThreadId &&
				it.connectorMessageId == item.connectorMessageId
		} ?: item
		if (!ConnectorReplyTarget.canReplyTo(resolved)) return
		val previous = replyTarget
		val next = ConnectorReplyTarget.from(resolved.withLocationLabel(resources), resources)
		val switched = previous != null && previous.messageId != next.messageId
		val selectionStart = composeText.selectionStart
		val selectionEnd = composeText.selectionEnd
		setReplyTarget(next)
		if (!composeText.hasFocus()) {
			composeText.requestFocus()
		}
		val length = composeText.text?.length ?: 0
		if (selectionStart in 0..length &&
			selectionEnd in 0..length &&
			(composeText.selectionStart != selectionStart || composeText.selectionEnd != selectionEnd)
		) {
			composeText.setSelection(selectionStart, selectionEnd)
		}
		if (switched) {
			Toast.makeText(this, R.string.connector_reply_target_switched, Toast.LENGTH_SHORT).show()
		}
	}

	private fun reconcileReplyTarget(messages: List<ConnectorConversationMessageItem>) {
		if (sendInFlight) return
		val currentTarget = replyTarget ?: return
		val activeSource = connector?.source ?: return
		val loaded = messages.firstOrNull {
			it.localEchoStatus == null &&
				it.connectorSource == activeSource &&
				it.connectorThreadId == threadId &&
				it.connectorMessageId == currentTarget.messageId
		} ?: return
		if (!ConnectorReplyTarget.canReplyTo(loaded)) {
			setReplyTarget(null)
		} else {
			val updated = ConnectorReplyTarget.from(loaded.withLocationLabel(resources), resources)
			if (updated != currentTarget) {
				setReplyTarget(updated)
			}
		}
	}

	internal fun setReplyTarget(target: ConnectorReplyTarget?) {
		val id = target?.messageId
		val ignorer = connector as? ConnectorUserIgnorer
		val ignored = ignorer?.confirmedIgnored()
		replyTarget = target?.takeUnless { replyAuthors[id] in ignored.orEmpty() }
		val withheld =
			ignorer != null && (ignored == null || (ignored.isNotEmpty() && replyAuthors[id] == null))
		val text = replyTarget?.let {
			val excerpt = if (withheld) "\u2026" else it.preview
			getString(R.string.connector_conversation_replying_to, excerpt)
		}.orEmpty()
		if (replyPreview?.text?.toString() != text) replyPreview?.text = text
		val visible = replyTarget != null && composeBar.visibility == View.VISIBLE
		replyBar?.visibility = if (visible) View.VISIBLE else View.GONE
	}

	private fun canSendFile(): Boolean = fileSender != null &&
		connector?.isEnabled() == true &&
		connector?.isAuthorized() == true &&
		hasValidThreadId(threadId)

	/** Captures the sending session before a file is chosen; reports failure if there is none. */
	private fun prepareFilePick(): Boolean {
		fileUpload.discard()
		val prepared = fileSender?.prepareFileSend(threadId)
		if (prepared == null) {
			fileUpload.complete(false)
			return false
		}
		fileUpload.pick(prepared)
		return true
	}

	private fun onFilesPicked(uris: List<Uri>) {
		if (fileUpload.status.value != ConnectorFileUploadState.Status.PICKING) return
		when {
			uris.size <= 1 -> onFilePicked(uris.singleOrNull())
			uris.size > 5 || uris.any { it.scheme != ContentResolver.SCHEME_CONTENT } -> {
				fileUpload.choose(false)
				val error = if (uris.size > 5) R.string.matrix_file_limit else R.string.connector_file_failed
				Toast.makeText(this, error, Toast.LENGTH_LONG).show()
			}
			else -> confirmAttachment(uris.first(), false, uris)
		}
	}

	private fun onFilePicked(uri: Uri?) {
		// Without a pending pick there is nothing to confirm, so the send path reports failure.
		if (uri != null && fileUpload.status.value == ConnectorFileUploadState.Status.PICKING) {
			confirmAttachment(uri, isImage = false)
		} else {
			onFileChosen(uri)
		}
	}

	private fun confirmAttachment(uri: Uri, isImage: Boolean, files: List<Uri> = emptyList()) {
		ConnectorAttachmentConfirmDialogFragment.newInstance(
			threadId,
			supportActionBar?.title?.toString().orEmpty(),
			uri,
			isImage,
			files,
		).show(supportFragmentManager, ConnectorAttachmentConfirmDialogFragment.TAG)
	}

	internal fun confirmFiles(room: String, files: List<Uri>) {
		if (room != threadId) return
		// After process death the dialog retains its URIs but the prepared sender is gone.
		if (fileUpload.status.value != ConnectorFileUploadState.Status.PICKING) {
			Toast.makeText(this, R.string.matrix_reselect_files, Toast.LENGTH_LONG).show()
			return
		}
		val send = fileUpload.choose(true) ?: return
		fileQueue.batch = DocumentQueue.Batch(send, files)
		sendDocument(files.first(), send)
	}

	internal fun onAttachmentConfirmed(confirmedThreadId: String, uri: Uri, isImage: Boolean) {
		if (confirmedThreadId != threadId) {
			if (isImage) imageUpload.discardUnconfirmed()
			return
		}
		if (isImage) onImageChosen(uri) else onFileChosen(uri)
	}

	internal fun onAttachmentCancelled(isImage: Boolean) {
		if (isImage) {
			imageUpload.discardUnconfirmed()
		} else if (fileUpload.status.value == ConnectorFileUploadState.Status.PICKING) {
			fileQueue.clearVideo()
			fileUpload.choose(false)
		}
	}

	/** A selection made for the room being left is never sent. */
	private fun discardUnconfirmedAttachment() {
		val tag = ConnectorAttachmentConfirmDialogFragment.TAG
		(supportFragmentManager.findFragmentByTag(tag) as? DialogFragment)
			?.dismissAllowingStateLoss()
		if (::imageUpload.isInitialized) imageUpload.discardUnconfirmed()
		onAttachmentCancelled(isImage = false)
	}

	private fun onFileChosen(uri: Uri?) {
		val prepared = fileUpload.choose(uri != null) ?: return
		sendDocument(uri, prepared)
	}

	private fun sendDocument(uri: Uri?, prepared: ConnectorFileSender.PreparedFileSend) {
		if (!canSendFile() || uri?.scheme != "content") {
			fileQueue.clearVideo()
			fileUpload.complete(false)
			return
		}
		// A confirmed recording or drop belongs to the worker even if the conversation closes.
		val videoDir = fileQueue.videoDir
		fileQueue.videoDir = null
		val drop = fileQueue.dropGrant
		fileQueue.dropGrant = null
		runFileSend(videoDir, drop) { retain ->
			val mime = contentResolver.getType(uri) ?: "application/octet-stream"
			sendConnectorFile(prepared, mime, retain) { contentResolver.openInputStream(uri) }
		}
	}

	private fun onAttachImageClicked() {
		if (!canSendImage() || sendInFlight) return
		val pick = {
			if (canSendImage() && !sendInFlight) {
				launchActivityToOpenFile(this, imageDocumentLauncher, imageContentLauncher, "image/*")
			}
		}
		if (connector?.source?.id != ConnectorSources.MATRIX_ID) return pick()
		activeImageSourceDialog?.dismiss()
		val items = mutableListOf(
			getString(R.string.connector_attach_choose_image),
			getString(R.string.connector_attach_take_photo),
		)
		if (canSendFile()) {
			items.add(getString(R.string.connector_record_video))
			items.add(getString(R.string.connector_record_audio))
		}
		activeImageSourceDialog = AlertDialog.Builder(this, R.style.BriarDialogTheme)
			.setItems(items.toTypedArray()) { _, which ->
				when (which) {
					0 -> pick()
					1 -> onTakePhotoClicked()
					2 -> recordVideo()
					3 -> recordAudio()
				}
			}
			.setOnDismissListener { if (activeImageSourceDialog === it) activeImageSourceDialog = null }
			.show()
	}

	private fun recordVideo() {
		if (!canSendFile() || sendInFlight) return
		val prepared = fileSender?.prepareFileSend(threadId)
			?: return showCaptureError(R.string.connector_file_failed)
		fileUpload.pick(prepared)
		fileQueue.awaitingVideoPermission = true
		runCatching { videoPermissionLauncher.launch(Manifest.permission.CAMERA) }
			.onFailure { cancelVideo(R.string.connector_video_failed) }
	}

	private fun cancelVideo(error: Int? = null) {
		onAttachmentCancelled(isImage = false)
		if (error != null) showCaptureError(error)
	}

	private fun onVideoPermission(granted: Boolean) {
		if (!fileQueue.awaitingVideoPermission) return
		fileQueue.awaitingVideoPermission = false
		if (!granted) return cancelVideo(R.string.connector_video_permission)
		if (!canSendFile()) return cancelVideo(R.string.connector_file_failed)
		val dir = File(File(cacheDir, ATTACHMENTS_DIR_NAME), "$CAPTURE_DIR_PREFIX${UUID.randomUUID()}")
		if (!dir.mkdirs()) return cancelVideo(R.string.connector_video_failed)
		retainCaptureDir(dir)
		fileQueue.videoDir = dir
		val uri = captureUriFor(dir, VIDEO_NAME) ?: return cancelVideo(R.string.connector_video_failed)
		// Launch directly so Android package visibility cannot hide a valid camera.
		val intent = Intent(MediaStore.ACTION_VIDEO_CAPTURE)
			.putExtra(MediaStore.EXTRA_SIZE_LIMIT, ConnectorFileSender.MAX_FILE_BYTES.toLong())
		runCatching { videoLauncher.launch(intent.withCaptureOutput(uri)) }.onFailure {
			cancelVideo(
				if (it is ActivityNotFoundException) {
					R.string.connector_take_photo_no_camera
				} else {
					R.string.connector_video_failed
				},
			)
		}
	}

	private fun onVideoResult(result: ActivityResult) {
		val dir = fileQueue.videoDir ?: return
		if (result.resultCode != RESULT_OK) return cancelVideo()
		val file = File(dir, VIDEO_NAME)
		if (!file.isFile || file.length() == 0L) return cancelVideo(R.string.connector_video_failed)
		if (file.length() > ConnectorFileSender.MAX_FILE_BYTES) {
			return cancelVideo(R.string.connector_video_large)
		}
		val uri = captureUriFor(dir, VIDEO_NAME) ?: return cancelVideo(R.string.connector_video_failed)
		onFilePicked(uri)
	}

	private fun recordAudio() {
		if (!canSendFile() || sendInFlight) return
		val intent = Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION)
			.putExtra(MediaStore.Audio.Media.EXTRA_MAX_BYTES, ConnectorFileSender.MAX_FILE_BYTES.toLong())
		if (intent.resolveActivity(packageManager) == null &&
			packageManager.queryIntentActivities(intent, 0).isEmpty()
		) {
			return showCaptureError(R.string.connector_record_audio_no_recorder)
		}
		fileUpload.discard()
		val prepared = fileSender?.prepareFileSend(threadId)
			?: return showCaptureError(R.string.connector_file_failed)
		fileUpload.pick(prepared)
		fileQueue.awaitingAudio = true
		runCatching { audioLauncher.launch(intent) }.onFailure {
			cancelAudio(
				if (it is ActivityNotFoundException) {
					R.string.connector_record_audio_no_recorder
				} else {
					R.string.connector_record_audio_failed
				},
			)
		}
	}

	private fun cancelAudio(error: Int? = null) = cancelVideo(error)

	private fun onAudioResult(result: ActivityResult) {
		if (!fileQueue.awaitingAudio) return
		fileQueue.awaitingAudio = false
		if (fileUpload.status.value != ConnectorFileUploadState.Status.PICKING) return
		if (result.resultCode != RESULT_OK || isFinishing || isDestroyed) return cancelAudio()
		val uri = result.data?.data
		val invalid = uri == null || !isForeignContent(uri) || !canSendFile()
		if (invalid || supportFragmentManager.isStateSaved) {
			return cancelAudio(R.string.connector_record_audio_failed)
		}
		onFilePicked(uri!!)
	}

	private fun isForeignContent(uri: Uri): Boolean {
		if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.isOpaque) return false
		val authority = uri.authority?.substringAfterLast('@')?.takeIf { it.isNotBlank() }
			?: return false
		return packageManager.resolveContentProvider(authority, 0)?.packageName != packageName
	}

	private fun onTakePhotoClicked() {
		if (!canSendImage() || sendInFlight) return
		if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
			PackageManager.PERMISSION_GRANTED
		) {
			launchTakePhoto()
		} else {
			runCatching { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) }
				.onFailure { showCaptureError(R.string.connector_take_photo_failed) }
		}
	}

	internal fun onCameraPermissionResult(granted: Boolean) {
		if (isFinishing || isDestroyed) return
		if (!granted) return showCaptureError(R.string.connector_take_photo_permission_denied)
		if (canSendImage() && !sendInFlight) launchTakePhoto()
	}

	private fun launchTakePhoto() {
		val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
		if (intent.resolveActivity(packageManager) == null &&
			packageManager.queryIntentActivities(intent, 0).isEmpty()
		) {
			return showCaptureError(R.string.connector_take_photo_no_camera)
		}
		val dir = File(File(cacheDir, ATTACHMENTS_DIR_NAME), "$CAPTURE_DIR_PREFIX${UUID.randomUUID()}")
		val uri = if (dir.mkdirs()) captureUriFor(dir) else null
		if (uri == null) {
			runCatching { dir.deleteRecursively() }
			return showCaptureError(R.string.connector_take_photo_failed)
		}
		retainCaptureDir(dir)
		if (imageUpload.swapCapture(dir) === dir) return deleteRetainedDownloadDir(dir)
		runCatching { takePhotoLauncher.launch(intent.withCaptureOutput(uri)) }.onFailure { e ->
			imageUpload.swapCapture(null)?.let(::deleteRetainedDownloadDir)
			val errorRes = if (e is ActivityNotFoundException) {
				R.string.connector_take_photo_no_camera
			} else {
				R.string.connector_take_photo_failed
			}
			showCaptureError(errorRes)
		}
	}

	internal fun onTakePhotoResult(result: ActivityResult) {
		val dir = imageUpload.swapCapture(null) ?: return
		val uri = if (result.resultCode == RESULT_OK) readyCaptureUri(dir) else null
		when {
			result.resultCode == RESULT_CANCELED || isFinishing || isDestroyed ->
				deleteRetainedDownloadDir(dir)
			uri == null ||
				sendInFlight ||
				supportFragmentManager.isStateSaved ||
				connector?.isEnabled() != true ||
				imageSender == null ||
				!hasValidThreadId(threadId) -> {
				deleteRetainedDownloadDir(dir)
				showCaptureError(R.string.connector_take_photo_failed)
			}
			else -> {
				val grant = ConnectorImageGrant(captureDir = dir)
				imageUpload.holdUnconfirmed(uri.toString(), grant)
				if (grant.isActive) confirmAttachment(uri, isImage = true)
			}
		}
	}

	private fun Intent.withCaptureOutput(uri: Uri) = apply {
		putExtra(MediaStore.EXTRA_OUTPUT, uri)
		clipData = ClipData.newRawUri(null, uri)
		addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
	}

	private fun captureUriFor(dir: File, name: String = CAPTURE_FILE_NAME): Uri? = runCatching {
		val auth = "${applicationContext.packageName}.connector.fileprovider"
		FileProvider.getUriForFile(this, auth, File(dir, name))
	}.getOrNull()

	private fun validatedCaptureDir(name: String?): File? = name
		?.takeIf {
			it.startsWith(CAPTURE_DIR_PREFIX) && '/' !in it && File.separatorChar !in it && ".." !in it
		}?.let { File(File(cacheDir, ATTACHMENTS_DIR_NAME), it).takeIf(File::isDirectory) }

	private fun readyCaptureUri(dir: File?): Uri? = dir
		?.takeIf { File(it, CAPTURE_FILE_NAME).let { f -> f.isFile && f.length() > 0L } }
		?.let(::captureUriFor)

	private fun restorePhotoCapture(state: Bundle?): Boolean {
		var missingCapture = false
		val pendingDir = validatedCaptureDir(state?.getString(STATE_PENDING_CAPTURE))
		var unconfirmed: Pair<String, File>? = null
		state?.getString(STATE_UNCONFIRMED_CAPTURE)?.let { name ->
			val dir = validatedCaptureDir(name)
			val uri = readyCaptureUri(dir)
			val dialog = supportFragmentManager
				.findFragmentByTag(ConnectorAttachmentConfirmDialogFragment.TAG) as? DialogFragment
			if (dialog != null && dir != null && uri != null) {
				unconfirmed = uri.toString() to dir
			} else if (!imageUpload.hasActiveUnconfirmedGrant()) {
				dir?.let(::deleteRetainedDownloadDir)
				dialog?.dismissAllowingStateLoss()?.also { missingCapture = true }
			}
		}
		val pendingImage = state?.getString(STATE_PENDING_IMAGE)
		var upload: Pair<String, File>? = null
		state?.getString(STATE_UPLOAD_CAPTURE)?.let { uploadName ->
			val dir = validatedCaptureDir(uploadName)
			val uri = readyCaptureUri(dir)
			if (dir != null && uri != null && pendingImage == uri.toString()) {
				imageUpload.restore(pendingImage)
				upload = pendingImage to dir
			} else if (!imageUpload.hasActiveUploadGrant()) {
				dir?.let(::deleteRetainedDownloadDir)
				if (!state.getBoolean(STATE_UPLOAD_IN_FLIGHT)) missingCapture = true
			}
		} ?: imageUpload.restore(pendingImage)
		imageUpload.restoreCaptures(pendingDir, unconfirmed, upload).forEach(::retainCaptureDir)
		return missingCapture
	}

	private fun showCaptureError(messageRes: Int) {
		if (isFinishing || isDestroyed || !::list.isInitialized) return
		BriarSnackbarBuilder().make(list, messageRes, Snackbar.LENGTH_LONG).show()
	}

	private fun canSendImage(): Boolean = shouldShowAttachButton(
		connector?.isEnabled() == true,
		connector?.isAuthorized() == true,
		threadId,
		imageSender,
	)

	private fun onImagePicked(uri: Uri?) {
		if (uri == null || sendInFlight) return
		imageUpload.discardUnconfirmed()
		confirmAttachment(uri, isImage = true)
	}

	private fun onComposeImageInserted(
		uri: Uri,
		description: ClipDescription,
		grant: ConnectorImageGrant,
	): ConnectorComposeText.ImageInsertResult {
		if (isFinishing || isDestroyed) return ConnectorComposeText.ImageInsertResult.NOT_IMAGE
		if (!isAttachableComposeImage(uri, description)) {
			return ConnectorComposeText.ImageInsertResult.NOT_IMAGE
		}
		val confirmTag = ConnectorAttachmentConfirmDialogFragment.TAG
		if (sendInFlight ||
			composeBar.visibility != View.VISIBLE ||
			!composeText.isEnabled ||
			!canSendImage() ||
			supportFragmentManager.isStateSaved ||
			supportFragmentManager.findFragmentByTag(confirmTag) != null
		) {
			return ConnectorComposeText.ImageInsertResult.REJECTED_IMAGE
		}
		imageUpload.holdUnconfirmed(uri.toString(), grant)
		confirmAttachment(uri, isImage = true)
		return ConnectorComposeText.ImageInsertResult.ACCEPTED
	}

	/** Leaves own-provider and image URIs to the composer; a busy composer drops the paste. */
	private fun onComposeDocumentPasted(uri: Uri): Boolean {
		if (isFinishing || isDestroyed || !isForeignContent(uri)) return false
		val mime = runCatching { contentResolver.getType(uri) }.getOrNull()
		if (mime?.startsWith("image/", ignoreCase = true) == true) return false
		val confirmTag = ConnectorAttachmentConfirmDialogFragment.TAG
		if (!sendInFlight &&
			composeBar.visibility == View.VISIBLE &&
			composeText.isEnabled &&
			canSendFile() &&
			!supportFragmentManager.isStateSaved &&
			supportFragmentManager.findFragmentByTag(confirmTag) == null &&
			prepareFilePick()
		) {
			confirmAttachment(uri, isImage = false)
		}
		return true
	}

	/** Takes URI drops over the conversation and the field; text drags keep their default. */
	private fun onConversationDrag(view: View, event: DragEvent): Boolean {
		// The field accepts drags by itself, and must keep doing so for text.
		if (event.action != DragEvent.ACTION_DROP) return view !== composeText
		val clip = event.clipData ?: return false
		val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
		if (uris.none { it.scheme == ContentResolver.SCHEME_CONTENT }) return false
		val error = if (clip.itemCount == 1) {
			attachDroppedUri(uris.single(), event)
		} else {
			R.string.connector_drop_one_file
		}
		if (error != null) Toast.makeText(this, error, Toast.LENGTH_LONG).show()
		return true
	}

	/** Offers one dropped URI for confirmation, or returns why it cannot be offered. */
	private fun attachDroppedUri(uri: Uri, event: DragEvent): Int? {
		val confirmTag = ConnectorAttachmentConfirmDialogFragment.TAG
		if (isFinishing ||
			isDestroyed ||
			sendInFlight ||
			composeBar.visibility != View.VISIBLE ||
			!(canSendImage() || canSendFile()) ||
			supportFragmentManager.isStateSaved ||
			supportFragmentManager.findFragmentByTag(confirmTag) != null
		) {
			return R.string.connector_drop_unavailable
		}
		if (!isForeignContent(uri)) return R.string.connector_drop_denied
		val permissions = runCatching { ActivityCompat.requestDragAndDropPermissions(this, event) }
			.getOrNull() ?: return R.string.connector_drop_denied
		val grant = ConnectorImageGrant(onRelease = { permissions.release() })
		val mime = runCatching { contentResolver.getType(uri) }.getOrNull()
		val isImage = canSendImage() && mime?.startsWith("image/", ignoreCase = true) == true
		if (isImage) {
			imageUpload.holdUnconfirmed(uri.toString(), grant)
		} else if (canSendFile() && prepareFilePick()) {
			fileQueue.dropGrant = grant
		} else {
			grant.release()
			return R.string.connector_drop_unavailable
		}
		confirmAttachment(uri, isImage)
		return null
	}

	private fun isAttachableComposeImage(uri: Uri, description: ClipDescription): Boolean {
		if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.isOpaque) return false
		val authority = uri.authority?.substringAfterLast('@')?.takeIf { it.isNotBlank() }
			?: return false
		if (packageManager.resolveContentProvider(authority, 0)?.packageName == packageName &&
			!isCopiedImage(uri)
		) {
			return false
		}
		val allowsImage = description.mimeTypeCount == 0 ||
			description.hasMimeType("image/*") ||
			description.hasMimeType(ClipDescription.MIMETYPE_TEXT_URILIST) ||
			(0 until description.mimeTypeCount).any { description.getMimeType(it) == "*/*" }
		if (!allowsImage) return false
		val mime = runCatching { contentResolver.getType(uri) }.getOrNull() ?: return false
		val subtype = mime.removePrefix("image/")
		return mime.startsWith("image/") &&
			subtype.isNotEmpty() &&
			subtype.none { it.isWhitespace() || it == '/' || it == '*' }
	}

	/** The only own-provider URI the composer accepts: the image viewer's clipboard copy. */
	private fun isCopiedImage(uri: Uri): Boolean {
		val path = uri.pathSegments
		return uri.authority == "${applicationContext.packageName}.connector.fileprovider" &&
			path.size == 4 &&
			path.take(2) == listOf(ATTACHMENTS_DIR_NAME, CLIPBOARD_DIR_NAME) &&
			path.none { it == ".." || '/' in it }
	}

	private fun onImageChosen(uri: Uri?) {
		startImageUpload(uri, isRetry = false)
	}

	private fun startImageUpload(uri: Uri?, isRetry: Boolean) {
		if (uri == null || sendInFlight) {
			if (!isRetry) imageUpload.discardUnconfirmed()
			return
		}
		if (!imageUpload.begin(uri.toString(), isRetry = isRetry)) {
			if (!isRetry) imageUpload.discardUnconfirmed()
			return
		}
		val uploadId = imageUpload.currentUploadId()
		val sender = imageSender
		if (!canSendImage() || sender == null) {
			imageUpload.complete(false, uploadId)
			return
		}
		val isCaptured = imageUpload.isCapturedUpload(uri.toString())
		sendInFlight = true
		setComposeEnabled(false)
		submitMessageState(
			messageState.beginMediaSend(connector!!.source, threadId, ConnectorMessageType.PHOTO),
		)
		pendingImageEchoId = messageState.localEchoes.last().item.stableId
		val activeThreadId = threadId
		try {
			ioExecutor.execute {
				var sent = false
				try {
					sent = sendPickedImage(sender, activeThreadId, uri, isCaptured)
				} catch (e: IOException) {
					sent = false
				} catch (e: RuntimeException) {
					sent = false
				} finally {
					imageUpload.finishIo(sent, uploadId)
				}
				runOnUiThread { imageUpload.complete(sent, uploadId) }
			}
		} catch (_: RuntimeException) {
			imageUpload.complete(false, uploadId)
		}
	}

	private fun sendPickedImage(
		sender: ConnectorImageSender,
		threadId: String,
		uri: Uri,
		isCaptured: Boolean = false,
	): Boolean {
		val rawMime = contentResolver.getType(uri)
		val mimeType = when {
			rawMime?.startsWith("image/") == true -> rawMime
			isCaptured -> "image/jpeg"
			else -> rawMime ?: return false
		}
		val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
		val fileName = "image." + (extension ?: DEFAULT_IMAGE_FILE_EXTENSION)
		return sendConnectorImage(sender, threadId, mimeType, fileName) {
			contentResolver.openInputStream(uri)
		}
	}

	private fun completeImageEcho(sent: Boolean) {
		val id = pendingImageEchoId ?: return
		pendingImageEchoId = null
		submitMessageState(messageState.completeSend(id, sent))
	}

	private fun completeFileEcho(sent: Boolean) {
		val id = pendingFileEchoId ?: return
		pendingFileEchoId = null
		submitMessageState(messageState.completeSend(id, sent))
	}

	internal fun showFileResult(sent: Boolean): Snackbar? {
		if (isFinishing || isDestroyed) return null
		if (sent) {
			return BriarSnackbarBuilder()
				.make(list, R.string.connector_file_sent, Snackbar.LENGTH_LONG)
				.also { it.show() }
		}
		val expired = connector?.isSessionExpired() == true
		val batch = if (::fileUpload.isInitialized) fileQueue.batch else null
		val payload = if (::fileUpload.isInitialized) fileUpload.retained() else null
		if (expired) {
			if (::fileUpload.isInitialized) fileUpload.discard()
			loadMessages(showLoading = false)
		}
		var retrySelected = false
		val builder = BriarSnackbarBuilder()
		if (expired) {
			builder.setAction(R.string.connector_reconnect) { launchReconnect() }
		} else if (payload != null) {
			builder.setAction(R.string.connector_file_retry) {
				if (fileUpload.retained() !== payload) return@setAction
				retrySelected = true
				retryFile()
			}
		}
		return builder.make(
			list,
			if (expired) {
				getString(R.string.connector_conversation_session_expired, sourceName)
			} else if (batch != null) {
				val position = batch.remaining.nextIndex()
				getString(R.string.matrix_batch_failed, position, batch.total, batch.total - position + 1)
			} else {
				getString(R.string.connector_file_failed)
			},
			Snackbar.LENGTH_LONG,
		).also { snackbar ->
			if (!expired && payload != null) {
				snackbar.addCallback(object : Snackbar.Callback() {
					override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
						if (!retrySelected && event != DISMISS_EVENT_ACTION && !isChangingConfigurations) {
							fileUpload.discard(payload)
						}
					}
				})
			}
			snackbar.show()
		}
	}

	private fun retryFile() {
		if (sendInFlight) {
			fileUpload.discard()
			return
		}
		if (connector?.isSessionExpired() == true) {
			fileUpload.discard()
			fileUpload.complete(false)
			return
		}
		if (!canSendFile()) {
			fileUpload.discard()
			return
		}
		val payload = fileUpload.retry() ?: return
		runFileSend { payload.send.send(payload.bytes, "document", payload.mime) }
	}

	private fun runFileSend(
		videoDir: File? = null,
		drop: ConnectorImageGrant? = null,
		send: ((ByteArray, String, ConnectorFileSender.PreparedFileSend) -> Unit) -> Boolean,
	) {
		submitMessageState(
			messageState.beginMediaSend(connector!!.source, threadId, ConnectorMessageType.FILE),
		)
		pendingFileEchoId = messageState.localEchoes.last().item.stableId
		val generation = fileQueue.generation
		try {
			ioExecutor.execute {
				var retry: ConnectorFileUploadState.Payload? = null
				val sent = try {
					if (generation != fileQueue.generation) return@execute
					send { bytes, type, sender ->
						retry = ConnectorFileUploadState.Payload(bytes, type, sender)
					}
				} catch (e: RuntimeException) {
					false
				} finally {
					videoDir?.let(::deleteRetainedDownloadDir)
					drop?.release()
				}
				runOnUiThread {
					if (generation != fileQueue.generation) return@runOnUiThread
					if (!sent) retry?.let { fileUpload.retain(it.bytes, it.mime, it.send) }
					fileUpload.complete(sent)
				}
			}
		} catch (e: RuntimeException) {
			videoDir?.let(::deleteRetainedDownloadDir)
			drop?.release()
			fileUpload.complete(false)
		}
	}

	private fun onSendCompleted(sent: Boolean, clearComposeText: Boolean) {
		if (isFinishing || isDestroyed) return
		sendInFlight = false
		if (sent && clearComposeText) pendingUnsent.clear()
		setComposeEnabled(true)
		if (sent) {
			typing?.stop()
			if (clearComposeText) {
				// An earlier send may have failed back into the store while this one ran.
				restoreDraft(null)
			}
			if (!clearComposeText) {
				sendResultSnackbar = BriarSnackbarBuilder().make(
					composeBar,
					R.string.connector_image_sent,
					Snackbar.LENGTH_SHORT,
				).also { it.show() }
			}
			loadMessages(showLoading = false)
		} else {
			val expired = connector?.isSessionExpired() == true
			if (expired && !clearComposeText && ::imageUpload.isInitialized) {
				imageUpload.discardUploadCapture()
			}
			if (expired) loadMessages(showLoading = false)
			val generation = roomGeneration
			val snackbar = BriarSnackbarBuilder()
			if (expired) {
				snackbar.setAction(R.string.connector_reconnect) { launchReconnect() }
			} else if (!clearComposeText) {
				snackbar.setAction(R.string.connector_image_retry) {
					if (generation == roomGeneration && !isFinishing && !isDestroyed) {
						startImageUpload(imageUpload.pendingImage?.let(Uri::parse), isRetry = true)
					}
				}
			}
			sendResultSnackbar = snackbar.make(
				list,
				when {
					expired -> getString(R.string.connector_conversation_session_expired, sourceName)
					clearComposeText -> getString(R.string.connector_conversation_send_failed)
					else -> getString(R.string.connector_image_failed)
				},
				if (clearComposeText) Snackbar.LENGTH_LONG else Snackbar.LENGTH_INDEFINITE,
			).also { it.show() }
		}
	}

	private fun setComposeEnabled(enabled: Boolean) {
		if (!enabled) typing?.stop()
		if (!enabled) hideMentionSuggestions()
		composeText.isEnabled = enabled
		sendButton.isEnabled = enabled
		attachButton.isEnabled = enabled
		fileButton.isEnabled = enabled
		sendButton.setText(
			if (enabled) R.string.connector_conversation_send else R.string.connector_message_sending,
		)
		updateDiscardDraftItem()
		if (enabled) {
			if (composeText.length() > 0) pendingUnsent.forEach(::mergeUnsent)
			pendingUnsent.clear()
			showRestoredDraft()
		}
	}

	private fun ClipboardManager.copySensitiveText(text: String) {
		val clip = ClipData.newPlainText(null, text)
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
			clip.description.extras = PersistableBundle().apply {
				putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
			}
		}
		setPrimaryClip(clip)
	}

	internal fun onCopyMessageClicked(
		item: ConnectorConversationMessageItem,
		sdkInt: Int = Build.VERSION.SDK_INT,
	) {
		if (item.type != ConnectorMessageType.TEXT) return
		val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
		clipboard.copySensitiveText(item.text)
		if (sdkInt < 33) {
			Toast.makeText(
				this,
				R.string.connector_conversation_text_copied_toast,
				Toast.LENGTH_SHORT,
			).show()
		}
	}

	private fun dismissCopySeveral() {
		pendingCopy = null
		activeCopyDialog?.dismiss()
		activeCopyDialog = null
	}

	private fun showCopySeveral(restored: List<String> = emptyList()) {
		if (isFinishing || isDestroyed) return
		val room = threadId
		val choices = messageState.messages.filter { canCopyInBatch(it, room) }
		val selected = choices.map { it.stableId }.filterTo(linkedSetOf()) { it in restored }
		if (selected.size < restored.size) showCopyNotice(R.string.matrix_copy_several_unticked)
		dismissCopySeveral()
		if (choices.isEmpty()) return
		copySelection = selected
		// The dialog redraws rows from this array, so a rejected tick must be cleared in it too.
		val ticks = BooleanArray(choices.size) { choices[it].stableId in selected }
		val dialog = AlertDialog.Builder(this, R.style.BriarDialogTheme)
			.setTitle(R.string.matrix_copy_several)
			.setMultiChoiceItems(
				choices.map(::formatFindResultLabel).toTypedArray(),
				ticks,
			) { dialog, index, checked ->
				val picker = dialog as AlertDialog
				val id = choices[index].stableId
				if (!checked) {
					selected.remove(id)
				} else if (selected.size < COPY_SEVERAL_MAX_MESSAGES &&
					formatCopySeveral(choices.filter { it.stableId in selected + id }).length <=
					COPY_SEVERAL_MAX_CHARS
				) {
					selected.add(id)
				} else {
					ticks[index] = false
					picker.listView.setItemChecked(index, false)
					showCopySeveralLimit()
				}
				picker.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = selected.isNotEmpty()
			}
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.matrix_copy_several_confirm) { _, _ ->
				copyMessages(room, selected)
			}
			.show()
		activeCopyDialog = dialog
		dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = selected.isNotEmpty()
		dialog.listView.setSelection(choices.lastIndex) // The latest are the likeliest choice.
	}

	private fun formatCopySeveral(items: List<ConnectorConversationMessageItem>): String =
		items.joinToString("\n") { item ->
			val sender = normalizeHeaderText(item.sender)
				?: if (item.isOutgoing) getString(R.string.you) else item.senderId.orEmpty()
			val body = item.text.replace(QUOTE_LINE_BREAK, "\n    ") // No forged senders.
			val line = if (item.isEmote) "* $sender $body" else "$sender: $body"
			if (item.dateMillis <= 0L) return@joinToString line
			"[${ConnectorTimestampFormatter.format(item.dateMillis, Locale.getDefault())}] $line"
		}

	private fun showCopyNotice(message: Int, vararg args: Any) =
		Toast.makeText(this, getString(message, *args), Toast.LENGTH_LONG).show()

	private fun showCopySeveralLimit() =
		showCopyNotice(R.string.matrix_copy_several_limit, COPY_SEVERAL_MAX_MESSAGES)

	private fun copyMessages(room: String, ids: Set<String>) {
		if (isFinishing || isDestroyed || threadId != room) return
		val items = messageState.messages.filter { it.stableId in ids && canCopyInBatch(it, room) }
		if (items.isEmpty()) return showCopyNotice(R.string.matrix_copy_several_gone)
		val text = formatCopySeveral(items)
		if (text.length > COPY_SEVERAL_MAX_CHARS) return showCopySeveralLimit()
		val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
		clipboard.copySensitiveText(text)
		if (items.size < ids.size || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
			showCopyNotice(R.string.matrix_copy_several_done, items.size, ids.size)
		}
	}

	internal fun onCopyFileNameClicked(
		item: ConnectorConversationMessageItem,
		sdkInt: Int = Build.VERSION.SDK_INT,
	) {
		if (isFinishing || isDestroyed) return
		if (item.type != ConnectorMessageType.FILE) return
		if (item.connectorSource.id != ConnectorSources.MATRIX_ID) return
		if (threadId.isNotEmpty() && item.connectorThreadId != threadId) return
		val name = ConnectorFileMetadataFormatter.sanitizeFileName(item.attachment?.fileName, "")
		if (name.isEmpty()) return
		val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
		clipboard.setPrimaryClip(ClipData.newPlainText(null, name))
		if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
			Toast.makeText(
				this,
				R.string.connector_conversation_file_name_copied_toast,
				Toast.LENGTH_SHORT,
			).show()
		}
	}

	internal fun onCopyQuoteClicked(
		item: ConnectorConversationMessageItem,
		sdkInt: Int = Build.VERSION.SDK_INT,
	) {
		if (isFinishing || isDestroyed) return
		val activeConnector = connector
		if (activeConnector != null &&
			(
				activeConnector.source.id != ConnectorSources.MATRIX_ID ||
					item.connectorSource != activeConnector.source
				)
		) {
			return
		}
		if (threadId.isNotEmpty() && item.connectorThreadId != threadId) return
		val resolved = if (item.connectorMessageId.isNotBlank()) {
			messageState.messages.firstOrNull {
				it.localEchoStatus == null &&
					it.connectorSource == item.connectorSource &&
					it.connectorThreadId == item.connectorThreadId &&
					it.connectorMessageId == item.connectorMessageId
			} ?: item
		} else {
			item
		}
		val quote = formatPlainQuotation(resolved) ?: return
		val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
		clipboard.copySensitiveText(quote)
		if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
			Toast.makeText(
				this,
				R.string.connector_quote_copied_toast,
				Toast.LENGTH_SHORT,
			).show()
		}
	}

	internal fun onCopyMessageLinkClicked(
		item: ConnectorConversationMessageItem,
		sdkInt: Int = Build.VERSION.SDK_INT,
	) {
		if (isFinishing || isDestroyed) return
		if (threadId.isNotEmpty() && item.connectorThreadId != threadId) return
		// The row may have been deleted while its menu was open.
		val current = messageState.messages.firstOrNull {
			it.localEchoStatus == null &&
				it.connectorSource == item.connectorSource &&
				it.connectorThreadId == item.connectorThreadId &&
				it.connectorMessageId == item.connectorMessageId
		} ?: item
		if (!ConnectorConversationAdapter.canCopyMessageLink(current)) return
		val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
		val link = roomLink(current.connectorThreadId, roomAlias) +
			"/" + Uri.encode(current.connectorMessageId)
		clipboard.copySensitiveText(link)
		if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
			Toast.makeText(this, R.string.connector_link_copied_toast, Toast.LENGTH_SHORT).show()
		}
	}

	/** Hands only the body to the system chooser: no sender, room or message identifiers. */
	internal fun onShareTextClicked(item: ConnectorConversationMessageItem) {
		if (isFinishing || isDestroyed) return
		if (threadId.isNotEmpty() && item.connectorThreadId != threadId) return
		// The row may have been edited or deleted while its menu was open.
		val current = messageState.messages.firstOrNull {
			it.localEchoStatus == null &&
				it.connectorSource == item.connectorSource &&
				it.connectorThreadId == item.connectorThreadId &&
				it.connectorMessageId == item.connectorMessageId
		} ?: item
		if (!canShareText(current)) return
		val send = Intent(Intent.ACTION_SEND).setType("text/plain")
			.putExtra(Intent.EXTRA_TEXT, current.text)
		try {
			startActivity(Intent.createChooser(send, null))
		} catch (e: ActivityNotFoundException) {
			BriarSnackbarBuilder()
				.make(list, R.string.error_start_activity, Snackbar.LENGTH_SHORT)
				.show()
		}
	}

	private var activeForwardDialog: AlertDialog? = null
	private var forwardMessageId: String? = null
	private var forwardFilters = ForwardFilters()

	/** Source message ID and filters of a picker waiting for its message to load again. */
	private var pendingForward: Pair<String, ForwardFilters>? = null

	/** The same pair while the target lookup is in flight, so another rotation keeps it. */
	private var forwardLookup: Pair<String, ForwardFilters>? = null
	private var editFailedSnackbar: Snackbar? = null

	internal fun getEditFailedSnackbar(): Snackbar? = editFailedSnackbar

	private var deleteFailedSnackbar: Snackbar? = null

	internal fun getDeleteFailedSnackbar(): Snackbar? = deleteFailedSnackbar

	private var forwardFailedSnackbar: Snackbar? = null
	private var reactionFailedSnackbar: Snackbar? = null
	private var downloadFailedSnackbar: Snackbar? = null

	internal fun getReactionFailedSnackbar(): Snackbar? = reactionFailedSnackbar

	internal fun getForwardFailedSnackbar(): Snackbar? = forwardFailedSnackbar

	internal fun getDownloadFailedSnackbar(): Snackbar? = downloadFailedSnackbar
	internal fun getActiveForwardDialog(): AlertDialog? = activeForwardDialog

	private fun restoreForwardPicker(messages: List<ConnectorConversationMessageItem>) {
		val (messageId, filters) = pendingForward ?: return
		pendingForward = null
		messages.firstOrNull {
			it.connectorMessageId == messageId &&
				it.connectorThreadId == threadId &&
				it.connectorSource == connector?.source &&
				it.localEchoStatus == null
		}?.let { openForwardPicker(it, filters) }
	}

	internal fun onForwardMessageClicked(item: ConnectorConversationMessageItem) =
		openForwardPicker(item, ForwardFilters())

	private fun openForwardPicker(item: ConnectorConversationMessageItem, filters: ForwardFilters) {
		if (isIgnored(item)) return
		if (item.type != ConnectorMessageType.TEXT && !canForwardAttachment(item)) return
		val activeConnector = connector ?: return
		if (activeConnector.source.id != ConnectorSources.MATRIX_ID) return
		val sender = textSender ?: return
		if (!activeConnector.isEnabled() || !activeConnector.isAuthorized()) return
		if (isFinishing || isDestroyed) return

		pendingForward = null
		val sourceRoomId = threadId
		val request = item.connectorMessageId to filters
		forwardLookup = request
		fun finishLookup() {
			if (forwardLookup === request) forwardLookup = null
		}
		fun showFailure() {
			finishLookup()
			if (isFinishing || isDestroyed || !::list.isInitialized) return
			BriarSnackbarBuilder()
				.setAction(R.string.connector_conversation_retry_refresh) {
					openForwardPicker(item, filters)
				}
				.make(
					list,
					R.string.connector_forward_load_failed,
					Snackbar.LENGTH_LONG,
				).show()
		}

		val lookup = Runnable {
			val candidateThreads = try {
				activeConnector.getRecentThreads(ConnectorForwardTargetPicker.ROOM_LIMIT)
			} catch (e: RuntimeException) {
				null
			}
			val mayHaveMore = candidateThreads?.let {
				ConnectorForwardTargetPicker.mayHaveMore(it)
			} ?: false
			val targets = candidateThreads?.let {
				ConnectorForwardTargetPicker.filterTargets(it, sourceRoomId)
			}
			runOnUiThread {
				if (isFinishing || isDestroyed || threadId != sourceRoomId) return@runOnUiThread
				if (isIgnored(item)) return@runOnUiThread finishLookup()
				if (targets == null) return@runOnUiThread showFailure()
				finishLookup()
				if (targets.isEmpty()) {
					if (::list.isInitialized) {
						BriarSnackbarBuilder().make(
							list,
							if (mayHaveMore) {
								R.string.connector_forward_no_targets_may_have_more
							} else {
								R.string.connector_forward_no_targets
							},
							Snackbar.LENGTH_LONG,
						).show()
					}
					return@runOnUiThread
				}
				showForwardTargetPicker(item, sender, targets, mayHaveMore, filters)
			}
		}
		try {
			ioExecutor.execute(lookup)
		} catch (_: RuntimeException) {
			showFailure()
		}
	}

	internal fun showForwardTargetPicker(
		item: ConnectorConversationMessageItem,
		sender: ConnectorTextSender,
		targets: List<ConnectorThread>,
		mayHaveMore: Boolean = false,
		filters: ForwardFilters = ForwardFilters(),
	) {
		if (isIgnored(item)) return
		activeForwardDialog?.dismiss()
		forwardMessageId = item.connectorMessageId
		activeForwardDialog = ConnectorForwardTargetPicker.showTargetPickerDialog(
			this,
			targets,
			onTargetSelected = { target ->
				val chosen = activeForwardDialog
					?.let(ConnectorForwardTargetPicker::currentFilters)
					?: ForwardFilters()
				forwardFilters = chosen
				showForwardConfirm(item, sender, target) {
					showForwardTargetPicker(item, sender, targets, mayHaveMore, chosen)
				}
			},
			mayHaveMore = mayHaveMore,
			initialFilters = filters,
		)
	}

	internal fun showForwardConfirm(
		item: ConnectorConversationMessageItem,
		sender: ConnectorTextSender,
		target: ConnectorThread,
		onBack: (() -> Unit)? = null,
	) {
		if (isIgnored(item)) return
		activeForwardDialog?.dismiss()
		forwardMessageId = item.connectorMessageId
		activeForwardDialog = ConnectorForwardTargetPicker.showConfirmDialog(
			this,
			target,
			messageText = if (item.type == ConnectorMessageType.TEXT) {
				item.text
			} else {
				forwardedFileName(item)
			},
			onConfirm = {
				val targetName = ConnectorForwardTargetPicker.displayName(target)
				if (item.type == ConnectorMessageType.TEXT) {
					sendForwardedMessage(item.text, sender, target.threadId, targetName)
				} else {
					sendForwardedAttachment(item, target.threadId, targetName)
				}
			},
			onBack = onBack,
		)
	}

	internal fun sendForwardedMessage(
		text: String,
		sender: ConnectorTextSender,
		targetThreadId: String,
		targetName: String = targetThreadId,
	) = runForward(targetName) {
		if (sender.sendText(targetThreadId, text)) {
			null
		} else {
			R.string.connector_conversation_send_failed
		}
	}

	private fun forwardedMimeType(item: ConnectorConversationMessageItem): String =
		ConnectorCachedFileCopy.mimeType(
			item.attachment?.mimeType,
			item.attachment?.fileName ?: item.downloadedFile?.name,
		)

	private fun forwardedFileName(item: ConnectorConversationMessageItem): String =
		ConnectorCachedFileCopy.suggestedName(item.attachment?.fileName, forwardedMimeType(item))

	/** Sends the cached bytes; the media is never re-downloaded or referenced on the server. */
	private fun sendForwardedAttachment(
		item: ConnectorConversationMessageItem,
		targetThreadId: String,
		targetName: String,
	) {
		val file = item.downloadedFile ?: return
		val mime = forwardedMimeType(item)
		val name = forwardedFileName(item)
		val images = imageSender.takeIf {
			item.type == ConnectorMessageType.PHOTO && mime.startsWith("image/")
		}
		// Captured before any IO so that a retry cannot move to a later session.
		val prepared = if (images == null) fileSender?.prepareFileSend(targetThreadId) else null
		runForward(targetName) {
			when {
				!file.isFile -> R.string.connector_forward_file_missing
				file.length() > ConnectorFileSender.MAX_FILE_BYTES ->
					R.string.connector_forward_file_too_large
				else -> {
					val bytes = file.readBytes()
					val sent = bytes.isNotEmpty() &&
						(
							images?.sendImage(targetThreadId, bytes, name, mime)
								?: prepared?.send(bytes, name, mime)
							) == true
					if (sent) null else R.string.connector_conversation_send_failed
				}
			}
		}
	}

	/** [attempt] runs on the IO executor and returns null on success or the failure message. */
	private fun runForward(targetName: String, attempt: () -> Int?) {
		val sourceRoomId = threadId
		fun isStale() = isFinishing || isDestroyed || threadId != sourceRoomId

		fun showSuccess() {
			if (isFinishing || isDestroyed || !::list.isInitialized) return
			val message = getString(R.string.connector_forward_succeeded, targetName)
			BriarSnackbarBuilder().make(list, message, Snackbar.LENGTH_LONG).show()
		}

		fun showFailure(message: Int) {
			if (isFinishing || isDestroyed || !::list.isInitialized) return
			val builder = BriarSnackbarBuilder()
			// A missing or oversized cached file fails the same way again, so offers no retry.
			if (!isStale() && message == R.string.connector_conversation_send_failed) {
				var retried = false
				builder.setAction(R.string.connector_conversation_retry_refresh) {
					if (!retried && !isStale()) {
						retried = true
						runForward(targetName, attempt)
					}
				}
			}
			forwardFailedSnackbar = builder.make(
				list,
				message,
				Snackbar.LENGTH_LONG,
			).apply { show() }
		}

		val send = Runnable {
			val failure = try {
				attempt()
			} catch (e: IOException) {
				R.string.connector_forward_file_missing
			} catch (e: RuntimeException) {
				R.string.connector_conversation_send_failed
			}
			runOnUiThread { if (failure == null) showSuccess() else showFailure(failure) }
		}
		try {
			ioExecutor.execute(send)
		} catch (_: RuntimeException) {
			showFailure(R.string.connector_conversation_send_failed)
		}
	}

	private fun showEditDialog(item: ConnectorConversationMessageItem) {
		ConnectorEditMessageDialogFragment.newInstance(
			item.connectorThreadId,
			item.connectorMessageId,
			item.text,
		)
			.show(supportFragmentManager, ConnectorEditMessageDialogFragment.TAG)
	}

	private fun onDeleteMessageClicked(item: ConnectorConversationMessageItem) {
		if (threadId.isEmpty()) return
		// MX-058: own text messages open an edit dialog that also offers Delete when supported.
		if (connector is ConnectorMessageEditor &&
			item.type == ConnectorMessageType.TEXT &&
			!item.isLocation
		) {
			showEditDialog(item)
			return
		}
		// MX-020: Prompt to delete an outgoing message
		if (connector is ConnectorMessageDeleter) {
			showDeleteConfirmation(item.connectorThreadId, item.connectorMessageId)
		}
	}

	private fun onReactClicked(item: ConnectorConversationMessageItem) {
		if (threadId.isEmpty()) return
		if (reactionSender == null && reactionRemover == null) return
		val ownReactions = ArrayList(item.reactions.filter { it.isOwn }.map { it.key })
		ConnectorReactionDialogFragment.newInstance(
			item.connectorThreadId,
			item.connectorMessageId,
			ownReactions,
		).show(supportFragmentManager, ConnectorReactionDialogFragment.TAG)
	}

	/** Replaces known sender IDs with names from one member page; any failure keeps the IDs. */
	internal fun loadReactionSenderNames(
		dialog: AlertDialog,
		showNames: (Map<String, String>) -> Unit,
	) {
		activeReactionSendersDialog = dialog
		val owner = connector
		val active = owner as? ConnectorRoomMembers ?: return
		if (!canViewRoomMembers()) return
		val room = threadId
		val prepared = active.prepareRoomMembers(room) ?: return
		fun isStale() = isFinishing ||
			isDestroyed ||
			!dialog.isShowing ||
			connector !== owner ||
			threadId != room ||
			!prepared.isCurrent()
		try {
			ioExecutor.execute {
				val page = try {
					if (prepared.isCurrent()) {
						prepared.loadMembers(ROOM_MEMBERS_PAGE_SIZE)
					} else {
						null
					}
				} catch (_: RuntimeException) {
					null
				} ?: return@execute
				val labels = page.members.filter { it.label != it.userId }.associate {
					it.userId to
						getString(R.string.connector_room_member_with_id, it.label, it.userId)
				}
				runOnUiThread { if (!isStale()) showNames(labels) }
			}
		} catch (_: RuntimeException) {
			// The list already shows raw IDs.
		}
	}

	private fun bindReactionChipActions() {
		adapter.onReactionSendersShown = ::loadReactionSenderNames
		adapter.onReactionAddClicked = if (reactionSender == null) {
			null
		} else {
			{ item, key -> confirmReaction(item.connectorThreadId, item.connectorMessageId, key) }
		}
		adapter.onReactionRemoveClicked = if (reactionRemover == null) {
			null
		} else {
			{ item, key ->
				confirmReaction(item.connectorThreadId, item.connectorMessageId, key, isRemove = true)
			}
		}
	}

	internal fun canSendReactions() = reactionSender != null

	internal fun confirmReaction(
		targetThreadId: String,
		connectorMessageId: String,
		reaction: String,
		isRemove: Boolean = false,
	) {
		val sender = reactionSender
		val remover = reactionRemover
		if (reaction.isBlank() || connectorMessageId.isBlank()) return
		if (isRemove && remover == null) return
		if (!isRemove && sender == null) return
		val flightKey = "$targetThreadId:$connectorMessageId:$reaction"
		if (!inFlightReactions.add(flightKey)) return
		val sourceConnector = connector
		fun isStale() = isFinishing ||
			isDestroyed ||
			threadId != targetThreadId ||
			connector !== sourceConnector ||
			sourceConnector == null ||
			!sourceConnector.isEnabled() ||
			!sourceConnector.isAuthorized() ||
			sourceConnector.isSessionExpired()

		fun showFailure() {
			if (isFinishing || isDestroyed || !::list.isInitialized) return
			val errorRes = if (isRemove) {
				R.string.connector_conversation_reaction_remove_failed
			} else {
				R.string.connector_conversation_reaction_failed
			}
			val builder = BriarSnackbarBuilder()
			if (!isStale()) {
				var retried = false
				builder.setAction(R.string.connector_conversation_retry_refresh) {
					if (!retried && !isStale()) {
						retried = true
						confirmReaction(targetThreadId, connectorMessageId, reaction, isRemove)
					}
				}
			}
			reactionFailedSnackbar = builder.make(list, errorRes, Snackbar.LENGTH_LONG)
				.apply { show() }
		}

		try {
			ioExecutor.execute {
				val success = try {
					if (isRemove) {
						remover?.removeReaction(targetThreadId, connectorMessageId, reaction) ?: false
					} else {
						sender?.sendReaction(targetThreadId, connectorMessageId, reaction) ?: false
					}
				} finally {
					inFlightReactions.remove(flightKey)
				}
				if (!success) runOnUiThread { showFailure() }
			}
		} catch (_: RuntimeException) {
			inFlightReactions.remove(flightKey)
			showFailure()
		}
	}

	private fun bindPollVoteAction() {
		pollResponder = connector as? ConnectorPollResponder
		adapter.onPollVoteClicked = if (pollResponder == null) null else ::onPollVoteClicked
	}

	internal fun onPollVoteClicked(item: ConnectorConversationMessageItem) {
		val poll = item.poll?.takeIf { it.canVote } ?: return
		val targetThreadId = item.connectorThreadId
		val messageId = item.connectorMessageId
		if ("$targetThreadId:$messageId" in inFlightPollVotes) return
		val labels = poll.answers.map {
			BidiFormatter.getInstance()
				.unicodeWrap(ConnectorConversationAdapter.pollAnswerLabel(resources, it.text))
		}.toTypedArray<CharSequence>()
		activePollDialog?.dismiss()
		activePollDialog = AlertDialog.Builder(this, R.style.BriarDialogTheme)
			.setTitle(BidiFormatter.getInstance().unicodeWrap(item.text))
			.setSingleChoiceItems(labels, poll.answers.indexOfFirst { it.isOwn }) { dialog, index ->
				dialog.dismiss()
				sendPollVote(targetThreadId, messageId, poll.answers[index].id)
			}
			.setNegativeButton(R.string.cancel, null)
			.show()
	}

	private fun sendPollVote(targetThreadId: String, messageId: String, answerId: String) {
		val responder = pollResponder ?: return
		val sourceConnector = connector ?: return
		if (threadId != targetThreadId) return
		fun showFailure(retry: Boolean) {
			if (isFinishing || isDestroyed || !::list.isInitialized) return
			val sameRoom = threadId == targetThreadId && connector === sourceConnector
			val expired = sameRoom && sourceConnector.isSessionExpired()
			val builder = BriarSnackbarBuilder()
			if (expired) {
				builder.setAction(R.string.connector_reconnect) { launchReconnect() }
			} else if (retry && sameRoom && sourceConnector.isAuthorized()) {
				builder.setAction(R.string.connector_conversation_retry_refresh) {
					sendPollVote(targetThreadId, messageId, answerId)
				}
			}
			val message = if (expired) {
				getString(R.string.connector_conversation_session_expired, sourceName)
			} else {
				getString(R.string.connector_poll_vote_failed)
			}
			reactionFailedSnackbar = builder.make(list, message, Snackbar.LENGTH_LONG)
				.apply { show() }
		}
		// The poll may have ended or been edited while the answers were being picked.
		val current = messageState.messages.firstOrNull { it.connectorMessageId == messageId }
		if (current != null &&
			current.poll?.takeIf { it.canVote }?.answers?.none { it.id == answerId } != false
		) {
			showFailure(retry = false)
			return
		}
		val flightKey = "$targetThreadId:$messageId"
		if (!inFlightPollVotes.add(flightKey)) return
		try {
			ioExecutor.execute {
				val sent = try {
					responder.sendPollResponse(targetThreadId, messageId, answerId)
				} finally {
					inFlightPollVotes.remove(flightKey)
				}
				if (!sent) runOnUiThread { showFailure(retry = true) }
			}
		} catch (_: RuntimeException) {
			inFlightPollVotes.remove(flightKey)
			showFailure(retry = true)
		}
	}

	private fun bindReportAction() {
		adapter.onReportClicked =
			if (connector is ConnectorMessageReporter) ::onReportMessageClicked else null
	}

	private fun onReportMessageClicked(item: ConnectorConversationMessageItem) {
		if (isFinishing || isDestroyed || item.connectorThreadId != threadId) return
		if (supportFragmentManager.isStateSaved) return
		val userId = matrixAuthSession.getSnapshot().userId
			?: return showReportNotice(R.string.matrix_report_session_lost)
		ConnectorReportMessageDialogFragment.newInstance(threadId, item.connectorMessageId, userId)
			.show(supportFragmentManager, ConnectorReportMessageDialogFragment.TAG)
	}

	internal fun confirmReportMessage(
		targetThreadId: String,
		messageId: String,
		userId: String,
		reason: String,
	) {
		if (isFinishing || isDestroyed || threadId != targetThreadId) return
		val prepared = (connector as? ConnectorMessageReporter)
			?.takeIf { matrixAuthSession.getSnapshot().userId == userId }
			?.prepareReport(targetThreadId)
			?: return showReportNotice(R.string.matrix_report_session_lost)
		val removed = messageState.messages.any {
			it.connectorMessageId == messageId && it.type == ConnectorMessageType.DELETED
		}
		if (removed) return showReportNotice(R.string.matrix_report_removed)
		val note = reason.trim().ifEmpty { null }
		fun finish(result: ReportResult) = showReportNotice(
			when (result) {
				ReportResult.SENT -> R.string.matrix_report_sent
				ReportResult.FAILED -> R.string.matrix_report_failed
				ReportResult.SESSION_LOST -> R.string.matrix_report_session_lost
			},
		)
		val run = Runnable {
			val result = runCatching { prepared.report(messageId, note) }
				.getOrDefault(ReportResult.FAILED)
			runOnUiThread { finish(result) }
		}
		if (runCatching { ioExecutor.execute(run) }.isFailure) finish(ReportResult.FAILED)
	}

	private fun showReportNotice(res: Int) {
		Toast.makeText(applicationContext, res, Toast.LENGTH_LONG).show()
	}

	internal fun canDeleteMessages() = connector is ConnectorMessageDeleter

	internal fun showDeleteConfirmation(targetThreadId: String, connectorMessageId: String) {
		// Captured now, so rotation and reloads cannot change what the dialog is asking about.
		val preview = messageState.messages.firstOrNull {
			it.connectorThreadId == targetThreadId &&
				it.connectorMessageId == connectorMessageId &&
				it.localEchoStatus == null &&
				it.type != ConnectorMessageType.DELETED
		}?.let { ConnectorReplyTarget.from(it.withLocationLabel(resources), resources).preview }
		ConnectorDeleteMessageDialogFragment
			.newInstance(targetThreadId, connectorMessageId, preview)
			.show(supportFragmentManager, ConnectorDeleteMessageDialogFragment.TAG)
	}

	// The local row changes only after the provider accepted the edit; failures keep the original.
	internal fun confirmEditMessage(
		targetThreadId: String,
		connectorMessageId: String,
		text: String,
		originalText: String? = null,
	) {
		val editor = connector as? ConnectorMessageEditor ?: return
		if (text.isBlank()) return
		val baseline = originalText ?: messageState.messages.firstOrNull {
			it.connectorThreadId == targetThreadId &&
				it.connectorMessageId == connectorMessageId &&
				it.localEchoStatus == null &&
				it.type == ConnectorMessageType.TEXT
		}?.text
		if (baseline != null && !canSubmitMessageEdit(baseline, text)) return
		val sourceRoomId = threadId
		val sourceConnector = connector
		fun isStale() = isFinishing ||
			isDestroyed ||
			threadId != sourceRoomId ||
			connector !== sourceConnector

		fun showFailure() {
			if (isFinishing || isDestroyed || !::list.isInitialized) return
			val builder = BriarSnackbarBuilder()
			// MX-279: the dialog is gone, so this action is the way back to the typed text.
			if (baseline != null && !isStale()) {
				builder.setAction(R.string.connector_edit_again) {
					if (!isStale() && !supportFragmentManager.isStateSaved) {
						ConnectorEditMessageDialogFragment.newInstance(
							targetThreadId,
							connectorMessageId,
							baseline,
							text,
						).show(supportFragmentManager, ConnectorEditMessageDialogFragment.TAG)
					}
				}
			}
			editFailedSnackbar = builder.make(
				list,
				R.string.connector_conversation_edit_failed,
				Snackbar.LENGTH_LONG,
			).apply { show() }
		}
		try {
			ioExecutor.execute {
				val success = editor.editTextMessage(targetThreadId, connectorMessageId, text)
				runOnUiThread {
					if (isFinishing || isDestroyed) return@runOnUiThread
					if (!success) {
						showFailure()
						return@runOnUiThread
					}
					olderRows = markMessageEdited(
						messageState.copy(messages = olderRows),
						targetThreadId,
						connectorMessageId,
						text,
					).messages
					submitMessageState(markMessageEdited(messageState, targetThreadId, connectorMessageId, text))
				}
			}
		} catch (_: RuntimeException) {
			showFailure()
		}
	}

	// Persisted ids let confirmation proceed before the post-rotation message reload finishes.
	internal fun confirmDeleteMessage(targetThreadId: String, connectorMessageId: String) {
		val deleter = connector as? ConnectorMessageDeleter ?: return
		executeDeleteMessage(deleter, targetThreadId, connectorMessageId)
	}

	private fun executeDeleteMessage(
		deleter: ConnectorMessageDeleter,
		targetThreadId: String,
		connectorMessageId: String,
	) {
		val sourceConnector = connector
		fun isStale() = isFinishing ||
			isDestroyed ||
			threadId != targetThreadId ||
			connector !== sourceConnector ||
			sourceConnector == null ||
			!sourceConnector.isEnabled() ||
			!sourceConnector.isAuthorized() ||
			sourceConnector.isSessionExpired()

		fun showFailure() {
			if (isFinishing || isDestroyed || !::list.isInitialized) return
			val builder = BriarSnackbarBuilder()
			if (!isStale()) {
				var retried = false
				builder.setAction(R.string.connector_conversation_retry_refresh) {
					if (!retried && !isStale()) {
						retried = true
						executeDeleteMessage(deleter, targetThreadId, connectorMessageId)
					}
				}
			}
			deleteFailedSnackbar = builder.make(
				list,
				R.string.connector_conversation_delete_failed,
				Snackbar.LENGTH_LONG,
			).apply { show() }
		}
		try {
			ioExecutor.execute {
				val success = deleter.deleteMessage(targetThreadId, connectorMessageId)
				runOnUiThread {
					if (isFinishing || isDestroyed) return@runOnUiThread
					if (!success) {
						showFailure()
						return@runOnUiThread
					}
					val item = messageState.messages.firstOrNull {
						it.connectorThreadId == targetThreadId && it.connectorMessageId == connectorMessageId
					} ?: return@runOnUiThread
					clearMessageDownload(item.stableId)
					olderRows = markMessageDeleted(messageState.copy(messages = olderRows), item).messages
					submitMessageState(markMessageDeleted(messageState, item))
				}
			}
		} catch (_: RuntimeException) {
			showFailure()
		}
	}

	internal fun onRetrySendClicked(item: ConnectorConversationMessageItem) {
		if (item.type != ConnectorMessageType.TEXT ||
			!item.isOutgoing ||
			item.localEchoStatus != ConnectorLocalEchoStatus.FAILED
		) {
			return
		}
		val echoId = item.stableId
		if (inFlightRetryIds.contains(echoId)) return
		val activeConnector = connector ?: return
		val sender = textSender ?: return
		val reply = replySender
		val unavailable = !activeConnector.isEnabled() || !activeConnector.isAuthorized()
		if (unavailable || isFinishing || isDestroyed) return
		val activeThreadId = threadId
		if (activeThreadId.isEmpty() ||
			item.connectorThreadId != activeThreadId ||
			item.connectorSource != activeConnector.source
		) {
			return
		}

		inFlightRetryIds.add(echoId)
		val generation = retryOwner.begin(echoId)
		val replyToId = messageState.localEchoes
			.firstOrNull { it.item.stableId == echoId }
			?.replyToMessageId
		submitMessageState(messageState.retrySend(echoId))

		fun finishRetry(sent: Boolean) {
			inFlightRetryIds.remove(echoId)
			val ownsRetry = retryOwner.owns(echoId, generation)
			retryOwner.clear(echoId)
			if (!ownsRetry || isFinishing || isDestroyed) return
			submitMessageState(messageState.completeSend(echoId, sent))
			if (sent) {
				loadMessages(showLoading = false)
			} else if (::list.isInitialized) {
				val res = R.string.connector_conversation_send_failed
				BriarSnackbarBuilder().make(list, res, Snackbar.LENGTH_LONG).show()
			}
		}

		try {
			ioExecutor.execute {
				val authorized = try {
					activeConnector.isAuthorized()
				} catch (e: RuntimeException) {
					false
				}
				val sent = authorized &&
					sendTextOrReply(
						sender,
						reply,
						activeThreadId,
						replyToId,
						item.text,
						item.isEmote,
					)
				runOnUiThread { finishRetry(sent) }
			}
		} catch (_: RuntimeException) {
			finishRetry(false)
		}
	}

	internal fun onRemoveFailedClicked(item: ConnectorConversationMessageItem) {
		// The menu may be stale: a retry can have started since it was opened.
		if (item.stableId in inFlightRetryIds) return
		val next = messageState.removeFailedSend(item.stableId)
		if (next !== messageState) submitMessageState(next)
	}

	private fun clearMessageDownload(id: String) {
		activeDownloads.remove(id)?.set(true)
		downloadDirs.remove(id)?.let { dir ->
			ownedDownloadDirs.remove(dir)
			if (::saveFile.isInitialized && saveFile.retainDir(dir)) return@let
			dir.deleteRecursively()
			activeProcessDownloadDirs.remove(dir)
		}
	}

	internal fun onFileClicked(clickedItem: ConnectorConversationMessageItem) {
		val item = messageState.messages.firstOrNull {
			it.stableId == clickedItem.stableId && it.type == clickedItem.type
		} ?: return
		val isImage = item.type == ConnectorMessageType.PHOTO
		if (item.type != ConnectorMessageType.FILE && !isImage) return
		val echoId = item.stableId
		if (item.downloadState == ConnectorDownloadState.DOWNLOADING) {
			clearMessageDownload(echoId)
			submitMessageState(
				messageState.updateDownloadState(echoId, ConnectorDownloadState.IDLE, null),
			)
			return
		}
		if (item.downloadState == ConnectorDownloadState.DOWNLOADED) {
			val file = item.downloadedFile
			if (file != null && file.exists()) {
				if (isImage) {
					openImageViewer(
						file,
					)
				} else {
					openDownloadedFile(file, item.attachment?.mimeType, echoId)
				}
				return
			}
			submitMessageState(
				messageState.updateDownloadState(echoId, ConnectorDownloadState.IDLE, null),
			)
		}

		val activeDownloader = connector as? ConnectorFileDownloader ?: return
		val attachment = item.attachment ?: return

		if (isDownloadSizeBlocked(attachment.size)) {
			showDownloadBlockedDialog(item, attachment)
			return
		}
		startFileDownload(item, attachment, activeDownloader)
	}

	private fun showDownloadBlockedDialog(
		item: ConnectorConversationMessageItem,
		attachment: ConnectorAttachmentMetadata,
	) {
		if (isFinishing || isDestroyed) return
		val fallbackName = getString(
			if (item.type == ConnectorMessageType.PHOTO) {
				R.string.connector_message_photo
			} else {
				R.string.connector_message_file
			},
		)
		val safeName = ConnectorFileMetadataFormatter.sanitizeFileName(
			attachment.fileName,
			fallbackName,
		)
		val formattedSize = ConnectorFileMetadataFormatter.formatFileSize(this, attachment.size)
		val notice = if (formattedSize != null) {
			getString(R.string.connector_download_blocked_large_message, safeName, formattedSize)
		} else {
			getString(R.string.connector_download_blocked_unknown_size_message, safeName)
		}
		activeDownloadNoticeDialog?.dismiss()
		val dialog = AlertDialog.Builder(this, R.style.BriarDialogTheme)
			.setTitle(R.string.connector_download_blocked_title)
			.setMessage(notice)
			.setPositiveButton(android.R.string.ok, null)
			.create()
		dialog.setOnDismissListener {
			if (activeDownloadNoticeDialog === dialog) {
				activeDownloadNoticeDialog = null
			}
		}
		activeDownloadNoticeDialog = dialog
		dialog.show()
	}

	private fun dismissDownloadFailedSnackbar() {
		downloadFailedSnackbar?.dismiss()
		downloadFailedSnackbar = null
	}

	private fun showDownloadFailedNotice(
		cause: FailureCause?,
		sourceConnector: ReadOnlyConnector?,
		sourceThreadId: String,
	) {
		if (isFinishing || isDestroyed || !::list.isInitialized || list.parent == null) return
		if (connector !== sourceConnector || threadId != sourceThreadId) return
		dismissDownloadFailedSnackbar()
		val builder = BriarSnackbarBuilder()
		if (cause == FailureCause.LOGGED_OUT) {
			builder.setAction(R.string.connector_reconnect) {
				if (!isFinishing &&
					!isDestroyed &&
					connector === sourceConnector &&
					threadId == sourceThreadId
				) {
					launchReconnect()
				}
			}
		}
		downloadFailedSnackbar = builder
			.make(list, downloadFailureMessageRes(cause), Snackbar.LENGTH_LONG)
			.also { it.show() }
	}

	private fun startFileDownload(
		item: ConnectorConversationMessageItem,
		attachment: ConnectorAttachmentMetadata,
		activeDownloader: ConnectorFileDownloader,
	) {
		val echoId = item.stableId
		val isImage = item.type == ConnectorMessageType.PHOTO
		val sourceConnector = connector
		val sourceThreadId = threadId
		val cancelFlag = AtomicBoolean(false)
		dismissDownloadFailedSnackbar()
		activeDownloads[echoId] = cancelFlag
		submitMessageState(
			messageState.updateDownloadState(echoId, ConnectorDownloadState.DOWNLOADING, null),
		)

		val downloadSubdir = File(File(cacheDir, ATTACHMENTS_DIR_NAME), UUID.randomUUID().toString())
		downloadSubdir.mkdirs()
		ownedDownloadDirs.add(downloadSubdir)
		downloadDirs[echoId] = downloadSubdir
		activeProcessDownloadDirs.add(downloadSubdir)

		val download = Runnable {
			val result = try {
				activeDownloader.downloadFile(
					threadId = item.connectorThreadId,
					messageId = item.connectorMessageId,
					attachment = attachment,
					destinationDir = downloadSubdir,
					isCancelled = { cancelFlag.get() },
				)
			} catch (_: RuntimeException) {
				ConnectorFileDownloader.DownloadResult.Failure(
					ConnectorFileDownloader.FailureCause.NETWORK_ERROR,
				)
			}
			if (cancelFlag.get() || activeDownloads[echoId] !== cancelFlag) {
				if (result is ConnectorFileDownloader.DownloadResult.Success) {
					result.file.delete()
				}
				downloadDirs.remove(echoId, downloadSubdir)
				downloadSubdir.deleteRecursively()
				ownedDownloadDirs.remove(downloadSubdir)
				activeProcessDownloadDirs.remove(downloadSubdir)
				return@Runnable
			}
			runOnUiThread {
				if (isFinishing ||
					isDestroyed ||
					connector !== sourceConnector ||
					threadId != sourceThreadId ||
					cancelFlag.get() ||
					!activeDownloads.remove(echoId, cancelFlag)
				) {
					if (result is ConnectorFileDownloader.DownloadResult.Success) {
						result.file.delete()
					}
					downloadDirs.remove(echoId, downloadSubdir)
					downloadSubdir.deleteRecursively()
					ownedDownloadDirs.remove(downloadSubdir)
					activeProcessDownloadDirs.remove(downloadSubdir)
					return@runOnUiThread
				}
				when (result) {
					is ConnectorFileDownloader.DownloadResult.Success -> {
						submitMessageState(
							messageState.updateDownloadState(
								echoId,
								ConnectorDownloadState.DOWNLOADED,
								result.file,
							),
						)
						if (isImage && !isIgnored(item)) openImageViewer(result.file)
					}
					is ConnectorFileDownloader.DownloadResult.Failure -> {
						downloadDirs.remove(echoId, downloadSubdir)
						downloadSubdir.deleteRecursively()
						ownedDownloadDirs.remove(downloadSubdir)
						activeProcessDownloadDirs.remove(downloadSubdir)
						if (result.cause == FailureCause.CANCELLED) {
							submitMessageState(
								messageState.updateDownloadState(echoId, ConnectorDownloadState.IDLE, null),
							)
						} else {
							submitMessageState(
								messageState.updateDownloadState(
									echoId,
									ConnectorDownloadState.FAILED,
									null,
									result.cause,
								),
							)
							showDownloadFailedNotice(result.cause, sourceConnector, sourceThreadId)
						}
					}
				}
			}
		}

		try {
			ioExecutor.execute(download)
		} catch (_: RuntimeException) {
			clearMessageDownload(echoId)
			if (!isFinishing && !isDestroyed) {
				submitMessageState(
					messageState.updateDownloadState(echoId, ConnectorDownloadState.FAILED, null),
				)
				showDownloadFailedNotice(null, sourceConnector, sourceThreadId)
			}
		}
	}

	private fun retainDownloads() {
		// A download may be on an earlier page, or leave the recent window before the next load.
		val rows = restoredRows.ifEmpty { messageState.messages }.filter { it.localEchoStatus == null }
		val retained = ViewModelProvider(this)[ConnectorRetainedDownloads::class.java]
		for (item in loadedDownloadedFiles(rows, threadId)) {
			val dir = downloadDirs.remove(item.stableId) ?: continue
			ownedDownloadDirs.remove(dir)
			retained.dirs[item.stableId] = dir
		}
		retained.rows = rows.takeUnless { retained.dirs.isEmpty() }.orEmpty().map {
			if (it.stableId in retained.dirs) return@map it
			it.copy(downloadState = ConnectorDownloadState.IDLE, downloadedFile = null)
		}
	}

	private fun takeRetainedDownloads() {
		val retained = ViewModelProvider(this)[ConnectorRetainedDownloads::class.java]
		downloadDirs.putAll(retained.dirs)
		ownedDownloadDirs.addAll(retained.dirs.values)
		retained.dirs.clear()
		restoredRows = retained.rows.filter { it.connectorThreadId == threadId }
	}

	private fun restoreDownloadedFiles() {
		val restored = pendingDownloads ?: return
		pendingDownloads = null
		if (loadedDownloadedFiles(messageState.messages, threadId).isEmpty()) return
		showDownloadedFiles(restored)
	}

	internal fun showDownloadedFiles() = showDownloadedFiles(DownloadsView())

	private fun showDownloadedFiles(initial: DownloadsView) {
		if (isFinishing || isDestroyed) return
		val owner = connector ?: return
		if (owner.source.id != ConnectorSources.MATRIX_ID ||
			!owner.isEnabled() ||
			!hasValidThreadId(threadId)
		) {
			return
		}
		val room = threadId
		val items = loadedDownloadedFiles(messageState.messages, room).toMutableList()
		if (items.isEmpty()) {
			Toast.makeText(this, R.string.connector_no_downloaded_files, Toast.LENGTH_SHORT).show()
			return
		}
		// The rows on screen; row actions index into this, not into all loaded downloads.
		val shown = items.toMutableList()
		val labels = shown.mapTo(mutableListOf(), ::formatDownloadedFileLabel)
		activeDownloadedFilesDialog?.dismiss()
		var handled = false
		lateinit var dialog: AlertDialog
		lateinit var rows: ArrayAdapter<String>
		fun choose(which: Int, action: (ConnectorConversationMessageItem) -> Unit) {
			if (handled) return
			handled = true
			dialog.dismiss()
			shown.getOrNull(which)?.let(action)
		}
		val builder = AlertDialog.Builder(this, R.style.BriarDialogTheme)
		val header = DownloadedFilesHeader(builder.context)
		fun applyFilter() {
			val query = header.filter.text.toString().trim()
			shown.clear()
			val kind = header.kind
			sortDownloadedFiles(items, header.largestFirst.isChecked).filterTo(shown) {
				kind.matchesItem(it) &&
					(
						downloadedFileName(it).contains(query, ignoreCase = true) ||
							downloadedFileSender(it)?.contains(query, ignoreCase = true) == true
						)
			}
			rows.setNotifyOnChange(false)
			rows.clear()
			rows.addAll(shown.map(::formatDownloadedFileLabel))
			rows.notifyDataSetChanged()
			val filtered = query.isNotEmpty() || kind != DownloadedFileKind.ALL
			header.visibleStorage.visibility = if (filtered) View.VISIBLE else View.GONE
			header.clearFilters.visibility = header.visibleStorage.visibility
			header.removeShown.visibility =
				if (filtered && shown.isNotEmpty()) View.VISIBLE else View.GONE
			if (filtered) {
				header.visibleStorage.text = getString(
					R.string.matrix_downloaded_visible_storage,
					shown.size,
					Formatter.formatFileSize(this, shown.sumOf(::cachedDownloadedBytes)),
				)
			}
			header.noMatches.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
		}

		// Covers every listed download, like Remove all; the filters do not change it.
		fun showTotal() {
			val bytes = items.sumOf(::cachedDownloadedBytes)
			val total = getString(
				R.string.connector_downloaded_total,
				items.size,
				Formatter.formatFileSize(this, bytes),
			)
			header.title.text = total
			// Names the window for screen readers, which a custom title does not.
			dialog.setTitle(total)
		}
		fun refresh(focusRow: Int) {
			val updated = if (isDownloadedFilesSessionCurrent(room, owner)) {
				loadedDownloadedFiles(messageState.messages, room)
			} else {
				emptyList()
			}
			if (updated.isEmpty()) {
				handled = true
				dialog.dismiss()
				return
			}
			val hadFocus = dialog.listView?.hasFocus() == true
			items.clear()
			items.addAll(updated)
			showTotal()
			applyFilter()
			if (shown.isEmpty()) {
				header.filter.requestFocus()
			} else if (hadFocus) {
				val target = focusRow.coerceAtMost(shown.lastIndex)
				dialog.listView?.post {
					val listView = dialog.listView
					if (!dialog.isShowing || listView == null) return@post
					val index = (target - listView.firstVisiblePosition)
						.coerceIn(0, (listView.childCount - 1).coerceAtLeast(0))
					(listView.getChildAt(index) as? ViewGroup)?.getChildAt(0)?.requestFocus()
				}
			}
		}
		fun open(which: Int) = choose(which) { openLoadedDownloadedFile(it, room, owner) }
		rows = downloadedFilesAdapter(
			builder.context,
			labels,
			::open,
			onSave = { which -> choose(which) { saveLoadedDownloadedFile(it, room, owner) } },
			onShare = { which -> choose(which) { shareLoadedDownloadedFile(it, room, owner) } },
			onShow = { which -> choose(which) { showFileInChat(it, room, owner) } },
			// Offered under the same condition as the message bubble's Forward action.
			onForward = if (textSender == null) {
				null
			} else {
				{ which -> choose(which) { forwardLoadedDownloadedFile(it, room, owner) } }
			},
			onRemove = { which ->
				if (handled) return@downloadedFilesAdapter
				val selected = shown.getOrNull(which) ?: return@downloadedFilesAdapter
				if (removeLoadedDownloadedFile(selected, room, owner)) refresh(which)
			},
		)
		dialog = builder
			.setCustomTitle(header)
			.setAdapter(rows) { _, which -> open(which) }
			.setNeutralButton(R.string.connector_downloaded_remove_all) { _, _ ->
				if (handled) return@setNeutralButton
				handled = true
				confirmRemoveAllDownloads(room, owner)
			}
			.setNegativeButton(R.string.cancel, null)
			.create()
		// Lets keyboard and D-pad focus move across a row's targets.
		dialog.listView.itemsCanFocus = true
		showTotal()
		header.largestFirst.setOnCheckedChangeListener { _, _ -> if (!handled) applyFilter() }
		header.kinds.setOnCheckedChangeListener { _, _ -> if (!handled) applyFilter() }
		header.filter.addTextChangedListener(
			object : TextWatcher {
				override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
				override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
				override fun afterTextChanged(s: Editable?) = applyFilter()
			},
		)
		header.show(initial)
		header.clearFilters.setOnClickListener {
			if (handled) return@setOnClickListener
			// The button hides itself, so keyboard focus moves to the filter first.
			header.filter.requestFocus()
			header.show(DownloadsView(largestFirst = header.largestFirst.isChecked))
		}
		header.removeShown.setOnClickListener {
			if (handled) return@setOnClickListener
			handled = true
			val snapshot = shown.toList()
			dialog.dismiss()
			confirmRemoveShownDownloads(snapshot, room, owner)
		}
		// Done and Enter open the only row; otherwise they keep their default handling.
		fun hasOnlyRow() = shown.size == 1 && isDownloadedFilesSessionCurrent(room, owner)
		header.filter.setOnEditorActionListener { _, actionId, _ ->
			val opens = actionId == EditorInfo.IME_ACTION_DONE && hasOnlyRow()
			if (opens) open(0)
			opens
		}
		header.filter.setOnKeyListener { _, keyCode, event ->
			val isEnter = keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
			val consumes = isEnter && hasOnlyRow()
			if (consumes && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) open(0)
			consumes
		}
		dialog.setOnDismissListener {
			if (activeDownloadedFilesDialog === dialog) {
				activeDownloadedFilesDialog = null
			}
		}
		activeDownloadedFilesDialog = dialog
		dialog.show()
		// Only an edit field in the dialog body lets the keyboard open by default.
		dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
	}

	/** Covers every loaded download of the room, including rows hidden by the filters. */
	private fun confirmRemoveAllDownloads(room: String, owner: ReadOnlyConnector) {
		if (!isDownloadedFilesSessionCurrent(room, owner)) return
		val items = loadedDownloadedFiles(messageState.messages, room)
		if (items.isEmpty()) return
		showRemoveDownloadsConfirmation(
			R.string.connector_downloaded_remove_all_title,
			getString(R.string.connector_downloaded_remove_all_message, items.size),
			R.string.connector_downloaded_remove_all,
		) { removeAllDownloads(items, room, owner) }
	}

	/** Covers only the rows that were listed when Remove shown was chosen. */
	private fun confirmRemoveShownDownloads(
		snapshot: List<ConnectorConversationMessageItem>,
		room: String,
		owner: ReadOnlyConnector,
	) {
		if (!isDownloadedFilesSessionCurrent(room, owner)) return
		val removable = snapshot.size - downloadsSharedWithHiddenRows(snapshot).size
		if (removable == 0) {
			showDownloadedFileNotice(
				getString(R.string.matrix_downloaded_remove_shown_kept, snapshot.size),
			)
			return
		}
		showRemoveDownloadsConfirmation(
			R.string.matrix_downloaded_remove_shown_title,
			getString(R.string.matrix_downloaded_remove_shown_message, removable),
			R.string.matrix_downloaded_remove_shown,
		) { removeShownDownloads(snapshot, room, owner) }
	}

	/** Snapshot rows whose cached file a row outside the snapshot also uses. */
	private fun downloadsSharedWithHiddenRows(
		snapshot: List<ConnectorConversationMessageItem>,
	): Set<ConnectorConversationMessageItem> {
		fun key(item: ConnectorConversationMessageItem) =
			item.downloadedFile?.let { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
		val ids = snapshot.mapTo(HashSet()) { it.stableId }
		val hidden = messageState.messages.filter { it.stableId !in ids }.mapNotNullTo(HashSet(), ::key)
		return snapshot.filterTo(LinkedHashSet()) { key(it) in hidden }
	}

	private fun removeShownDownloads(
		snapshot: List<ConnectorConversationMessageItem>,
		room: String,
		owner: ReadOnlyConnector,
	) {
		if (!isDownloadedFilesSessionCurrent(room, owner)) return
		// Checked again here, since rows may have changed while the confirmation was open.
		val kept = downloadsSharedWithHiddenRows(snapshot)
		var failed = 0
		for (item in snapshot - kept) {
			if (!isDownloadedFilesSessionCurrent(room, owner)) return
			if (!removeLoadedDownloadedFile(item, room, owner) {}) failed++
		}
		if (!isDownloadedFilesSessionCurrent(room, owner)) return
		val notices = listOfNotNull(
			getString(R.string.matrix_downloaded_remove_shown_failed, failed).takeIf { failed > 0 },
			getString(R.string.matrix_downloaded_remove_shown_kept, kept.size)
				.takeIf { kept.isNotEmpty() },
		)
		showDownloadedFileNotice(
			if (notices.isEmpty()) {
				getString(R.string.matrix_downloaded_remove_shown_done)
			} else {
				notices.joinToString("\n")
			},
		)
	}

	private fun showRemoveDownloadsConfirmation(
		title: Int,
		message: String,
		action: Int,
		onConfirm: () -> Unit,
	) {
		val dialog = AlertDialog.Builder(this, R.style.BriarDialogTheme)
			.setTitle(title)
			.setMessage(message)
			.setPositiveButton(action) { _, _ -> onConfirm() }
			.setNegativeButton(R.string.cancel, null)
			.create()
		dialog.setOnDismissListener {
			if (activeDownloadedFilesDialog === dialog) {
				activeDownloadedFilesDialog = null
			}
		}
		// Tracked like the list itself, so session teardown dismisses it.
		activeDownloadedFilesDialog = dialog
		dialog.show()
	}

	private fun removeAllDownloads(
		items: List<ConnectorConversationMessageItem>,
		room: String,
		owner: ReadOnlyConnector,
	) {
		var failed = 0
		for (item in items) {
			if (!isDownloadedFilesSessionCurrent(room, owner)) return
			// One summary replaces the per-file notices.
			if (!removeLoadedDownloadedFile(item, room, owner) {}) failed++
		}
		// A session that ended during the last removal gets no summary either.
		if (!isDownloadedFilesSessionCurrent(room, owner)) return
		showDownloadedFileNotice(
			if (failed == 0) {
				getString(R.string.connector_downloaded_remove_all_done)
			} else {
				getString(R.string.connector_downloaded_remove_all_failed, failed)
			},
		)
	}

	private fun showDownloadedFileNotice(message: CharSequence) =
		Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

	/** Title, filters, size order and no-match notice above the Downloaded files rows. */
	private class DownloadedFilesHeader(context: Context) : LinearLayout(context) {
		val filter = EditText(context).apply {
			id = android.R.id.edit
			setHint(R.string.connector_downloaded_filter)
			isSingleLine = true
			// Without this the keyboard offers Next, towards the type filter below.
			imeOptions = EditorInfo.IME_ACTION_DONE
			isSaveEnabled = false
		}
		val largestFirst = CheckBox(context).apply {
			id = android.R.id.checkbox
			setText(R.string.matrix_downloaded_sort_largest)
			isSaveEnabled = false
		}
		val kinds = RadioGroup(context).apply {
			orientation = HORIZONTAL
			isSaveEnabled = false
		}
		private val kindButtons = DownloadedFileKind.values().associateWith { kind ->
			RadioButton(context).apply {
				id = View.generateViewId()
				setText(kind.label)
				isSaveEnabled = false
				kinds.addView(this)
			}
		}
		val kind: DownloadedFileKind
			get() = kindButtons.entries.first { it.value.id == kinds.checkedRadioButtonId }.key
		val title = TextView(context).apply {
			id = android.R.id.title
			TextViewCompat.setTextAppearance(this, R.style.TextAppearance_AppCompat_Title)
		}
		val visibleStorage = TextView(context).apply {
			id = android.R.id.summary
			accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
		}
		val clearFilters = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
			id = android.R.id.button1
			setText(R.string.matrix_downloaded_clear_filters)
			visibility = View.GONE
		}
		val removeShown = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
			id = android.R.id.button2
			setText(R.string.matrix_downloaded_remove_shown)
			visibility = View.GONE
		}
		val noMatches = TextView(context).apply {
			id = android.R.id.empty
			setText(R.string.connector_downloaded_filter_no_matches)
			visibility = View.GONE
		}

		fun shownView() = DownloadsView(filter.text.toString(), kind, largestFirst.isChecked)

		/** Sets the text last, so its watcher applies all three choices together. */
		fun show(view: DownloadsView) {
			kinds.check(kindButtons.getValue(view.kind).id)
			largestFirst.isChecked = view.largestFirst
			filter.setText(view.filter)
		}

		init {
			orientation = VERTICAL
			// Lets instance state find this header through the open dialog.
			filter.tag = this
			val margin = (24 * resources.displayMetrics.density).toInt()
			setPadding(margin, margin * 3 / 4, margin, 0)
			// Shares the filter's line, so the header takes no extra height from the rows.
			val filterRow = LinearLayout(context)
			filterRow.addView(filter, LayoutParams(0, WRAP_CONTENT, 1f))
			filterRow.addView(largestFirst, WRAP_CONTENT, WRAP_CONTENT)
			addView(title, MATCH_PARENT, WRAP_CONTENT)
			addView(filterRow, MATCH_PARENT, WRAP_CONTENT)
			kinds.check(kindButtons.getValue(DownloadedFileKind.ALL).id)
			addView(kinds, MATCH_PARENT, WRAP_CONTENT)
			addView(visibleStorage, MATCH_PARENT, WRAP_CONTENT)
			val actions = LinearLayout(context)
			actions.addView(clearFilters, WRAP_CONTENT, WRAP_CONTENT)
			actions.addView(removeShown, WRAP_CONTENT, WRAP_CONTENT)
			addView(actions, MATCH_PARENT, WRAP_CONTENT)
			addView(noMatches, MATCH_PARENT, WRAP_CONTENT)
		}
	}

	/** Row targets, all focusable: open, save copy, share, remove, show in chat, and forward. */
	private fun downloadedFilesAdapter(
		context: Context,
		labels: MutableList<String>,
		onOpen: (Int) -> Unit,
		onSave: (Int) -> Unit,
		onShare: (Int) -> Unit,
		onShow: (Int) -> Unit,
		onForward: ((Int) -> Unit)?,
		onRemove: (Int) -> Unit,
	) = object : ArrayAdapter<String>(context, android.R.layout.select_dialog_item, labels) {
		override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
			val text = getItem(position).orEmpty()
			val label = super.getView(position, null, parent).apply {
				val background = TypedValue()
				context.theme.resolveAttribute(
					android.R.attr.selectableItemBackground,
					background,
					true,
				)
				setBackgroundResource(background.resourceId)
				isFocusable = true
				setOnClickListener { onOpen(position) }
			}
			val save = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
				setText(R.string.connector_file_save_copy)
				contentDescription =
					getString(R.string.connector_downloaded_save_description, text)
				setOnClickListener { onSave(position) }
			}
			val share = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
				setText(R.string.connector_conversation_share_file)
				contentDescription =
					getString(R.string.connector_downloaded_share_description, text)
				setOnClickListener { onShare(position) }
			}
			val show = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
				setText(R.string.connector_downloaded_show)
				contentDescription =
					getString(R.string.connector_downloaded_show_description, text)
				setOnClickListener { onShow(position) }
			}
			val remove = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
				setText(R.string.connector_downloaded_remove)
				contentDescription =
					getString(R.string.connector_downloaded_remove_description, text)
				setOnClickListener { onRemove(position) }
			}
			val forward = onForward?.let { action ->
				Button(context, null, android.R.attr.borderlessButtonStyle).apply {
					setText(R.string.connector_conversation_forward)
					contentDescription =
						getString(R.string.connector_downloaded_forward_description, text)
					setOnClickListener { action(position) }
				}
			}
			return LinearLayout(context).apply {
				// Stacked so the actions never squeeze the label on narrow screens or large fonts.
				orientation = LinearLayout.VERTICAL
				gravity = Gravity.END
				addView(label, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
				addView(save, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
				addView(share, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
				addView(remove, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
				addView(show, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
				forward?.let { addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)) }
			}
		}
	}

	private fun downloadedFileName(item: ConnectorConversationMessageItem): String =
		ConnectorFileMetadataFormatter.sanitizeFileName(
			item.attachment?.fileName,
			getString(
				if (item.type == ConnectorMessageType.PHOTO) {
					R.string.connector_message_photo
				} else {
					R.string.connector_message_file
				},
			),
		)

	/** The sender as the row shows it; outgoing rows name nobody. */
	private fun downloadedFileSender(item: ConnectorConversationMessageItem): String? =
		if (item.isOutgoing) null else normalizeHeaderText(item.sender)

	private fun formatDownloadedFileLabel(item: ConnectorConversationMessageItem): String {
		val name = downloadedFileName(item)
		val mime = ConnectorFileMetadataFormatter.sanitizeMimeType(item.attachment?.mimeType)
		// The cached length, not the sender's claim: it is what removing frees and what sorts.
		val size = Formatter.formatFileSize(this, cachedDownloadedBytes(item))
		val details = ConnectorFileMetadataFormatter.formatFileDetails(resources, mime, size)
		val date = item.dateMillis.takeIf { it > 0L }?.let { formatDate(this, it) }
		return listOfNotNull(name, details, date, downloadedFileSender(item))
			.filter { it.isNotEmpty() }
			.reduce { label, part -> getString(R.string.connector_file_details, label, part) }
	}

	private fun showFileInChat(
		selected: ConnectorConversationMessageItem,
		room: String,
		owner: ReadOnlyConnector,
	) {
		if (!isDownloadedFilesSessionCurrent(room, owner)) return
		// The adapter may still contain a removed message while its diff is pending.
		val loaded = messageState.messages.any {
			it.connectorSource == ConnectorSources.MATRIX &&
				it.connectorThreadId == room &&
				it.connectorMessageId == selected.connectorMessageId &&
				it.localEchoStatus == null &&
				it.type == selected.type
		}
		val index = replyTargetRowIndex(adapter.currentList, selected, selected.connectorMessageId)
		if (loaded && index >= 0) {
			list.scrollToPosition(index)
		} else {
			showDownloadedFileNotice(getString(R.string.connector_downloaded_message_missing))
		}
	}

	private fun openLoadedDownloadedFile(
		selected: ConnectorConversationMessageItem,
		room: String,
		owner: ReadOnlyConnector,
	) {
		val current = currentDownloadedFile(selected, room, owner) ?: return
		val file = current.downloadedFile ?: return
		if (current.type == ConnectorMessageType.PHOTO) {
			openImageViewer(file)
		} else {
			openDownloadedFile(file, current.attachment?.mimeType, current.stableId)
		}
	}

	private fun saveLoadedDownloadedFile(
		selected: ConnectorConversationMessageItem,
		room: String,
		owner: ReadOnlyConnector,
	) {
		if (!owner.isEnabled()) return
		currentDownloadedFile(selected, room, owner)?.let(::onSaveCopyClicked)
	}

	private fun shareLoadedDownloadedFile(
		selected: ConnectorConversationMessageItem,
		room: String,
		owner: ReadOnlyConnector,
	) {
		if (!owner.isEnabled()) return
		currentDownloadedFile(selected, room, owner)?.let(::onShareFileClicked)
	}

	private fun forwardLoadedDownloadedFile(
		selected: ConnectorConversationMessageItem,
		room: String,
		owner: ReadOnlyConnector,
	) {
		if (!owner.isEnabled()) return
		currentDownloadedFile(selected, room, owner)?.let(::onForwardMessageClicked)
	}

	private fun isDownloadedFilesSessionCurrent(room: String, owner: ReadOnlyConnector): Boolean =
		!isFinishing && !isDestroyed && connector === owner && owner.isEnabled() && threadId == room

	private fun isAppPrivateDownload(file: File): Boolean = runCatching {
		val root = File(cacheDir, ATTACHMENTS_DIR_NAME).canonicalPath
		file.canonicalPath.startsWith("$root${File.separator}")
	}.getOrDefault(false)

	/** Returns true when the open Downloaded files dialog should refresh or dismiss. */
	private fun removeLoadedDownloadedFile(
		selected: ConnectorConversationMessageItem,
		room: String,
		owner: ReadOnlyConnector,
		notify: (Int) -> Unit = { showDownloadedFileNotice(getString(it)) },
	): Boolean {
		if (!isDownloadedFilesSessionCurrent(room, owner)) return true
		val current = currentDownloadedFile(selected, room, owner, notify) ?: return true
		val file = current.downloadedFile ?: return true
		if (!isAppPrivateDownload(file)) {
			notify(R.string.connector_downloaded_remove_failed)
			return false
		}
		val id = current.stableId
		val trackedDir = downloadDirs[id]
		val activeSave = if (::saveFile.isInitialized) saveFile else null
		if (trackedDir != null && activeSave?.retainDir(trackedDir) == true) {
			downloadDirs.remove(id, trackedDir)
			ownedDownloadDirs.remove(trackedDir)
		} else {
			val deleted = runCatching { deleteDownloadedFile(file) }.getOrDefault(false) &&
				!file.exists()
			if (!deleted) {
				val missing = !file.exists()
				if (missing) clearMissingCachedDownload(id)
				val msg = if (missing) {
					R.string.connector_downloaded_file_unavailable
				} else {
					R.string.connector_downloaded_remove_failed
				}
				notify(msg)
				return missing
			}
			// Rotated copies go with the download, and would keep dir.delete() from working.
			File(file.parentFile, ConnectorImageViewerActivity.ROTATED_DIR_NAME).deleteRecursively()
			downloadDirs.remove(id)?.let { dir ->
				ownedDownloadDirs.remove(dir)
				activeProcessDownloadDirs.remove(dir)
				if (isAppPrivateDownload(dir)) runCatching { dir.delete() }
			}
		}
		submitMessageState(
			messageState.updateDownloadState(id, ConnectorDownloadState.IDLE, null),
		)
		notify(R.string.connector_downloaded_removed)
		return true
	}

	/** Rechecks session, room and cached file for a choice made in the Downloaded files list. */
	private fun currentDownloadedFile(
		selected: ConnectorConversationMessageItem,
		room: String,
		owner: ReadOnlyConnector,
		notify: (Int) -> Unit = { showDownloadedFileNotice(getString(it)) },
	): ConnectorConversationMessageItem? {
		if (isFinishing || isDestroyed || connector !== owner || threadId != room) return null
		val current = messageState.messages.firstOrNull {
			it.stableId == selected.stableId &&
				it.connectorSource == ConnectorSources.MATRIX &&
				it.connectorThreadId == room &&
				it.localEchoStatus == null &&
				it.type == selected.type &&
				it.downloadState == ConnectorDownloadState.DOWNLOADED &&
				it.downloadedFile == selected.downloadedFile
		}
		val file = current?.downloadedFile
		if (current == null || file == null || !file.isFile) {
			if (current != null) clearMissingCachedDownload(current.stableId)
			notify(R.string.connector_downloaded_file_unavailable)
			return null
		}
		return current
	}

	/** MX-056: images open in-app rather than through external viewers. */
	internal fun openImageViewer(file: File) {
		startActivity(ConnectorImageViewerActivity.intent(this, file))
	}

	/** Hands the cached copy to the system chooser, under the same refusals as Open. */
	internal fun onShareFileClicked(clickedItem: ConnectorConversationMessageItem) {
		if (isFinishing || isDestroyed) return
		val item = messageState.messages.firstOrNull {
			it.stableId == clickedItem.stableId && it.type == clickedItem.type
		} ?: return
		val media = item.type == ConnectorMessageType.FILE || item.type == ConnectorMessageType.PHOTO
		if (item.connectorSource != ConnectorSources.MATRIX ||
			!media ||
			item.downloadState != ConnectorDownloadState.DOWNLOADED
		) {
			return
		}
		val file = item.downloadedFile?.takeIf { it.isFile } ?: run {
			clearMissingCachedDownload(item.stableId)
			return showSaveFileFeedback(R.string.connector_downloaded_file_unavailable)
		}
		openDownloadedFile(file, item.attachment?.mimeType, item.stableId, share = true)
	}

	internal fun openDownloadedFile(
		file: File,
		mimeType: String?,
		messageId: String? = null,
		share: Boolean = false,
	) {
		if (!file.exists()) return
		val authority = "${applicationContext.packageName}.connector.fileprovider"
		val rawMime = ConnectorFileMetadataFormatter.sanitizeMimeType(mimeType)
		val ext = file.extension.lowercase(Locale.ROOT)
		val type = if (!rawMime.isNullOrEmpty() && rawMime != "*/*") {
			rawMime
		} else if (ext.isNotEmpty()) {
			MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: DEFAULT_MIME_TYPE
		} else {
			DEFAULT_MIME_TYPE
		}

		if (isExecutable(mimeType = type, extension = ext)) {
			BriarSnackbarBuilder()
				.make(list, R.string.error_start_activity, Snackbar.LENGTH_SHORT)
				.show()
			return
		}

		val openFile = Runnable {
			if (!file.exists()) return@Runnable
			val executable = isExecutable(file, type, ext)
			runOnUiThread {
				if (isFinishing || isDestroyed || !file.exists()) return@runOnUiThread
				if (messageId != null &&
					messageState.messages.none {
						it.stableId == messageId &&
							(
								it.type == ConnectorMessageType.FILE ||
									share &&
									it.type == ConnectorMessageType.PHOTO
								) &&
							it.downloadedFile == file &&
							it.downloadState == ConnectorDownloadState.DOWNLOADED
					}
				) {
					return@runOnUiThread
				}
				if (executable) {
					BriarSnackbarBuilder()
						.make(list, R.string.error_start_activity, Snackbar.LENGTH_SHORT)
						.show()
					return@runOnUiThread
				}

				try {
					val uri = FileProvider.getUriForFile(this, authority, file)
					val intent = Intent(if (share) Intent.ACTION_SEND else Intent.ACTION_VIEW).apply {
						if (share) {
							setType(type)
							putExtra(Intent.EXTRA_STREAM, uri)
							clipData = ClipData.newRawUri(null, uri)
						} else {
							setDataAndType(uri, type)
						}
						addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
					}
					// The chooser reports an empty share target list itself.
					if (!share &&
						intent.resolveActivity(packageManager) == null &&
						packageManager.queryIntentActivities(intent, 0).isEmpty()
					) {
						BriarSnackbarBuilder()
							.make(list, R.string.error_start_activity, Snackbar.LENGTH_SHORT)
							.show()
						return@runOnUiThread
					}

					val chooser = Intent.createChooser(intent, file.name).apply {
						addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
					}
					startActivity(chooser)
				} catch (e: ActivityNotFoundException) {
					BriarSnackbarBuilder()
						.make(list, R.string.error_start_activity, Snackbar.LENGTH_SHORT)
						.show()
				} catch (e: SecurityException) {
					BriarSnackbarBuilder()
						.make(list, R.string.error_start_activity, Snackbar.LENGTH_SHORT)
						.show()
				} catch (e: Exception) {
					BriarSnackbarBuilder()
						.make(list, R.string.error_start_activity, Snackbar.LENGTH_SHORT)
						.show()
				}
			}
		}

		try {
			ioExecutor.execute(openFile)
		} catch (_: RuntimeException) {
			if (!isFinishing && !isDestroyed && ::list.isInitialized) {
				BriarSnackbarBuilder()
					.make(list, R.string.error_start_activity, Snackbar.LENGTH_SHORT)
					.show()
			}
		}
	}

	internal fun onSaveCopyClicked(clickedItem: ConnectorConversationMessageItem) {
		if (isFinishing || isDestroyed || !::saveFile.isInitialized || saveFile.isBusy) return
		val item = messageState.messages.firstOrNull {
			it.stableId == clickedItem.stableId && it.type == clickedItem.type
		} ?: return
		val media = item.type == ConnectorMessageType.FILE || item.type == ConnectorMessageType.PHOTO
		if (item.connectorSource != ConnectorSources.MATRIX ||
			!media ||
			item.downloadState != ConnectorDownloadState.DOWNLOADED
		) {
			return
		}
		val source = item.downloadedFile?.takeIf { it.isFile } ?: run {
			clearMissingCachedDownload(item.stableId)
			return showSaveFileFeedback(R.string.connector_file_save_missing)
		}
		val mime = ConnectorCachedFileCopy.mimeType(
			item.attachment?.mimeType,
			item.attachment?.fileName ?: source.name,
		)
		val name = ConnectorCachedFileCopy.suggestedName(item.attachment?.fileName, mime)
		if (!saveFile.beginPick(item.stableId, source, downloadDirs[item.stableId])) return
		val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
			.setType(mime).putExtra(Intent.EXTRA_TITLE, name)
		runCatching { saveFileLauncher.launch(intent) }.onFailure {
			saveFile.finish(ConnectorCachedFileCopy.Result.FAILED, ConnectorSaveFileState.Phase.PICKING)
		}
	}

	internal fun onSaveDocumentResult(result: ActivityResult) {
		if (!::saveFile.isInitialized) return
		val uri = if (result.resultCode == RESULT_OK) result.data?.data else null
		val request = saveFile.beginCopy(uri != null) ?: return
		val resolver = saveFileContentResolver ?: contentResolver
		runCatching {
			ConnectorCachedFileCopy.copy(request.source, uri!!, resolver, ioExecutor, saveFile::deliver)
		}.onFailure { saveFile.deliver(ConnectorCachedFileCopy.Result.FAILED) }
	}

	internal fun onSaveFileResult(result: ConnectorCachedFileCopy.Result?) {
		if (result == null || isFinishing || isDestroyed) return
		val msg = when (result) {
			ConnectorCachedFileCopy.Result.SAVED -> R.string.connector_file_saved
			ConnectorCachedFileCopy.Result.MISSING_SOURCE -> {
				saveFile.lastMessageId?.let(::clearMissingCachedDownload)
				R.string.connector_file_save_missing
			}
			ConnectorCachedFileCopy.Result.FAILED -> R.string.connector_file_save_failed
		}
		showSaveFileFeedback(msg)
		saveFile.acknowledge()
	}

	private fun clearMissingCachedDownload(id: String) {
		clearMessageDownload(id)
		val had = messageState.messages.any {
			it.stableId == id && it.downloadState == ConnectorDownloadState.DOWNLOADED
		}
		if (had) {
			submitMessageState(
				messageState.updateDownloadState(id, ConnectorDownloadState.IDLE, null),
			)
		}
	}

	private fun showSaveFileFeedback(messageRes: Int) {
		if (!::list.isInitialized) return
		saveFileSnackbar?.dismiss()
		saveFileSnackbar =
			BriarSnackbarBuilder().make(list, messageRes, Snackbar.LENGTH_LONG).also { it.show() }
	}

	internal fun clearOwnedDownloads() {
		downloadDirs.clear()
		val dirs = synchronized(ownedDownloadDirs) {
			val copy = ownedDownloadDirs.toList()
			ownedDownloadDirs.clear()
			copy
		}
		val activeSave = if (::saveFile.isInitialized) saveFile else null
		for (dir in dirs) {
			if (activeSave?.retainDir(dir) == true) continue
			deleteRetainedDownloadDir(dir)
		}
	}

	internal fun clearAttachmentDirectory() {
		clearOwnedDownloads()
		sweepOrphanedDownloads(cacheDir)
	}
}

class ConnectorLeaveRoomDialogFragment : DialogFragment() {
	companion object {
		const val TAG = "ConnectorLeaveRoomDialogFragment"
		private const val ARG_THREAD_ID = "threadId"
		private const val ARG_ROOM_NAME = "roomName"

		fun newInstance(threadId: String, roomName: String = threadId) =
			ConnectorLeaveRoomDialogFragment().apply {
				arguments = Bundle().apply {
					putString(ARG_THREAD_ID, threadId)
					putString(ARG_ROOM_NAME, roomName)
				}
			}
	}

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		val activity = requireActivity() as ConnectorConversationActivity
		val threadId = requireArguments().getString(ARG_THREAD_ID)!!
		return AlertDialog.Builder(activity)
			.setMessage(
				getString(
					R.string.connector_leave_room_confirm_named,
					requireArguments().getString(ARG_ROOM_NAME),
				),
			)
			.setNegativeButton(R.string.cancel, null)
			.setPositiveButton(R.string.connector_leave_room_action) { _, _ ->
				activity.confirmLeaveRoom(threadId)
			}
			.create()
	}
}

internal class DocumentQueue : ViewModel() {
	class Batch(val send: ConnectorFileSender.PreparedFileSend, files: List<Uri>) {
		val total = files.size
		val remaining = files.listIterator(1)
	}
	var batch: Batch? = null
	var awaitingVideoPermission = false
	var awaitingAudio = false
	var videoDir: File? = null

	/** Read access to a dropped document that is still awaiting confirmation. */
	var dropGrant: ConnectorImageGrant? = null

	/** Discards an unsent recording and any unsent drop's read access. */
	fun clearVideo() {
		dropGrant?.release()
		dropGrant = null
		awaitingVideoPermission = false
		awaitingAudio = false
		videoDir?.let { ConnectorConversationActivity.deleteRetainedDownloadDir(it) }
		videoDir = null
	}

	override fun onCleared() = clearVideo()

	@Volatile var generation = 0L
}

/** Asks before a picked attachment is read. Only the selection survives recreation. */
class ConnectorAttachmentConfirmDialogFragment : DialogFragment() {
	companion object {
		const val TAG = "ConnectorAttachmentConfirmDialogFragment"
		private const val ARG_THREAD_ID = "threadId"
		private const val ARG_ROOM_NAME = "roomName"
		private const val ARG_URI = "uri"
		private const val ARG_IS_IMAGE = "isImage"
		private const val PREVIEW_MAX_HEIGHT_DP = 200
		internal const val PREVIEW_MAX_DIMENSION = 480

		fun newInstance(
			threadId: String,
			roomName: String,
			uri: Uri,
			isImage: Boolean,
			files: List<Uri> = emptyList(),
		) = ConnectorAttachmentConfirmDialogFragment().apply {
			arguments = Bundle().apply {
				putString(ARG_THREAD_ID, threadId)
				putString(ARG_ROOM_NAME, roomName)
				putString(ARG_URI, uri.toString())
				if (files.isNotEmpty()) putStringArrayList("files", files.mapTo(ArrayList()) { it.toString() })
				putBoolean(ARG_IS_IMAGE, isImage)
			}
		}
	}

	private var loadingFiles = false
	private val isImage get() = requireArguments().getBoolean(ARG_IS_IMAGE)

	private fun showDocuments(
		activity: ConnectorConversationActivity,
		dialog: AlertDialog,
		files: List<Uri>,
		room: String?,
	) {
		val question = getString(R.string.matrix_confirm_files, files.size, room)
		dialog.setMessage(question)
		loadingFiles = true
		cancelled = false
		try {
			activity.ioExecutor.execute {
				val limit = ConnectorFileSender.MAX_FILE_BYTES.toLong()
				val labels = files.mapIndexed { index, uri ->
					if (cancelled) return@execute
					val details = queryAttachmentDetails(activity.contentResolver, uri)
					val name = details?.first?.let(BidiFormatter.getInstance()::unicodeWrap)
						?: activity.getString(R.string.matrix_numbered_file, index + 1)
					val size = details?.second ?: 0L
					if (size > limit) {
						oversize = true
						tooLargeMessage(activity, name, Formatter.formatFileSize(activity, size), limit)
					} else {
						name
					}
				}
				activity.runOnUiThread {
					if (cancelled) return@runOnUiThread
					loadingFiles = false
					dialog.setMessage((listOf(question) + labels).joinToString("\n"))
					dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.isEnabled = !oversize
				}
			}
		} catch (_: RuntimeException) {
			dialog.setMessage(getString(R.string.connector_file_failed))
		}
	}

	@Volatile
	private var previewWanted = false

	@Volatile
	private var cancelled = false

	@Volatile
	private var oversize = false

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		val activity = requireActivity() as ConnectorConversationActivity
		val args = requireArguments()
		val message = if (isImage) {
			R.string.connector_attach_confirm_image
		} else {
			R.string.connector_attach_confirm_file
		}
		val roomName = args.getString(ARG_ROOM_NAME)
		val files = args.getStringArrayList("files")?.map(Uri::parse)
		val dialog = AlertDialog.Builder(activity, R.style.BriarDialogTheme)
			.setMessage(getString(message, roomName))
			.setPositiveButton(R.string.connector_attach_confirm_send) { _, _ ->
				if (oversize || loadingFiles) {
					activity.onAttachmentCancelled(isImage)
					return@setPositiveButton
				}
				if (files != null) {
					activity.confirmFiles(args.getString(ARG_THREAD_ID)!!, files)
					return@setPositiveButton
				}
				activity.onAttachmentConfirmed(
					args.getString(ARG_THREAD_ID)!!,
					Uri.parse(args.getString(ARG_URI)),
					isImage,
				)
			}
			.setNegativeButton(R.string.cancel) { dialog, _ -> dialog.cancel() }
			.create()
		if (files == null) {
			showAttachmentDetails(activity, dialog, Uri.parse(args.getString(ARG_URI)), roomName)
		} else {
			showDocuments(activity, dialog, files, roomName)
		}
		return dialog
	}

	/** Started once the dialog is shown, so the message view the preview sits under exists. */
	override fun onStart() {
		super.onStart()
		(dialog as? AlertDialog)?.getButton(DialogInterface.BUTTON_POSITIVE)?.isEnabled =
			!oversize &&
			!loadingFiles
		if (!isImage || previewWanted || oversize) return
		val activity = requireActivity() as ConnectorConversationActivity
		val uri = Uri.parse(requireArguments().getString(ARG_URI))
		if (uri.scheme != ContentResolver.SCHEME_CONTENT) return
		val dialog = requireDialog()
		val resolver = activity.contentResolver
		previewWanted = true
		try {
			activity.ioExecutor.execute {
				if (!previewWanted || oversize) return@execute
				val bitmap = runCatching {
					resolver.openAssetFileDescriptor(uri, "r")?.use { file ->
						file.createInputStream().use(::decodePreview)
					}
				}.getOrNull() ?: return@execute
				activity.runOnUiThread {
					if (previewWanted && !oversize) addPreview(dialog, bitmap)
				}
			}
		} catch (_: RuntimeException) {
			// The text-only confirmation still works.
		}
	}

	/** Joins the scrolling message, so the buttons keep their height and nothing is reserved. */
	private fun addPreview(dialog: Dialog, bitmap: Bitmap) {
		val message = dialog.findViewById<View>(android.R.id.message) ?: return
		val content = message.parent as? ViewGroup ?: return
		val metrics = dialog.context.resources.displayMetrics
		val preview = ImageView(dialog.context).apply {
			id = R.id.connectorAttachConfirmPreview
			adjustViewBounds = true
			// A share of the window, so the message stays in view on short landscape screens.
			maxHeight = minOf(
				(PREVIEW_MAX_HEIGHT_DP * metrics.density).toInt(),
				metrics.heightPixels / 4,
			)
			contentDescription = getString(R.string.connector_attach_confirm_preview)
			setImageBitmap(bitmap)
		}
		content.addView(preview, content.indexOfChild(message) + 1)
	}

	/** An upright, downsampled thumbnail, or null for unusable or too large to send input. */
	private fun decodePreview(input: InputStream): Bitmap? {
		val output = ByteArrayOutputStream()
		val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
		while (output.size() <= ConnectorImageSender.MAX_IMAGE_BYTES) {
			val read = input.read(buffer)
			if (read < 0) break
			output.write(buffer, 0, read)
		}
		val bytes = output.toByteArray()
		val bitmap = ConnectorThumbnailManager.decodeBoundedBitmap(
			bytes,
			PREVIEW_MAX_DIMENSION,
			PREVIEW_MAX_DIMENSION,
		) ?: return null
		val orientation = runCatching {
			ExifInterface(bytes.inputStream()).getAttributeInt(
				ExifInterface.TAG_ORIENTATION,
				ExifInterface.ORIENTATION_NORMAL,
			)
		}.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
		return ConnectorImageViewerActivity.orient(bitmap, orientation)
	}

	override fun onDestroyView() {
		previewWanted = false
		cancelled = true
		super.onDestroyView()
	}

	/** Names the pick once the provider answers; the generic wording stays if it cannot. */
	private fun showAttachmentDetails(
		activity: ConnectorConversationActivity,
		dialog: AlertDialog,
		uri: Uri,
		roomName: String?,
	) {
		if (uri.scheme != ContentResolver.SCHEME_CONTENT) return
		cancelled = false
		val resolver = activity.contentResolver
		val maxBytes = if (isImage) {
			ConnectorImageSender.MAX_IMAGE_BYTES.toLong()
		} else {
			ConnectorFileSender.MAX_FILE_BYTES.toLong()
		}
		val message = if (isImage) {
			R.string.connector_attach_confirm_image_details
		} else {
			R.string.connector_attach_confirm_file_details
		}
		try {
			activity.ioExecutor.execute {
				if (cancelled) return@execute
				val (name, size) = queryAttachmentDetails(resolver, uri) ?: return@execute
				if (size <= 0L) return@execute
				val tooLarge = size > maxBytes
				if (tooLarge) oversize = true
				activity.runOnUiThread {
					if (cancelled) return@runOnUiThread
					val formattedSize = ConnectorFileMetadataFormatter.formatFileSize(activity, size)
						?: return@runOnUiThread
					val wrappedName = name?.let(BidiFormatter.getInstance()::unicodeWrap)
					if (tooLarge) {
						dialog.setMessage(
							tooLargeMessage(activity, wrappedName, formattedSize, maxBytes),
						)
						dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.isEnabled = false
						dialog.findViewById<View>(R.id.connectorAttachConfirmPreview)
							?.visibility = View.GONE
					} else if (wrappedName != null) {
						dialog.setMessage(
							activity.getString(message, wrappedName, formattedSize, roomName),
						)
					}
				}
			}
		} catch (_: RuntimeException) {
			// The generic wording is already showing.
		}
	}

	private fun tooLargeMessage(
		context: Context,
		wrappedName: String?,
		size: String,
		maxBytes: Long,
	): String {
		val mib = 1024L * 1024L
		val limit = if (maxBytes % mib == 0L) {
			context.getString(R.string.connector_attach_limit_mib, maxBytes / mib)
		} else {
			ConnectorFileMetadataFormatter.formatFileSize(context, maxBytes) ?: maxBytes.toString()
		}
		val res = when {
			wrappedName != null && isImage -> R.string.connector_attach_too_large_image_details
			wrappedName != null -> R.string.connector_attach_too_large_file_details
			isImage -> R.string.connector_attach_too_large_image
			else -> R.string.connector_attach_too_large_file
		}
		return wrappedName?.let { context.getString(res, it, size, limit) }
			?: context.getString(res, size, limit)
	}

	private fun queryAttachmentDetails(resolver: ContentResolver, uri: Uri): Pair<String?, Long>? =
		try {
			val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
			resolver.query(uri, columns, null, null, null)?.use { cursor ->
				if (!cursor.moveToFirst()) return@use null
				val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
				val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
				val size = if (sizeColumn < 0 || cursor.isNull(sizeColumn)) 0L else cursor.getLong(sizeColumn)
				val rawName = nameColumn.takeIf { it >= 0 && !cursor.isNull(it) }
					?.let(cursor::getString)
				val name = ConnectorFileMetadataFormatter.sanitizeFileName(rawName, "")
					.ifEmpty { null }
				name to size
			}
		} catch (_: RuntimeException) {
			null
		}

	override fun onCancel(dialog: DialogInterface) {
		cancelled = true
		previewWanted = false
		super.onCancel(dialog)
		(activity as? ConnectorConversationActivity)?.onAttachmentCancelled(isImage)
	}
}

class ConnectorDeleteMessageDialogFragment : DialogFragment() {
	companion object {
		const val TAG = "ConnectorDeleteMessageDialogFragment"
		private const val ARG_THREAD_ID = "threadId"
		private const val ARG_MESSAGE_ID = "messageId"
		private const val ARG_PREVIEW = "preview"

		fun newInstance(
			threadId: String,
			messageId: String,
			preview: String? = null,
		): ConnectorDeleteMessageDialogFragment {
			val fragment = ConnectorDeleteMessageDialogFragment()
			fragment.arguments = Bundle().apply {
				putString(ARG_THREAD_ID, threadId)
				putString(ARG_MESSAGE_ID, messageId)
				putString(ARG_PREVIEW, preview)
			}
			return fragment
		}
	}

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		val activity = requireActivity() as ConnectorConversationActivity
		val threadId = requireArguments().getString(ARG_THREAD_ID)!!
		val messageId = requireArguments().getString(ARG_MESSAGE_ID)!!
		return AlertDialog.Builder(activity, R.style.BriarDialogTheme)
			.setTitle(R.string.delete)
			.setMessage(deleteQuestion(requireArguments().getString(ARG_PREVIEW)))
			.setPositiveButton(R.string.delete) { _, _ ->
				activity.confirmDeleteMessage(threadId, messageId)
			}
			.setNegativeButton(R.string.cancel, null)
			.create()
	}

	private fun deleteQuestion(preview: String?): String {
		val question = getString(R.string.dialog_message_delete)
		if (preview.isNullOrBlank()) return question
		return getString(R.string.connector_delete_preview_message, question, preview)
	}
}

class ConnectorReportMessageDialogFragment : DialogFragment() {
	companion object {
		const val TAG = "ConnectorReportMessageDialogFragment"
		internal const val MAX_REASON_CHARS = 500
		private const val ARG_THREAD_ID = "threadId"
		private const val ARG_MESSAGE_ID = "messageId"
		private const val ARG_USER_ID = "userId"

		fun newInstance(threadId: String, messageId: String, userId: String) =
			ConnectorReportMessageDialogFragment().apply {
				arguments = Bundle().apply {
					putString(ARG_THREAD_ID, threadId)
					putString(ARG_MESSAGE_ID, messageId)
					putString(ARG_USER_ID, userId)
				}
			}
	}

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		val activity = requireActivity() as ConnectorConversationActivity
		val args = requireArguments()
		val userId = args.getString(ARG_USER_ID)!!
		val builder = AlertDialog.Builder(activity, R.style.BriarDialogTheme)
		// The id lets the dialog keep the typed reason across rotation.
		val input = EditText(builder.context).apply {
			id = android.R.id.edit
			setHint(R.string.matrix_report_reason_hint)
			filters = arrayOf(InputFilter.LengthFilter(MAX_REASON_CHARS))
		}
		return builder
			.setTitle(R.string.matrix_report_title)
			.setMessage(getString(R.string.matrix_report_message, userId.substringAfter(':')))
			.setView(input)
			.setPositiveButton(R.string.matrix_report_action) { _, _ ->
				activity.confirmReportMessage(
					args.getString(ARG_THREAD_ID)!!,
					args.getString(ARG_MESSAGE_ID)!!,
					userId,
					input.text.toString(),
				)
			}
			.setNegativeButton(R.string.cancel, null)
			.create()
	}
}

internal fun markMessageDeleted(
	state: ConnectorConversationMessageListState,
	item: ConnectorConversationMessageItem,
): ConnectorConversationMessageListState {
	val updated = item.copy(
		type = ConnectorMessageType.DELETED,
		attachment = null,
		downloadState = null,
		downloadedFile = null,
		downloadFailureCause = null,
	)
	val messages = state.messages.map { if (it.stableId == item.stableId) updated else it }
	return state.copy(messages = messages)
}

internal fun canSubmitMessageEdit(originalText: String, proposedText: String): Boolean =
	proposedText.isNotBlank() && proposedText != originalText

class ConnectorEditMessageDialogFragment : DialogFragment() {
	companion object {
		const val TAG = "ConnectorEditMessageDialogFragment"
		private const val ARG_THREAD_ID = "threadId"
		private const val ARG_MESSAGE_ID = "messageId"
		private const val ARG_TEXT = "text"
		private const val ARG_PROPOSED_TEXT = "proposedText"

		fun newInstance(
			threadId: String,
			messageId: String,
			text: String,
			proposedText: String? = null,
		): ConnectorEditMessageDialogFragment = ConnectorEditMessageDialogFragment().apply {
			arguments = Bundle().apply {
				putString(ARG_THREAD_ID, threadId)
				putString(ARG_MESSAGE_ID, messageId)
				putString(ARG_TEXT, text)
				putString(ARG_PROPOSED_TEXT, proposedText)
			}
		}
	}

	private var originalText = ""
	private var proposedInput: EditText? = null
	private var handled = false
	internal var activeAbandonDialog: AlertDialog? = null
		private set

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		val activity = requireActivity() as ConnectorConversationActivity
		val args = requireArguments()
		val threadId = args.getString(ARG_THREAD_ID)!!
		val messageId = args.getString(ARG_MESSAGE_ID)!!
		originalText = args.getString(ARG_TEXT).orEmpty()
		handled = false
		val builder = AlertDialog.Builder(activity, R.style.BriarDialogTheme)
		val dialogContext = builder.context
		val density = dialogContext.resources.displayMetrics.density
		val horizontalPadding = (24 * density).toInt()
		val verticalSpacing = (12 * density).toInt()
		val originalLabel = TextView(dialogContext).apply {
			setText(R.string.connector_edit_original_label)
			setTypeface(typeface, Typeface.BOLD)
		}
		val originalView = TextView(dialogContext).apply {
			id = android.R.id.text1
			text = originalText
		}
		val proposedLabel = TextView(dialogContext).apply {
			setText(R.string.connector_edit_proposed_label)
			setTypeface(typeface, Typeface.BOLD)
			labelFor = android.R.id.edit
		}
		// A stable id lets the dialog restore in-progress text after rotation.
		val input = EditText(dialogContext).apply {
			id = android.R.id.edit
			setText(args.getString(ARG_PROPOSED_TEXT) ?: originalText)
			setSelection(text.length)
		}
		proposedInput = input
		val content = LinearLayout(dialogContext).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(horizontalPadding, verticalSpacing, horizontalPadding, 0)
			addView(
				originalLabel,
				LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT,
					LinearLayout.LayoutParams.WRAP_CONTENT,
				),
			)
			addView(
				originalView,
				LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT,
					LinearLayout.LayoutParams.WRAP_CONTENT,
				).apply { topMargin = verticalSpacing / 3 },
			)
			addView(
				proposedLabel,
				LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT,
					LinearLayout.LayoutParams.WRAP_CONTENT,
				).apply { topMargin = verticalSpacing },
			)
			addView(
				input,
				LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT,
					LinearLayout.LayoutParams.WRAP_CONTENT,
				),
			)
		}
		val scroll = ScrollView(dialogContext).apply { addView(content) }
		builder
			.setTitle(R.string.connector_conversation_edit)
			.setView(scroll)
			.setPositiveButton(R.string.connector_conversation_edit_save, null)
			.setNegativeButton(R.string.cancel, null)
		if (activity.canDeleteMessages()) {
			builder.setNeutralButton(R.string.delete) { _, _ ->
				if (!handled) {
					handled = true
					activity.showDeleteConfirmation(threadId, messageId)
				}
			}
		}
		val dialog = builder.create()
		input.addTextChangedListener(object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
			override fun afterTextChanged(s: Editable?) {
				updateSaveButton(dialog)
			}
		})
		dialog.onBackPressedDispatcher.addCallback { requestDismiss(dialog) }
		dialog.setOnShowListener { bindPositiveButton(dialog, activity, threadId, messageId) }
		return dialog
	}

	override fun onStart() {
		super.onStart()
		val alert = dialog as? AlertDialog ?: return
		val activity = activity as? ConnectorConversationActivity ?: return
		val args = arguments ?: return
		val threadId = args.getString(ARG_THREAD_ID) ?: return
		val messageId = args.getString(ARG_MESSAGE_ID) ?: return
		bindPositiveButton(alert, activity, threadId, messageId)
	}

	override fun onDestroyView() {
		activeAbandonDialog?.dismiss()
		activeAbandonDialog = null
		proposedInput = null
		super.onDestroyView()
	}

	private fun bindPositiveButton(
		dialog: AlertDialog,
		activity: ConnectorConversationActivity,
		threadId: String,
		messageId: String,
	) {
		val saveButton = dialog.getButton(DialogInterface.BUTTON_POSITIVE) ?: return
		updateSaveButton(dialog)
		// Replaces the default listener, which would dismiss before we could ask.
		dialog.getButton(DialogInterface.BUTTON_NEGATIVE)?.setOnClickListener { requestDismiss(dialog) }
		saveButton.setOnClickListener {
			val proposed = proposedInput?.text?.toString().orEmpty()
			if (!handled &&
				!activity.isFinishing &&
				!activity.isDestroyed &&
				canSubmitMessageEdit(originalText, proposed)
			) {
				handled = true
				activity.confirmEditMessage(threadId, messageId, proposed, originalText)
				dialog.dismiss()
			}
		}
	}

	private fun requestDismiss(dialog: AlertDialog) {
		val proposed = proposedInput?.text?.toString().orEmpty()
		if (handled || proposed == originalText) {
			dialog.cancel()
			return
		}
		if (activeAbandonDialog?.isShowing == true) return
		activeAbandonDialog = AlertDialog.Builder(dialog.context, R.style.BriarDialogTheme)
			.setTitle(R.string.connector_edit_abandon_title)
			.setMessage(R.string.connector_edit_abandon_message)
			.setPositiveButton(R.string.connector_edit_abandon_discard) { _, _ -> dialog.cancel() }
			.setNegativeButton(R.string.connector_edit_abandon_keep, null)
			.show()
	}

	private fun updateSaveButton(dialog: AlertDialog) {
		val proposed = proposedInput?.text?.toString().orEmpty()
		// An outside tap must not silently drop a changed edit.
		dialog.setCanceledOnTouchOutside(proposed == originalText)
		dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.isEnabled =
			!handled &&
			canSubmitMessageEdit(originalText, proposed)
	}
}

internal fun markMessageEdited(
	state: ConnectorConversationMessageListState,
	threadId: String,
	messageId: String,
	text: String,
): ConnectorConversationMessageListState = state.copy(
	messages = state.messages.map {
		if (it.connectorThreadId == threadId &&
			it.connectorMessageId == messageId &&
			it.localEchoStatus == null &&
			it.type == ConnectorMessageType.TEXT
		) {
			it.copy(text = text, isEdited = true)
		} else {
			it
		}
	},
)

class ConnectorReactionDialogFragment : DialogFragment() {
	companion object {
		const val TAG = "ConnectorReactionDialogFragment"
		private const val ARG_THREAD_ID = "threadId"
		private const val ARG_MESSAGE_ID = "messageId"
		private const val ARG_OWN_REACTIONS = "ownReactions"
		private const val ARG_CUSTOM = "custom"
		private const val MAX_CUSTOM_LENGTH = 32

		// One emoji: a flag, a keycap, or symbols with modifiers joined by zero-width joiners.
		private const val FLAG = """[\x{1F1E6}-\x{1F1FF}]{2}"""
		private const val KEYCAP = """[0-9#*]\x{FE0F}?\x{20E3}"""
		private const val SYMBOL = """(?![\x{1F1E6}-\x{1F1FF}\x{1F3FB}-\x{1F3FF}])""" +
			"""[\p{So}\x{203C}\x{2049}\x{2194}-\x{21AA}\x{2934}\x{2935}""" +
			"""\x{3030}\x{303D}\x{1F000}-\x{1FAFF}]""" +
			"""\x{FE0F}?[\x{1F3FB}-\x{1F3FF}]?[\x{E0020}-\x{E007F}]*"""
		private val SINGLE_EMOJI = Regex("$FLAG|$KEYCAP|$SYMBOL(?:\\x{200D}$SYMBOL)*")

		/** The key to send for typed [input], or null unless it is a single short emoji. */
		fun customReactionKey(input: String): String? {
			val emoji = input.trim()
			if (emoji.length > MAX_CUSTOM_LENGTH || !SINGLE_EMOJI.matches(emoji)) return null
			return DEFAULT_REACTIONS.firstOrNull { sameEmoji(it, emoji) } ?: emoji
		}

		private fun sameEmoji(first: String, second: String) =
			first.replace("\uFE0F", "") == second.replace("\uFE0F", "")

		val DEFAULT_REACTIONS = listOf(
			"👍",
			"❤️",
			"😂",
			"😮",
			"😢",
			"🎉",
		)

		fun newInstance(
			threadId: String,
			messageId: String,
			ownReactions: ArrayList<String> = arrayListOf(),
		): ConnectorReactionDialogFragment = ConnectorReactionDialogFragment().apply {
			arguments = Bundle().apply {
				putString(ARG_THREAD_ID, threadId)
				putString(ARG_MESSAGE_ID, messageId)
				putStringArrayList(ARG_OWN_REACTIONS, ownReactions)
			}
		}
	}

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		val activity = requireActivity() as ConnectorConversationActivity
		val threadId = requireArguments().getString(ARG_THREAD_ID)!!
		val messageId = requireArguments().getString(ARG_MESSAGE_ID)!!
		val ownReactions = requireArguments().getStringArrayList(ARG_OWN_REACTIONS) ?: emptyList<String>()
		if (requireArguments().getBoolean(ARG_CUSTOM)) {
			return createCustomDialog(activity, threadId, messageId, ownReactions)
		}

		val defaultLabels = listOf(
			getString(R.string.connector_reaction_thumbs_up),
			getString(R.string.connector_reaction_heart),
			getString(R.string.connector_reaction_joy),
			getString(R.string.connector_reaction_surprised),
			getString(R.string.connector_reaction_sad),
			getString(R.string.connector_reaction_celebrate),
		)

		val choiceKeys = mutableListOf<String>()
		val choiceLabels = mutableListOf<String>()
		val isRemoveList = mutableListOf<Boolean>()

		for (i in DEFAULT_REACTIONS.indices) {
			val key = DEFAULT_REACTIONS[i]
			val isOwn = ownReactions.contains(key)
			choiceKeys.add(key)
			isRemoveList.add(isOwn)
			if (isOwn) {
				choiceLabels.add(getString(R.string.connector_reaction_remove, defaultLabels[i]))
			} else {
				choiceLabels.add(defaultLabels[i])
			}
		}

		for (ownKey in ownReactions) {
			if (!DEFAULT_REACTIONS.contains(ownKey)) {
				choiceKeys.add(ownKey)
				isRemoveList.add(true)
				choiceLabels.add(getString(R.string.connector_reaction_remove, ownKey))
			}
		}

		if (activity.canSendReactions()) choiceLabels.add(getString(R.string.connector_reaction_other))

		var submitted = false
		return AlertDialog.Builder(activity, R.style.BriarDialogTheme)
			.setTitle(R.string.connector_conversation_react)
			.setItems(choiceLabels.toTypedArray()) { dialog, which ->
				if (submitted) return@setItems
				submitted = true
				if (which == choiceKeys.size) {
					newInstance(threadId, messageId, ArrayList(ownReactions)).also {
						it.requireArguments().putBoolean(ARG_CUSTOM, true)
					}.show(parentFragmentManager, TAG)
				} else {
					val key = choiceKeys[which]
					activity.confirmReaction(threadId, messageId, key, isRemoveList[which])
				}
				dialog.dismiss()
			}
			.setNegativeButton(R.string.cancel, null)
			.create()
	}

	internal fun createCustomDialog(
		activity: ConnectorConversationActivity,
		threadId: String,
		messageId: String,
		ownReactions: List<String>,
	): Dialog {
		val input = EditText(activity).apply {
			id = android.R.id.input // An ID lets the typed text survive rotation.
			setHint(R.string.connector_reaction_other_hint)
			isSingleLine = true
		}
		val padding = activity.resources.getDimensionPixelSize(R.dimen.margin_large)
		val content = FrameLayout(activity).apply {
			setPadding(padding, 0, padding, 0)
			addView(input)
		}
		val dialog = AlertDialog.Builder(activity, R.style.BriarDialogTheme)
			.setTitle(R.string.connector_conversation_react)
			.setView(content)
			.setPositiveButton(android.R.string.ok, null)
			.setNegativeButton(R.string.cancel, null)
			.create()
		dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
		var submitted = false
		// Bound after show so that rejected input keeps the dialog open.
		dialog.setOnShowListener {
			input.requestFocus()
			dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
				val key = customReactionKey(input.text.toString())
				if (key == null) {
					input.error = activity.getString(R.string.connector_reaction_other_invalid)
				} else if (ownReactions.any { sameEmoji(it, key) }) {
					input.error = activity.getString(R.string.connector_reaction_other_own)
				} else if (!submitted) {
					submitted = true
					activity.confirmReaction(threadId, messageId, key)
					dialog.dismiss()
				}
			}
		}
		return dialog
	}
}

/** Hands downloaded files to the recreated activity; deletes them if none takes them. */
internal class ConnectorRetainedDownloads : ViewModel() {
	val dirs = HashMap<String, File>()
	var rows = emptyList<ConnectorConversationMessageItem>()

	public override fun onCleared() {
		dirs.values.forEach(ConnectorConversationActivity::deleteRetainedDownloadDir)
	}
}

/** Retains a pending SAF picker request and copy result across rotation (MX-114). */
internal class ConnectorSaveFileState : ViewModel() {
	enum class Phase { IDLE, PICKING, SAVING }
	data class Request(val messageId: String, val source: File, val sourceDir: File?)

	val result = MutableLiveData<ConnectorCachedFileCopy.Result?>(null)
	private var phase = Phase.IDLE
	private var request: Request? = null
	private var detachedDir: File? = null
	var lastMessageId: String? = null
		private set
	val isBusy get() = phase != Phase.IDLE

	fun beginPick(messageId: String, source: File, sourceDir: File?): Boolean {
		if (isBusy) return false
		request = Request(messageId, source, sourceDir)
		lastMessageId = messageId
		phase = Phase.PICKING
		return true
	}

	fun beginCopy(hasSelection: Boolean): Request? = when {
		!hasSelection -> null.also { finish(null, Phase.PICKING) }
		phase == Phase.PICKING -> request?.also { phase = Phase.SAVING }
		phase == Phase.IDLE -> null.also { result.value = ConnectorCachedFileCopy.Result.MISSING_SOURCE }
		else -> null
	}

	fun deliver(res: ConnectorCachedFileCopy.Result) {
		if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
			finish(res, Phase.SAVING)
		} else {
			android.os.Handler(android.os.Looper.getMainLooper()).post { finish(res, Phase.SAVING) }
		}
	}

	fun finish(res: ConnectorCachedFileCopy.Result?, expected: Phase) {
		if (phase != expected) return
		phase = Phase.IDLE
		request = null
		detachedDir?.let(ConnectorConversationActivity::deleteRetainedDownloadDir)
		detachedDir = null
		if (res != null) result.value = res
	}

	fun acknowledge() {
		if (isBusy) return
		lastMessageId = null
		result.value = null
	}

	fun retainDir(dir: File): Boolean =
		(isBusy && request?.sourceDir == dir).also { if (it) detachedDir = dir }

	public override fun onCleared() {
		if (phase != Phase.SAVING) finish(null, phase)
	}
}

internal fun topMessageDate(rows: List<ConnectorConversationRow>, first: Int, last: Int): Long? {
	if (first < 0) return null
	for (position in first..minOf(last, rows.lastIndex)) {
		val row = rows[position] as? ConnectorConversationRow.Message ?: continue
		return row.item.dateMillis.takeIf { it > 0 }
	}
	return null
}

class ConnectorRoomRenameState : ViewModel() {
	class Outcome(val roomId: String, val name: String, val result: RenameResult)
	val outcome = MutableLiveData<Outcome?>()
	var pending = false
	var baseline = "" // Stored name when the dialog was opened.
	var draft: Pair<String, String>? = null // Room ID and typed name.
	val topicOutcome = MutableLiveData<Outcome?>()
	var topicPending = false
	var topicBaseline = ""
	var topicDraft: Pair<String, String>? = null // Room ID and typed topic.
}
