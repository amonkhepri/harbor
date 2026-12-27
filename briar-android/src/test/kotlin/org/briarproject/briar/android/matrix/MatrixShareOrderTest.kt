package org.briarproject.briar.android.matrix

import android.app.Application
import android.content.Intent
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import java.util.concurrent.Executor
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixShareOrderTest {
	@Before @After
	fun clearDrafts() = ConnectorDraftStore.clearAll()

	private fun openPicker(rooms: List<ConnectorThread>): MatrixShareTargetActivity {
		val app = RuntimeEnvironment.getApplication()
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
			.putExtra(Intent.EXTRA_TEXT, "Synthetic note")
		val activity = Robolectric.buildActivity(MatrixShareTargetActivity::class.java, intent).get()
		activity.setTheme(R.style.BriarTheme)
		val connector = mock(ReadOnlyConnector::class.java)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		`when`(connector.getRecentThreads(MatrixShareTargetActivity.ROOM_LIMIT)).thenReturn(rooms)
		activity.connectorRegistry = object : ConnectorRegistry {
			override val connectors = listOf(connector)
		}
		activity.ioExecutor = Executor { it.run() }
		activity.showShareTarget(true)
		return activity
	}

	@Test fun togglesAlphabeticalOrderWithTieBreakDraftsFiltersAndSelection() {
		fun room(id: String, title: String, direct: Boolean? = null) = ConnectorThread(
			ConnectorSources.MATRIX,
			id,
			title,
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
			isDirect = direct,
		)
		val rooms = listOf(
			room("!z:beta.example", "Zebra", false),
			room("!b:alpha.example", "General", true),
			room("!a:alpha.example", "General", false),
			room("!c:alpha.example", "alpha", true),
			room("!d:alpha.example", "   "),
		)
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!b:alpha.example", "Draft text")
		val activity = openPicker(rooms)
		val sort = activity.findViewById<CheckBox>(R.id.matrixShareSortAlphabetical)
		val list = activity.findViewById<ListView>(R.id.matrixShareRooms)
		val count = activity.findViewById<TextView>(R.id.matrixShareRoomCount)
		fun rows(target: MatrixShareTargetActivity = activity): List<String> {
			val view = target.findViewById<ListView>(R.id.matrixShareRooms)
			return (0 until view.count).map { view.getItemAtPosition(it).toString() }
		}
		fun assertCount(visible: Int) = assertEquals(
			activity.resources.getQuantityString(
				R.plurals.matrix_share_room_count,
				rooms.size,
				visible,
				rooms.size,
			),
			count.text.toString(),
		)
		fun confirmMessage(): CharSequence = checkNotNull(activity.getActiveConfirmDialog())
			.findViewById<TextView>(android.R.id.message)!!.text

		val zebra = "Zebra · Group"
		val generalB = "General (!b:alpha.example) · Direct · Draft"
		val generalA = "General (!a:alpha.example) · Group"
		val alpha = "alpha · Direct"
		val blank = "!d:alpha.example"
		val original = listOf(zebra, generalB, generalA, alpha, blank)
		val alphabetical = listOf(blank, alpha, generalA, generalB, zebra)

		assertFalse(sort.isChecked)
		assertEquals(original, rows())
		assertCount(5)

		sort.performClick()
		assertTrue(sort.isChecked)
		assertEquals(alphabetical, rows())
		assertCount(5)

		sort.performClick()
		assertFalse(sort.isChecked)
		assertEquals(original, rows())
		assertCount(5)

		activity.findViewById<Spinner>(R.id.matrixShareServerFilter).setSelection(1)
		shadowOf(activity.mainLooper).idle()
		activity.findViewById<EditText>(R.id.matrixShareFilter).setText("general")
		assertEquals(listOf(generalB, generalA), rows())
		assertCount(2)

		sort.performClick()
		assertEquals(listOf(generalA, generalB), rows())
		assertCount(2)

		shadowOf(list).performItemClick(0)
		assertTrue(confirmMessage().contains("!a:alpha.example"))
		assertEquals(0, list.checkedItemPosition)

		sort.performClick()
		assertEquals(1, list.checkedItemPosition)
		assertCount(2)
		activity.getActiveConfirmDialog()!!.cancel()
		shadowOf(activity.mainLooper).idle()

		shadowOf(list).performItemClick(0)
		assertTrue(confirmMessage().contains("!b:alpha.example"))

		val fresh = openPicker(rooms)
		assertFalse(fresh.findViewById<CheckBox>(R.id.matrixShareSortAlphabetical).isChecked)
		assertEquals(original, rows(fresh))
	}
}
