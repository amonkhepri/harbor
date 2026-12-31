package org.briarproject.briar.android.connector

import org.briarproject.briar.android.connector.ConnectorLocalEchoStatus.PENDING
import org.briarproject.briar.api.connector.ConnectorFileDownloader
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID

internal data class ConnectorConversationMessageListState(
	val messages: List<ConnectorConversationMessageItem> = emptyList(),
	val emptyText: String? = null,
	val visibleStatusText: String? = null,
	val isLoading: Boolean = false,
	val localEchoes: List<ConnectorLocalEcho> = emptyList(),
) {
	fun beginTextSend(
		source: ConnectorSource,
		threadId: String,
		text: String,
		now: Long = System.currentTimeMillis(),
		replyToMessageId: String? = null,
		isEmote: Boolean = false,
	): ConnectorConversationMessageListState = beginSend(
		source,
		threadId,
		ConnectorMessageType.TEXT,
		text,
		now,
		replyToMessageId,
		isEmote,
	)

	/** Image/file sends have no caption to show up front, so the row carries the type alone. */
	fun beginMediaSend(
		source: ConnectorSource,
		threadId: String,
		type: ConnectorMessageType,
		now: Long = System.currentTimeMillis(),
	): ConnectorConversationMessageListState = beginSend(source, threadId, type, "", now)

	private fun beginSend(
		source: ConnectorSource,
		threadId: String,
		type: ConnectorMessageType,
		text: String,
		now: Long,
		replyToMessageId: String? = null,
		isEmote: Boolean = false,
	): ConnectorConversationMessageListState {
		val item = ConnectorConversationMessageItem(
			source,
			threadId,
			UUID.randomUUID().toString(),
			now,
			true,
			text,
			type,
			isReply = replyToMessageId != null,
			localEchoStatus = ConnectorLocalEchoStatus.PENDING,
			isEmote = isEmote,
		)
		val confirmed = messages.filter { it.localEchoStatus == null }
		return copy(
			messages = messages + item,
			isLoading = false,
			localEchoes = localEchoes + ConnectorLocalEcho(
				item,
				confirmed.map { it.stableId }.toSet(),
				historyBaseline = confirmed.maxOfOrNull { it.dateMillis },
				replyToMessageId = replyToMessageId,
			),
		)
	}

	fun completeSend(id: String, sent: Boolean): ConnectorConversationMessageListState {
		val status = if (sent) ConnectorLocalEchoStatus.SENT else ConnectorLocalEchoStatus.FAILED
		val echoes = localEchoes.map {
			if (it.item.stableId != id) {
				it
			} else {
				it.copy(completed = true, item = it.item.copy(localEchoStatus = status))
			}
		}
		return copy(
			localEchoes = echoes,
			// Completion updates visible rows without restoring echoes hidden by availability.
			messages = messages.map { message ->
				echoes.firstOrNull { it.item.stableId == message.stableId }?.item ?: message
			},
		)
	}

	fun retrySend(id: String): ConnectorConversationMessageListState {
		val echoes = localEchoes.map { echo ->
			if (echo.item.stableId != id) {
				echo
			} else {
				echo.copy(completed = false, item = echo.item.copy(localEchoStatus = PENDING))
			}
		}
		return copy(
			localEchoes = echoes,
			messages = messages.map { m ->
				echoes.firstOrNull { it.item.stableId == m.stableId }?.item ?: m
			},
		)
	}

	/** Local only: drops a failed Matrix echo. A retry is PENDING again, so it stays. */
	fun removeFailedSend(id: String): ConnectorConversationMessageListState {
		if (localEchoes.none { it.item.stableId == id && it.item.isRemovableFailedSend() }) {
			return this
		}
		return copy(
			messages = messages.filterNot { it.stableId == id },
			localEchoes = localEchoes.filterNot { it.item.stableId == id },
		)
	}

	fun updateDownloadState(
		id: String,
		state: ConnectorDownloadState,
		file: java.io.File? = null,
		failureCause: ConnectorFileDownloader.FailureCause? = null,
	): ConnectorConversationMessageListState = copy(
		messages = messages.map { message ->
			if (message.stableId == id && message.type != ConnectorMessageType.DELETED) {
				message.copy(
					downloadState = state,
					downloadedFile = file,
					downloadFailureCause = failureCause.takeIf { state == ConnectorDownloadState.FAILED },
				)
			} else {
				message
			}
		},
	)

	fun reconcile(
		serverMessages: List<ConnectorConversationMessageItem>,
	): ConnectorConversationMessageListState {
		val consumed = mutableSetOf<String>()
		val remaining = localEchoes.filter { echo ->
			// The sender returns only a Boolean, so match new outgoing messages conservatively:
			// text sends compare body text; media sends have no caption and match on type/source/thread.
			// Known IDs and history baselines protect pre-existing rows against clock skew.
			val match = serverMessages.firstOrNull {
				echo.completed &&
					echo.item.localEchoStatus == ConnectorLocalEchoStatus.SENT &&
					it.stableId !in echo.knownIds &&
					it.stableId !in consumed &&
					it.connectorSource == echo.item.connectorSource &&
					it.connectorThreadId == echo.item.connectorThreadId &&
					it.isOutgoing &&
					it.type == echo.item.type &&
					it.isEmote == echo.item.isEmote &&
					!it.isLocation &&
					(echo.item.type != ConnectorMessageType.TEXT || it.text == echo.item.text) &&
					(
						it.dateMillis / 1000 >= echo.item.dateMillis / 1000 ||
							(echo.historyBaseline != null && it.dateMillis >= echo.historyBaseline)
						)
			}
			if (match != null) consumed.add(match.stableId)
			match == null
		}.map { it.copy(knownIds = it.knownIds + consumed) }
		val downloads = messages.associate {
			it.stableId to Triple(it.downloadState, it.downloadedFile, it.downloadFailureCause)
		}
		fun keepDownload(item: ConnectorConversationMessageItem): ConnectorConversationMessageItem {
			val (state, file, cause) = downloads[item.stableId] ?: return item
			if (item.type == ConnectorMessageType.DELETED || state == null) return item
			return item.copy(downloadState = state, downloadedFile = file, downloadFailureCause = cause)
		}
		val mergedServerMessages = serverMessages.map(::keepDownload)
		val remainingItems = remaining.map { keepDownload(it.item) }
		return copy(messages = mergedServerMessages + remainingItems, localEchoes = remaining)
	}
}

