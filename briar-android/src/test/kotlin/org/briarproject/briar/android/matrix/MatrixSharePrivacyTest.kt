package org.briarproject.briar.android.matrix

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.widget.ListView
import android.widget.TextView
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
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixSharePrivacyTest {
	private val application: Application get() = RuntimeEnvironment.getApplication()

	@Before
	@After
	fun cleanUp() = ConnectorDraftStore.clearAll()

	private fun room(id: String, encrypted: Boolean?) = ConnectorThread(
		ConnectorSources.MATRIX,
		id,
		"Team",
		0,
		"",
		false,
		ConnectorMessageType.TEXT,
		isEncrypted = encrypted,
	)

	/** Switches between same-name rooms and checks each whole prompt. */
	private fun assertPrompts(intent: Intent, question: (String) -> String) {
		Localizer.initialize(application.getSharedPreferences("test", 0))
		val connector = mock(ReadOnlyConnector::class.java)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		`when`(connector.getRecentThreads(MatrixShareTargetActivity.ROOM_LIMIT)).thenReturn(
			listOf(
				room("!a:example.org", true),
				room("!b:example.org", false),
				room("!c:example.org", null),
			),
		)
		val activity = Robolectric.buildActivity(MatrixShareTargetActivity::class.java, intent).get()
		activity.setTheme(R.style.BriarTheme)
		activity.connectorRegistry = object : ConnectorRegistry {
			override val connectors = listOf(connector)
		}
		activity.ioExecutor = Executor { it.run() }
		activity.showShareTarget(true)
		val expected = listOf(
			Triple(0, "a", R.string.matrix_share_encryption_encrypted),
			Triple(1, "b", R.string.matrix_share_encryption_plain),
			Triple(2, "c", R.string.matrix_share_encryption_unknown),
			Triple(0, "a", R.string.matrix_share_encryption_encrypted),
		)
		for ((position, id, status) in expected) {
			shadowOf(activity.findViewById<ListView>(R.id.matrixShareRooms))
				.performItemClick(position)
			shadowOf(activity.mainLooper).idle()
			val message = activity.getActiveConfirmDialog()!!
				.findViewById<TextView>(android.R.id.message)!!
			assertEquals(
				question("Team (!$id:example.org)") + "\n\n" + activity.getString(status),
				message.text.toString(),
			)
		}
	}

	@Test fun textPromptShowsEncryptionAndKeepsTheDraftWarning() {
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!b:example.org", "unsent")
		val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
			.putExtra(Intent.EXTRA_TEXT, "synthetic")
		assertPrompts(intent) { destination ->
			val id = if ("!b:" in destination) {
				R.string.matrix_share_existing_draft_confirm_message
			} else {
				R.string.matrix_share_confirm_message
			}
			application.getString(id, destination)
		}
	}

	private val uri = Uri.parse("content://synthetic.share/1")

	private fun stream(type: String) =
		Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)

	@Test fun imagePromptShowsEncryption() = assertPrompts(stream("image/png")) {
		application.getString(R.string.matrix_share_image_confirm_message, it)
	}

	@Test fun filePromptShowsEncryption() = assertPrompts(stream("application/pdf")) {
		application.getString(R.string.matrix_share_file_confirm_message, it)
	}

	@Test fun multipleImagePromptShowsEncryption() {
		val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/png")
			.putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri, uri))
		assertPrompts(intent) {
			application.resources
				.getQuantityString(R.plurals.matrix_share_images_confirm_message, 2, 2, it)
		}
	}
}
