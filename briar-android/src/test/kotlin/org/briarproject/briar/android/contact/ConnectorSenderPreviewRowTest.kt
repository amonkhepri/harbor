package org.briarproject.briar.android.contact

import android.app.Application
import android.view.LayoutInflater
import android.widget.TextView
import com.vanniktech.emoji.EmojiManager
import com.vanniktech.emoji.google.GoogleEmojiProvider
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorMediaKind
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorSenderPreviewRowTest {
	@Test
	fun onlyIncomingPreviewsOfKnownMatrixGroupsNameTheSender() {
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		EmojiManager.install(GoogleEmojiProvider())
		val view = LayoutInflater.from(app).inflate(R.layout.list_item_connector_thread, null)
		val holder = ConnectorInboxThreadViewHolder(view)
		val preview = view.findViewById<TextView>(R.id.connectorThreadPreview)
		val group = GenericConnectorInboxThreadItem(
			ConnectorThread(
				source = ConnectorSources.MATRIX,
				threadId = "!group:example.org",
				title = "Room",
				latestActivityDateSeconds = 1,
				latestMessageText = "Hello",
				isLatestMessageOutgoing = false,
				latestMessageType = ConnectorMessageType.TEXT,
				isDirect = false,
				latestSenderLabel = "Alice",
			),
		)
		fun assertPreview(expected: String, item: GenericConnectorInboxThreadItem) {
			holder.bind(item) { _, _ -> }
			assertEquals(expected, preview.text.toString())
		}

		assertPreview("Alice: Hello", group)
		assertPreview("Hello", group.copy(isDirect = true))
		assertPreview("Hello", group.copy(isDirect = null))
		assertPreview("Outgoing: Hello", group.copy(isLastMessageOutgoing = true))
		assertPreview("Hello", group.copy(connectorSource = ConnectorSources.TELEGRAM))
		assertPreview("Alice: Photo", group.copy(previewType = ConnectorMessageType.PHOTO))
		val video = group.copy(
			previewType = ConnectorMessageType.FILE,
			previewMediaKind = ConnectorMediaKind.VIDEO,
		)
		assertPreview("Alice: ${app.getString(R.string.connector_message_video)}", video)
		assertPreview(
			"Alice: ${app.getString(R.string.connector_message_deleted)}",
			group.copy(previewType = ConnectorMessageType.DELETED),
		)
		for (name in listOf(null, "", "  ", "\u200B\u2060", "\u202E")) {
			assertPreview("Hello", group.copy(previewSenderLabel = name))
		}
		assertPreview("Alice B: Hello", group.copy(previewSenderLabel = "\u202EAlice\nB"))
		assertPreview(
			app.getString(R.string.connector_thread_preview_empty),
			group.copy(previewText = ""),
		)
	}
}
