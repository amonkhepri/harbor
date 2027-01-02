package org.briarproject.briar.android.contact

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.UiThread
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.text.BidiFormatter
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.recyclerview.widget.RecyclerView
import java.util.Locale
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.briarproject.briar.android.util.UiUtils.formatDate
import org.briarproject.briar.api.connector.ConnectorMediaKind
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorMessageType

private const val MAX_DRAFT_PREVIEW_CODE_POINTS = 120
private val draftBreaks = Regex("[\\p{Z}\\p{Cc}]+")
private val draftInvisibles = Regex("[\\p{Z}\\p{Cc}\\p{Cf}]+")
private val bidiControls = Regex("[\\u202A-\\u202E\\u2066-\\u2069]")

/** The single-line draft to show on a Matrix room row, or null to show the last message. */
internal fun matrixDraftPreview(item: ConnectorInboxThreadItem): String? {
	if (item.isInvited || item.connectorSource.id != ConnectorSources.MATRIX_ID) return null
	val draft = ConnectorDraftStore.getDraft(item.connectorSource.id, item.connectorThreadId)
	if (draft == null || draft.replace(draftInvisibles, "").isEmpty()) return null
	val line = draft.replace(draftBreaks, " ").trim()
	if (line.codePointCount(0, line.length) <= MAX_DRAFT_PREVIEW_CODE_POINTS) return line
	return line.substring(0, line.offsetByCodePoints(0, MAX_DRAFT_PREVIEW_CODE_POINTS))
}

/** The matrix.to link for a Matrix room ID, or null if the ID cannot form a valid link. */
internal fun matrixRoomLink(roomId: String): String? {
	if (roomId.length <= 1 || roomId[0] != '!') return null
	if (draftInvisibles.containsMatchIn(roomId) ||
		roomId.any { it.isSurrogate() || it == '\uFFFD' }
	) {
		return null
	}
	return "https://matrix.to/#/${Uri.encode(roomId)}"
}

@UiThread
class ConnectorInboxThreadViewHolder(view: View) : RecyclerView.ViewHolder(view) {
	private val sourceIcon: ImageView = view.findViewById(R.id.connectorThreadIcon)
	private val avatarInitials: TextView = view.findViewById(R.id.connectorThreadInitials)
	private val title: TextView = view.findViewById(R.id.connectorThreadTitle)
	private val date: TextView = view.findViewById(R.id.connectorThreadDate)
	private val badge: TextView = view.findViewById(R.id.connectorThreadBadge)
	private val preview: TextView = view.findViewById(R.id.connectorThreadPreview)
	internal val unreadBadge: TextView = view.findViewById(R.id.connectorThreadUnreadBadge)
	private val mentionMarker: TextView = view.findViewById(R.id.connectorThreadMentionMarker)
	internal var copyMenu: PopupMenu? = null
		private set
	internal var discardDraftDialog: AlertDialog? = null
		private set
	private var copyMenuRoomId: String? = null
	private var copyMenuInvited = false
	private var copyMenuMuted: Boolean? = null
	private var copyMenuFavourite: Boolean? = null
	private var copyMenuHasDraft = false
	private var boundItem: ConnectorInboxThreadItem? = null

	private var joinedActions: (() -> Map<Int, () -> Unit>)? = null

