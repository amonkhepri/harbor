package org.briarproject.briar.android.connector

import android.app.Application
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class MatrixWarnBeforeForwardingToARoomWithoutConfirmedEncryptionTest {

	private val question = "Forward this message to Team (!team:example.org)?"

	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
	}

	@Test
	fun encryptedRoomHasNoWarning() {
		assertEquals("$question\n\nhello", message(confirm(true)))
	}

	@Test
	fun unencryptedRoomIsLabelledBeforeThePreview() {
		assertEquals(
			"$question\n\nWarning: this room is not encrypted.\n\nhello",
			message(confirm(false)),
		)
	}

	@Test
	fun unknownEncryptionIsLabelledDistinctly() {
		assertEquals(
			"$question\n\nWarning: encryption is not confirmed for this room.\n\nhello",
			message(confirm(null)),
		)
	}

	@Test
	fun cancellingAWarnedForwardDoesNotSend() {
		var confirmed = false
		var cancelled = false
		val dialog = confirm(false, { confirmed = true }, { cancelled = true })

		dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
		ShadowLooper.idleMainLooper()

		assertFalse(confirmed)
		assertEquals(true, cancelled)
		assertFalse(dialog.isShowing)
	}

	private fun message(dialog: AlertDialog) =
		dialog.findViewById<TextView>(android.R.id.message)!!.text.toString()

	private fun confirm(
		encrypted: Boolean?,
		onConfirm: () -> Unit = {},
		onCancel: () -> Unit = {},
	): AlertDialog {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val room = ConnectorThread(
			ConnectorSources.MATRIX,
			"!team:example.org",
			"Team",
			1000,
			"latest",
			false,
			ConnectorMessageType.TEXT,
			isEncrypted = encrypted,
		)
		return ConnectorForwardTargetPicker.showConfirmDialog(
			activity,
			room,
			onConfirm,
			onCancel,
			messageText = "hello",
		).also { ShadowLooper.idleMainLooper() }
	}
}
