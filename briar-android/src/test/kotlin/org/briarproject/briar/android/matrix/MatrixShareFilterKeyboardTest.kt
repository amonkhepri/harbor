package org.briarproject.briar.android.matrix

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.EditText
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixShareFilterKeyboardTest {
	interface FileConnector :
		ReadOnlyConnector,
		ConnectorFileSender

	@Test fun onlyExplicitSubmitWithOneMatchOpensConfirmation() {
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
		val rooms = listOf("North", "South").map {
			ConnectorThread(
				ConnectorSources.MATRIX,
				"!$it:example.org",
				it,
				0,
				"",
				false,
				ConnectorMessageType.TEXT,
			)
		}
		`when`(connector.getRecentThreads(MatrixShareTargetActivity.ROOM_LIMIT)).thenReturn(rooms)
		activity.connectorRegistry = object : ConnectorRegistry {
			override val connectors = listOf(connector)
		}
		activity.ioExecutor = Executor { it.run() }
		activity.showShareTarget(true)
		val filter = activity.findViewById<EditText>(R.id.matrixShareFilter)
		assertEquals(EditorInfo.IME_ACTION_DONE, filter.imeOptions)
		for (query in listOf("th", "absent")) {
			filter.setText(query)
			filter.onEditorAction(EditorInfo.IME_ACTION_DONE)
			assertNull(activity.getActiveConfirmDialog())
		}

		filter.setText("sou")
		assertNull(activity.getActiveConfirmDialog())
		for (key in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) {
			val enter = KeyEvent(KeyEvent.ACTION_DOWN, key)
			filter.dispatchKeyEvent(KeyEvent.changeTimeRepeat(enter, 1, 1))
			assertNull(activity.getActiveConfirmDialog())
			filter.dispatchKeyEvent(enter)
			val dialog = checkNotNull(activity.getActiveConfirmDialog())
			val message = dialog.findViewById<TextView>(android.R.id.message)!!
			assertTrue(message.text.contains("!South:example.org"))
			filter.onEditorAction(EditorInfo.IME_ACTION_DONE)
			assertSame(dialog, activity.getActiveConfirmDialog())
			dialog.cancel()
			org.robolectric.Shadows.shadowOf(activity.mainLooper).idle()
			assertNull(activity.getActiveConfirmDialog())
		}

		filter.onEditorAction(EditorInfo.IME_ACTION_DONE)
		assertTrue(activity.getActiveConfirmDialog()!!.isShowing)
		verify(connector, never()).prepareFileSend(anyString())
	}
}
