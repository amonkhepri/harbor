package org.briarproject.briar.android.contact

import android.app.Activity
import android.app.Application
import android.content.ClipDescription.EXTRA_IS_SENSITIVE
import android.content.ClipboardManager
import android.content.Context.CLIPBOARD_SERVICE
import android.os.Build
import android.os.Looper.getMainLooper
import android.view.LayoutInflater
import com.vanniktech.emoji.EmojiManager
import com.vanniktech.emoji.google.GoogleEmojiProvider
import org.briarproject.briar.R
import org.briarproject.briar.android.matrix.matrixToIdentifier
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 28], application = Application::class)
class ConnectorInboxCopyLinkTest {
	@Test fun encodesRoomIdWithoutViaParametersAndRejectsMalformedIds() {
		val prefix = "https://matrix.to/#/"
		for ((roomId, encoded) in listOf(
			"!room:example.org" to "!room%3Aexample.org",
			"!a/b+c=d:example.org:8448" to "!a%2Fb%2Bc%3Dd%3Aexample.org%3A8448",
			"!room:[2001:db8::1]:8448" to "!room%3A%5B2001%3Adb8%3A%3A1%5D%3A8448",
		)) {
			val link = matrixRoomLink(roomId)!!
			assertEquals(prefix + encoded, link)
			assertFalse("?" in link)
			assertEquals(roomId, matrixToIdentifier(link))
		}
		assertEquals("$prefix!a%3Fb%23c%25d", matrixRoomLink("!a?b#c%d"))
		for (bad in listOf("", " ", "!", "#a:e", "@a:e", "!a b:e", "!a\u202e:e", "!a\uFFFD:e")) {
			assertNull(matrixRoomLink(bad))
		}
	}

	@Test fun copiesSensitiveLinkOnlyForJoinedMatrixRowsAndDismissesOnRebind() {
		val controller = Robolectric.buildActivity(Activity::class.java)
		val activity = controller.get().apply { setTheme(R.style.BriarTheme) }
		EmojiManager.install(GoogleEmojiProvider())
		controller.setup()
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_thread, null)
		activity.setContentView(view)
		shadowOf(getMainLooper()).idle()
		val holder = ConnectorInboxThreadViewHolder(view)
		val clipboard = activity.getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
		val joined = FakeConnectorInboxThreadItem(ConnectorSources.MATRIX, "!a/b+c=d:example.org:8448")
		val linkId = R.string.matrix_inbox_copy_room_link

		holder.bind(joined) { _, _ -> }
		assertTrue(view.performLongClick())
		val menu = holder.copyMenu!!.menu
		assertEquals("Copy room link", menu.findItem(linkId).title.toString())
		assertTrue(menu.performIdentifierAction(linkId, 0))
		val clip = clipboard.primaryClip!!
		assertEquals("https://matrix.to/#/!a%2Fb%2Bc%3Dd%3Aexample.org%3A8448", clip.getItemAt(0).text)
		assertEquals("Copy room link", clip.description.label.toString())
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
			assertTrue(clip.description.extras!!.getBoolean(EXTRA_IS_SENSITIVE))
		}
		assertEquals("Link copied", ShadowToast.getTextOfLatestToast())

		for (rebound in listOf(
			joined.copy(connectorThreadId = "!other:example.org"),
			joined.copy(isInvited = true),
			joined.copy(connectorThreadId = ""),
			joined.copy(connectorSource = ConnectorSources.TELEGRAM),
			joined.copy(connectorSource = ConnectorSource("other", "Other")),
		)) {
			holder.bind(joined) { _, _ -> }
			assertTrue(view.performLongClick())
			var dismissed = false
			holder.copyMenu!!.setOnDismissListener { dismissed = true }
			holder.bind(rebound) { _, _ -> }
			assertTrue(dismissed)
			if (rebound.connectorSource != ConnectorSources.MATRIX) {
				assertFalse(view.isLongClickable)
				assertFalse(view.performLongClick())
			} else if (rebound.isInvited || rebound.connectorThreadId.isEmpty()) {
				assertTrue(view.performLongClick())
				assertNull(holder.copyMenu!!.menu.findItem(linkId))
			}
		}
	}
}
