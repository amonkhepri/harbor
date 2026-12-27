package org.briarproject.briar.android.contact

import android.app.Application
import android.view.LayoutInflater
import android.widget.TextView
import com.vanniktech.emoji.EmojiManager
import com.vanniktech.emoji.google.GoogleEmojiProvider
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorInvitationKindRowTest {
	@Test
	fun recycledRowShowsInvitationKindAndTopicOnlyWhileInvited() {
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		EmojiManager.install(GoogleEmojiProvider())
		val view = LayoutInflater.from(app).inflate(R.layout.list_item_connector_thread, null)
		val holder = ConnectorInboxThreadViewHolder(view)
		val preview = view.findViewById<TextView>(R.id.connectorThreadPreview)
		val invite = GenericConnectorInboxThreadItem(
			ConnectorSources.MATRIX,
			"!invite:example.org",
			"Room",
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
			isInvited = true,
		)
		val labels = mapOf(
			true to "Direct chat invitation",
			false to "Group room invitation",
			null to "Invitation",
		)
		for ((direct, label) in labels) {
			val room = invite.copy(isDirect = direct)
			holder.bind(room) { _, _ -> }
			assertEquals(label, preview.text.toString())
			holder.bind(room.copy(previewText = "   ")) { _, _ -> }
			assertEquals(label, preview.text.toString())
			holder.bind(room.copy(previewText = "Plans")) { _, _ -> }
			assertEquals("$label: Plans", preview.text.toString())
			holder.bind(room.copy(isInvited = false, previewText = "Hello")) { _, _ -> }
			assertEquals("Hello", preview.text.toString())
		}
	}
}
