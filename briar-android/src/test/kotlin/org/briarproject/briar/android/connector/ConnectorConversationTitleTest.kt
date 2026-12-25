package org.briarproject.briar.android.connector

import android.app.AlertDialog as PlatformAlertDialog
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentController
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ConnectorConversationTitleTest {
	@Test
	fun invisibleTitlesFallBackAndVisibleTitlesRemainUnchanged() {
		val invisible = listOf(
			null, "", " \t\n", "\u00a0\u2007\u202f", "\u0000\u0007",
			"\u200b", "\ufeff", "\u200e\u200f", "\u2060", " \u200b\u0000\ufeff ",
		)
		val visible = listOf("Room title", "😀", "👩‍💻", "\u200eRoom\u200f", "  Room  ")
		for (source in listOf("Matrix", "Telegram")) {
			val fallback = "$source conversation"
			for (title in invisible) {
				assertEquals(fallback, ConnectorConversationActivity.titleText(title, fallback))
			}
			for (title in visible) {
				assertEquals(title, ConnectorConversationActivity.titleText(title, fallback))
			}
		}
	}

	@Test
	fun copyTopicPlacesTheShownMultilineLinkedTopicOnTheClipboard() {
		val activity = matrixRoom()
		val header = activity.findViewById<View>(androidx.appcompat.R.id.action_bar)
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		fun clipText() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
		fun open(): AlertDialog {
			assertTrue(header.performClick())
			return field(ConnectorConversationActivity::class.java, "roomDetailsDialog")
				.get(activity) as AlertDialog
		}
		fun click(dialog: AlertDialog, button: Int) {
			dialog.getButton(button).performClick()
			shadowOf(Looper.getMainLooper()).idle()
		}
		val topic = "Rules\n\thttps://example.org/rules\nSynthetic Street 1"
		activity.bindRoomDetails(
			"  Rules\r\n\thttps://example.org/rules\rSynthetic\u202e Street 1\n",
			null,
		)

		val dialog = open()
		val shown = dialog.findViewById<TextView>(android.R.id.message)!!.text.toString()
		assertEquals("Room ID: !room:example.org\n\n$topic", shown)
		assertEquals("Copy topic", dialog.getButton(PlatformAlertDialog.BUTTON_NEGATIVE).text)
		ShadowToast.reset()
		click(dialog, PlatformAlertDialog.BUTTON_NEGATIVE)
		assertEquals(topic, clipText())
		assertEquals("Room topic copied", ShadowToast.getTextOfLatestToast())

		click(open(), PlatformAlertDialog.BUTTON_NEUTRAL)
		assertEquals("!room:example.org", clipText())
	}

	@Test
	fun copyTopicFollowsTheTopicWhileDetailsStayOpen() {
		val activity = matrixRoom()
		val header = activity.findViewById<View>(androidx.appcompat.R.id.action_bar)
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		clipboard.setPrimaryClip(ClipData.newPlainText(null, "sentinel"))
		activity.bindRoomDetails(" \u200b\n", null)
		assertTrue(header.performClick())
		val dialog = field(ConnectorConversationActivity::class.java, "roomDetailsDialog")
			.get(activity) as AlertDialog
		val button = dialog.getButton(PlatformAlertDialog.BUTTON_NEGATIVE)
		assertEquals(View.GONE, button.visibility)
		activity.copyRoomTopic()
		assertEquals("sentinel", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

		activity.bindRoomDetails("New topic", null)
		assertEquals(View.VISIBLE, button.visibility)
		ShadowToast.reset()
		activity.copyRoomTopic(sdkInt = 33)
		assertEquals("New topic", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
		assertEquals(null, ShadowToast.getLatestToast())

		activity.bindRoomDetails(null, null)
		assertEquals(View.GONE, button.visibility)
		dialog.dismiss()
	}

	private fun matrixRoom(): ConnectorConversationActivity {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val registry = field(
			androidx.activity.ComponentActivity::class.java,
			"mSavedStateRegistryController",
		).get(activity)
		(registry as androidx.savedstate.SavedStateRegistryController).performRestore(null)
		val fragments = field(FragmentActivity::class.java, "mFragments")
			.get(activity) as FragmentController
		fragments.attachHost(null)
		fragments.dispatchCreate()
		fragments.dispatchActivityCreated()
		fragments.dispatchStart()
		fragments.dispatchResume()
		activity.supportActionBar
		val connector = mock(ReadOnlyConnector::class.java)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		field(ConnectorConversationActivity::class.java, "connector").set(activity, connector)
		field(ConnectorConversationActivity::class.java, "threadId")
			.set(activity, "!room:example.org")
		return activity
	}

	private fun field(owner: Class<*>, name: String) =
		owner.getDeclaredField(name).apply { isAccessible = true }
}
