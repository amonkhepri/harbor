package org.briarproject.briar.android.connector

import android.app.Application
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.Spinner
import androidx.appcompat.app.AlertDialog
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixForwardSubmitTest {

	@Test
	fun doneReviewsOnlyTheSoleVisibleRoomOnceAndCancelDoesNotSend() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val rooms = listOf(
			room("!first:a.org", "General"),
			room("!second:b.org", "Team East"),
			room("!third:b.org", "Team West"),
		)
		val reviewed = mutableListOf<String>()
		var sent = false
		lateinit var review: AlertDialog
		val picker = ConnectorForwardTargetPicker.showTargetPickerDialog(
			activity,
			rooms,
			{ target ->
				reviewed.add(target.threadId)
				review = ConnectorForwardTargetPicker.showConfirmDialog(
					activity,
					target,
					onConfirm = { sent = true },
				)
			},
		)
		ShadowLooper.idleMainLooper()
		val search = picker.findViewById<EditText>(android.R.id.input)!!
		val server = picker.findViewById<Spinner>(R.id.connectorForwardServerFilter)!!
		assertEquals(EditorInfo.IME_ACTION_DONE, search.imeOptions and EditorInfo.IME_MASK_ACTION)
		search.setText("Team")
		server.setSelection(1)
		ShadowLooper.idleMainLooper()
		search.onEditorAction(EditorInfo.IME_ACTION_DONE)
		assertTrue(picker.isShowing)
		assertTrue(reviewed.isEmpty())

		server.setSelection(2)
		ShadowLooper.idleMainLooper()
		search.onEditorAction(EditorInfo.IME_ACTION_DONE)
		assertTrue(picker.isShowing)
		assertTrue(reviewed.isEmpty())

		search.setText("West")
		search.onEditorAction(EditorInfo.IME_ACTION_DONE)
		search.onEditorAction(EditorInfo.IME_ACTION_DONE)
		ShadowLooper.idleMainLooper()
		assertFalse(picker.isShowing)
		assertEquals(listOf("!third:b.org"), reviewed)
		assertTrue(review.isShowing)
		assertFalse(sent)

		review.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
		ShadowLooper.idleMainLooper()
		assertFalse(review.isShowing)
		assertFalse(sent)
	}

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
