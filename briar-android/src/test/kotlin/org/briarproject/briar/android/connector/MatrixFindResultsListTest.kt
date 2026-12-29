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
import org.briarproject.briar.api.connector.ConnectorMessageType.TEXT
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorSources.MATRIX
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
@Config(sdk = [28], application = Application::class, qualifiers = "en-rUS")
class MatrixFindResultsListTest {
	private val room = "!room:example.org"
	private val scrolled = mutableListOf<Int>()
	private val activity = run {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
			.apply { setTheme(R.style.BriarTheme) }
	}
	private val findCount = TextView(activity)
	private val inputs = List(3) { EditText(activity) }
	private val checks = List(5) { CheckBox(activity) }

	init {
		val lm = object : LinearLayoutManager(activity) {
			override fun scrollToPosition(pos: Int) {
				scrolled += pos
			}
		}
		val btn = ImageButton(activity)
		mapOf(
			"findBar" to View(activity).apply { visibility = View.VISIBLE },
			"findQuery" to inputs[0], "findSender" to inputs[1], "findAttachmentSuffix" to inputs[2],
			"findWholeWord" to checks[0], "findMatchCase" to checks[1], "findLinksOnly" to checks[2],
			"findOutgoingOnly" to checks[3], "findAcrossLines" to checks[4], "findCount" to findCount,
			"findPrevious" to btn, "findNext" to btn, "fileButton" to btn, "attachButton" to btn,
			"composeBar" to View(activity), "composeText" to EditText(activity), "threadId" to room,
			"connector" to DisabledMatrixConnector(),
			"list" to BriarRecyclerView(activity).apply { setLayoutManager(lm) },
		).forEach { (k, v) -> setField(activity, k, v) }
		activity.bindFindResultsTrigger()
	}

	private fun msg(id: String, text: String, from: String = "Alice", at: Long = 1_700_000_000L) =
		ConnectorConversationMessageItem(MATRIX, room, id, at, false, text, TEXT, sender = from)

	private fun find(q: String = "", config: () -> Unit = {}) {
		inputs.forEachIndexed { i, e -> e.setText(if (i == 0) q else "") }
		checks.forEach { it.isChecked = false }
		setField(activity, "findDateRange", ConnectorSearchDateRange())
		config()
		callInstanceMethod<Unit>(activity, "onFindQueryChanged")
		scrolled.clear()
		ShadowToast.reset()
	}

	private fun rows(d: AlertDialog? = null) = (d ?: activity.showFindResultsDialog()!!).let { dlg ->
		(0 until dlg.listView.count).map { "${dlg.listView.adapter.getItem(it)}" }
			.also { if (d == null) dlg.dismiss() }
	}

	private fun pick(d: AlertDialog, i: Int) {
		d.listView.performItemClick(null, i, i.toLong())
	}

	private fun selected() =
		getField<ConnectorConversationSearchState>(activity, "searchState").selectedId

	private fun submit(items: List<ConnectorConversationMessageItem>, during: () -> Unit = {}) {
		activity.javaClass.declaredMethods.first { it.name == "submitMessageState" }
			.apply { isAccessible = true }
			.invoke(activity, ConnectorConversationMessageListState(items), false)
		during()
		while (getField<Boolean>(activity, "timelineDiffPending")) {
			Thread.sleep(5)
			shadowOf(Looper.getMainLooper()).idle()
		}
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
		submit(items)
		find("alpha")
		assertTrue(findCount.minHeight >= (48 * activity.resources.displayMetrics.density).toInt())
		assertTrue(findCount.isClickable)
		findCount.performClick()
		val dialog = activity.activeFindResultsDialog!!
		val you = activity.getString(R.string.you)
		val labels = rows(dialog)
		assertEquals(3, labels.size)
		assertEquals(0, dialog.listView.checkedItemPosition)
		val (h0, e0) = labels[0].split('\n')
		assertTrue(h0.contains("Alice") && h0.contains(formatDateAbsolute(activity, t1)))
		assertEquals("catalog Alpha", e0)
		val (h2, e2) = labels[2].split('\n')
		assertTrue(h2.contains(you) && h2.contains(formatDateAbsolute(activity, t2)))
		assertEquals("alpha world", e2)
		val shifted = items.drop(1)
		submit(shifted) {
			pick(dialog, 2)
			assertTrue(scrolled.isEmpty())
		}
		assertNull(activity.activeFindResultsDialog)
		val row = shifted.toTimelineRows()
			.indexOfFirst { it is ConnectorConversationRow.Message && it.rowId == items[2].stableId }
		assertEquals(items[2].stableId, selected())
		assertEquals("2/2", findCount.text.toString())
		assertEquals(row, scrolled.single())
		submit(items)
		fun only(expected: String, q: String = "", cfg: () -> Unit = {}) {
			find(q, cfg)
			assertTrue(rows().single().contains(expected))
		}
		only("Bob") { inputs[1].setText("Bob") }
		only("plan.pdf") { inputs[2].setText(".pdf") }
		only("cat alpha", "cat") { checks[0].isChecked = true }
		only("catalog Alpha", "Alpha") { checks[1].isChecked = true }
		only("https://example.org") { checks[2].isChecked = true }
		only(you) { checks[3].isChecked = true }
		find { setField(activity, "findDateRange", ConnectorSearchDateRange(d2, d2)) }
		assertEquals(2, rows().size)
		only("alpha world", "alpha world") { checks[4].isChecked = true }
		pick(activity.showFindResultsDialog()!!, 0)
		val adapter = getField<ConnectorConversationAdapter>(activity, "adapter")
		assertEquals(items[2].stableId, adapter.searchHighlight?.rowId)
		assertTrue(activity.showFindResultsDialog()!!.isShowing)
		callInstanceMethod<Unit>(activity, "closeFind")
		assertNull(activity.activeFindResultsDialog)
		assertNull(activity.showFindResultsDialog())
	}

