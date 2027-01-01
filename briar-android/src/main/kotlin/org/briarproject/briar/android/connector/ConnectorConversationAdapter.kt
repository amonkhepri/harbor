package org.briarproject.briar.android.connector

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Resources
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.os.ConfigurationCompat
import androidx.core.text.BidiFormatter
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.recyclerview.widget.DiffUtil.ItemCallback
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.briarproject.briar.R
import org.briarproject.briar.android.matrix.isDirectChatUserId
import org.briarproject.briar.android.util.UiUtils.formatDate
import org.briarproject.briar.android.util.UiUtils.formatDateFull
import org.briarproject.briar.api.connector.ConnectorMembershipChange
import org.briarproject.briar.api.connector.ConnectorMessageReceiptState
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorPoll
import org.briarproject.briar.api.connector.ConnectorReactionSummary
import org.briarproject.briar.api.connector.ConnectorSources
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** A loaded file or photo whose cached download can be sent on. */
internal fun canForwardAttachment(item: ConnectorConversationMessageItem): Boolean =
	(item.type == ConnectorMessageType.FILE || item.type == ConnectorMessageType.PHOTO) &&
		item.localEchoStatus == null &&
		item.downloadState == ConnectorDownloadState.DOWNLOADED &&
		item.downloadedFile != null

