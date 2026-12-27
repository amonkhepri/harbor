package org.briarproject.briar.android.matrix

import android.app.Application
import android.content.DialogInterface
import android.content.Intent
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.Executor
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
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
class MatrixShareTopicTest {
	@Test fun confirmationShowsOnlyTheSelectedRoomsTopicOnOneLine() {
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
		fun room(id: String, topic: String?) = ConnectorThread(
			ConnectorSources.MATRIX,
			"!$id:example.org",
			"General",
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
			topic = topic,
		)
		val rooms = listOf(
			room("a", "  Release\r\nplanning\u2028 notes "),
			room("b", " \n\u200B "),
			room("c", null),
			room("d", "x".repeat(500)),
		)
		`when`(connector.getRecentThreads(MatrixShareTargetActivity.ROOM_LIMIT)).thenReturn(rooms)
		activity.connectorRegistry = object : ConnectorRegistry {
			override val connectors = listOf(connector)
		}
		activity.ioExecutor = Executor { it.run() }
		activity.showShareTarget(true)
		val list = activity.findViewById<ListView>(R.id.matrixShareRooms)

		fun assertConfirmation(position: Int, topic: String?) {
			shadowOf(list).performItemClick(position)
			shadowOf(activity.mainLooper).idle()
			val dialog = checkNotNull(activity.getActiveConfirmDialog())
			val id = rooms[position].threadId
			val expected = listOfNotNull(
				activity.getString(R.string.matrix_share_confirm_message, "General ($id)"),
				topic?.let { activity.getString(R.string.matrix_share_confirm_topic, it) },
				activity.getString(R.string.matrix_share_encryption_unknown),
			).joinToString("\n\n")
			val message = dialog.findViewById<TextView>(android.R.id.message)!!
			assertEquals(expected, message.text.toString())
			dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
			shadowOf(activity.mainLooper).idle()
		}

		assertConfirmation(0, "Release planning notes")
		assertConfirmation(1, null)
		assertConfirmation(0, "Release planning notes")
		assertConfirmation(2, null)
		assertConfirmation(3, "x".repeat(119) + "…")
	}
}
