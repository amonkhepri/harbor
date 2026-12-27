package org.briarproject.briar.android.connector

import android.app.Application
import android.widget.EditText
import android.widget.ListView
import android.widget.Spinner
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
class MatrixForwardAliasTest {

	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
	}

	@Test
	fun aliasSelectsOnlyTheMatchingRoomAndRespectsServerFilter() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val rooms = listOf(
			room("!first:a.org", null),
			room("!second:b.org", "#general:b.org"),
			room("!third:b.org", "  #Planning:b.org  "),
		)
		var selectedId: String? = null
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			rooms,
			{ selectedId = it.threadId },
		)
		ShadowLooper.idleMainLooper()
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		val server = picker.findViewById<Spinner>(R.id.connectorForwardServerFilter)!!
		picker.findViewById<EditText>(android.R.id.input)!!.setText("#PLANNING")
		assertEquals(1, list.adapter.count)

		server.setSelection(1)
		ShadowLooper.idleMainLooper()
		assertFalse(list.adapter.isEnabled(0))
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		assertNull(selectedId)

		server.setSelection(2)
		ShadowLooper.idleMainLooper()
		assertEquals(1, list.adapter.count)
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		assertEquals("!third:b.org", selectedId)
	}

	private fun room(id: String, alias: String?) = ConnectorThread(
		ConnectorSources.MATRIX,
		id,
		"Team",
		1000,
		"latest",
		false,
		ConnectorMessageType.TEXT,
		canonicalAlias = alias,
	)
}
