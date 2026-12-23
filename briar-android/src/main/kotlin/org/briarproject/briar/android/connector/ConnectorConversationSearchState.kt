package org.briarproject.briar.android.connector

import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import java.util.Calendar
import java.util.TimeZone

internal data class ConnectorSearchDate(val year: Int, val month: Int, val dayOfMonth: Int) :
	Comparable<ConnectorSearchDate> {
	override fun compareTo(other: ConnectorSearchDate): Int =
		compareValuesBy(this, other, { it.year }, { it.month }, { it.dayOfMonth })

	fun toDayStartMillis(timeZone: TimeZone = TimeZone.getDefault()): Long =
		Calendar.getInstance(timeZone).apply {
			clear()
			set(year, month, dayOfMonth)
		}.timeInMillis

	companion object {
		fun fromMillis(millis: Long, timeZone: TimeZone = TimeZone.getDefault()): ConnectorSearchDate =
			Calendar.getInstance(timeZone).apply { timeInMillis = millis }.let {
				ConnectorSearchDate(
					it.get(Calendar.YEAR),
					it.get(Calendar.MONTH),
					it.get(Calendar.DAY_OF_MONTH),
				)
			}
	}
}

internal data class ConnectorSearchDateRange(
	val start: ConnectorSearchDate? = null,
	val end: ConnectorSearchDate? = null,
) {
	val isActive: Boolean get() = start != null || end != null

	fun withBound(date: ConnectorSearchDate, isEnd: Boolean): ConnectorSearchDateRange = if (isEnd) {
		copy(start = start?.coerceAtMost(date), end = date)
	} else {
		copy(start = date, end = end?.coerceAtLeast(date))
	}

	fun contains(dateMillis: Long, timeZone: TimeZone = TimeZone.getDefault()): Boolean {
		if (!isActive) return true
		if (dateMillis <= 0L) return false
		val day = ConnectorSearchDate.fromMillis(dateMillis, timeZone)
		return (start == null || day >= start) && (end == null || day <= end)
	}

	fun toStateArray(): IntArray = listOf(start, end)
		.flatMap { listOf(it?.year ?: -1, it?.month ?: -1, it?.dayOfMonth ?: -1) }
		.toIntArray()

	companion object {
		fun fromStateArray(raw: IntArray?): ConnectorSearchDateRange {
			if (raw == null || raw.size != 6) return ConnectorSearchDateRange()
			fun at(i: Int) =
				raw[i].takeIf { it >= 0 }?.let { ConnectorSearchDate(it, raw[i + 1], raw[i + 2]) }
			return ConnectorSearchDateRange(at(0), at(3))
		}
	}
}