	@Test fun handlesNoMatchesLongBidiAnchorsRemovalRoomSwitchAndNonMatrix() {
		val pad = "x".repeat(120)
		val m0 = msg("m0", "category $pad needle $pad cat", "S".repeat(60))
		val m1 = msg("m1", "مرحبا\u202E\u2067 بالعالم\nneedle \u202Dسطر", "سارة\u202Eevil")
		val m2 = msg("m2", "foo\nbar $pad$pad foo bar", "Bob")
		val m3 = msg("m3", "$pad foo\n\t  bar $pad", "Carol")
		val del = msg("m4", "needle gone").copy(type = ConnectorMessageType.DELETED)
		val edge = listOf(m0, m1, m2, m3, del)
		setField(activity, "messageState", ConnectorConversationMessageListState(edge))
		for (q in listOf("absent", "")) {
			find(q)
			assertFalse(findCount.isClickable)
			findCount.performClick()
			assertNull(activity.activeFindResultsDialog)
		}
		fun bounded(text: String) = text.codePointCount(0, text.length) <= 84
		fun excerpt(q: String, cfg: () -> Unit = {}): String {
			find(q, cfg)
			return rows().single().substringAfter('\n').also { assertTrue(bounded(it)) }
		}
		val whole = excerpt("cat") { checks[0].isChecked = true }
		assertTrue(whole.startsWith("…") && whole.endsWith(" cat") && "category" !in whole)
		val same = excerpt("foo bar")
		assertTrue(same.startsWith("…") && same.endsWith(" foo bar"))
		find("foo bar") { checks[4].isChecked = true }
		val across = rows().map { it.substringAfter('\n') }
		assertEquals(2, across.size)
		assertTrue(across[0].startsWith("foo bar "))
		assertTrue(bounded(across[1]) && across[1].startsWith("…") && across[1].endsWith("…"))
		assertTrue("foo bar" in across[1])
		val tg = object : ReadOnlyConnector by DisabledMatrixConnector() {
			override val source = ConnectorSources.TELEGRAM
		}
		setField(activity, "connector", tg)
		callInstanceMethod<Unit>(activity, "updateFindUi")
		assertFalse(findCount.isClickable)
		assertNull(activity.showFindResultsDialog())
		setField(activity, "connector", DisabledMatrixConnector())
		find("needle")
		val dialog = activity.showFindResultsDialog()!!
		val labels = rows(dialog)
		assertEquals(2, labels.size)
		val (header, excerpt) = labels[0].split('\n')
		assertTrue(bounded(excerpt) && excerpt.startsWith("…") && excerpt.endsWith("…"))
		assertTrue(excerpt.contains("needle") && header.contains("S".repeat(39) + "…"))
		val bidi = labels[1]
		assertTrue(bidi.contains("سارة") && bidi.contains("مرحبا") && bidi.split('\n').size == 2)
		assertTrue(listOf('\u202E', '\u202D', '\u2067', '\u2066', '\r').none { it in bidi })
		fun assertStale(toast: String? = null) {
			assertEquals(m0.stableId, selected())
			assertTrue(scrolled.isEmpty())
			assertEquals(toast, ShadowToast.getTextOfLatestToast())
		}
		setField(activity, "threadId", "!other:example.org")
		pick(dialog, 1)
		assertStale()
		setField(activity, "threadId", room)
		val stale = activity.showFindResultsDialog()!!
		submit(listOf(m0, m1.copy(type = ConnectorMessageType.DELETED)))
		scrolled.clear()
		pick(stale, 1)
		assertStale(activity.getString(R.string.connector_conversation_find_result_missing))
		assertTrue(activity.showFindResultsDialog()!!.isShowing)
		submit(listOf(m0.copy(type = ConnectorMessageType.DELETED)))
		assertNull(activity.activeFindResultsDialog)
	}
}
