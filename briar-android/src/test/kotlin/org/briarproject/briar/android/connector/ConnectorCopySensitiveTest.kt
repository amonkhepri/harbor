package org.briarproject.briar.android.connector

import android.app.Application
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 24, 28], application = Application::class)
class ConnectorCopySensitiveTest {
	private val item = ConnectorConversationMessageItem(
		ConnectorSources.MATRIX,
		"!room:example.org",
		"\$event",
		1L,
		false,
		"Private message",
		ConnectorMessageType.TEXT,
		sender = "Sam",
	)
	private lateinit var activity: ConnectorConversationActivity

	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
	}

	@Test
	fun copyTextPreservesBodyAndShowsFeedback() {
		activity.onCopyMessageClicked(item)
		assertClip(item.text)
		assertEquals(
			activity.getString(R.string.connector_conversation_text_copied_toast),
			ShadowToast.getTextOfLatestToast(),
		)
	}

	@Test
	fun copyQuotePreservesAttributionAndShowsFeedback() {
		activity.onCopyQuoteClicked(item)
		assertClip("> Sam:\n> Private message")
		assertEquals(
			activity.getString(R.string.connector_quote_copied_toast),
			ShadowToast.getTextOfLatestToast(),
		)
	}

	@Test
	@Config(sdk = [28])
	fun android13FeedbackIsLeftToTheSystem() {
		activity.onCopyMessageClicked(item, sdkInt = 33)
		assertClip(item.text)
		activity.onCopyQuoteClicked(item, sdkInt = 33)
		assertClip("> Sam:\n> Private message")
		assertEquals(0, ShadowToast.shownToastCount())
	}

	private fun assertClip(expected: String) {
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		val clip = requireNotNull(clipboard.primaryClip)
		assertEquals(expected, clip.getItemAt(0).text.toString())
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
			assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
		}
	}
}