internal class ConnectorConversationAdapter(
	private val onDeleteClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	private val onRetrySendClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	private val onFileClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	var thumbnailManager: ConnectorThumbnailManager? = null,
	var onReplyClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	var onReplyPreviewClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	/** True when the own-message action opens the edit dialog for text rows (MX-058). */
	var editsOwnText: Boolean = false,
	var onReactClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	var onLinkClicked: ((String) -> Unit)? = null,
	var onCopyClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	var onForwardClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	var onSaveCopyClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	var onDecryptClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	var onLinkLongClicked: ((String) -> Unit)? = null,
	var onCopyQuoteClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	var onCopyFileNameClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	var onRemoveFailedClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	var onShareTextClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	var onShareFileClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	var onCopyMessageLinkClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
) : ListAdapter<ConnectorConversationRow, RecyclerView.ViewHolder>(RowCallback()) {

	/** Tapping another participant's reaction chip joins it; null without that capability. */
	var onReactionAddClicked: ((ConnectorConversationMessageItem, String) -> Unit)? = null

	/** Tapping an own reaction chip withdraws it; null without that capability. */
	var onReactionRemoveClicked: ((ConnectorConversationMessageItem, String) -> Unit)? = null

	/** Opens the answer picker of an open single-choice poll; null without that capability. */
	var onPollVoteClicked: ((ConnectorConversationMessageItem) -> Unit)? = null
	var onThreadLabelClicked: ((ConnectorConversationMessageItem) -> Unit)? = null

	/** Sees each opened sender list and may later supply labels keyed by sender ID. */
	var onReactionSendersShown: ((AlertDialog, (Map<String, String>) -> Unit) -> Unit)? = null

	/** Long-press find for the sender of an incoming message; null outside Matrix. */
	var onFindFromSenderClicked: ((ConnectorConversationMessageItem) -> Unit)? = null

	/** Opens a direct chat with an incoming message's sender; null unless Matrix is enabled. */
	var onStartDirectChatClicked: ((ConnectorConversationMessageItem) -> Unit)? = null

	/** Finds an incoming message's sender in the member list; null without a Matrix roster. */
	var onShowSenderMemberClicked: ((ConnectorConversationMessageItem) -> Unit)? = null

	/** Reports an incoming message to the homeserver; null without that capability. */
	var onReportClicked: ((ConnectorConversationMessageItem) -> Unit)? = null

	/** Asked at long press: true offers Pin, false offers Unpin, null offers neither. */
	var pinChoice: ((ConnectorConversationMessageItem) -> Boolean?)? = null
	var onPinClicked: ((ConnectorConversationMessageItem, Boolean) -> Unit)? = null

	/** Read at each day separator bind to decide Today and Yesterday; replaced in tests. */
	var clock: () -> Long = System::currentTimeMillis

	private val expandedEventKeys = LinkedHashSet<Pair<String, String>>()

	/** Matrix rows show their localized time of day instead of a relative date. */
	var showExactTimes: Boolean = false
		set(value) {
			if (field == value) return
			field = value
			notifyItemRangeChanged(0, itemCount)
		}

	/** The find bar's marked phrase; only the rows losing or gaining it are rebound. */
	var searchHighlight: ConnectorSearchHighlight? = null
		set(value) {
			if (field == value) return
			val rowIds = setOfNotNull(field?.rowId, value?.rowId)
			field = value
			currentList.forEachIndexed { index, row ->
				if (row.rowId in rowIds) notifyItemChanged(index)
			}
		}

	private fun isExpanded(item: ConnectorConversationMessageItem): Boolean {
		val key = expandKey(item) ?: return false
		return key in expandedEventKeys
	}

	private fun toggleExpanded(item: ConnectorConversationMessageItem): Boolean {
		val key = expandKey(item) ?: return false
		return if (expandedEventKeys.remove(key)) {
			false
		} else {
			if (expandedEventKeys.size >= MAX_EXPANDED_EVENTS) {
				val oldest = expandedEventKeys.iterator()
				if (oldest.hasNext()) {
					oldest.next()
					oldest.remove()
				}
			}
			expandedEventKeys.add(key)
			true
		}
	}

	override fun getItemViewType(position: Int): Int = when (getItem(position)) {
		is ConnectorConversationRow.Message -> if (isEventLine(position)) {
			VIEW_TYPE_EVENT
		} else {
			VIEW_TYPE_MESSAGE
		}
		is ConnectorConversationRow.DaySeparator,
		ConnectorConversationRow.NewMessages,
		-> VIEW_TYPE_DAY_SEPARATOR
	}

	/** Closers for menus and dialogs that hold a message's content. */
	private val openMessageViews = ArrayList<() -> Unit>()

	fun dismissMessageViews() {
		openMessageViews.toList().forEach { it() }
		openMessageViews.clear()
	}

	override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
		val inflater = LayoutInflater.from(parent.context)
		if (viewType == VIEW_TYPE_EVENT) {
			return EventLineViewHolder(
				inflater.inflate(R.layout.list_item_connector_day_separator, parent, false),
			)
		}
		if (viewType == VIEW_TYPE_DAY_SEPARATOR) {
			return DaySeparatorViewHolder(
				inflater.inflate(R.layout.list_item_connector_day_separator, parent, false),
			)
		}
		val view = inflater.inflate(R.layout.list_item_connector_message, parent, false)
		return MessageViewHolder(
			view,
			onDeleteClicked,
			onRetrySendClicked,
			onFileClicked,
			thumbnailManager,
			onReplyClicked,
			editsOwnText,
			onReactClicked,
			onCopyClicked,
			onForwardClicked,
			onSaveCopyClicked,
		).apply {
			onLinkClicked = this@ConnectorConversationAdapter.onLinkClicked
			onLinkLongClicked = this@ConnectorConversationAdapter.onLinkLongClicked
			onCopyQuoteClicked = this@ConnectorConversationAdapter.onCopyQuoteClicked
			onCopyFileNameClicked = this@ConnectorConversationAdapter.onCopyFileNameClicked
			onShareTextClicked = this@ConnectorConversationAdapter.onShareTextClicked
			onShareFileClicked = this@ConnectorConversationAdapter.onShareFileClicked
			onCopyMessageLinkClicked =
				this@ConnectorConversationAdapter.onCopyMessageLinkClicked
		}
	}

	private fun isEventLine(position: Int): Boolean =
		(getItem(position) as? ConnectorConversationRow.Message)?.item?.type?.isMessage == false

	override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
		if (holder is EventLineViewHolder) {
			holder.bind((getItem(position) as ConnectorConversationRow.Message).item)
			return
		}
		when (val row = getItem(position)) {
			is ConnectorConversationRow.Message -> (holder as MessageViewHolder).let {
				it.onReplyClicked = onReplyClicked
				it.onReactClicked = onReactClicked
				it.onReactionAddClicked = onReactionAddClicked
				it.onReactionRemoveClicked = onReactionRemoveClicked
				it.onReactionSendersShown = onReactionSendersShown
				it.onMessageViewShown = { close ->
					openMessageViews.add(close)
					AutoCloseable { openMessageViews.remove(close) }
				}
				it.editsOwnText = editsOwnText
				it.onReplyPreviewClicked = onReplyPreviewClicked
				it.onThreadLabelClicked = onThreadLabelClicked
				it.onLinkClicked = onLinkClicked
				it.onLinkLongClicked = onLinkLongClicked
				it.onCopyClicked = onCopyClicked
				it.onCopyQuoteClicked = onCopyQuoteClicked
				it.onCopyFileNameClicked = onCopyFileNameClicked
				it.onShareTextClicked = onShareTextClicked
				it.onShareFileClicked = onShareFileClicked
				it.onCopyMessageLinkClicked = onCopyMessageLinkClicked
				it.onRemoveFailedClicked = onRemoveFailedClicked
				it.onFindFromSenderClicked = onFindFromSenderClicked
				it.onStartDirectChatClicked = onStartDirectChatClicked
				it.onShowSenderMemberClicked = onShowSenderMemberClicked
				it.onForwardClicked = onForwardClicked
				it.onReportClicked = onReportClicked
				it.pinChoice = pinChoice
				it.onPinClicked = onPinClicked
				it.onSaveCopyClicked = onSaveCopyClicked
				it.onExpandToggleClicked = ::toggleExpanded
				val highlightRange = searchHighlight?.takeIf { mark -> mark.rowId == row.rowId }?.range
				it.bind(row.item, isExpanded(row.item), showExactTimes, highlightRange)
				val vote = holder.itemView.findViewById<View>(R.id.connectorPollVote)
				val voteAction = onPollVoteClicked?.takeIf { row.item.poll?.canVote == true }
				vote.visibility = if (voteAction == null) View.GONE else View.VISIBLE
				vote.setOnClickListener(
					voteAction?.let { action -> View.OnClickListener { action(row.item) } },
				)
				val retry = holder.itemView.findViewById<View>(R.id.connectorDecryptRetry)
				retry.visibility = if (row.item.type == ConnectorMessageType.UNDECRYPTABLE &&
					!row.item.decryptionSessionId.isNullOrBlank() &&
					onDecryptClicked != null
				) {
					View.VISIBLE
				} else {
					View.GONE
				}
				retry.setOnClickListener(
					if (retry.visibility == View.VISIBLE) {
						View.OnClickListener {
							onDecryptClicked?.invoke(row.item)
						}
					} else {
						null
					},
				)
			}
			is ConnectorConversationRow.DaySeparator ->
				(holder as DaySeparatorViewHolder).bind(row.dayStartMillis, clock())
			ConnectorConversationRow.NewMessages ->
				(holder as DaySeparatorViewHolder).bindNewMessages()
		}
	}

	override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
		(holder as? MessageViewHolder)?.let {
			it.itemView.findViewById<View>(R.id.connectorDecryptRetry).setOnClickListener(null)
			it.itemView.findViewById<View>(R.id.connectorPollVote).setOnClickListener(null)
			it.recycle()
		}
		super.onViewRecycled(holder)
	}

	/** A compact line for a membership change or a call. */
	class EventLineViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
		private val label: TextView = itemView.findViewById(R.id.connectorDaySeparatorText)

		fun bind(item: ConnectorConversationMessageItem) {
			if (item.type == ConnectorMessageType.CALL) {
				label.text = callLabel(item)
				return
			}
			val change = when (item.membershipChange) {
				ConnectorMembershipChange.JOINED -> R.string.connector_membership_joined
				ConnectorMembershipChange.LEFT -> R.string.connector_membership_left
				ConnectorMembershipChange.INVITED -> R.string.connector_membership_invited
				ConnectorMembershipChange.REMOVED -> R.string.connector_membership_removed
				null -> null
			}
			label.text = change?.let {
				itemView.context.getString(it, BidiFormatter.getInstance().unicodeWrap(item.text))
			}
		}

		private fun callLabel(item: ConnectorConversationMessageItem): String {
			val context = itemView.context
			val sender = if (item.isOutgoing) {
				context.getString(R.string.you)
			} else {
				BidiFormatter.getInstance().unicodeWrap(item.sender ?: item.senderId.orEmpty())
			}
			return context.getString(
				R.string.connector_call_row,
				sender,
				formatDate(context, item.dateMillis),
			)
		}
	}

	class DaySeparatorViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
		private val label: TextView = itemView.findViewById(R.id.connectorDaySeparatorText)

		init {
			ViewCompat.setAccessibilityHeading(label, true)
		}

		fun bindNewMessages() {
			label.setText(R.string.connector_new_messages)
		}

		fun bind(dayStartMillis: Long, nowMillis: Long) {
			label.bindTimelineDate(dayStartMillis, nowMillis)
		}
	}

	class MessageViewHolder(
		itemView: View,
		private val onDeleteClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
		private val onRetrySendClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
		private val onFileClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
		private val thumbnailManager: ConnectorThumbnailManager? = null,
		var onReplyClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
		var editsOwnText: Boolean = false,
		var onReactClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
		var onCopyClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
		var onForwardClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
		var onSaveCopyClicked: ((ConnectorConversationMessageItem) -> Unit)? = null,
	) : RecyclerView.ViewHolder(itemView) {
		constructor(itemView: View, onDeleteClicked: ((ConnectorConversationMessageItem) -> Unit)?) :
			this(itemView, onDeleteClicked, null, null, null, null, false, null, null, null, null)

		var onReplyPreviewClicked: ((ConnectorConversationMessageItem) -> Unit)? = null
		var onThreadLabelClicked: ((ConnectorConversationMessageItem) -> Unit)? = null
		var onCopyQuoteClicked: ((ConnectorConversationMessageItem) -> Unit)? = null
		var onRemoveFailedClicked: ((ConnectorConversationMessageItem) -> Unit)? = null
		var onCopyFileNameClicked: ((ConnectorConversationMessageItem) -> Unit)? = null
		var onReactionAddClicked: ((ConnectorConversationMessageItem, String) -> Unit)? = null
		var onReactionRemoveClicked: ((ConnectorConversationMessageItem, String) -> Unit)? = null
		var onReactionSendersShown: ((AlertDialog, (Map<String, String>) -> Unit) -> Unit)? = null
		var onShareTextClicked: ((ConnectorConversationMessageItem) -> Unit)? = null
		var onShareFileClicked: ((ConnectorConversationMessageItem) -> Unit)? = null
		var onCopyMessageLinkClicked: ((ConnectorConversationMessageItem) -> Unit)? = null
		var onFindFromSenderClicked: ((ConnectorConversationMessageItem) -> Unit)? = null
		var onStartDirectChatClicked: ((ConnectorConversationMessageItem) -> Unit)? = null
		var onShowSenderMemberClicked: ((ConnectorConversationMessageItem) -> Unit)? = null
		internal var latestPopupMenu: PopupMenu? = null
		var onReportClicked: ((ConnectorConversationMessageItem) -> Unit)? = null
		var pinChoice: ((ConnectorConversationMessageItem) -> Boolean?)? = null
		var onPinClicked: ((ConnectorConversationMessageItem, Boolean) -> Unit)? = null
		internal var onMessageViewShown: ((() -> Unit) -> AutoCloseable)? = null
		var onLinkClicked: ((String) -> Unit)? = null
		var onLinkLongClicked: ((String) -> Unit)? = null
		internal var onExpandToggleClicked: ((ConnectorConversationMessageItem) -> Boolean)? = null
		private val sender: TextView =
			itemView.findViewById(R.id.connectorMessageSender)
		private val replyPreview: TextView = itemView.findViewById(R.id.connectorReplyPreview)
		private val threadLabel: TextView = itemView.findViewById(R.id.connectorThreadLabel)
		private val text: TextView =
			itemView.findViewById(R.id.connectorMessageText)
		private val expandToggle: Button =
			itemView.findViewById(R.id.connectorMessageExpandToggle)
		private var isMessageExpanded: Boolean = false
		private val defaultTypeface: Typeface? = text.typeface
		private val defaultTextColors = text.textColors
		private val secondaryTextColors = itemView.context.obtainStyledAttributes(
			intArrayOf(android.R.attr.textColorSecondary),
		).let { attributes ->
			try {
				attributes.getColorStateList(0) ?: defaultTextColors
			} finally {
				attributes.recycle()
			}
		}
		private val thumbnail: ImageView =
			itemView.findViewById(R.id.connectorMessageThumbnail)
		private val direction: TextView =
			itemView.findViewById(R.id.connectorMessageDirection)
		private val date: TextView =
			itemView.findViewById(R.id.connectorMessageDate)
		private val fileLayout: View =
			itemView.findViewById(R.id.connectorFileLayout)
		private val fileIcon: ImageView = itemView.findViewById(R.id.connectorFileIcon)
		private val fileName: TextView =
			itemView.findViewById(R.id.connectorFileName)
		private val fileDetails: TextView =
			itemView.findViewById(R.id.connectorFileDetails)

		private val reactionChips: ConnectorReactionFlowLayout =
			itemView.findViewById(R.id.connectorReactionChips)

		private var boundThreadId: String? = null
		private var boundMessageId: String? = null
		private var thumbnailCancellation: Cancellable? = null

		fun recycle() {
			clearMessageActions()
			date.setOnClickListener(null)
			date.isClickable = false
			latestPopupMenu = null
			clearReactionChips()
			reactionChips.visibility = View.GONE
			thumbnailCancellation?.cancel()
			thumbnailCancellation = null
			boundThreadId = null
			boundMessageId = null
			onLinkClicked = null
			onLinkLongClicked = null
			thumbnail.setImageDrawable(null)
			thumbnail.visibility = View.GONE
			sender.text = ""
			sender.visibility = View.GONE
			replyPreview.setOnClickListener(null)
			replyPreview.text = ""
			replyPreview.visibility = View.GONE
			threadLabel.setOnClickListener(null)
			threadLabel.isClickable = false
			threadLabel.visibility = View.GONE
			text.movementMethod = null
			text.isFocusable = false
			text.isClickable = false
			text.isLongClickable = false
			text.setOnLongClickListener(null)
			fileLayout.setOnLongClickListener(null)
			fileLayout.isLongClickable = false
			text.typeface = defaultTypeface
			text.setTextColor(defaultTextColors)
			onExpandToggleClicked = null
			isMessageExpanded = false
			text.maxLines = Int.MAX_VALUE
			text.ellipsize = null
			expandToggle.setOnClickListener(null)
			expandToggle.isClickable = false
			expandToggle.text = ""
			expandToggle.visibility = View.GONE
		}

		fun bind(
			item: ConnectorConversationMessageItem,
			isExpanded: Boolean = false,
			showExactTime: Boolean = false,
			highlightRange: IntRange? = null,
		) {
			val reply = item.replyReference
			replyPreview.text = reply?.preview ?: itemView.context.getString(
				R.string.connector_reply_original_unavailable,
			)
			replyPreview.visibility = if (reply == null) View.GONE else View.VISIBLE
			replyPreview.setOnClickListener(
				if (reply == null) {
					null
				} else {
					View.OnClickListener {
						onReplyPreviewClicked?.invoke(item)
					}
				},
			)
			val inThread = item.threadRootId != null
			threadLabel.visibility = if (inThread) View.VISIBLE else View.GONE
			threadLabel.setOnClickListener(
				if (inThread) View.OnClickListener { onThreadLabelClicked?.invoke(item) } else null,
			)
			threadLabel.isClickable = inThread
			thumbnailCancellation?.cancel()
			thumbnailCancellation = null
			boundThreadId = item.connectorThreadId
			boundMessageId = item.connectorMessageId

			val highlighted = item.isHighlighted &&
				!item.isOutgoing &&
				item.type != ConnectorMessageType.DELETED
			itemView.setBackgroundColor(
				if (highlighted) {
					ColorUtils.setAlphaComponent(
						ContextCompat.getColor(itemView.context, R.color.briar_accent),
						40,
					)
				} else {
					android.graphics.Color.TRANSPARENT
				},
			)
			val senderText = item.sender
			if (!item.isOutgoing && !item.isEmote && !senderText.isNullOrBlank()) {
				sender.text = senderText
				sender.visibility = View.VISIBLE
			} else {
				sender.text = ""
				sender.visibility = View.GONE
			}

			if (item.type == ConnectorMessageType.PHOTO) {
				thumbnail.visibility = View.VISIBLE
				val manager = thumbnailManager
				if (manager != null) {
					val cached = manager.getCached(item.connectorThreadId, item.connectorMessageId)
					if (cached != null) {
						thumbnail.setImageBitmap(cached)
					} else {
						thumbnail.setImageDrawable(null)
						thumbnailCancellation = manager.loadThumbnail(item) { bitmap ->
							if (boundThreadId == item.connectorThreadId &&
								boundMessageId == item.connectorMessageId
							) {
								if (bitmap != null) {
									thumbnail.setImageBitmap(bitmap)
								} else {
									thumbnail.setImageResource(R.drawable.ic_image_broken)
								}
							}
						}
					}
				} else {
					thumbnail.setImageDrawable(null)
				}
			} else {
				thumbnail.visibility = View.GONE
				thumbnail.setImageDrawable(null)
			}
			val isFile = item.type == ConnectorMessageType.FILE
			val fileFallbackName = text.resources.getString(R.string.connector_message_file)
			val safeFileName = if (isFile) {
				ConnectorFileMetadataFormatter.sanitizeFileName(
					item.attachment?.fileName,
					fileFallbackName,
				)
			} else {
				""
			}
			val messageText = when (item.type) {
				ConnectorMessageType.PHOTO -> {
					val label = text.resources.getString(R.string.connector_message_photo)
					if (item.connectorSource == ConnectorSources.TELEGRAM && item.text.isNotBlank()) {
						text.resources.getString(R.string.connector_file_details, label, item.text)
					} else {
						label
					}
				}
				ConnectorMessageType.FILE -> safeFileName
				ConnectorMessageType.UNDECRYPTABLE ->
					text.resources.getString(R.string.connector_message_undecryptable)
				ConnectorMessageType.DELETED ->
					text.resources.getString(R.string.connector_message_deleted)
				ConnectorMessageType.STICKER ->
					text.resources.getString(R.string.connector_message_sticker)
				ConnectorMessageType.POLL -> if (item.text.isBlank()) {
					text.resources.getString(R.string.connector_message_poll)
				} else {
					text.resources.getString(R.string.connector_message_poll_row, item.text)
				}
				else -> if (item.isEmote) {
					val actor = item.senderLabel?.takeIf { it.isNotBlank() }
					if (actor != null) "* $actor ${item.text}" else "* ${item.text}"
				} else {
					item.text
				}
			}

			// Row labels around the body; also used to find where the body starts.
			fun decorate(body: String): String {
				val noticeText = if (item.isLocation && item.type == ConnectorMessageType.TEXT) {
					if (item.text.isBlank()) {
						text.resources.getString(R.string.connector_message_location)
					} else {
						text.resources.getString(R.string.connector_message_location_row, body)
					}
				} else if (item.isNotice && item.type == ConnectorMessageType.TEXT) {
					text.resources.getString(R.string.connector_message_notice, body)
				} else {
					body
				}
				val replyText = if (item.isReply) {
					text.resources.getString(R.string.connector_message_reply, noticeText)
				} else {
					noticeText
				}
				return if (item.isEdited) {
					text.resources.getString(R.string.connector_message_edited, replyText)
				} else {
					replyText
				}
			}
			// Appended after the row labels, so "(edited)" stays with the question.
			val decoratedText = decorate(messageText) + pollAnswerLines(text.resources, item.poll)
			val showChips = item.connectorSource == ConnectorSources.MATRIX &&
				item.reactions.any { it.senderIds.isNotEmpty() || it.isOwn }
			clearReactionChips()
			reactionChips.visibility = if (showChips) View.VISIBLE else View.GONE
			if (showChips) {
				item.reactions.forEach { reaction ->
					reactionChips.addView(buildReactionChip(item, reaction))
				}
			}
			val allReactions = if (item.reactions.isEmpty()) {
				null
			} else {
				item.reactions.joinToString("  ") { reaction ->
					text.resources.getString(
						R.string.connector_message_reaction_summary,
						reaction.key,
						reaction.count,
					)
				}
			}
			val reactionSummary = if (showChips) null else allReactions
			val downloadStatus = when (item.downloadState) {
				ConnectorDownloadState.DOWNLOADING ->
					text.resources.getString(
						if (onFileClicked != null) {
							R.string.connector_file_downloading_cancel
						} else {
							R.string.connector_file_downloading
						},
					)
				ConnectorDownloadState.DOWNLOADED ->
					text.resources.getString(R.string.connector_file_downloaded)
				ConnectorDownloadState.FAILED ->
					text.resources.getString(downloadFailureMessageRes(item.downloadFailureCause))
				null, ConnectorDownloadState.IDLE -> null
			}
			if (isFile) {
				val mimeType =
					ConnectorFileMetadataFormatter.sanitizeMimeType(item.attachment?.mimeType)
				val formattedSize = ConnectorFileMetadataFormatter.formatFileSize(
					itemView.context,
					item.attachment?.size,
				)
				val isAudio = item.attachment?.isAudio == true
				val isVideo = mimeType?.startsWith("video/", ignoreCase = true) == true
				val duration = if (isAudio || isVideo) {
					ConnectorFileMetadataFormatter.formatDuration(item.attachment?.durationMillis)
				} else {
					null
				}
				fileIcon.setImageResource(
					when {
						isAudio -> R.drawable.ic_audio
						isVideo -> R.drawable.ic_connector_video
						else -> R.drawable.ic_file
					},
				)
				fileName.text = decoratedText
				val baseDetails = ConnectorFileMetadataFormatter.formatFileDetails(
					text.resources,
					mimeType,
					formattedSize,
				)
				val mediaDetails = listOfNotNull(
					if (isVideo) text.resources.getString(R.string.connector_message_video) else null,
					duration,
					baseDetails.takeIf { it.isNotEmpty() },
				)
					.reduceOrNull { acc, part ->
						text.resources.getString(R.string.connector_file_details, acc, part)
					}
					.orEmpty()
				val details = if (downloadStatus != null) {
					if (mediaDetails.isNotEmpty()) {
						text.resources.getString(R.string.connector_file_details, mediaDetails, downloadStatus)
					} else {
						downloadStatus
					}
				} else {
					mediaDetails
				}
				fileDetails.text = details
				fileDetails.visibility = if (details.isNotEmpty()) View.VISIBLE else View.GONE
				fileLayout.contentDescription =
					ConnectorFileMetadataFormatter.formatFileAccessibility(
						text.resources,
						if (isVideo) {
							text.resources.getString(
								R.string.connector_file_accessibility_named,
								text.resources.getString(R.string.connector_message_video),
								decoratedText,
							)
						} else {
							decoratedText
						},
						mimeType,
						listOfNotNull(formattedSize, duration).reduceOrNull { acc, part ->
							text.resources.getString(R.string.connector_file_accessibility, acc, part)
						},
						allReactions,
						downloadStatus,
					)
				fileLayout.visibility = View.VISIBLE
				if (onFileClicked != null) {
					fileLayout.setOnClickListener { onFileClicked.invoke(item) }
					fileLayout.isClickable = true
				} else {
					fileLayout.setOnClickListener(null)
					fileLayout.isClickable = false
				}
				fileLayout.setOnLongClickListener { itemView.performLongClick() }
				if (reactionSummary != null) {
					text.text = reactionSummary
					text.visibility = View.VISIBLE
				} else if (item.attachment == null) {
					text.text = decoratedText
					text.visibility = View.GONE
				} else {
					text.text = ""
					text.visibility = View.GONE
				}
			} else {
				fileLayout.visibility = View.GONE
				fileLayout.contentDescription = null
				fileLayout.setOnClickListener(null)
				fileLayout.isClickable = false
				fileLayout.setOnLongClickListener(null)
				fileLayout.isLongClickable = false
				fileName.text = ""
				fileDetails.text = ""
				fileDetails.visibility = View.GONE
				val photoText = if (item.type == ConnectorMessageType.PHOTO && downloadStatus != null) {
					text.resources.getString(R.string.connector_file_details, decoratedText, downloadStatus)
				} else {
					decoratedText
				}
				text.text = if (reactionSummary == null) {
					photoText
				} else {
					text.resources.getString(
						R.string.connector_message_with_reactions,
						photoText,
						reactionSummary,
					)
				}
				text.visibility = View.VISIBLE
			}
			text.contentDescription = if (highlighted && !isFile) {
				text.resources.getString(R.string.connector_message_mentioned_you, text.text)
			} else {
				null
			}
			if (highlighted && isFile) {
				fileLayout.contentDescription = text.resources.getString(
					R.string.connector_message_mentioned_you,
					fileLayout.contentDescription,
				)
			}
			val notice = item.isNotice && item.type == ConnectorMessageType.TEXT
			text.setTextColor(if (notice) secondaryTextColors else defaultTextColors)
			text.typeface = if (item.isEmote || notice) {
				Typeface.create(defaultTypeface, Typeface.ITALIC)
			} else {
				defaultTypeface
			}
			// Not the first occurrence of the body: a row label may contain the same letters.
			val bodyStart = decorate("\u0000").indexOf('\u0000')
			if (highlightRange != null && bodyStart >= 0 && highlightRange.last < item.text.length) {
				// Emotes prefix the actor inside messageText; the other decorations wrap around it.
				val offset = bodyStart + messageText.length - item.text.length
				text.text = SpannableString(text.text).apply {
					setSpan(
						BackgroundColorSpan(
							ColorUtils.setAlphaComponent(
								ContextCompat.getColor(itemView.context, R.color.briar_accent),
								96,
							),
						),
						offset + highlightRange.first,
						offset + highlightRange.last + 1,
						Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
					)
				}
			}
			if (item.type == ConnectorMessageType.TEXT) {
				ConnectorMessageLinks.linkify(
					text,
					onLinkClicked,
					onLinkLongClicked ?: ::showLinkInspectionDialog,
				)
				ConnectorMessageLinks.linkifyMatrixIds(text, item.connectorSource)
				trackDialLinks()
			} else {
				text.movementMethod = null
				text.isFocusable = false
				text.isClickable = false
				text.isLongClickable = false
				text.setOnLongClickListener(null)
			}
			val collapsible = isCollapsibleBody(item)
			isMessageExpanded = collapsible && isExpanded
			applyBodyExpansion(collapsible, isMessageExpanded)
			if (collapsible) {
				expandToggle.setOnClickListener {
					val expanded = onExpandToggleClicked?.invoke(item) ?: !isMessageExpanded
					isMessageExpanded = expanded
					applyBodyExpansion(collapsible = true, expanded = expanded)
				}
			} else {
				expandToggle.setOnClickListener(null)
				expandToggle.isClickable = false
			}
			direction.setText(
				when (item.localEchoStatus) {
					ConnectorLocalEchoStatus.PENDING -> R.string.connector_message_sending
					ConnectorLocalEchoStatus.SENT -> R.string.connector_message_sent
					ConnectorLocalEchoStatus.FAILED -> R.string.connector_conversation_send_failed
					null -> if (item.isOutgoing) {
						when (item.receiptState) {
							ConnectorMessageReceiptState.READ -> R.string.connector_message_read
							ConnectorMessageReceiptState.UNREAD -> R.string.connector_message_unread
							ConnectorMessageReceiptState.UNKNOWN ->
								R.string.connector_conversation_direction_outgoing
						}
					} else {
						R.string.connector_conversation_direction_incoming
					}
				},
			)
			date.visibility = if (item.dateMillis > 0) View.VISIBLE else View.GONE
			date.text = when {
				item.dateMillis <= 0 -> ""
				showExactTime && item.connectorSource == ConnectorSources.MATRIX ->
					DateFormat.getTimeFormat(date.context).format(Date(item.dateMillis))
				else -> formatDate(date.context, item.dateMillis)
			}
			if (item.connectorSource == ConnectorSources.MATRIX && item.dateMillis > 0) {
				date.setOnClickListener {
					val locale =
						ConfigurationCompat.getLocales(date.resources.configuration)[0] ?: Locale.getDefault()
					Toast.makeText(
						date.context,
						ConnectorTimestampFormatter.format(item.dateMillis, locale),
						Toast.LENGTH_SHORT,
					).show()
				}
			} else {
				date.setOnClickListener(null)
				date.isClickable = false
			}
			if (item.isOutgoing &&
				item.type == ConnectorMessageType.TEXT &&
				item.localEchoStatus == ConnectorLocalEchoStatus.FAILED &&
				onRetrySendClicked != null
			) {
				itemView.setOnClickListener { onRetrySendClicked.invoke(item) }
			} else if (item.type == ConnectorMessageType.PHOTO &&
				item.attachment != null &&
				onFileClicked != null
			) {
				itemView.setOnClickListener { onFileClicked.invoke(item) }
			} else {
				itemView.setOnClickListener(null)
				itemView.isClickable = false
			}
			val canReply = onReplyClicked != null && ConnectorReplyTarget.canReplyTo(item)
			// A location may arrive without any body, leaving nothing to copy or forward.
			val blankLocation = item.isLocation && item.text.isBlank()
			val canCopy = onCopyClicked != null &&
				item.type == ConnectorMessageType.TEXT &&
				!blankLocation
			val mapUri = ConnectorMessageLinks.locationMapUri(item)
			clearMessageActions()
			if (item.type == ConnectorMessageType.TEXT && canReply) {
				addMessageAction(R.string.connector_conversation_reply) {
					onReplyClicked?.invoke(item)
				}
			}
			if (canCopy) {
				addMessageAction(R.string.connector_conversation_copy_text) {
					onCopyClicked?.invoke(item)
				}
			}
			if (mapUri != null) {
				addMessageAction(R.string.connector_message_open_in_maps) {
					ConnectorMessageLinks.showLinkDialog(itemView, mapUri)
				}
			}
			itemView.setOnLongClickListener {
				// Delete affordance is connector-neutral: own sent messages without pending
				// local echo and not already deleted trigger the callback when delete is supported.
				val canDelete = item.isOutgoing &&
					item.localEchoStatus == null &&
					item.type != ConnectorMessageType.DELETED &&
					onDeleteClicked != null
				val canReact = onReactClicked != null && acceptsReactions(item)
				val canCopyQuote = onCopyQuoteClicked != null && canCopyAsQuote(item)
				val canForward = onForwardClicked != null &&
					!blankLocation &&
					(item.type == ConnectorMessageType.TEXT || canForwardAttachment(item))
				val canShare = onShareTextClicked != null && canShareText(item)
				val canSaveCopy = onSaveCopyClicked != null &&
					(item.type == ConnectorMessageType.FILE || item.type == ConnectorMessageType.PHOTO) &&
					item.downloadState == ConnectorDownloadState.DOWNLOADED &&
					item.downloadedFile != null
				val canShareFile = onShareFileClicked != null &&
					(item.type == ConnectorMessageType.FILE || item.type == ConnectorMessageType.PHOTO) &&
					item.downloadState == ConnectorDownloadState.DOWNLOADED &&
					item.downloadedFile != null
				val canCopyFileName = onCopyFileNameClicked != null &&
					item.type == ConnectorMessageType.FILE &&
					ConnectorFileMetadataFormatter.sanitizeFileName(item.attachment?.fileName, "")
						.isNotEmpty()
				val canCopyMessageLink =
					onCopyMessageLinkClicked != null && canCopyMessageLink(item)
				val canRemoveFailed =
					onRemoveFailedClicked != null && item.isRemovableFailedSend()
				val canFindFromSender = onFindFromSenderClicked != null &&
					!item.isOutgoing &&
					item.type != ConnectorMessageType.DELETED &&
					!item.sender.isNullOrBlank()
				val canCopySenderId = !item.isOutgoing &&
					item.type != ConnectorMessageType.DELETED &&
					!item.senderId.isNullOrBlank()
				val canStartDirectChat = onStartDirectChatClicked != null &&
					canCopySenderId &&
					item.localEchoStatus == null &&
					isDirectChatUserId(item.senderId.orEmpty())
				val canShowSenderMember = onShowSenderMemberClicked != null &&
					canCopySenderId &&
					isDirectChatUserId(item.senderId.orEmpty())
				val canReport = onReportClicked != null && !item.isOutgoing && canCopyMessageLink(item)
				val pin = if (onPinClicked != null) pinChoice?.invoke(item) else null
				val actionCount =
					(if (canDelete) 1 else 0) +
						(if (canReply) 1 else 0) +
						(if (canReact) 1 else 0) +
						(if (canCopy) 1 else 0) +
						(if (canCopyQuote) 1 else 0) +
						(if (canForward) 1 else 0) +
						(if (canShare) 1 else 0) +
						(if (canSaveCopy) 1 else 0) +
						(if (canShareFile) 1 else 0) +
						(if (canCopyFileName) 1 else 0) +
						(if (canCopyMessageLink) 1 else 0) +
						(if (canFindFromSender) 1 else 0) +
						(if (canCopySenderId) 1 else 0) +
						(if (canStartDirectChat) 1 else 0) +
						(if (canShowSenderMember) 1 else 0) +
						(if (canRemoveFailed) 1 else 0) +
						(if (canReport) 1 else 0) +
						(if (pin != null) 1 else 0) +
						(if (mapUri != null) 1 else 0)
				when {
					// Removal always goes through the menu so a long press alone drops nothing.
					actionCount > 1 || canRemoveFailed || canReport ->
						showMessageActions(
							item,
							canDelete,
							canReply,
							canReact,
							canCopy,
							canForward,
							canSaveCopy,
							canCopyQuote,
							canRemoveFailed,
							canCopyFileName,
							canShare,
							canShareFile,
							// Listed only when the menu opens anyway, so a lone copy stays one press.
							canSelectText = canCopy,
							canCopyMessageLink = canCopyMessageLink,
							canFindFromSender = canFindFromSender,
							canCopySenderId = canCopySenderId,
							canStartDirectChat = canStartDirectChat,
							canShowSenderMember = canShowSenderMember,
							canReport = canReport,
							mapUri = mapUri,
							pin = pin,
						)
					canDelete -> onDeleteClicked?.invoke(item)
					canReply -> onReplyClicked?.invoke(item)
					canReact -> onReactClicked?.invoke(item)
					canCopy -> onCopyClicked?.invoke(item)
					canCopyQuote -> onCopyQuoteClicked?.invoke(item)
					canForward -> onForwardClicked?.invoke(item)
					canShare -> onShareTextClicked?.invoke(item)
					canSaveCopy -> onSaveCopyClicked?.invoke(item)
					canShareFile -> onShareFileClicked?.invoke(item)
					canCopyFileName -> onCopyFileNameClicked?.invoke(item)
					canCopyMessageLink -> onCopyMessageLinkClicked?.invoke(item)
					canFindFromSender -> onFindFromSenderClicked?.invoke(item)
					canCopySenderId -> item.senderId?.let { copySenderId(it) }
					mapUri != null -> ConnectorMessageLinks.showLinkDialog(itemView, mapUri)
					pin != null -> onPinClicked?.invoke(item, pin)
				}
				actionCount > 0
			}
		}

		private fun clearMessageActions() {
			ViewCompat.removeAccessibilityAction(itemView, R.string.connector_conversation_reply)
			ViewCompat.removeAccessibilityAction(itemView, R.string.connector_conversation_copy_text)
			ViewCompat.removeAccessibilityAction(itemView, R.string.connector_message_open_in_maps)
		}

		private fun addMessageAction(labelId: Int, invoke: () -> Unit) {
			// Keep each action ID stable even when a rebind leaves only Copy available.
			val label = itemView.context.getString(labelId)
			val action = AccessibilityActionCompat(labelId, label)
			ViewCompat.replaceAccessibilityAction(itemView, action, label) { _, _ ->
				invoke()
				true
			}
		}

		private fun applyBodyExpansion(collapsible: Boolean, expanded: Boolean) {
			if (!collapsible) {
				text.maxLines = Int.MAX_VALUE
				text.ellipsize = null
				expandToggle.text = ""
				expandToggle.visibility = View.GONE
				return
			}
			if (expanded) {
				text.maxLines = Int.MAX_VALUE
				text.ellipsize = null
				expandToggle.setText(R.string.connector_message_show_less)
			} else {
				text.maxLines = COLLAPSED_MAX_LINES
				text.ellipsize = TextUtils.TruncateAt.END
				expandToggle.setText(R.string.connector_message_show_more)
			}
			expandToggle.visibility = View.VISIBLE
		}

		private fun showLinkInspectionDialog(url: String) {
			val activity = findActivity(itemView.context)
			if (activity != null && (activity.isFinishing || activity.isDestroyed)) return
			// Captured now because recycling the row clears the holder's callback.
			val openHandler = onLinkClicked
			val dialog = AlertDialog.Builder(itemView.context, R.style.BriarDialogTheme)
				.setTitle(R.string.connector_link_inspect_title)
				.setMessage(url)
				.setPositiveButton(R.string.connector_link_inspect_copy) { _, _ ->
					copyLinkToClipboard(itemView.context, url)
				}
				.setNeutralButton(R.string.connector_link_inspect_open) { _, _ ->
					if (openHandler != null) {
						openHandler(url)
					} else {
						ConnectorMessageLinks.showLinkDialog(itemView, url)
					}
				}
				.setNegativeButton(R.string.close, null)
				.show()
			val registration = onMessageViewShown?.invoke(dialog::dismiss)
			dialog.setOnDismissListener { registration?.close() }
			dialog.findViewById<TextView>(android.R.id.message)?.apply {
				typeface = Typeface.MONOSPACE
				setTextIsSelectable(true)
			}
		}

		/** A dial confirmation repeats the sender's number, so it must close with the message views. */
		private fun trackDialLinks() {
			val body = text.text as? Spannable ?: return
			for (span in body.getSpans(0, body.length, ClickableSpan::class.java)) {
				val start = body.getSpanStart(span)
				val end = body.getSpanEnd(span)
				val link = body.substring(start, end)
				if (!link.startsWith("tel:", ignoreCase = true)) continue
				val tracked = object : ClickableSpan() {
					override fun onClick(widget: View) = showDialDialog(link.substring(4))
				}
				val flags = body.getSpanFlags(span)
				body.removeSpan(span)
				body.setSpan(tracked, start, end, flags)
			}
		}

		private fun showDialDialog(number: String) {
			val context = itemView.context
			val dialog = AlertDialog.Builder(context, R.style.BriarDialogTheme)
				.setMessage(context.getString(R.string.connector_dial_confirm, number))
				.setPositiveButton(R.string.connector_dial_open) { _, _ ->
					try {
						context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")))
					} catch (e: ActivityNotFoundException) {
						Toast.makeText(context, R.string.error_start_activity, Toast.LENGTH_SHORT).show()
					}
				}
				.setNegativeButton(R.string.cancel, null)
				.show()
			val registration = onMessageViewShown?.invoke(dialog::dismiss)
			dialog.setOnDismissListener { registration?.close() }
		}

		private fun showSelectTextDialog(body: String) {
			val dialog = AlertDialog.Builder(itemView.context, R.style.BriarDialogTheme)
				.setTitle(R.string.connector_conversation_select_text)
				.setMessage(body)
				.setNegativeButton(R.string.close, null)
				.show()
			val registration = onMessageViewShown?.invoke(dialog::dismiss)
			dialog.setOnDismissListener { registration?.close() }
			dialog.findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
		}

		private fun acceptsReactions(item: ConnectorConversationMessageItem): Boolean =
			item.localEchoStatus == null &&
				item.type != ConnectorMessageType.DELETED &&
				item.connectorMessageId.isNotBlank()

		private fun clearReactionChips() {
			for (index in 0 until reactionChips.childCount) {
				reactionChips.getChildAt(index).setOnClickListener(null)
			}
			reactionChips.removeAllViews()
		}

		private fun buildReactionChip(
			item: ConnectorConversationMessageItem,
			reaction: ConnectorReactionSummary,
		): TextView {
			val context = itemView.context
			val resources = text.resources
			val density = resources.displayMetrics.density
			val touchTarget = (48 * density).toInt()
			val horizontalInset = (4 * density).toInt()
			val verticalInset = (6 * density).toInt()
			val horizontalPadding = (touchTarget / 6) + horizontalInset
			val verticalPadding = verticalInset + (4 * density).toInt()
			val accentColor = ContextCompat.getColor(context, R.color.briar_accent)
			val pill = GradientDrawable().apply {
				shape = GradientDrawable.RECTANGLE
				cornerRadius = 16f * density
				if (reaction.isOwn) {
					setColor(ColorUtils.setAlphaComponent(accentColor, 40))
					setStroke(maxOf(1, (1.5f * density).toInt()), accentColor)
				} else {
					setColor(android.graphics.Color.TRANSPARENT)
					setStroke(
						maxOf(1, density.toInt()),
						ContextCompat.getColor(context, R.color.msg_stroke),
					)
				}
			}
			return TextView(context).apply {
				text = resources.getString(
					R.string.connector_message_reaction_summary,
					reaction.key,
					reaction.count,
				)
				val countDescription = resources.getQuantityString(
					R.plurals.connector_reaction_chip_description,
					reaction.count,
					reaction.key,
					reaction.count,
				)
				contentDescription = if (reaction.isOwn) {
					resources.getString(
						R.string.connector_reaction_chip_description_own,
						countDescription,
						resources.getString(R.string.connector_reaction_own_state),
					)
				} else {
					countDescription
				}
				isSelected = reaction.isOwn
				ViewCompat.setStateDescription(
					this,
					if (reaction.isOwn) {
						resources.getString(R.string.connector_reaction_own_state)
					} else {
						null
					},
				)
				if (reaction.isOwn) {
					setTextColor(accentColor)
				} else {
					setTextColor(defaultTextColors)
				}
				typeface = if (reaction.isOwn) {
					Typeface.create(defaultTypeface, Typeface.BOLD)
				} else {
					defaultTypeface
				}
				background = InsetDrawable(
					pill,
					horizontalInset,
					verticalInset,
					horizontalInset,
					verticalInset,
				)
				minHeight = touchTarget
				minWidth = touchTarget
				gravity = Gravity.CENTER
				setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
				if (reaction.senderIds.isNotEmpty()) {
					setOnLongClickListener {
						showReactionSenders(reaction)
						true
					}
				}
				val toggle = if (reaction.isOwn) onReactionRemoveClicked else onReactionAddClicked
				if (toggle != null && acceptsReactions(item)) {
					setOnClickListener { toggle(item, reaction.key) }
					if (reaction.senderIds.isEmpty()) {
						// A clickable chip would otherwise swallow the row's long press.
						setOnLongClickListener {
							this@MessageViewHolder.itemView.performLongClick()
							true
						}
					}
				}
			}
		}

		private fun showReactionSenders(reaction: ConnectorReactionSummary) {
			val senders = reaction.senderIds.take(ConnectorReactionSummary.MAX_SENDERS)
			val entries = senders.toMutableList()
			if (reaction.count > senders.size) {
				entries.add(
					text.resources.getString(
						R.string.connector_reaction_more_senders,
						reaction.count - senders.size,
					),
				)
			}
			// The dialog's list reads this array, so names can replace IDs after it opens.
			val rows = entries.toTypedArray<CharSequence>()
			val dialog = AlertDialog.Builder(itemView.context, R.style.BriarDialogTheme)
				.setTitle(reaction.key)
				.setItems(rows) { _, index ->
					// The overflow count row follows the senders and has no ID to copy.
					senders.getOrNull(index)?.let { copySenderId(it) }
				}
				.setPositiveButton(android.R.string.ok, null)
				.show()
			onReactionSendersShown?.invoke(dialog) { labels ->
				senders.forEachIndexed { index, id -> rows[index] = labels[id] ?: id }
				(dialog.listView.adapter as BaseAdapter).notifyDataSetChanged()
			}
		}

		private fun copySenderId(senderId: String) {
			val context = itemView.context
			val clipboard =
				context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
			val label = context.getString(R.string.connector_room_member_copy_id)
			val clip = ClipData.newPlainText(label, senderId)
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
				clip.description.extras = PersistableBundle().apply {
					putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
				}
			}
			clipboard.setPrimaryClip(clip)
			if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
				Toast.makeText(
					context,
					R.string.connector_room_member_id_copied,
					Toast.LENGTH_SHORT,
				).show()
			}
		}

		internal fun showMessageActions(
			item: ConnectorConversationMessageItem,
			canDelete: Boolean,
			canReply: Boolean,
			canReact: Boolean,
			canCopy: Boolean = false,
			canForward: Boolean = false,
			canSaveCopy: Boolean = false,
			canCopyQuote: Boolean = false,
			canRemoveFailed: Boolean = false,
			canCopyFileName: Boolean = false,
			canShare: Boolean = false,
			canShareFile: Boolean = false,
			canSelectText: Boolean = false,
			canCopyMessageLink: Boolean = false,
			canFindFromSender: Boolean = false,
			canCopySenderId: Boolean = false,
			canStartDirectChat: Boolean = false,
			canShowSenderMember: Boolean = false,
			canReport: Boolean = false,
			mapUri: String? = null,
			pin: Boolean? = null,
		): PopupMenu {
			val popup = PopupMenu(itemView.context, itemView)
			latestPopupMenu = popup
			val registration = onMessageViewShown?.invoke {
				popup.setOnMenuItemClickListener(null)
				popup.menu.clear()
				popup.dismiss()
			}
			popup.setOnDismissListener { registration?.close() }
			if (mapUri != null) {
				popup.menu.add(
					Menu.NONE,
					ACTION_OPEN_IN_MAPS,
					0,
					R.string.connector_message_open_in_maps,
				)
			}
			if (canReact) {
				popup.menu.add(Menu.NONE, ACTION_REACT, 0, R.string.connector_conversation_react)
			}
			if (canReply) {
				popup.menu.add(Menu.NONE, ACTION_REPLY, 1, R.string.connector_conversation_reply)
			}
			if (canCopy) {
				popup.menu.add(Menu.NONE, ACTION_COPY, 2, R.string.connector_conversation_copy_text)
			}
			if (canSelectText) {
				popup.menu.add(
					Menu.NONE,
					ACTION_SELECT_TEXT,
					2,
					R.string.connector_conversation_select_text,
				)
			}
			if (canCopyFileName) {
				popup.menu.add(
					Menu.NONE,
					ACTION_COPY_FILE_NAME,
					2,
					R.string.connector_conversation_copy_file_name,
				)
			}
			if (canCopyQuote) {
				popup.menu.add(
					Menu.NONE,
					ACTION_COPY_QUOTE,
					3,
					R.string.connector_conversation_copy_quote,
				)
			}
			if (canCopyMessageLink) {
				popup.menu.add(
					Menu.NONE,
					ACTION_COPY_MESSAGE_LINK,
					3,
					R.string.connector_conversation_copy_message_link,
				)
			}
			if (canShare) {
				popup.menu.add(
					Menu.NONE,
					ACTION_SHARE_TEXT,
					3,
					R.string.connector_conversation_share_text,
				)
			}
			if (canFindFromSender) {
				popup.menu.add(
					Menu.NONE,
					ACTION_FIND_FROM_SENDER,
					4,
					R.string.connector_conversation_find_from_sender,
				)
			}
			if (canCopySenderId) {
				popup.menu.add(
					Menu.NONE,
					ACTION_COPY_SENDER_ID,
					3,
					R.string.connector_message_copy_sender_id,
				)
			}
			if (canStartDirectChat) {
				popup.menu.add(
					Menu.NONE,
					ACTION_START_DIRECT_CHAT,
					3,
					R.string.connector_room_member_direct_chat,
				)
			}
			if (canShowSenderMember) {
				popup.menu.add(
					Menu.NONE,
					ACTION_SHOW_SENDER_MEMBER,
					4,
					R.string.matrix_message_show_sender_member,
				)
			}
			if (canForward) {
				popup.menu.add(
					Menu.NONE,
					ACTION_FORWARD,
					4,
					R.string.connector_conversation_forward,
				)
			}
			if (canSaveCopy) {
				popup.menu.add(Menu.NONE, ACTION_SAVE_COPY, 5, R.string.connector_file_save_copy)
			}
			if (canShareFile) {
				popup.menu.add(
					Menu.NONE,
					ACTION_SHARE_FILE,
					5,
					R.string.connector_conversation_share_file,
				)
			}
			if (canDelete) {
				val ownAction = if (editsOwnText &&
					item.type == ConnectorMessageType.TEXT &&
					!item.isLocation
				) {
					R.string.connector_conversation_edit
				} else {
					R.string.delete
				}
				popup.menu.add(Menu.NONE, ACTION_OWN, 6, ownAction)
			}
			if (canRemoveFailed) {
				popup.menu.add(
					Menu.NONE,
					ACTION_REMOVE_FAILED,
					7,
					R.string.connector_conversation_remove_failed,
				)
			}
			if (canReport) {
				popup.menu.add(Menu.NONE, ACTION_REPORT, 8, R.string.matrix_report_action)
			}
			if (pin != null) {
				val label = if (pin) R.string.matrix_pin_message else R.string.matrix_unpin_message
				popup.menu.add(Menu.NONE, ACTION_PIN, 5, label)
			}
			popup.setOnMenuItemClickListener { menuItem ->
				when (menuItem.itemId) {
					ACTION_PIN -> pin?.let { onPinClicked?.invoke(item, it) }
					ACTION_REACT -> onReactClicked?.invoke(item)
					ACTION_REPLY -> onReplyClicked?.invoke(item)
					ACTION_COPY -> onCopyClicked?.invoke(item)
					ACTION_SELECT_TEXT -> showSelectTextDialog(item.text)
					ACTION_COPY_QUOTE -> onCopyQuoteClicked?.invoke(item)
					ACTION_COPY_FILE_NAME -> onCopyFileNameClicked?.invoke(item)
					ACTION_SHARE_TEXT -> onShareTextClicked?.invoke(item)
					ACTION_COPY_MESSAGE_LINK -> onCopyMessageLinkClicked?.invoke(item)
					ACTION_FORWARD -> onForwardClicked?.invoke(item)
					ACTION_FIND_FROM_SENDER -> onFindFromSenderClicked?.invoke(item)
					ACTION_COPY_SENDER_ID -> item.senderId?.let { copySenderId(it) }
					ACTION_START_DIRECT_CHAT -> onStartDirectChatClicked?.invoke(item)
					ACTION_SHOW_SENDER_MEMBER -> onShowSenderMemberClicked?.invoke(item)
					ACTION_SAVE_COPY -> onSaveCopyClicked?.invoke(item)
					ACTION_SHARE_FILE -> onShareFileClicked?.invoke(item)
					ACTION_OWN -> onDeleteClicked?.invoke(item)
					ACTION_REMOVE_FAILED -> onRemoveFailedClicked?.invoke(item)
					ACTION_REPORT -> onReportClicked?.invoke(item)
					ACTION_OPEN_IN_MAPS -> mapUri?.let {
						ConnectorMessageLinks.showLinkDialog(itemView, it)
					}
				}
				true
			}
			popup.show()
			return popup
		}

		internal companion object {
			const val ACTION_REPLY = 1
			const val ACTION_OWN = 2
			const val ACTION_REACT = 3
			const val ACTION_COPY = 4
			const val ACTION_FORWARD = 5
			const val ACTION_SAVE_COPY = 6
			const val ACTION_COPY_QUOTE = 7
			const val ACTION_REMOVE_FAILED = 8
			const val ACTION_COPY_FILE_NAME = 9
			const val ACTION_SHARE_TEXT = 10
			const val ACTION_SHARE_FILE = 11
			const val ACTION_SELECT_TEXT = 12
			const val ACTION_COPY_MESSAGE_LINK = 13
			const val ACTION_FIND_FROM_SENDER = 14
			const val ACTION_COPY_SENDER_ID = 15
			const val ACTION_START_DIRECT_CHAT = 16
			const val ACTION_SHOW_SENDER_MEMBER = 17
			const val ACTION_REPORT = 18
			const val ACTION_OPEN_IN_MAPS = 19
			const val ACTION_PIN = 20
		}
	}

	private class RowCallback : ItemCallback<ConnectorConversationRow>() {

		override fun areItemsTheSame(
			r1: ConnectorConversationRow,
			r2: ConnectorConversationRow,
		): Boolean = r1.rowId == r2.rowId

		override fun areContentsTheSame(
			r1: ConnectorConversationRow,
			r2: ConnectorConversationRow,
		): Boolean {
			if (r1 !is ConnectorConversationRow.Message ||
				r2 !is ConnectorConversationRow.Message
			) {
				return r1 == r2
			}
			val i1 = r1.item
			val i2 = r2.item
			return i1.sender == i2.sender &&
				i1.isEmote == i2.isEmote &&
				i1.dateMillis == i2.dateMillis &&
				i1.isOutgoing == i2.isOutgoing &&
				i1.text == i2.text &&
				i1.type == i2.type &&
				i1.decryptionSessionId == i2.decryptionSessionId &&
				i1.isEdited == i2.isEdited &&
				i1.isReply == i2.isReply &&
				i1.replyReference == i2.replyReference &&
				i1.threadRootId == i2.threadRootId &&
				i1.reactions == i2.reactions &&
				i1.localEchoStatus == i2.localEchoStatus &&
				i1.attachment == i2.attachment &&
				i1.downloadState == i2.downloadState &&
				i1.downloadedFile == i2.downloadedFile &&
				i1.downloadFailureCause == i2.downloadFailureCause &&
				i1.receiptState == i2.receiptState &&
				i1.isHighlighted == i2.isHighlighted &&
				i1.isNotice == i2.isNotice &&
				i1.isLocation == i2.isLocation &&
				i1.locationUri == i2.locationUri &&
				i1.poll == i2.poll
		}
	}

	internal companion object {
		private const val VIEW_TYPE_MESSAGE = 0
		private const val VIEW_TYPE_DAY_SEPARATOR = 1
		private const val MAX_POLL_ANSWER_CHARS = 300

		// ZWNJ keeps Persian and Indic letters apart; ZWJ builds emoji sequences.
		private val JOINERS = setOf(0x200C, 0x200D)

		// A subdivision flag: black flag, tag digits or letters, then the cancel tag.
		private val FLAG_TAG_SEQUENCE =
			Regex("\\x{1F3F4}[\\x{E0030}-\\x{E0039}\\x{E0061}-\\x{E007A}]+\\x{E007F}")

		// Hangul fillers and the blank Braille pattern draw nothing despite being "characters".
		private val BLANK_LETTERS = setOf(0x115F, 0x1160, 0x2800, 0x3164, 0xFFA0)
		private const val VIEW_TYPE_EVENT = 2
		private const val MAX_EXPANDED_EVENTS = 200
		const val COLLAPSED_MAX_LINES = 8
		const val COLLAPSE_CHAR_THRESHOLD = 480

		private fun findActivity(context: Context): Activity? {
			var ctx: Context? = context
			while (ctx is ContextWrapper) {
				if (ctx is Activity) return ctx
				ctx = ctx.baseContext
			}
			return null
		}

		/** A link needs a server-assigned event ID, so echoes and deleted rows have none. */
		internal fun canCopyMessageLink(item: ConnectorConversationMessageItem): Boolean =
			item.connectorSource == ConnectorSources.MATRIX &&
				item.localEchoStatus == null &&
				item.type != ConnectorMessageType.DELETED &&
				item.connectorThreadId.isNotEmpty() &&
				item.connectorMessageId.startsWith("$")

		internal fun copyLinkToClipboard(
			context: Context,
			url: String,
			sdkInt: Int = Build.VERSION.SDK_INT,
		) {
			val clipboard =
				context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
			clipboard.setPrimaryClip(ClipData.newPlainText(null, url))
			if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
				Toast.makeText(
					context,
					R.string.connector_link_copied_toast,
					Toast.LENGTH_SHORT,
				).show()
			}
		}

		/** Numbered rather than bulleted so that screen readers announce each answer clearly. */
		private fun pollAnswerLines(res: Resources, poll: ConnectorPoll?): String {
			if (poll == null) return ""
			val bidi = BidiFormatter.getInstance()
			val lines = poll.answers.mapIndexed { index, answer ->
				val numbered = res.getString(
					R.string.connector_poll_answer,
					index + 1,
					bidi.unicodeWrap(pollAnswerLabel(res, answer.text)),
				)
				val counted = answer.votes?.let { votes ->
					val count = res.getQuantityString(R.plurals.connector_poll_votes, votes, votes)
					res.getString(R.string.connector_poll_answer_votes, numbered, count)
				} ?: numbered
				if (answer.isOwn) {
					res.getString(R.string.connector_poll_answer_own, counted)
				} else {
					counted
				}
			}
			val footer = when {
				poll.isEnded -> res.getString(R.string.connector_poll_ended)
				poll.answers.any { it.votes == null } ->
					res.getString(R.string.connector_poll_results_hidden)
				else -> null
			}
			return (lines + listOfNotNull(footer)).joinToString("") { "\n$it" }
		}

		internal fun pollAnswerLabel(res: Resources, raw: String): String =
			boundPollAnswer(raw).ifEmpty { res.getString(R.string.connector_poll_answer_empty) }

		// The answer shares its line with the vote count, so it may not break the line or carry
		// bidi controls that reorder it. Joiners and flag tags are part of the answer's spelling.
		private fun boundPollAnswer(raw: String): String {
			val text = StringBuilder()
			var visible = false
			var index = 0
			val flag = FLAG_TAG_SEQUENCE.toPattern().matcher(raw)
			while (index < raw.length) {
				if (flag.region(index, raw.length).lookingAt()) {
					text.append(flag.group())
					index = flag.end()
					visible = true
					continue
				}
				val point = raw.codePointAt(index)
				index += Character.charCount(point)
				val type = Character.getType(point).toByte()
				if (Character.isWhitespace(point) || Character.isSpaceChar(point) || point == 0x85) {
					if (text.isNotEmpty() && text.last() != ' ') text.append(' ')
				} else if (point in JOINERS ||
					type != Character.CONTROL &&
					type != Character.FORMAT &&
					type != Character.SURROGATE
				) {
					text.appendCodePoint(point)
					visible = visible ||
						point !in JOINERS &&
						type != Character.NON_SPACING_MARK &&
						point !in BLANK_LETTERS
				}
			}
			if (!visible) return ""
			val line = text.toString().trim()
			if (line.length <= MAX_POLL_ANSWER_CHARS) return line
			var end = MAX_POLL_ANSWER_CHARS
			if (Character.isHighSurrogate(line[end - 1])) end--
			return line.substring(0, end) + "\u2026"
		}

		internal fun expandKey(item: ConnectorConversationMessageItem): Pair<String, String>? {
			if (item.connectorSource != ConnectorSources.MATRIX ||
				item.type != ConnectorMessageType.TEXT ||
				item.connectorMessageId.isBlank()
			) {
				return null
			}
			return item.connectorThreadId to item.connectorMessageId
		}

		internal fun isCollapsibleBody(item: ConnectorConversationMessageItem): Boolean {
			if (expandKey(item) == null) return false
			return isLongBody(item.text)
		}

		internal fun isLongBody(text: CharSequence): Boolean {
			if (text.length > COLLAPSE_CHAR_THRESHOLD) return true
			var lines = 1
			for (i in 0 until text.length) {
				val c = text[i]
				if (c == '\n' || (c == '\r' && (i + 1 >= text.length || text[i + 1] != '\n'))) {
					lines++
					if (lines > COLLAPSED_MAX_LINES) return true
				}
			}
			return false
		}
	}
}

