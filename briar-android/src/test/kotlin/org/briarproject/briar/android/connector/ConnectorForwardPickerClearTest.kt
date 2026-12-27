package org.briarproject.briar.android.connector

import android.app.Application
import android.view.View
import android.widget.EditText
import android.widget.ListView
import android.widget.Spinner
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
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorForwardPickerClearTest {

	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
	}

	@Test
	fun clearResetsEachFilterAloneAndCombined() {
		val picker = show()
		assertState(picker, View.GONE, ForwardFilters(), 4)
		listOf(
			ForwardFilters(query = "DA"),
			ForwardFilters(server = "b.org"),
			ForwardFilters(direct = false),
			ForwardFilters("G", "b.org", false),
		).forEach { filters ->
			apply(picker, filters)
			val shown = picker.findViewById<ListView>(android.R.id.list)!!.adapter.count
			assertState(picker, View.VISIBLE, filters, shown)
			picker.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
			ShadowLooper.idleMainLooper()
			assertState(picker, View.GONE, ForwardFilters(), 4)
		}
	}

	@Test
	fun buttonFollowsFiltersCarriedOverRotation() {
		val filters = ForwardFilters(server = "b.org", direct = true)
		val restored = show(filters)
		assertState(restored, View.VISIBLE, filters, 1)
		restored.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
		ShadowLooper.idleMainLooper()
		val cleared = show(ConnectorForwardTargetPicker.currentFilters(restored)!!)
		assertState(cleared, View.GONE, ForwardFilters(), 4)
	}

	@Test
	@Config(qualifiers = "w731dp-h411dp-land")
	fun showingClearTakesNoHeightFromTheRoomList() {
		val picker = show()
		val unfiltered = listHeight(picker)
		assertTrue("list is not laid out", unfiltered > 0)
		apply(picker, ForwardFilters(server = "b.org"))
		assertEquals(View.VISIBLE, picker.getButton(AlertDialog.BUTTON_NEUTRAL).visibility)
		assertEquals(unfiltered, listHeight(picker))
	}

	private fun listHeight(picker: AlertDialog): Int {
		val decor = picker.window!!.decorView
		decor.measure(
			View.MeasureSpec.makeMeasureSpec(731, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(411, View.MeasureSpec.EXACTLY),
		)
		decor.layout(0, 0, 731, 411)
		return picker.findViewById<ListView>(android.R.id.list)!!.height
	}

	private fun apply(picker: AlertDialog, filters: ForwardFilters) {
		picker.findViewById<EditText>(android.R.id.input)!!.setText(filters.query)
		picker.findViewById<Spinner>(R.id.connectorForwardServerFilter)!!
			.setSelection(if (filters.server == null) 0 else 2)
		picker.findViewById<Spinner>(R.id.connectorForwardKindFilter)!!
			.setSelection(if (filters.direct == null) 0 else 2)
		ShadowLooper.idleMainLooper()
	}

	private fun assertState(
		picker: AlertDialog,
		visibility: Int,
		filters: ForwardFilters,
		shown: Int,
	) {
		val button = picker.getButton(AlertDialog.BUTTON_NEUTRAL)
		assertEquals(visibility, button.visibility)
		assertEquals(filters, ConnectorForwardTargetPicker.currentFilters(picker))
		assertEquals(shown, picker.findViewById<ListView>(android.R.id.list)!!.adapter.count)
	}

	private fun show(filters: ForwardFilters = ForwardFilters()): AlertDialog {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val rooms = listOf("!da:a.org", "!ga:a.org", "!db:b.org", "!gb:b.org").map {
			ConnectorThread(
				ConnectorSources.MATRIX,
				it,
				it.substring(1, 3).uppercase(),
				1000,
				"latest",
				false,
				ConnectorMessageType.TEXT,
				isDirect = it[1] == 'd',
			)
		}
		return ConnectorForwardTargetPicker
			.showTargetPickerDialog(activity, rooms, {}, initialFilters = filters)
			.also { ShadowLooper.idleMainLooper() }
	}
}
