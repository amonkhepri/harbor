package org.briarproject.briar.android.connector

import android.app.Application
import android.content.DialogInterface
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorForwardTargetPicker.ForwardFilters
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixBrowseForwardDestinationsAlphabeticallyTest {

	private val rooms = listOf(
		room("!z:a.org", "beta"),
		room("!twin2:a.org", "Twin"),
		room("!c:a.org", "Alpha"),
		room("!twin1:a.org", "Twin"),
	)
	private var selected: ConnectorThread? = null

	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
	}

	@Test
	fun snapshotOrderIsDefaultAndNameOrderBreaksTiesByRoomId() {
		val picker = show()
		val snapshotOrder = listOf("beta", "Twin (!twin2:a.org)", "Alpha", "Twin (!twin1:a.org)")
		assertEquals(snapshotOrder, rows(picker))

		sortToggle(picker).performClick()
		assertEquals(
			listOf("Alpha", "beta", "Twin (!twin1:a.org)", "Twin (!twin2:a.org)"),
			rows(picker),
		)
		assertTrue(ConnectorForwardTargetPicker.currentFilters(picker)!!.sortByName)

		sortToggle(picker).performClick()
		assertEquals(snapshotOrder, rows(picker))
	}

	@Test
	fun filteredSortedRowConfirmsTheShownRoomId() {
		val picker = show(ForwardFilters(sortByName = true))
		picker.findViewById<EditText>(android.R.id.input)!!.setText("twin")
		assertEquals(listOf("Twin (!twin1:a.org)", "Twin (!twin2:a.org)"), rows(picker))
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		assertEquals("!twin1:a.org", selected!!.threadId)

		var confirmed = false
		val confirm = ConnectorForwardTargetPicker.showConfirmDialog(
			activity(),
			selected!!,
			onConfirm = { confirmed = true },
		)
		ShadowLooper.idleMainLooper()
		assertEquals(confirm, ShadowDialog.getLatestDialog())
		val message = confirm.findViewById<TextView>(android.R.id.message)!!.text.toString()
		assertTrue(message, message.contains("Twin (!twin1:a.org)"))
		confirm.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		ShadowLooper.idleMainLooper()
		assertTrue(confirmed)
	}

	@Test
	fun clearKeepsTheChosenOrder() {
		val picker = show(ForwardFilters(query = "a", sortByName = true))
		picker.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
		ShadowLooper.idleMainLooper()
		assertEquals(
			ForwardFilters(sortByName = true),
			ConnectorForwardTargetPicker.currentFilters(picker),
		)
		assertEquals("Alpha", rows(picker).first())
	}

	private fun sortToggle(picker: AlertDialog) =
		picker.findViewById<CheckBox>(R.id.connectorForwardSortByName)!!

	private fun rows(picker: AlertDialog): List<String> {
		val adapter = picker.findViewById<ListView>(android.R.id.list)!!.adapter
		return (0 until adapter.count).map { adapter.getItem(it) as String }
	}

	private fun activity() = Robolectric.buildActivity(ConnectorConversationActivity::class.java)
		.get()
		.apply { setTheme(R.style.BriarTheme) }

	private fun show(filters: ForwardFilters = ForwardFilters()): AlertDialog =
		ConnectorForwardTargetPicker
			.showTargetPickerDialog(activity(), rooms, { selected = it }, initialFilters = filters)
			.also { ShadowLooper.idleMainLooper() }

	private fun room(id: String, title: String) = ConnectorThread(
		ConnectorSources.MATRIX,
		id,
		title,
		1000,
		"latest",
		false,
		ConnectorMessageType.TEXT,
	)
}
