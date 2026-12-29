package org.briarproject.briar.android.connector

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.util.UiUtils.formatDateAbsolute
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.matrix.DisabledMatrixConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers.callInstanceMethod
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixFindResultsListTest {
	private val room = "!room:example.org"
	private val scrolled = mutableListOf<Int>()
	private val activity = run {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
	}
	private val findBar = View(activity).apply { visibility = View.VISIBLE }
	private val findCount = TextView(activity)
	private val inputs = List(3) { EditText(activity) }
	private val checks = List(5) { CheckBox(activity) }

	init {
		val lm = object : LinearLayoutManager(activity) {
			override fun scrollToPosition(pos: Int) {
				scrolled.add(pos)
				super.scrollToPosition(pos)
			}
		}
		val btn = ImageButton(activity)
		activity.setTheme(R.style.BriarTheme)
		arrayOf(
			"findBar" to findBar, "findQuery" to inputs[0], "findSender" to inputs[1],
			"findAttachmentSuffix" to inputs[2], "findWholeWord" to checks[0], "findMatchCase" to checks[1],
			"findLinksOnly" to checks[2], "findOutgoingOnly" to checks[3], "findAcrossLines" to checks[4],
			"findCount" to findCount, "findPrevious" to btn, "findNext" to btn, "fileButton" to btn,
			"attachButton" to btn, "composeBar" to View(activity), "composeText" to EditText(activity),
			"layoutManager" to lm, "list" to BriarRecyclerView(activity).apply { setLayoutManager(lm) },
			"connector" to DisabledMatrixConnector(), "threadId" to room,
		).forEach { (k, v) -> setField(activity, k, v) }
		activity.bindFindResultsTrigger()
	}

	private fun msg(
		id: String,
		text: String,
		from: String = "Alice",
		time: Long = 1_700_000_000_000L,
	) = ConnectorConversationMessageItem(
		ConnectorSources.MATRIX,
		room,
		id,
		time,
		false,
		text,
		ConnectorMessageType.TEXT,
		sender = from,
	)

	private fun find(q: String = "", config: () -> Unit = {}) {
		inputs.forEach { it.setText("") }
		checks.forEach { it.isChecked = false }
		setField(activity, "findDateRange", ConnectorSearchDateRange())
		inputs[0].setText(q)
		config()
		callInstanceMethod<Unit>(activity, "onFindQueryChanged")
		scrolled.clear()
		ShadowToast.reset()
	}

	private fun rows(d: AlertDialog) =
		(0 until d.listView.count).map { d.listView.adapter.getItem(it).toString() }

	private fun pick(d: AlertDialog, i: Int) {
		d.listView.performItemClick(null, i, i.toLong())
		shadowOf(Looper.getMainLooper()).idle()
	}

	private fun selected() =
		getField<ConnectorConversationSearchState>(activity, "searchState").selectedId

	private fun submit(items: List<ConnectorConversationMessageItem>) {
		val m = activity.javaClass.declaredMethods.first { it.name == "submitMessageState" }
		m.isAccessible = true
		m.invoke(activity, ConnectorConversationMessageListState(items), false)
		while (getField<Boolean>(activity, "timelineDiffPending")) {
			Thread.sleep(5)
			shadowOf(Looper.getMainLooper()).idle()
		}
		scrolled.clear()
	}

	@Test fun listsMatchesAndSelectsRowAcrossAllFilters() {
		val d2 = ConnectorSearchDate(2025, 0, 12)
		val t1 = ConnectorSearchDate(2025, 0, 10).toDayStartMillis() + 3_600_000L
		val t2 = d2.toDayStartMillis() + 3_600_000L
		val pdf = ConnectorAttachmentMetadata("plan.pdf", "application/pdf", 12L, "mxc://e/m3")
		val items = listOf(
			msg("m0", "catalog Alpha", "Alice", t1),
			msg("m1", "cat alpha https://example.org", "Bob", t1),
			msg("m2", "alpha\nworld", "Me", t2).copy(isOutgoing = true),
			msg("m3", "", "Carol", t2).copy(type = ConnectorMessageType.FILE, attachment = pdf),
		)
		setField(activity, "messageState", ConnectorConversationMessageListState(items))
		find("alpha")
		assertTrue(findCount.isClickable)
		findCount.performClick()
		val dialog = activity.activeFindResultsDialog!!
		val you = activity.getString(R.string.you)
		val labels = rows(dialog)
		assertEquals(3, labels.size)
		assertEquals(0, dialog.listView.checkedItemPosition)
		assertTrue(labels[0].contains("Alice") && labels[0].contains(formatDateAbsolute(activity, t1)))
		assertTrue(labels[0].endsWith("\ncatalog Alpha"))
		assertTrue(labels[2].contains(you) && labels[2].endsWith("\nalpha world"))
		pick(dialog, 2)
		assertNull(activity.activeFindResultsDialog)
		val row = items.toTimelineRows()
			.indexOfFirst { it is ConnectorConversationRow.Message && it.rowId == items[2].stableId }
		assertEquals(items[2].stableId, selected())
		assertEquals("3/3", findCount.text.toString())
		assertEquals(row, scrolled.last())
		fun only(s: String) = activity.showFindResultsDialog()!!.let {
			assertTrue(rows(it).single().contains(s))
			it.dismiss()
		}
		find { inputs[1].setText("Bob") }.also { only("Bob") }
		find { inputs[2].setText(".pdf") }.also { only("plan.pdf") }
		find("cat") { checks[0].isChecked = true }.also { only("cat alpha") }
		find("Alpha") { checks[1].isChecked = true }.also { only("catalog Alpha") }
		find { checks[2].isChecked = true }.also { only("https://example.org") }
		find { checks[3].isChecked = true }.also { only(you) }
		find { setField(activity, "findDateRange", ConnectorSearchDateRange(d2, d2)) }
		activity.showFindResultsDialog()!!.also { assertEquals(2, it.listView.count) }.dismiss()
		find("alpha world") { checks[4].isChecked = true }
		val across = activity.showFindResultsDialog()!!
		assertTrue(rows(across).single().contains("alpha world"))
		pick(across, 0)
		val hl = getField<ConnectorConversationAdapter>(activity, "adapter").searchHighlight
		assertEquals(items[2].stableId, hl?.rowId)
	}

	@Test fun handlesNoMatchesLongBidiDeletedRemovalAndRoomSwitch() {
		val m0 = msg("m0", "a".repeat(120) + " needle " + "b".repeat(120), "S".repeat(60))
		val m1 = msg("m1", "مرحبا\u202E\u2067 بالعالم\nneedle \u202Dسطر", "سارة\u202Eevil")
		val del = msg("m2", "needle gone", "Carol").copy(type = ConnectorMessageType.DELETED)
		setField(activity, "messageState", ConnectorConversationMessageListState(listOf(m0, m1, del)))
		for (q in listOf("absent", "")) {
			find(q)
			assertFalse(findCount.isClickable)
			findCount.performClick()
			assertNull(activity.activeFindResultsDialog)
		}
		find("needle")
		val dialog = activity.showFindResultsDialog()!!
		val labels = rows(dialog)
		assertEquals(2, labels.size)
		val (header, excerpt) = labels[0].split('\n')
		assertTrue(excerpt.contains("needle") && excerpt.startsWith("…") && excerpt.endsWith("…"))
		assertTrue(excerpt.codePointCount(0, excerpt.length) <= 84)
		assertTrue(header.contains("S".repeat(39) + "…"))
		val bidi = labels[1]
		assertTrue(bidi.contains("سارة") && bidi.contains("مرحبا") && bidi.split('\n').size == 2)
		for (c in listOf('\u202E', '\u202D', '\u2067', '\u2066', '\r')) assertFalse(bidi.contains(c))
		submit(listOf(m0, m1.copy(type = ConnectorMessageType.DELETED)))
		pick(dialog, 1)
		assertEquals(m0.stableId, selected())
		assertTrue(scrolled.isEmpty())
		val missing = activity.getString(R.string.connector_conversation_find_result_missing)
		assertEquals(missing, ShadowToast.getTextOfLatestToast())
		assertTrue(activity.showFindResultsDialog()!!.isShowing)
		submit(listOf(m0.copy(type = ConnectorMessageType.DELETED)))
		assertNull(activity.activeFindResultsDialog)
		setField(activity, "messageState", ConnectorConversationMessageListState(listOf(m0, m1)))
		find("needle")
		assertTrue(activity.showFindResultsDialog()!!.isShowing)
		callInstanceMethod<Unit>(activity, "closeFind")
		assertNull(activity.activeFindResultsDialog)
		assertNull(activity.showFindResultsDialog())
		findBar.visibility = View.VISIBLE
		find("needle")
		val switched = activity.showFindResultsDialog()!!
		setField(activity, "threadId", "!other:example.org")
		pick(switched, 1)
		assertEquals(m0.stableId, selected())
		assertTrue(scrolled.isEmpty())
		assertNull(ShadowToast.getTextOfLatestToast())
		setField(activity, "threadId", room)
		val tg = object : ReadOnlyConnector by DisabledMatrixConnector() {
			override val source = ConnectorSources.TELEGRAM
		}
		setField(activity, "connector", tg)
		callInstanceMethod<Unit>(activity, "updateFindUi")
		assertFalse(findCount.isClickable)
		assertNull(activity.showFindResultsDialog())
	}

	@Test fun anchorsLongExcerptOnActualSearchMatch() {
		val wholeWordMsg = msg("m0", "category " + "x".repeat(200) + " cat", "Alice")
		val sameLineMsg = msg("m1", "foo\nbar " + "x".repeat(200) + " foo bar", "Bob")
		val acrossLinesMsg = msg("m2", "x".repeat(120) + " foo\n\t  bar " + "y".repeat(120), "Carol")
		setField(
			activity,
			"messageState",
			ConnectorConversationMessageListState(listOf(wholeWordMsg, sameLineMsg, acrossLinesMsg)),
		)
		find("cat") { checks[0].isChecked = true }
		val wholeWordExcerpt = activity.showFindResultsDialog()!!.let { dialog ->
			val text = rows(dialog).single().substringAfter('\n')
			dialog.dismiss()
			text
		}
		assertTrue(wholeWordExcerpt.startsWith("…") && wholeWordExcerpt.endsWith(" cat"))
		assertFalse(wholeWordExcerpt.contains("category"))
		assertTrue(wholeWordExcerpt.codePointCount(0, wholeWordExcerpt.length) <= 84)

		find("foo bar")
		val sameLineExcerpt = activity.showFindResultsDialog()!!.let { dialog ->
			val text = rows(dialog).single().substringAfter('\n')
			dialog.dismiss()
			text
		}
		assertTrue(sameLineExcerpt.startsWith("…") && sameLineExcerpt.endsWith(" foo bar"))
		assertTrue(sameLineExcerpt.codePointCount(0, sameLineExcerpt.length) <= 84)

		find("foo bar") { checks[4].isChecked = true }
		val acrossLinesExcerpts = activity.showFindResultsDialog()!!.let { dialog ->
			val texts = rows(dialog).map { it.substringAfter('\n') }
			dialog.dismiss()
			texts
		}
		assertEquals(2, acrossLinesExcerpts.size)
		assertTrue(acrossLinesExcerpts[0].startsWith("foo bar "))
		assertTrue(
			acrossLinesExcerpts[1].startsWith("…") &&
				acrossLinesExcerpts[1].endsWith("…") &&
				acrossLinesExcerpts[1].contains("foo bar"),
		)
		assertTrue(acrossLinesExcerpts[1].codePointCount(0, acrossLinesExcerpts[1].length) <= 84)
	}
}