/** Lays reaction chips out in horizontal rows that wrap at the available width. */
internal class ConnectorReactionFlowLayout(context: Context, attrs: AttributeSet? = null) :
	ViewGroup(context, attrs) {

	override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
		for (i in 0 until childCount) {
			measureChild(getChildAt(i), widthMeasureSpec, heightMeasureSpec)
		}
		val maxWidth = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
			Int.MAX_VALUE
		} else {
			MeasureSpec.getSize(widthMeasureSpec)
		}
		var widest = 0
		val height = flow(maxWidth) { child, left, _ ->
			widest = maxOf(widest, left + child.measuredWidth)
		}
		setMeasuredDimension(
			resolveSize(widest, widthMeasureSpec),
			resolveSize(height, heightMeasureSpec),
		)
	}

	override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
		val width = r - l
		val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
		flow(width) { child, left, top ->
			val start = if (rtl) width - left - child.measuredWidth else left
			child.layout(start, top, start + child.measuredWidth, top + child.measuredHeight)
		}
	}

	/** Places each measured child and returns the total height of all rows. */
	private fun flow(maxWidth: Int, place: (View, Int, Int) -> Unit): Int {
		var left = 0
		var top = 0
		var rowHeight = 0
		for (i in 0 until childCount) {
			val child = getChildAt(i)
			if (left > 0 && left + child.measuredWidth > maxWidth) {
				left = 0
				top += rowHeight
				rowHeight = 0
			}
			place(child, left, top)
			left += child.measuredWidth
			rowHeight = maxOf(rowHeight, child.measuredHeight)
		}
		return top + rowHeight
	}
}

internal fun TextView.bindTimelineDate(dateMillis: Long, nowMillis: Long) {
	// Noon keeps the step back one day clear of daylight-saving transitions.
	val day = Calendar.getInstance().apply {
		timeInMillis = nowMillis
		set(Calendar.HOUR_OF_DAY, 12)
	}
	val isToday = day.isSameDate(dateMillis)
	day.add(Calendar.DAY_OF_MONTH, -1)
	text = when {
		isToday -> context.getString(R.string.connector_day_today)
		day.isSameDate(dateMillis) ->
			context.getString(R.string.connector_day_yesterday)
		else -> formatDateFull(context, dateMillis)
	}
}

private fun Calendar.isSameDate(millis: Long): Boolean {
	val other = (clone() as Calendar).apply { timeInMillis = millis }
	return get(Calendar.ERA) == other.get(Calendar.ERA) &&
		get(Calendar.YEAR) == other.get(Calendar.YEAR) &&
		get(Calendar.DAY_OF_YEAR) == other.get(Calendar.DAY_OF_YEAR)
}
