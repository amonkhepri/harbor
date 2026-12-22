package org.briarproject.briar.android.connector

import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources

// MX-030: tracks matches by stable id, not list index, so a refresh/redaction can't select a stale row.
internal data class ConnectorConversationSearchState(
	val query: String = "",
	val matchIds: List<String> = emptyList(),
	val selectedId: String? = null,
	val sender: String = "",
	val wholeWord: Boolean = false,
	val linksOnly: Boolean = false,
) {
	val isActive: Boolean get() = query.isNotEmpty() || sender.isNotEmpty() || linksOnly
	val matchCount: Int get() = matchIds.size
	val selectedIndex: Int get() = matchIds.indexOf(selectedId)

	fun withQuery(
		query: String,
		messages: List<ConnectorConversationMessageItem>,
		sender: String = "",
		wholeWord: Boolean = false,
		linksOnly: Boolean = false,
	): ConnectorConversationSearchState {
		if (query.isEmpty() && sender.isEmpty() && !linksOnly) {
			return ConnectorConversationSearchState(wholeWord = wholeWord)
		}
		val matches = findMatches(messages, query, sender, wholeWord, linksOnly)
		return ConnectorConversationSearchState(
			query = query,
			matchIds = matches,
			selectedId = matches.firstOrNull(),
			sender = sender,
			wholeWord = wholeWord,
			linksOnly = linksOnly,
		)
	}

	fun withMessages(
		messages: List<ConnectorConversationMessageItem>,
	): ConnectorConversationSearchState {
		if (!isActive) return this
		val matches = findMatches(messages, query, sender, wholeWord, linksOnly)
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
			.filter { !linksOnly || it.hasClickableWebLink() }
			.filter { it.searchableText()?.matchesQuery(query, wholeWord) == true }
			.map { it.stableId }

		private fun String.matchesQuery(query: String, wholeWord: Boolean): Boolean {
			if (query.isEmpty()) return true
			if (!wholeWord) return contains(query, ignoreCase = true)
			val requireLeadingBoundary = isWordCodePoint(query.codePointAt(0))
			val requireTrailingBoundary = isWordCodePoint(query.codePointBefore(query.length))
			var fromIndex = 0
			while (fromIndex <= length - query.length) {
				val index = indexOf(query, fromIndex, ignoreCase = true)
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
