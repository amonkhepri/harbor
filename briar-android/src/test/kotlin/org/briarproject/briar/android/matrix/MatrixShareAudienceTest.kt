package org.briarproject.briar.android.matrix

import android.app.Application
import android.content.Intent
import android.widget.ListView
import android.widget.EditText
import java.util.concurrent.Executor
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixShareAudienceTest {
	@After fun cleanUp() = ConnectorDraftStore.clearAll()

	@Test fun groupCountsDecorateRowsWithoutChangingSearch() {
		val app = RuntimeEnvironment.getApplication()
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
			.putExtra(Intent.EXTRA_TEXT, "synthetic text")
		val activity = Robolectric.buildActivity(MatrixShareTargetActivity::class.java, intent).get()
		activity.setTheme(R.style.BriarTheme)
		val connector = mock(ReadOnlyConnector::class.java)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		fun room(id: String, count: Int?, direct: Boolean? = false) = ConnectorThread(
			ConnectorSources.MATRIX,
			"!$id:example.org",
			"General",
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
			memberCount = count,
			isDirect = direct,
		)
		val rooms = listOf(
			room("a", null),
			room("b", 0),
			room("c", Int.MAX_VALUE),
			room("d", 2, true),
			room("e", 1),
			room("f", -1),
			room("g", 5, null),
		)
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, rooms[2].threadId, "existing")
		`when`(connector.getRecentThreads(MatrixShareTargetActivity.ROOM_LIMIT)).thenReturn(rooms)
		activity.connectorRegistry = object : ConnectorRegistry {
			override val connectors = listOf(connector)
		}
		activity.ioExecutor = Executor { it.run() }
		activity.showShareTarget(true)
		val list = activity.findViewById<ListView>(R.id.matrixShareRooms)

		val adapter = list.adapter
		assertEquals("General (!a:example.org) · Group", adapter.getItem(0))
		assertEquals("General (!b:example.org) · Group · 0 members", adapter.getItem(1))
		val draft = "General (!c:example.org) · Group · 2147483647 members · Draft"
		assertEquals(draft, adapter.getItem(2))
		assertEquals("General (!d:example.org) · Direct", adapter.getItem(3))
		assertEquals("General (!e:example.org) · Group · 1 member", adapter.getItem(4))
		assertEquals("General (!f:example.org) · Group", adapter.getItem(5))
		assertEquals("General (!g:example.org)", adapter.getItem(6))

		val filter = activity.findViewById<EditText>(R.id.matrixShareFilter)
		filter.setText("2147483647")
		assertEquals(0, adapter.count)
		filter.setText("members")
		assertEquals(0, adapter.count)
		filter.setText("General (!c")
		assertEquals(1, adapter.count)
		assertEquals(draft, adapter.getItem(0))
	}
}