// MX-030: tracks matches by stable id, not list index, so a refresh/redaction can't select a stale row.
internal data class ConnectorConversationSearchState(
	val query: String = "",
	val matchIds: List<String> = emptyList(),
	val selectedId: String? = null,
	val sender: String = "",
	val wholeWord: Boolean = false,
	val linksOnly: Boolean = false,
	val dateRange: ConnectorSearchDateRange = ConnectorSearchDateRange(),
	val matchCase: Boolean = false,
	val attachmentExtension: String = "",
	val outgoingOnly: Boolean = false,
) {
	val isActive: Boolean
		get() = query.isNotEmpty() ||
			sender.isNotEmpty() ||
			linksOnly ||
			outgoingOnly ||
			dateRange.isActive ||
			attachmentExtension.isNotEmpty()
	val matchCount: Int get() = matchIds.size
	val selectedIndex: Int get() = matchIds.indexOf(selectedId)

	fun withQuery(
		query: String,
		messages: List<ConnectorConversationMessageItem>,
		sender: String = "",
		wholeWord: Boolean = false,
		linksOnly: Boolean = false,
		dateRange: ConnectorSearchDateRange = ConnectorSearchDateRange(),
		timeZone: TimeZone = TimeZone.getDefault(),
		matchCase: Boolean = false,
		attachmentSuffix: String = "",
		outgoingOnly: Boolean = false,
	): ConnectorConversationSearchState {
		val extension = normalizeExtension(attachmentSuffix)
		if (query.isEmpty() &&
			sender.isEmpty() &&
			!linksOnly &&
			!outgoingOnly &&
			!dateRange.isActive &&
			extension.isEmpty()
		) {
			return ConnectorConversationSearchState(wholeWord = wholeWord, matchCase = matchCase)
		}
		val matches = findMatches(
			messages,
			query,
			sender,
			wholeWord,
			linksOnly,
			dateRange,
			timeZone,
			matchCase,
			extension,
			outgoingOnly,
		)
		return ConnectorConversationSearchState(
			query = query,
			matchIds = matches,
			selectedId = matches.firstOrNull(),
			sender = sender,
			wholeWord = wholeWord,
			linksOnly = linksOnly,
			dateRange = dateRange,
			matchCase = matchCase,
			attachmentExtension = extension,
			outgoingOnly = outgoingOnly,
		)
	}

	fun withoutDateRange(
		messages: List<ConnectorConversationMessageItem>,
		timeZone: TimeZone = TimeZone.getDefault(),
	): ConnectorConversationSearchState = withQuery(
		query,
		messages,
		sender,
		wholeWord,
		linksOnly,
		ConnectorSearchDateRange(),
		timeZone,
		matchCase,
		attachmentExtension,
		outgoingOnly,
	)

	fun withMessages(
		messages: List<ConnectorConversationMessageItem>,
		timeZone: TimeZone = TimeZone.getDefault(),
	): ConnectorConversationSearchState {
		if (!isActive) return this
		val matches = findMatches(
			messages,
			query,
			sender,
			wholeWord,
			linksOnly,
			dateRange,
			timeZone,
			matchCase,
			attachmentExtension,
			outgoingOnly,
		)
		val selected = selectedId?.takeIf { it in matches } ?: matches.firstOrNull()
		return copy(matchIds = matches, selectedId = selected)
	}

	/** Adapter position of the selected match, or -1; separators shift it away from the message index. */
	fun selectedRowIndex(rows: List<ConnectorConversationRow>): Int {
		val id = selectedId ?: return -1
		return rows.indexOfFirst { it is ConnectorConversationRow.Message && it.rowId == id }
	}

	fun next(): ConnectorConversationSearchState = move(1)
	fun previous(): ConnectorConversationSearchState = move(-1)

	private fun move(delta: Int): ConnectorConversationSearchState {
		if (matchIds.isEmpty()) return this
		val current = matchIds.indexOf(selectedId)
		val wrapped = (if (current == -1) 0 else current + delta).mod(matchIds.size)
		return copy(selectedId = matchIds[wrapped])
	}

	companion object {
		fun findMatches(
			messages: List<ConnectorConversationMessageItem>,
			query: String,
			sender: String = "",
			wholeWord: Boolean = false,
			linksOnly: Boolean = false,
			dateRange: ConnectorSearchDateRange = ConnectorSearchDateRange(),
			timeZone: TimeZone = TimeZone.getDefault(),
			matchCase: Boolean = false,
			attachmentSuffix: String = "",
			outgoingOnly: Boolean = false,
		): List<String> = messages
			.filter { it.localEchoStatus != ConnectorLocalEchoStatus.PENDING }
			.filter { it.localEchoStatus != ConnectorLocalEchoStatus.FAILED }
			.filter {
				sender.isEmpty() ||
					(
						!it.isOutgoing &&
							it.sender?.contains(sender, ignoreCase = true) == true
						)
			}
			.filter { !outgoingOnly || it.isOutgoing }
			.filter { !linksOnly || it.hasClickableWebLink() }
			.filter { dateRange.contains(it.dateMillis, timeZone) }
			.filter { it.hasAttachmentExtension(normalizeExtension(attachmentSuffix)) }
			.filter { it.searchableText()?.matchesQuery(query, wholeWord, matchCase) == true }
			.map { it.stableId }

		// "pdf" and ".pdf" both select the extension; a bare dot selects nothing.
		private fun normalizeExtension(suffix: String): String = suffix.trim().trimStart('.')

		private fun ConnectorConversationMessageItem.hasAttachmentExtension(extension: String): Boolean =
			extension.isEmpty() ||
				(
					type == ConnectorMessageType.FILE &&
						searchableText()?.endsWith(".$extension", ignoreCase = true) == true
					)

		private fun String.matchesQuery(query: String, wholeWord: Boolean, matchCase: Boolean): Boolean {
			if (query.isEmpty()) return true
			if (!wholeWord) return contains(query, ignoreCase = !matchCase)
			val requireLeadingBoundary = isWordCodePoint(query.codePointAt(0))
			val requireTrailingBoundary = isWordCodePoint(query.codePointBefore(query.length))
			var fromIndex = 0
			while (fromIndex <= length - query.length) {
				val index = indexOf(query, fromIndex, ignoreCase = !matchCase)
				if (index < 0) return false
				val end = index + query.length
				val leadingOk = !requireLeadingBoundary ||
					index == 0 ||
					!isWordCodePoint(codePointBefore(index))
				val trailingOk = !requireTrailingBoundary ||
					end == length ||
					!isWordCodePoint(codePointAt(end))
				if (leadingOk && trailingOk) return true
				fromIndex = index + 1
			}
			return false
		}

		private fun isWordCodePoint(codePoint: Int): Boolean {
			if (Character.isAlphabetic(codePoint) || Character.isDigit(codePoint)) return true
			return when (Character.getType(codePoint).toByte()) {
				Character.NON_SPACING_MARK,
				Character.COMBINING_SPACING_MARK,
				Character.ENCLOSING_MARK,
				Character.CONNECTOR_PUNCTUATION,
				-> true
				else -> codePoint == 0x200C || codePoint == 0x200D
			}
		}

		private fun ConnectorConversationMessageItem.hasClickableWebLink(): Boolean =
			type == ConnectorMessageType.TEXT && ConnectorMessageLinks.hasWebLink(text)

		private fun ConnectorConversationMessageItem.searchableText(): String? = when {
			type == ConnectorMessageType.TEXT -> text
			type == ConnectorMessageType.PHOTO && connectorSource == ConnectorSources.TELEGRAM ->
				text.takeIf { it.isNotBlank() }
			type == ConnectorMessageType.FILE && connectorSource == ConnectorSources.MATRIX ->
				ConnectorFileMetadataFormatter.sanitizeFileName(attachment?.fileName, "")
					.takeIf { it.isNotEmpty() }
			else -> null
		}
	}
}

// Keep current versions of overlapping rows while prepending a single older page.
internal fun mergeOlderRows(
	older: List<ConnectorConversationMessageItem>,
	current: List<ConnectorConversationMessageItem>,
): List<ConnectorConversationMessageItem> {
	val currentIds = current.mapTo(mutableSetOf()) { it.stableId }
	return older.distinctBy { it.stableId }.filterNot { it.stableId in currentIds } + current
}