	init {
		ViewCompat.setAccessibilityDelegate(
			view,
			object : AccessibilityDelegateCompat() {
				override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
					super.onInitializeAccessibilityNodeInfo(host, info)
					joinedActions?.invoke()?.keys?.forEach { id ->
						info.addAction(AccessibilityActionCompat(id, host.context.getString(id)))
					}
				}

				override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
					val command = joinedActions?.invoke()?.get(action)
						?: return super.performAccessibilityAction(host, action, args)
					command()
					return true
				}
			},
		)
		view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
			override fun onViewAttachedToWindow(v: View) = Unit
			override fun onViewDetachedFromWindow(v: View) = dismissDiscardDraftDialog()
		})
	}

	fun bind(
		item: ConnectorInboxThreadItem,
		listener: OnContactClickListener<ConnectorInboxThreadItem>,
	) = bind(item, listener, null) { false }

	fun bind(
		item: ConnectorInboxThreadItem,
		listener: OnContactClickListener<ConnectorInboxThreadItem>,
		onMarkUnread: ((ConnectorInboxThreadItem) -> Unit)?,
		canMarkUnread: (ConnectorInboxThreadItem) -> Boolean = { onMarkUnread != null },
	) = bind(item, listener, onMarkUnread, canMarkUnread, null) { false }

	fun bind(
		item: ConnectorInboxThreadItem,
		listener: OnContactClickListener<ConnectorInboxThreadItem>,
		onMarkUnread: ((ConnectorInboxThreadItem) -> Unit)?,
		canMarkUnread: (ConnectorInboxThreadItem) -> Boolean,
		onToggleMute: ((ConnectorInboxThreadItem) -> Unit)?,
		canToggleMute: (ConnectorInboxThreadItem) -> Boolean = { onToggleMute != null },
	) = bind(item, listener, onMarkUnread, canMarkUnread, onToggleMute, canToggleMute, null) { false }

	fun bind(
		item: ConnectorInboxThreadItem,
		listener: OnContactClickListener<ConnectorInboxThreadItem>,
		onMarkUnread: ((ConnectorInboxThreadItem) -> Unit)?,
		canMarkUnread: (ConnectorInboxThreadItem) -> Boolean,
		onToggleMute: ((ConnectorInboxThreadItem) -> Unit)?,
		canToggleMute: (ConnectorInboxThreadItem) -> Boolean,
		onMarkRead: ((ConnectorInboxThreadItem) -> Unit)?,
		canMarkRead: (ConnectorInboxThreadItem) -> Boolean,
	) = bind(
		item,
		listener,
		onMarkUnread,
		canMarkUnread,
		onToggleMute,
		canToggleMute,
		onMarkRead,
		canMarkRead,
		null,
	) { false }

	fun bind(
		item: ConnectorInboxThreadItem,
		listener: OnContactClickListener<ConnectorInboxThreadItem>,
		onMarkUnread: ((ConnectorInboxThreadItem) -> Unit)?,
		canMarkUnread: (ConnectorInboxThreadItem) -> Boolean,
		onToggleMute: ((ConnectorInboxThreadItem) -> Unit)?,
		canToggleMute: (ConnectorInboxThreadItem) -> Boolean,
		onMarkRead: ((ConnectorInboxThreadItem) -> Unit)?,
		canMarkRead: (ConnectorInboxThreadItem) -> Boolean,
		onLeave: ((ConnectorInboxThreadItem) -> Unit)?,
		canLeave: (ConnectorInboxThreadItem) -> Boolean = { onLeave != null },
		onToggleFavourite: ((ConnectorInboxThreadItem) -> Unit)? = null,
		canToggleFavourite: (ConnectorInboxThreadItem) -> Boolean = { onToggleFavourite != null },
	) {
		title.text = titleText(title.resources, item)
		date.visibility = dateVisibility(item)
		date.text = dateText(date.context, item)
		val matrix = item.connectorSource.id == ConnectorSources.MATRIX_ID
		avatarInitials.visibility = if (matrix) View.VISIBLE else View.GONE
		avatarInitials.text =
			if (matrix) ConnectorAvatarBadgeHelper.initials(title.text.toString()) else ""
		sourceIcon.backgroundTintList = if (matrix) {
			ColorStateList.valueOf(ConnectorAvatarBadgeHelper.color(title.text.toString()))
		} else {
			null
		}
		if (matrix) {
			sourceIcon.setImageDrawable(
				null,
			)
		} else {
			sourceIcon.setImageResource(sourceIconRes(item))
		}
		sourceIcon.imageTintList =
			if (isMatrixGroup(item)) ColorStateList.valueOf(Color.WHITE) else null
		sourceIcon.contentDescription =
			sourceContentDescription(sourceIcon.resources, item)
		val muted = isMutedMatrixRoom(item)
		badge.text = if (muted) {
			badge.resources.getString(R.string.matrix_inbox_muted_badge, sourceLabel(item))
		} else {
			sourceLabel(item)
		}
		badge.contentDescription = if (muted) {
			badge.resources.getString(
				R.string.matrix_inbox_muted_content_description,
				sourceLabel(item),
			)
		} else {
			null
		}
		if (matrix && !item.isInvited && item.isFavourite == true) {
			val description = badge.contentDescription ?: badge.text
			badge.text = badge.resources.getString(R.string.matrix_inbox_favourite_badge, badge.text)
			badge.contentDescription = badge.resources.getString(
				R.string.matrix_inbox_favourite_content_description,
				description,
			)
		}
		val unreadCount = item.unreadCount
		if (!item.isInvited &&
			item.connectorSource.id == ConnectorSources.MATRIX_ID &&
			unreadCount != null &&
			unreadCount > 0
		) {
			unreadBadge.visibility = View.VISIBLE
			unreadBadge.text = unreadText(unreadBadge.resources, unreadCount)
			unreadBadge.contentDescription =
				unreadContentDescription(unreadBadge.resources, unreadCount)
		} else if (!item.isInvited &&
			item.connectorSource.id == ConnectorSources.MATRIX_ID &&
			item.isMarkedUnread == true
		) {
			unreadBadge.visibility = View.VISIBLE
			unreadBadge.text = "•"
			unreadBadge.contentDescription =
				unreadBadge.resources.getString(R.string.connector_thread_marked_unread)
		} else {
			unreadBadge.visibility = View.GONE
			unreadBadge.text = ""
			unreadBadge.contentDescription = null
		}
		bindMentionMarker(item)
		val previousRoomId = boundItem?.connectorThreadId
		boundItem = item
		val hasDraft = bindPreview(item)
		if (!hasDraft || item.connectorThreadId != previousRoomId) dismissDiscardDraftDialog()
		itemView.setOnClickListener { view -> listener.onItemClick(view, item) }
		bindRowMenu(
			item,
			hasDraft,
			onMarkUnread,
			canMarkUnread,
			onToggleMute,
			canToggleMute,
			onMarkRead,
			canMarkRead,
			onLeave,
			canLeave,
			onToggleFavourite,
			canToggleFavourite,
		)
	}

	/** Shown for muted rooms too: muting does not make a mention less relevant to the reader. */
	private fun bindMentionMarker(item: ConnectorInboxThreadItem) {
		val count = item.unreadMentionCount?.takeIf {
			!item.isInvited && item.connectorSource.id == ConnectorSources.MATRIX_ID && it > 0
		}
		mentionMarker.visibility = if (count == null) View.GONE else View.VISIBLE
		mentionMarker.contentDescription = count?.let {
			mentionMarker.resources.getQuantityString(R.plurals.matrix_inbox_unread_mentions, it, it)
		}
	}

	private fun bindPreview(item: ConnectorInboxThreadItem): Boolean {
		val draft = matrixDraftPreview(item)
		preview.text = when {
			draft != null ->
				preview.resources.getString(R.string.matrix_inbox_draft_preview, draft)
			item.isInvited -> invitationPreview(preview.resources, item)
			item.previewType == ConnectorMessageType.PHOTO &&
				item.connectorSource == ConnectorSources.TELEGRAM &&
				item.hasPreviewText() &&
				item.previewText.isNotBlank() ->
				previewText(
					preview.resources,
					item,
					preview.resources.getString(
						R.string.connector_file_details,
						preview.resources.getString(R.string.connector_message_photo),
						item.previewText,
					),
				)
			item.previewType == ConnectorMessageType.PHOTO ->
				previewText(preview.resources, item, R.string.connector_message_photo)
			item.previewType == ConnectorMessageType.FILE &&
				item.previewMediaKind == ConnectorMediaKind.AUDIO ->
				previewText(preview.resources, item, R.string.connector_message_audio_preview)
			item.previewType == ConnectorMessageType.FILE &&
				item.previewMediaKind == ConnectorMediaKind.VIDEO ->
				previewText(preview.resources, item, R.string.connector_message_video)
			item.previewType == ConnectorMessageType.FILE ->
				previewText(preview.resources, item, R.string.connector_message_file)
			item.previewType == ConnectorMessageType.UNDECRYPTABLE ->
				previewText(preview.resources, item, R.string.connector_message_undecryptable)
			item.previewType == ConnectorMessageType.STICKER ->
				previewText(preview.resources, item, R.string.connector_message_sticker)
			item.previewType == ConnectorMessageType.POLL &&
				item.hasPreviewText() &&
				item.previewText.isNotBlank() ->
				previewText(
					preview.resources,
					item,
					preview.resources.getString(
						R.string.connector_message_poll_preview,
						item.previewText,
					),
				)
			item.previewType == ConnectorMessageType.POLL ->
				previewText(preview.resources, item, R.string.connector_message_poll)
			item.previewType == ConnectorMessageType.DELETED ->
				previewText(preview.resources, item, R.string.connector_message_deleted)
			item.hasPreviewText() -> previewText(preview.resources, item)
			else -> preview.resources.getString(R.string.connector_thread_preview_empty)
		}
		return draft != null
	}

	private fun bindRowMenu(
		item: ConnectorInboxThreadItem,
		hasDraft: Boolean,
		onMarkUnread: ((ConnectorInboxThreadItem) -> Unit)?,
		canMarkUnread: (ConnectorInboxThreadItem) -> Boolean,
		onToggleMute: ((ConnectorInboxThreadItem) -> Unit)?,
		canToggleMute: (ConnectorInboxThreadItem) -> Boolean,
		onMarkRead: ((ConnectorInboxThreadItem) -> Unit)?,
		canMarkRead: (ConnectorInboxThreadItem) -> Boolean,
		onLeave: ((ConnectorInboxThreadItem) -> Unit)?,
		canLeave: (ConnectorInboxThreadItem) -> Boolean,
		onToggleFavourite: ((ConnectorInboxThreadItem) -> Unit)?,
		canToggleFavourite: (ConnectorInboxThreadItem) -> Boolean,
	) {
		val roomId = item.connectorThreadId.takeIf {
			item.connectorSource.id == ConnectorSources.MATRIX_ID
		}
		// An open menu must not stay anchored to a row that now shows something else
		if (roomId != copyMenuRoomId ||
			item.isMuted != copyMenuMuted ||
			item.isFavourite != copyMenuFavourite ||
			item.isInvited != copyMenuInvited ||
			hasDraft != copyMenuHasDraft
		) {
			copyMenu?.dismiss()
		}
		joinedActions = null
		if (roomId == null) {
			itemView.setOnLongClickListener(null)
			// Setting a listener, even null, makes the view long-clickable
			itemView.isLongClickable = false
			return
		}

		// Resolve eligibility when opening the popup, describing the row or invoking an action.
		fun actions(): Map<Int, () -> Unit> = buildMap {
			val copyId = R.string.matrix_inbox_copy_room_id
			this[copyId] = {
				copyText(copyId, roomId, R.string.connector_room_id_copied, sensitive = false)
			}
			val roomLink = if (item.isInvited) null else matrixRoomLink(roomId)
			if (roomLink != null) {
				val copyLinkId = R.string.matrix_inbox_copy_room_link
				this[copyLinkId] = {
					copyText(copyLinkId, roomLink, R.string.connector_link_copied_toast, sensitive = true)
				}
				this[R.string.matrix_inbox_share_room_link] = { shareText(roomLink) }
			}
			if (!item.isInvited && onMarkRead != null && canMarkRead(item)) {
				this[R.string.matrix_inbox_mark_read] = { onMarkRead(item) }
			}
			if (!item.isInvited && onMarkUnread != null && canMarkUnread(item)) {
				this[R.string.matrix_inbox_mark_unread] = { onMarkUnread(item) }
			}
			val muted = item.isMuted
			if (!item.isInvited && muted != null && onToggleMute != null && canToggleMute(item)) {
				val muteId = if (muted) R.string.matrix_inbox_unmute else R.string.matrix_inbox_mute
				this[muteId] = { onToggleMute(item) }
			}
			item.isFavourite?.takeIf { !item.isInvited && canToggleFavourite(item) }?.let {
				val id = if (it) R.string.matrix_inbox_remove_favourite else R.string.matrix_inbox_favourite
				this[id] = { onToggleFavourite?.invoke(item) }
			}
			if (matrixDraftPreview(item) != null) {
				this[R.string.connector_discard_draft] = { showDiscardDraftDialog(item) }
			}
			if (!item.isInvited && onLeave != null && canLeave(item)) {
				this[R.string.connector_leave_room] = { onLeave(item) }
			}
		}
		if (!item.isInvited) joinedActions = ::actions
		itemView.setOnLongClickListener {
			showRowMenu(item, actions())
			true
		}
	}

	private fun showRowMenu(item: ConnectorInboxThreadItem, actions: Map<Int, () -> Unit>) {
		val popup = PopupMenu(itemView.context, itemView)
		actions.forEach { (id, command) ->
			popup.menu.add(0, id, 0, id).setOnMenuItemClickListener {
				command()
				true
			}
		}
		copyMenu = popup
		copyMenuRoomId = item.connectorThreadId
		copyMenuInvited = item.isInvited
		copyMenuMuted = item.isMuted
		copyMenuFavourite = item.isFavourite
		copyMenuHasDraft = R.string.connector_discard_draft in actions
		popup.show()
	}

	private fun showDiscardDraftDialog(item: ConnectorInboxThreadItem) {
		val roomId = item.connectorThreadId
		if (matrixDraftPreview(item) == null || !isBoundMatrixRoom(roomId)) return
		val activity = generateSequence(itemView.context) { (it as? ContextWrapper)?.baseContext }
			.filterIsInstance<Activity>()
			.firstOrNull()
		if (activity != null && (activity.isFinishing || activity.isDestroyed)) return
		if (discardDraftDialog?.isShowing == true) return
		var dialog: AlertDialog? = null
		dialog = AlertDialog.Builder(itemView.context, R.style.BriarDialogTheme)
			.setTitle(R.string.connector_discard_draft_title)
			.setMessage(R.string.connector_discard_draft_message)
			.setPositiveButton(R.string.connector_discard_draft_confirm) { _, _ ->
				val current = boundItem
				if (discardDraftDialog === dialog && current != null && isBoundMatrixRoom(roomId)) {
					ConnectorDraftStore.clearDraft(ConnectorSources.MATRIX_ID, roomId)
					bindPreview(current)
				}
			}
			.setNegativeButton(android.R.string.cancel, null)
			.create()
		dialog.setOnDismissListener { if (discardDraftDialog === dialog) discardDraftDialog = null }
		discardDraftDialog = dialog
		dialog.show()
	}

	private fun dismissDiscardDraftDialog() {
		val dialog = discardDraftDialog ?: return
		discardDraftDialog = null
		dialog.dismiss()
	}

	private fun isBoundMatrixRoom(roomId: String): Boolean = boundItem?.let {
		!it.isInvited &&
			it.connectorSource.id == ConnectorSources.MATRIX_ID &&
			it.connectorThreadId == roomId
	} == true

	private fun copyText(labelRes: Int, text: String, toastRes: Int, sensitive: Boolean) {
		val context = itemView.context
		val clipboard =
			context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
		val clip = ClipData.newPlainText(context.getString(labelRes), text)
		if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
			clip.description.extras = PersistableBundle().apply {
				putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
			}
		}
		clipboard.setPrimaryClip(clip)
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
			Toast.makeText(context, toastRes, Toast.LENGTH_SHORT).show()
		}
	}

	private fun shareText(text: String) {
		val context = itemView.context
		val send = Intent(Intent.ACTION_SEND)
			.setType("text/plain")
			.putExtra(Intent.EXTRA_TEXT, text)
		try {
			context.startActivity(Intent.createChooser(send, null))
		} catch (e: ActivityNotFoundException) {
			Toast.makeText(context, R.string.error_start_activity, Toast.LENGTH_SHORT).show()
		}
	}

	private companion object {
		fun titleText(resources: Resources, item: ConnectorInboxThreadItem): CharSequence {
			val title = item.title
			return if (isWhitespaceOrInvisible(title)) {
				resources.getString(R.string.connector_thread_title_fallback)
			} else {
				title
			}
		}

		/**
		 * `CharSequence.trim()` only strips JDK-whitespace code points, so a title
		 * made up solely of zero-width/format characters (e.g. U+200B, U+FEFF,
		 * U+200E/U+200F, U+2060) would otherwise pass the blank-title guard and
		 * render as an empty row with no accessible label.
		 *
		 * This walks code points via [String.codePointAt], not
		 * `CharSequence.codePoints()`: that default method was only added to the
		 * platform `CharSequence` interface at API 24, and briar-android's
		 * minSdkVersion is 21 with no core library desugaring configured, so
		 * calling it here would crash every connector inbox row bind on
		 * API 21-23. `codePointAt`/`Character.charCount` are concrete `String`/
		 * `Character` methods available on all supported API levels, and walking
		 * by code point (rather than by UTF-16 char) avoids misclassifying either
		 * half of a surrogate pair that encodes a visible supplementary-plane
		 * character (e.g. most emoji) as [Character.SURROGATE] on its own.
		 */
		fun isWhitespaceOrInvisible(title: String): Boolean {
			var index = 0
			while (index < title.length) {
				val codePoint = title.codePointAt(index)
				if (!isWhitespaceOrInvisible(codePoint)) return false
				index += Character.charCount(codePoint)
			}
			return true
		}

		/**
		 * `Character.isWhitespace(int)` excludes the non-breaking-space-class
		 * code points (e.g. U+00A0, U+2007, U+202F); Kotlin's `Char.isWhitespace()`
		 * covers those by also OR-ing in `Character.isSpaceChar(int)`. Matching
		 * that broader definition here keeps this guard at least as inclusive as
		 * the old `title.trim().isEmpty()` check it replaces.
		 */
		fun isWhitespaceOrInvisible(codePoint: Int): Boolean {
			if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) return true
			val type = Character.getType(codePoint).toByte()
			return type == Character.FORMAT || type == Character.CONTROL || type == Character.SURROGATE
		}

		fun sourceLabel(item: ConnectorInboxThreadItem): CharSequence = item.connectorSource.displayName

		@DrawableRes
		fun sourceIconRes(item: ConnectorInboxThreadItem): Int =
			if (item.connectorSource.id == ConnectorSources.TELEGRAM_ID) {
				R.drawable.ic_telegram
			} else if (isMatrixGroup(item)) {
				R.drawable.ic_group
			} else {
				R.drawable.ic_link_menu
			}

		fun sourceContentDescription(resources: Resources, item: ConnectorInboxThreadItem): CharSequence =
			resources.getString(
				if (isMatrixGroup(item)) {
					R.string.connector_thread_group_content_description
				} else {
					R.string.connector_thread_source_content_description
				},
				item.connectorSource.displayName,
			)

		fun isMatrixGroup(item: ConnectorInboxThreadItem): Boolean =
			item.connectorSource.id == ConnectorSources.MATRIX_ID && item.isDirect == false

		fun isMutedMatrixRoom(item: ConnectorInboxThreadItem): Boolean = !item.isInvited &&
			item.connectorSource.id == ConnectorSources.MATRIX_ID &&
			item.isMuted == true

		fun dateVisibility(item: ConnectorInboxThreadItem): Int =
			if (!item.isInvited && item.latestActivityMillis > 0) View.VISIBLE else View.GONE

		fun dateText(context: Context, item: ConnectorInboxThreadItem): CharSequence {
			val latestActivityMillis = item.latestActivityMillis
			if (item.isInvited || latestActivityMillis <= 0) return ""
			return formatDate(context, latestActivityMillis)
		}

		fun invitationPreview(resources: Resources, item: ConnectorInboxThreadItem): String {
			val direct = item.isDirect.takeIf { item.connectorSource.id == ConnectorSources.MATRIX_ID }
			if (item.hasPreviewText() && item.previewText.isNotBlank()) {
				val format = when (direct) {
					true -> R.string.matrix_direct_invitation_with_topic
					false -> R.string.matrix_group_invitation_with_topic
					null -> R.string.connector_thread_invitation_with_topic
				}
				return resources.getString(format, previewText(resources, item))
			}
			val label = when (direct) {
				true -> R.string.matrix_direct_invitation
				false -> R.string.matrix_group_invitation
				null -> R.string.connector_thread_invitation
			}
			return resources.getString(label)
		}

		fun previewText(resources: Resources, item: ConnectorInboxThreadItem): CharSequence =
			previewText(resources, item, item.previewText)

		fun previewText(
			resources: Resources,
			item: ConnectorInboxThreadItem,
			@androidx.annotation.StringRes textRes: Int,
		): CharSequence = previewText(resources, item, resources.getString(textRes))

		private fun previewText(
			resources: Resources,
			item: ConnectorInboxThreadItem,
			text: CharSequence,
		): CharSequence = if (!item.isLastMessageOutgoing) {
			withSender(resources, item, text)
		} else {
			resources.getString(
				R.string.connector_thread_preview_outgoing,
				text,
			)
		}

		/** Prefixes the sender's name in rooms known to be groups, if it has visible text. */
		private fun withSender(
			resources: Resources,
			item: ConnectorInboxThreadItem,
			text: CharSequence,
		): CharSequence {
			if (!isMatrixGroup(item)) return text
			val sender = cleanPreviewText(item.previewSenderLabel.orEmpty().replace(bidiControls, ""))
			if (isWhitespaceOrInvisible(sender)) return text
			return resources.getString(
				R.string.matrix_inbox_sender_preview,
				BidiFormatter.getInstance().unicodeWrap(sender),
				text,
			)
		}

		private const val MAX_BADGE_UNREAD_COUNT = 99

		fun unreadText(resources: Resources, count: Int): CharSequence {
			val visibleCount = minOf(count, MAX_BADGE_UNREAD_COUNT)
			val number = String.format(Locale.getDefault(), "%d", visibleCount)
			return if (count > MAX_BADGE_UNREAD_COUNT) {
				resources.getString(R.string.matrix_unread_badge_overflow, number)
			} else {
				number
			}
		}

		fun unreadContentDescription(resources: Resources, count: Int): CharSequence =
			resources.getQuantityString(
				R.plurals.connector_thread_unread_messages,
				count,
				count,
			)
	}
}
