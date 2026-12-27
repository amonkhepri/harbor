package org.briarproject.briar.android.connector

import android.app.Application
import android.widget.EditText
import android.widget.ListView
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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
class MatrixForwardAudienceTest {

	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
	}

	@Test
	fun onlyKnownGroupCountsAppearAndTheyDoNotAffectSearchOrSelection() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val rooms = listOf(
			room("Empty", 0),
			room("Solo", 1),
			room("Team", 42),
			room("Missing", null),
			room("Invalid", -1),
			room("Chat", 2, true),
			room("Unclassified", 3, null),
		)
		var selected: ConnectorThread? = null
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			rooms,
			{ selected = it },
		)
		ShadowLooper.idleMainLooper()
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		val adapter = list.adapter
		assertEquals("Empty · Group · 0 members", adapter.getItem(0))
		assertEquals("Solo · Group · 1 member", adapter.getItem(1))
		assertEquals("Team · Group · 42 members", adapter.getItem(2))
		assertEquals("Missing · Group", adapter.getItem(3))
		assertEquals("Invalid · Group", adapter.getItem(4))
		assertEquals("Chat · Direct", adapter.getItem(5))
		assertEquals("Unclassified", adapter.getItem(6))

		val search = picker.findViewById<EditText>(android.R.id.input)!!
		for (query in listOf("42", "member")) {
			search.setText(query)
			assertFalse(adapter.isEnabled(0))
		}
		search.setText("team")
		assertEquals(1, adapter.count)
		assertEquals("Team · Group · 42 members", adapter.getItem(0))
		list.performItemClick(adapter.getView(0, null, null), 0, 0L)
		assertSame(rooms[2], selected)
	}

	private fun room(name: String, count: Int?, direct: Boolean? = false) = ConnectorThread(
		ConnectorSources.MATRIX,
		"!$name:example.org",
		name,
		1000,
		"latest",
		false,
		ConnectorMessageType.TEXT,
		isDirect = direct,
		memberCount = count,
	)
}