internal fun ConnectorConversationMessageItem.isRemovableFailedSend(): Boolean =
	connectorSource == ConnectorSources.MATRIX &&
		isOutgoing &&
		(
			type == ConnectorMessageType.TEXT ||
				type == ConnectorMessageType.PHOTO ||
				type == ConnectorMessageType.FILE
			) &&
		localEchoStatus == ConnectorLocalEchoStatus.FAILED

internal data class ConnectorLocalEcho(
	val item: ConnectorConversationMessageItem,
	val knownIds: Set<String>,
	val completed: Boolean = false,
	val historyBaseline: Long? = null,
	/** Kept so a failed reply retries as a reply rather than as ordinary text (MX-057). */
	val replyToMessageId: String? = null,
)

internal enum class ConnectorConversationAvailabilityState {
	LOADING,
	DISABLED,
	ACCOUNT_UNAVAILABLE,
	SESSION_EXPIRED,
	EMPTY,
	LOAD_FAILED,
}

internal fun ConnectorConversationMessageListState.withAvailabilityState(
	availabilityState: ConnectorConversationAvailabilityState,
	previousState: ConnectorConversationMessageListState,
	emptyText: String,
): ConnectorConversationMessageListState {
	val nextMessages = if (availabilityState.shouldKeepPreviousMessages()) {
		previousState.messages.ifEmpty { messages }
	} else {
		messages
	}
	return copy(
		localEchoes = previousState.localEchoes,
		messages = nextMessages,
		emptyText = emptyText,
		visibleStatusText = if (nextMessages.isNotEmpty() &&
			availabilityState.shouldKeepPreviousMessages()
		) {
			emptyText
		} else {
			null
		},
		isLoading = false,
	)
}

private fun ConnectorConversationAvailabilityState.shouldKeepPreviousMessages(): Boolean =
	this == ConnectorConversationAvailabilityState.ACCOUNT_UNAVAILABLE ||
		this == ConnectorConversationAvailabilityState.SESSION_EXPIRED ||
		this == ConnectorConversationAvailabilityState.LOAD_FAILED

/** One adapter row: a message or the local-calendar-day separator above its first message (MX-078). */
internal sealed interface ConnectorConversationRow {
	val rowId: String

	data class Message(val item: ConnectorConversationMessageItem) : ConnectorConversationRow {
		override val rowId: String get() = item.stableId
	}

	data object NewMessages : ConnectorConversationRow {
		override val rowId: String get() = "new-messages"
	}

	/** [dayStartMillis] is local midnight, so the id stays stable when older same-day history is prepended. */
	data class DaySeparator(val dayStartMillis: Long) : ConnectorConversationRow {
		override val rowId: String get() = "day:$dayStartMillis"
	}
}

/**
 * Interleaves a [ConnectorConversationRow.DaySeparator] before the first message of each local
 * calendar day. Undated rows (`dateMillis <= 0`) never start a day; they stay with the preceding day.
 */
internal fun List<ConnectorConversationMessageItem>.toTimelineRows(
	timeZone: TimeZone = TimeZone.getDefault(),
	unreadAnchorId: String? = null,
): List<ConnectorConversationRow> {
	if (isEmpty()) return emptyList()
	val rows = ArrayList<ConnectorConversationRow>(size + 1)
	val calendar = Calendar.getInstance(timeZone)
	var currentDayStart: Long? = null
	for (item in this) {
		if (item.dateMillis > 0) {
			val dayStart = calendar.startOfDay(item.dateMillis)
			if (dayStart != currentDayStart) {
				rows += ConnectorConversationRow.DaySeparator(dayStart)
				currentDayStart = dayStart
			}
		}
		if (item.stableId == unreadAnchorId) rows += ConnectorConversationRow.NewMessages
		rows += ConnectorConversationRow.Message(item)
	}
	return rows
}

private fun Calendar.startOfDay(millis: Long): Long {
	timeInMillis = millis
	set(Calendar.HOUR_OF_DAY, 0)
	set(Calendar.MINUTE, 0)
	set(Calendar.SECOND, 0)
	set(Calendar.MILLISECOND, 0)
	return timeInMillis
}

internal fun unreadAnchor(messages: List<ConnectorConversationMessageItem>, count: Int?): String? =
	if (count == null || count <= 0) {
		null
	} else {
		// The server's unread count covers messages only.
		val counted = messages.filter { it.type != ConnectorMessageType.MEMBERSHIP }
		counted.getOrNull((counted.size - count).coerceAtLeast(0))?.stableId
	}
