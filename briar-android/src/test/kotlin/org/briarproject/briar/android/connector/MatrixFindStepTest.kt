package org.briarproject.briar.android.connector

import android.app.Application
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorOlderMessageLoader
import org.briarproject.briar.api.connector.ConnectorOlderMessageReadResult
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers.callInstanceMethod
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixFindStepTest {

	private var olderLoadCalls = 0
	private val scrolledTo = mutableListOf<Int>()
	private val activity = run {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
	}
	private val findBar = View(activity).apply { visibility = View.VISIBLE }
	private val findQuery = EditText(activity)
	private val findCount = TextView(activity)
	private val list = BriarRecyclerView(activity).apply {
		setLayoutManager(
			object : LinearLayoutManager(activity) {
				override fun scrollToPosition(position: Int) {
					scrolledTo.add(position)
					super.scrollToPosition(position)
				}
			},
		)
	}
	private val messages = listOf("alpha one", "beta only", "alpha two", "alpha three").mapIndexed {
			i,
			text,
		->
		ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"m$i",
			(i + 1) * 1_000L,
			false,
			text,
			ConnectorMessageType.TEXT,
		)
	}

	init {
		val connector = object :
			ReadOnlyConnector by DisabledMatrixConnector(),
			ConnectorOlderMessageLoader {
			override fun loadOlderMessages(t: String, b: String, l: Int): ConnectorOlderMessageReadResult {
				olderLoadCalls++
				return ConnectorOlderMessageReadResult.Success(emptyList(), reachedStart = true)
			}
		}
		activity.setTheme(R.style.BriarTheme)
		setField(activity, "findBar", findBar)
		setField(activity, "findQuery", findQuery)
		setField(activity, "findCount", findCount)
		setField(activity, "findPrevious", ImageButton(activity))
		setField(activity, "findNext", ImageButton(activity))
		setField(activity, "list", list)
		setField(activity, "connector", connector)
		setField(activity, "threadId", "!room:example.org")
		setField(activity, "messageState", ConnectorConversationMessageListState(messages = messages))
	}

	private fun selectedId(): String? =
		getField<ConnectorConversationSearchState>(activity, "searchState").selectedId

	private fun search(query: String) {
		findQuery.setText(query)
		callInstanceMethod<Unit>(activity, "onFindQueryChanged")
		scrolledTo.clear()
		ShadowToast.reset()
	}

	private fun press(meta: Int = 0, action: Int = KeyEvent.ACTION_DOWN, repeat: Int = 0): Boolean =
		activity.dispatchKeyEvent(KeyEvent(0L, 0L, action, KeyEvent.KEYCODE_F3, repeat, meta))

	private fun step(meta: Int = 0) {
		assertTrue(press(meta = meta))
		assertTrue(press(meta = meta, action = KeyEvent.ACTION_UP))
	}

	@Test fun stepsForwardBackwardAndWrapsWithNotice() {
		search("alpha")
		val rows = messages.toTimelineRows()
		fun assertStep(meta: Int, messageIndex: Int, countText: String, wrapRes: Int? = null) {
			ShadowToast.reset()
			step(meta)
			val id = messages[messageIndex].stableId
			val row = rows.indexOfFirst { it is ConnectorConversationRow.Message && it.rowId == id }
			assertEquals(id, selectedId())
			assertEquals(countText, findCount.text.toString())
			assertEquals(row, scrolledTo.last())
			assertEquals(wrapRes?.let(activity::getString), ShadowToast.getTextOfLatestToast())
		}

		assertEquals(messages[0].stableId, selectedId())
		assertStep(0, 2, "2/3")
		assertStep(0, 3, "3/3")
		assertStep(0, 0, "1/3", R.string.connector_find_wrapped_to_first)
		assertStep(KeyEvent.META_SHIFT_LEFT_ON, 3, "3/3", R.string.connector_find_wrapped_to_last)
		assertStep(KeyEvent.META_SHIFT_ON, 2, "2/3")
		assertEquals("alpha", findQuery.text.toString())
		assertEquals(0, olderLoadCalls)
	}

	@Test fun heldF3AndShiftF3StepOncePerPress() {
		search("alpha")
		assertTrue(press())
		assertTrue(press(repeat = 1))
		assertTrue(press(meta = KeyEvent.META_SHIFT_ON, repeat = 2))
		assertTrue(press(action = KeyEvent.ACTION_UP))
		assertEquals(messages[2].stableId, selectedId())

		assertTrue(press(meta = KeyEvent.META_SHIFT_ON))
		assertTrue(press(meta = KeyEvent.META_SHIFT_ON, repeat = 1))
		assertTrue(press(repeat = 2))
		assertTrue(press(action = KeyEvent.ACTION_UP))
		assertEquals(messages[0].stableId, selectedId())
		assertNull(ShadowToast.getTextOfLatestToast())
	}

	@Test fun zeroMatchesAndEmptyQueryConsumeWithoutWrapOrScroll() {
		val noMatches = activity.getString(R.string.connector_conversation_find_no_matches)
		for ((query, expectedCount) in listOf("absent" to noMatches, "" to "")) {
			search(query)
			step()
			step(KeyEvent.META_SHIFT_ON)
			assertNull(selectedId())
			assertEquals(expectedCount, findCount.text.toString())
			assertEquals(query, findQuery.text.toString())
			assertTrue(scrolledTo.isEmpty())
			assertNull(ShadowToast.getTextOfLatestToast())
		}
		assertEquals(0, olderLoadCalls)
	}

	@Test fun closedBarAndOtherModifiersPassThrough() {
		search("alpha")
		val ignored = listOf(
			KeyEvent.META_CTRL_ON,
			KeyEvent.META_ALT_ON,
			KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON,
		)
		for (meta in ignored) {
			assertFalse(press(meta = meta))
			assertFalse(press(meta = meta, action = KeyEvent.ACTION_UP))
		}
		assertEquals(messages[0].stableId, selectedId())

		findBar.visibility = View.GONE
		for (meta in listOf(0, KeyEvent.META_SHIFT_ON)) {
			assertFalse(press(meta = meta))
			assertFalse(press(meta = meta, repeat = 1))
			assertFalse(press(meta = meta, action = KeyEvent.ACTION_UP))
		}
		assertEquals(View.GONE, findBar.visibility)
		assertEquals(messages[0].stableId, selectedId())
		assertTrue(scrolledTo.isEmpty())
		assertNull(ShadowToast.getTextOfLatestToast())
	}
}
