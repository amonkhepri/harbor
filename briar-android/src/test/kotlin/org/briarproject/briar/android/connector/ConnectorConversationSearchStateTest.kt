package org.briarproject.briar.android.connector

import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ConnectorConversationSearchStateTest {

	@Test
	fun dateRangeAppliesInclusiveLocalBoundsAcrossDstTransitionsAndResetsToAllMatches() {
		val ny = TimeZone.getTimeZone("America/New_York")
		fun nyMsg(id: String, month: Int, day: Int, end: Boolean) = item(id, "standup").copy(
			dateMillis = Calendar.getInstance(ny).apply {
				clear()
				set(2025, month, day, if (end) 23 else 0, if (end) 59 else 0, if (end) 59 else 0)
				set(Calendar.MILLISECOND, if (end) 999 else 0)
			}.timeInMillis,
		)
		fun find(msgs: List<ConnectorConversationMessageItem>, r: ConnectorSearchDateRange) =
			ConnectorConversationSearchState().withQuery("standup", msgs, dateRange = r, timeZone = ny)

		// Spring-forward (23h day) and fall-back (25h day) endpoints in America/New_York.
		val spring = listOf(
			nyMsg("1", Calendar.MARCH, 8, end = true),
			nyMsg("2", Calendar.MARCH, 9, end = false),
			nyMsg("3", Calendar.MARCH, 9, end = true),
			nyMsg("4", Calendar.MARCH, 10, end = false),
			nyMsg("5", Calendar.MARCH, 10, end = true),
			nyMsg("6", Calendar.MARCH, 11, end = false),
			item("7", "standup").copy(dateMillis = 0L),
		)
		val mar9 = ConnectorSearchDate(2025, Calendar.MARCH, 9)
		val mar10 = ConnectorSearchDate(2025, Calendar.MARCH, 10)
		val all = find(spring, ConnectorSearchDateRange())
		assertFalse(all.dateRange.isActive)
		assertEquals(spring.map { it.stableId }, all.matchIds)

		val dstDay = find(spring, ConnectorSearchDateRange(mar9, mar9))
		assertTrue(dstDay.dateRange.isActive)
		assertEquals(listOf(spring[1].stableId, spring[2].stableId), dstDay.matchIds)

		val acrossDst = find(spring, ConnectorSearchDateRange(mar9, mar10))
		assertEquals(spring.subList(1, 5).map { it.stableId }, acrossDst.matchIds)

		val reset = acrossDst.withoutDateRange(spring, timeZone = ny)
		assertFalse(reset.dateRange.isActive)
		assertEquals(spring.map { it.stableId }, reset.matchIds)
		assertEquals(spring[0].stableId, reset.selectedId)

		val fall = listOf(
			nyMsg("f1", Calendar.NOVEMBER, 1, end = true),
			nyMsg("f2", Calendar.NOVEMBER, 2, end = false),
			nyMsg("f3", Calendar.NOVEMBER, 2, end = true),
			nyMsg("f4", Calendar.NOVEMBER, 3, end = false),
		)
		val nov2 = ConnectorSearchDate(2025, Calendar.NOVEMBER, 2)
		val fallState = find(fall, ConnectorSearchDateRange(nov2, nov2))
		assertEquals(listOf(fall[1].stableId, fall[2].stableId), fallState.matchIds)
		assertEquals(fall.map { it.stableId }, fallState.withoutDateRange(fall, timeZone = ny).matchIds)
	}

	@Test
	fun dateRangeSupportsOpenEndedDateOnlyInvertedAndRefresh() {
		val utc = TimeZone.getTimeZone("UTC")
		val d1 = ConnectorSearchDate(2025, Calendar.MAY, 1)
		val d2 = ConnectorSearchDate(2025, Calendar.MAY, 2)
		val d3 = ConnectorSearchDate(2025, Calendar.MAY, 3)
		val msgs = listOf(
			item("1", "alpha").copy(sender = "Alice", dateMillis = d1.toDayStartMillis(utc)),
			item("2", "beta").copy(sender = "Alice", dateMillis = d2.toDayStartMillis(utc)),
			item("3", "alpha").copy(sender = "Bob", dateMillis = d3.toDayStartMillis(utc)),
		)
		fun find(q: String, r: ConnectorSearchDateRange, sender: String = "") =
			ConnectorConversationSearchState().withQuery(q, msgs, sender, dateRange = r, timeZone = utc)

		val fromD2 = find("", ConnectorSearchDateRange(start = d2))
		assertTrue(fromD2.isActive)
		assertEquals(listOf(msgs[1].stableId, msgs[2].stableId), fromD2.matchIds)
		assertFalse(fromD2.withoutDateRange(msgs, utc).isActive)

		val untilD2 = find("", ConnectorSearchDateRange(end = d2))
		assertEquals(listOf(msgs[0].stableId, msgs[1].stableId), untilD2.matchIds)

		val inverted = find("alpha", ConnectorSearchDateRange(d3, d1))
		assertEquals(emptyList<String>(), inverted.matchIds)
		assertEquals(
			ConnectorSearchDateRange(d3, d3),
			ConnectorSearchDateRange(d1, d2).withBound(d3, false),
		)
		assertEquals(
			ConnectorSearchDateRange(d1, d1),
			ConnectorSearchDateRange(d2, d3).withBound(d1, true),
		)

		val range = ConnectorSearchDateRange(d2, d3)
		assertEquals(range, ConnectorSearchDateRange.fromStateArray(range.toStateArray()))
		val combined = find("", range, sender = "Alice")
		val added = item("4", "gamma").copy(sender = "Alice", dateMillis = d3.toDayStartMillis(utc))
		val refreshed = combined.withMessages(msgs + added, timeZone = utc)
		assertEquals(listOf(msgs[1].stableId, added.stableId), refreshed.matchIds)
		assertEquals(msgs[1].stableId, refreshed.selectedId)
	}

	@Test
	fun linksOnlyIsolatesClickableWebLinksBesidePunctuationAndExcludesLookalikesAndDeletedRows() {
		val wrappedHttps = item("1", "Check (https://example.org/docs)!")
		val trailingPeriod = item("2", "See https://example.com.")
		val wikiParens = item("3", "Read https://en.wikipedia.org/wiki/Foo_(bar), ok?")
		val uppercaseHttp = item("4", "HTTP://EXAMPLE.NET/path?a=1")
		val sentEcho = item("5", "https://sent.example.org").copy(
			localEchoStatus = ConnectorLocalEchoStatus.SENT,
		)
		val standaloneWww = item("7", "www.example.org/docs")
		val messages = listOf(
			wrappedHttps,
			trailingPeriod,
			wikiParens,
			uppercaseHttp,
			sentEcho,
			item("6", "plain example.org without scheme"),
			standaloneWww,
			item("8", "https://"),
			item("9", "https://."),
			item("10", "javascript:alert(1)"),
			item("11", "matrix:r/room:example.org"),
			item("12", "ftp://example.org/file"),
			item("13", "user@example.org and @alice:example.org"),
			item("14", "https://deleted.example.org").copy(type = ConnectorMessageType.DELETED),
			item("15", "https://file.example.org").copy(
				type = ConnectorMessageType.FILE,
				attachment = ConnectorAttachmentMetadata(
					fileName = "report.pdf",
					mimeType = "application/pdf",
					size = 10L,
					uri = "mxc://example.org/file",
				),
			),
			telegramPhoto("16", "https://photo.example.org"),
			item("17", "https://undecryptable.example.org").copy(
				type = ConnectorMessageType.UNDECRYPTABLE,
			),
			item("18", "https://pending.example.org").copy(
				localEchoStatus = ConnectorLocalEchoStatus.PENDING,
			),
			item("19", "https://failed.example.org").copy(
				localEchoStatus = ConnectorLocalEchoStatus.FAILED,
			),
		)

		val defaultState = ConnectorConversationSearchState().withQuery("example", messages)
		assertFalse(defaultState.linksOnly)
		assertTrue(defaultState.matchIds.contains(item("6", "").stableId))

		val linksState = ConnectorConversationSearchState().withQuery(
			"",
			messages,
			linksOnly = true,
		)
		assertTrue(linksState.isActive)
		assertTrue(linksState.linksOnly)
		assertEquals(
			listOf(
				wrappedHttps.stableId,
				trailingPeriod.stableId,
				wikiParens.stableId,
				uppercaseHttp.stableId,
				sentEcho.stableId,
				standaloneWww.stableId,
			),
			linksState.matchIds,
		)
		assertEquals(wrappedHttps.stableId, linksState.selectedId)

		val cleared = linksState.withQuery("", messages, linksOnly = false)
		assertFalse(cleared.isActive)
		assertFalse(cleared.linksOnly)
		assertNull(cleared.selectedId)
	}

	@Test
	fun linksOnlyCombinesWithQuerySenderWholeWordAndSurvivesRefreshAndRedaction() {
		val aliceDocLink = item("1", "See (https://example.org/doc)!").copy(sender = "Alice")
		val aliceDocsLink = item("2", "See (https://example.org/docs)!").copy(sender = "Alice")
		val alicePlainDoc = item("3", "See doc at example.org").copy(sender = "Alice")
		val bobDocLink = item("4", "See https://example.org/doc.").copy(sender = "Bob")
		val messages = listOf(aliceDocLink, aliceDocsLink, alicePlainDoc, bobDocLink)

		val combined = ConnectorConversationSearchState().withQuery(
			"doc",
			messages,
			sender = "alice",
			wholeWord = true,
			linksOnly = true,
		)
		assertEquals(listOf(aliceDocLink.stableId), combined.matchIds)

		val allLinks = ConnectorConversationSearchState().withQuery("", messages, linksOnly = true)
		val onSecond = allLinks.next()
		assertEquals(aliceDocsLink.stableId, onSecond.selectedId)

		val addedLink = item("5", "New: https://new.example.org!").copy(sender = "Carol")
		val addedLookalike = item("6", "new.example.org").copy(sender = "Carol")
		val refreshed = onSecond.withMessages(messages + addedLink + addedLookalike)
		assertEquals(
			listOf(
				aliceDocLink.stableId,
				aliceDocsLink.stableId,
				bobDocLink.stableId,
				addedLink.stableId,
			),
			refreshed.matchIds,
		)
		assertEquals(aliceDocsLink.stableId, refreshed.selectedId)

		val afterRedactionAndEdit = refreshed.withMessages(
			listOf(
				aliceDocLink.copy(text = "See example.org"),
				aliceDocsLink.copy(type = ConnectorMessageType.DELETED),
				bobDocLink,
				addedLink,
			),
		)
		assertEquals(
			listOf(bobDocLink.stableId, addedLink.stableId),
			afterRedactionAndEdit.matchIds,
		)
		assertEquals(bobDocLink.stableId, afterRedactionAndEdit.selectedId)
	}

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
	fun matchCaseSurvivesRefreshAndDateReset() {
		val upper = item("1", "ABC")
		val lower = item("2", "abc")
		val state = ConnectorConversationSearchState().withQuery(
			"ABC",
			listOf(upper, lower),
			matchCase = true,
		)

		val later = item("3", "ABC again")
		val messages = listOf(upper, lower, later)
		val expected = listOf(upper.stableId, later.stableId)
		assertEquals(expected, state.withMessages(messages).matchIds)
		assertEquals(expected, state.withoutDateRange(messages).matchIds)
	}

	@Test
	fun attachmentExtensionSurvivesRefreshAndDateResetAndIgnoresBareDot() {
		fun file(id: String, fileName: String) = item(id, "").copy(
			type = ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				fileName = fileName,
				mimeType = null,
				size = null,
				uri = "mxc://example.org/$id",
			),
		)
		val report = file("1", "report.pdf")
		val archive = file("2", "report.pdf.zip")
		val state = ConnectorConversationSearchState().withQuery(
			"",
			listOf(report, archive),
			attachmentSuffix = " .PDF ",
		)

		val later = file("3", "later.Pdf")
		val messages = listOf(report, archive, later, item("4", "notes.pdf"))
		val expected = listOf(report.stableId, later.stableId)
		assertEquals(expected, state.withMessages(messages).matchIds)
		assertEquals(expected, state.withoutDateRange(messages).matchIds)
		assertEquals(false, state.withQuery("", messages, attachmentSuffix = ".").isActive)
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
	fun wrapsOnlyWhenAStepPassesAnEndOfSeveralMatches() {
		val messages = listOf(item("1", "a"), item("2", "a"), item("3", "a b"))
		val first = ConnectorConversationSearchState().withQuery("a", messages)
		assertFalse(first.wraps(forward = true))
		assertTrue(first.wraps(forward = false))
		assertFalse(first.next().wraps(forward = true))
		assertFalse(first.next().wraps(forward = false))
		assertTrue(first.next().next().wraps(forward = true))
		assertFalse(first.next().next().wraps(forward = false))
		for (query in listOf("b", "absent")) {
			val state = ConnectorConversationSearchState().withQuery(query, messages)
			assertFalse(state.wraps(forward = true))
			assertFalse(state.wraps(forward = false))
		}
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

	@Test
	fun acrossLinesKeepsWordBoundariesCaseAndOffsetsThroughRefresh() {
		val rows = listOf(item("1", "Prerelease notes, then Release\u00a0\r\n\tNotes."))
		fun find(query: String, wholeWord: Boolean = false, matchCase: Boolean = false) =
			ConnectorConversationSearchState().withQuery(
				query,
				rows,
				wholeWord = wholeWord,
				matchCase = matchCase,
				acrossLines = true,
			)
		fun marked(state: ConnectorConversationSearchState, text: String) =
			state.highlight(rows)?.let { text.substring(it.range) }

		val text = rows.single().text
		assertEquals("release notes", marked(find("release  notes"), text))
		assertEquals("Release\u00a0\r\n\tNotes", marked(find(" release notes ", true), text))
		assertEquals(1, find("Release Notes", matchCase = true).matchCount)
		assertEquals(0, find("RELEASE NOTES", matchCase = true).matchCount)
		assertEquals(0, find("release note", wholeWord = true).matchCount)

		val edited = listOf(rows.single().copy(text = "new release\nnotes"))
		val refreshed = find("release notes").withMessages(edited)
		assertEquals(4..16, refreshed.highlight(edited)?.range)
		assertNull(ConnectorConversationSearchState().withQuery("notes", rows).highlight(rows))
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
