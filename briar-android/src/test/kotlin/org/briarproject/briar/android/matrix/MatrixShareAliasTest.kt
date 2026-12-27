package org.briarproject.briar.android.matrix

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.widget.EditText
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import java.util.concurrent.Executor
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
class MatrixShareAliasTest {
	interface FileConnector :
		ReadOnlyConnector,
		ConnectorFileSender

	@Test fun aliasMatchesRespectServerAndKindAndConfirmTheFilteredRoom() {
		val app = RuntimeEnvironment.getApplication()
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val intent = Intent(Intent.ACTION_SEND).setType("application/pdf")
			.putExtra(Intent.EXTRA_STREAM, Uri.parse("content://synthetic.files/1"))
		val activity = Robolectric.buildActivity(MatrixShareTargetActivity::class.java, intent).get()
		activity.setTheme(R.style.BriarTheme)
		val connector = mock(FileConnector::class.java)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		fun room(id: String, alias: String?, direct: Boolean = false) = ConnectorThread(
			ConnectorSources.MATRIX,
			"!$id",
			id.substringBefore(':'),
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
			isDirect = direct,
			canonicalAlias = alias,
		)
		val rooms = listOf(
			room("North:example.org", null),
			room("East:other.org", "#crew:other.org"),
			room("West:example.org", "#crew-chat:example.org", direct = true),
			room("South:example.org", "#crew:example.org"),
		)
		`when`(connector.getRecentThreads(MatrixShareTargetActivity.ROOM_LIMIT)).thenReturn(rooms)
		activity.connectorRegistry = object : ConnectorRegistry {
			override val connectors = listOf(connector)
		}
		activity.ioExecutor = Executor { it.run() }
		activity.showShareTarget(true)
		val filter = activity.findViewById<EditText>(R.id.matrixShareFilter)
		val list = activity.findViewById<ListView>(R.id.matrixShareRooms)
		val count = activity.findViewById<TextView>(R.id.matrixShareRoomCount)
		fun assertMatches(expected: Int) {
			assertEquals(expected, list.count)
			assertEquals(
				activity.resources.getQuantityString(
					R.plurals.matrix_share_room_count,
					rooms.size,
					expected,
					rooms.size,
				),
				count.text.toString(),
			)
		}
		filter.setText("null")
		assertMatches(0)
		filter.setText("  #CREW  ")
		assertMatches(3)
		activity.findViewById<Spinner>(R.id.matrixShareServerFilter).setSelection(1)
		shadowOf(activity.mainLooper).idle()
		assertMatches(2)
		activity.findViewById<Spinner>(R.id.matrixShareKindFilter).setSelection(2)
		shadowOf(activity.mainLooper).idle()
		assertMatches(1)
		shadowOf(list).performItemClick(0)
		val dialog = checkNotNull(activity.getActiveConfirmDialog())
		val message = dialog.findViewById<TextView>(android.R.id.message)!!
		assertTrue(message.text.contains("!South:example.org"))
	}
}
