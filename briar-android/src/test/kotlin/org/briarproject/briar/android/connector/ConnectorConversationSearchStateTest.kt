package org.briarproject.briar.android.connector

import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectorConversationSearchStateTest {

	@Test
	fun wholeWordModeMatchesBesidePunctuationExcludesSubstringsAndKeepsDefaultMode() {
		val punctuated = item("1", "cat, dog")
		val wrapped = item("2", "(Cat)!")
		val catalog = item("3", "catalog")
		val scatter = item("4", "scatter")
		val underscore = item("5", "cat_1")
		val secondHit = item("6", "catalog has a cat.")
		val messages = listOf(punctuated, wrapped, catalog, scatter, underscore, secondHit)

		val defaultState = ConnectorConversationSearchState().withQuery("cat", messages)
		assertEquals(messages.map { it.stableId }, defaultState.matchIds)
		assertFalse(defaultState.wholeWord)

		val wholeState = ConnectorConversationSearchState().withQuery(
			"cat",
			messages,
			wholeWord = true,
		)
		assertEquals(
			listOf(punctuated.stableId, wrapped.stableId, secondHit.stableId),
			wholeState.matchIds,
		)
		val addedDigit = item("7", "cat2")
		val addedWord = item("8", "the cat?")
		val refreshed = wholeState.next().withMessages(messages + addedDigit + addedWord)
		assertEquals(
			listOf(
				punctuated.stableId,
				wrapped.stableId,
				secondHit.stableId,
				addedWord.stableId,
			),
			refreshed.matchIds,
		)
		assertEquals(wrapped.stableId, refreshed.selectedId)
	}

	@Test
	fun wholeWordModeHandlesUnicodeBoundariesAndLiteralMetacharacters() {
		val cyrillic = item("1", "«Кот»")
		val cyrillicSub = item("2", "котик")
		val umlaut = item("3", "Über!")
		val umlautSub = item("4", "überall")
		val nfdCafe = item("5", "cafe\u0301")
		val emojiCat = item("6", "😀cat😀")
		val supplementaryWord = item("7", "cat\uD801\uDC00")
		val regexLiteral = item("8", "c.t!")
		val cpp = item("9", "use c++ now")
		val cppSub = item("10", "abc++")
		val messages = listOf(
			cyrillic,
			cyrillicSub,
			umlaut,
			umlautSub,
			nfdCafe,
			emojiCat,
			supplementaryWord,
			regexLiteral,
			cpp,
			cppSub,
		)

		assertEquals(
			listOf(cyrillic.stableId),
			ConnectorConversationSearchState.findMatches(messages, "кот", wholeWord = true),
		)
		assertEquals(
			listOf(umlaut.stableId),
			ConnectorConversationSearchState.findMatches(messages, "über", wholeWord = true),
		)
		assertEquals(
			emptyList<String>(),
			ConnectorConversationSearchState.findMatches(messages, "cafe", wholeWord = true),
		)
		assertEquals(
			listOf(emojiCat.stableId),
			ConnectorConversationSearchState.findMatches(messages, "cat", wholeWord = true),
		)
		assertEquals(
			listOf(regexLiteral.stableId),
			ConnectorConversationSearchState.findMatches(messages, "c.t", wholeWord = true),
		)
		assertEquals(
			listOf(cpp.stableId),
			ConnectorConversationSearchState.findMatches(messages, "c++", wholeWord = true),
		)

		val inactive = ConnectorConversationSearchState().withQuery("", messages, wholeWord = true)
		assertFalse(inactive.isActive)
		val alice = item("11", "plain").copy(sender = "Alice")
		val senderOnly = ConnectorConversationSearchState().withQuery(
			"",
			listOf(alice),
			sender = "Alice",
			wholeWord = true,
		)
		assertEquals(listOf(alice.stableId), senderOnly.matchIds)
	}

	@Test
	fun matrixFileMatchesVisibleNameOnceAndDropsOutAfterDeletion() {
		val file = item("1", "hidden body").copy(
			type = ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				fileName = "private/Report.PDF",
				mimeType = "application/pdf",
				size = 10L,
				uri = "mxc://example.org/file",
			),
		)
		val deleted = file.copy(type = ConnectorMessageType.DELETED)
		val messages = listOf(
			file,
			deleted.copy(connectorMessageId = "2"),
			file.copy(connectorMessageId = "3", text = "Report.PDF", attachment = null),
			file.copy(connectorMessageId = "4", localEchoStatus = ConnectorLocalEchoStatus.PENDING),
		)
		val state = ConnectorConversationSearchState().withQuery(".pdf", messages)
		assertEquals(listOf(file.stableId), state.matchIds)
		assertEquals(0, state.withQuery("private", messages).matchCount)
		assertEquals(0, state.withQuery("hidden", messages).matchCount)
		assertNull(state.withMessages(listOf(deleted)).selectedId)
	}

	@Test
	fun senderFilterNarrowsIdenticalMessagesAndSurvivesRefresh() {
		val alice = item("1", "same text").copy(sender = "Alice Smith")
		val bob = item("2", "same text").copy(sender = "Bob")
		val other = item("3", "different").copy(sender = "Alice Smith")
		val messages = listOf(
			alice,
			bob,
			other,
			item("4", "same text").copy(sender = "Alice Smith", isOutgoing = true),
			item("5", "same text"),
		)
		val state = ConnectorConversationSearchState().withQuery("same", messages, "aLiCe")
		assertEquals(listOf(alice.stableId), state.matchIds)
		assertNull(state.withMessages(listOf(bob)).selectedId)

		val senderOnly = state.withQuery("", messages, "Smith")
		assertEquals(listOf(alice.stableId, other.stableId), senderOnly.matchIds)
		assertEquals(other.stableId, senderOnly.next().withMessages(messages).selectedId)
	}

	@Test
	fun matchesAreCaseInsensitiveAndExcludeNonTextOrUnconfirmedRows() {
		val messages = listOf(
			item("1", "Hello World"),
			item("2", "no match here"),
			item("3", "hello again").copy(type = ConnectorMessageType.DELETED),
			item("4", "hello photo").copy(type = ConnectorMessageType.PHOTO),
			item("5", "hello pending").copy(localEchoStatus = ConnectorLocalEchoStatus.PENDING),
			item("6", "hello failed").copy(localEchoStatus = ConnectorLocalEchoStatus.FAILED),
			item("7", "hello sent").copy(localEchoStatus = ConnectorLocalEchoStatus.SENT),
		)
		val state = ConnectorConversationSearchState().withQuery("hello", messages)
		assertEquals(listOf(messages[0].stableId, messages[6].stableId), state.matchIds)
		assertEquals(messages[0].stableId, state.selectedId)
	}

	@Test
	fun telegramPhotoCaptionsAreSearchableOnlyWhenConfirmedAndNonBlank() {
		val photo = item("1", "Hello Caption").copy(
			connectorSource = ConnectorSources.TELEGRAM,
			type = ConnectorMessageType.PHOTO,
		)
		val messages = listOf(
			photo,
			photo.copy(connectorMessageId = "2", text = ""),
			photo.copy(connectorMessageId = "3", text = "  "),
			photo.copy(connectorMessageId = "4", localEchoStatus = ConnectorLocalEchoStatus.PENDING),
			photo.copy(connectorMessageId = "5", localEchoStatus = ConnectorLocalEchoStatus.FAILED),
			photo.copy(connectorMessageId = "6", type = ConnectorMessageType.FILE),
			photo.copy(connectorMessageId = "7", type = ConnectorMessageType.UNDECRYPTABLE),
		)
		assertEquals(
			listOf(photo.stableId),
			ConnectorConversationSearchState.findMatches(messages, "hELLo"),
		)
		assertEquals(emptyList<String>(), ConnectorConversationSearchState.findMatches(messages, "  "))
	}

	@Test
	fun blankQueryClearsSelectionAndUnmatchedQueryReportsNoMatches() {
		val messages = listOf(item("1", "hello"))
		val active = ConnectorConversationSearchState().withQuery("hello", messages)
		val blank = active.withQuery("", messages)
		assertEquals(false, blank.isActive)
		assertNull(blank.selectedId)

		val noMatch = ConnectorConversationSearchState().withQuery("xyz", messages)
		assertEquals(0, noMatch.matchCount)
		assertNull(noMatch.selectedId)
	}

	@Test
	fun navigationWrapsAroundInBothDirections() {
		val messages = listOf(item("1", "a"), item("2", "a"), item("3", "a"))
		val first = ConnectorConversationSearchState().withQuery("a", messages)
		assertEquals(messages[0].stableId, first.selectedId)
		assertEquals(messages[2].stableId, first.previous().selectedId)
		assertEquals(messages[1].stableId, first.previous().next().next().selectedId)
	}

	@Test
	fun refreshKeepsSelectionWhenStillMatchedAndFallsBackToFirstMatchOtherwise() {
		val messages = listOf(item("1", "a"), telegramPhoto("2", "a"))
		val selected = ConnectorConversationSearchState().withQuery("a", messages).next()
		assertEquals(messages[1].stableId, selected.selectedId)
		assertEquals(messages[1].stableId, selected.withMessages(messages.reversed()).selectedId)

		val deleted = messages[1].copy(type = ConnectorMessageType.DELETED)
		assertEquals(messages[0].stableId, selected.withMessages(listOf(messages[0], deleted)).selectedId)
	}

	@Test
	fun selectedRowIndexAccountsForDaySeparators() {
		val day = 86_400_000L
		val messages = listOf(
			item("1", "x").copy(dateMillis = day),
			item("2", "hit").copy(dateMillis = day + 1_000L),
			telegramPhoto("3", "hit").copy(dateMillis = 3 * day),
		)
		val rows = messages.toTimelineRows()
		val state = ConnectorConversationSearchState().withQuery("hit", messages)

		// Rows: sep, 1, 2, sep, 3 -- the message index would point at the wrong row.
		assertEquals(2, state.selectedRowIndex(rows))
		assertEquals(4, state.next().selectedRowIndex(rows))
		assertEquals(-1, ConnectorConversationSearchState().selectedRowIndex(rows))
		assertEquals(-1, state.selectedRowIndex(emptyList()))
	}

	@Test
	fun olderPageAddsMatchesWithoutDuplicatingOrLosingSelection() {
		val current = listOf(item("2", "current"), item("3", "hit"))
		val noMatch = ConnectorConversationSearchState().withQuery("older", current)
		val page = listOf(item("1", "older hit"), current[0], current[0])
		val merged = mergeOlderRows(page, current)
		assertEquals(listOf("1", "2", "3"), merged.map { it.connectorMessageId })
		assertEquals(merged[0].stableId, noMatch.withMessages(merged).selectedId)
		val selected = ConnectorConversationSearchState().withQuery("hit", current)
		assertEquals(current[1].stableId, selected.withMessages(merged).selectedId)
	}

	private fun telegramPhoto(id: String, text: String) = item(id, text).copy(
		connectorSource = ConnectorSources.TELEGRAM,
		type = ConnectorMessageType.PHOTO,
	)

	private fun item(id: String, text: String) = ConnectorConversationMessageItem(
		ConnectorSources.MATRIX,
		"room",
		id,
		1_000L,
		false,
		text,
		ConnectorMessageType.TEXT,
	)
}
