package org.briarproject.briar.android.connector

import android.app.Application
import android.view.View
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.junit.Assert.assertEquals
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
class ConnectorForwardPickerCountTest {

	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
	}

	@Test
	fun countFollowsTextServerAndKindFilters() {
		val picker = show(
			room("!da:a.org", "DA", true),
			room("!ga:a.org", "GA", false),
			room("!db:b.org", "DB", true),
			room("!gb:b.org", "GB", false),
		)
		assertCount(picker, "4 of 4 rooms")
		picker.findViewById<Spinner>(R.id.connectorForwardServerFilter)!!.setSelection(2)
		ShadowLooper.idleMainLooper()
		assertCount(picker, "2 of 4 rooms")
		picker.findViewById<Spinner>(R.id.connectorForwardKindFilter)!!.setSelection(2)
		ShadowLooper.idleMainLooper()
		assertCount(picker, "1 of 4 rooms")
		val search = picker.findViewById<EditText>(android.R.id.input)!!
		search.setText("missing")
		assertCount(picker, "0 of 4 rooms")
		search.setText("")
		assertCount(picker, "1 of 4 rooms")
	}

	@Test
	fun singleRoomUsesSingularCount() {
		val picker = show(room("!da:a.org", "DA", true))
		assertCount(picker, "1 of 1 room")
		picker.findViewById<EditText>(android.R.id.input)!!.setText("missing")
		assertCount(picker, "0 of 1 room")
	}

	private fun assertCount(picker: AlertDialog, expected: String) {
		val count = picker.findViewById<TextView>(R.id.connectorForwardRoomCount)!!
		assertEquals(expected, count.text.toString())
		assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, count.accessibilityLiveRegion)
	}

	private fun show(vararg rooms: ConnectorThread): AlertDialog {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val picker =
			ConnectorForwardTargetPicker.showTargetPickerDialog(activity, rooms.toList(), {})
		ShadowLooper.idleMainLooper()
		return picker
	}

	private fun room(id: String, title: String, isDirect: Boolean) = ConnectorThread(
		ConnectorSources.MATRIX,
		id,
		title,
		1000,
		"latest",
		false,
		ConnectorMessageType.TEXT,
		isDirect = isDirect,
	)
}
