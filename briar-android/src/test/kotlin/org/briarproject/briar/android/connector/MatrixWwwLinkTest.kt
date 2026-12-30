package org.briarproject.briar.android.connector

import android.app.Application
import android.text.Spanned
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.widget.LinkDialogFragment
import org.briarproject.briar.api.connector.ConnectorSources.MATRIX
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixWwwLinkTest {
	private val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
	private val view = TextView(activity)

	private fun links(message: String): List<ClickableSpan> {
		view.text = message
		ConnectorMessageLinks.linkify(view)
		ConnectorMessageLinks.linkifyMatrixIds(view, MATRIX)
		assertEquals(message, view.text.toString())
		val text = view.text as? Spanned ?: return emptyList()
		return text.getSpans(0, text.length, ClickableSpan::class.java).sortedBy(text::getSpanStart)
	}

	@Test fun tapInspectsFullHttpsTarget() {
		val address = "www.example.org/wiki/Foo_(bar)?q=1#part"
		val message = "See ($address)."
		assertTrue(ConnectorMessageLinks.hasWebLink(message))
		val link = links(message).single()
		val text = view.text as Spanned
		assertEquals(address, message.substring(text.getSpanStart(link), text.getSpanEnd(link)))
		link.onClick(view)
		activity.supportFragmentManager.executePendingTransactions()
		val dialog = activity.supportFragmentManager.fragments.single() as LinkDialogFragment
		val url = dialog.requireView().findViewById<TextView>(R.id.urlView)
		assertEquals("https://$address", url.text.toString())
	}

	@Test fun punctuationAndExplicitSchemes() {
		val message = "www.example.org, (WWW.EXAMPLE.co.uk/)! http://www.example.org/a."
		assertEquals(
			listOf("https://www.example.org", "https://WWW.EXAMPLE.co.uk/", "http://www.example.org/a"),
			links(message).filterIsInstance<URLSpan>().map { it.url },
		)
	}

	@Test fun excludesSentenceQuestionsButKeepsQueries() {
		val message = "Visit www.example.org? Or (www.example.org:8080?)! Try www.example.org?q=1?"
		assertEquals(
			listOf("https://www.example.org", "https://www.example.org:8080", "https://www.example.org?q=1"),
			links(message).filterIsInstance<URLSpan>().map { it.url },
		)
	}

	@Test fun leavesIdentifiersAndLookalikesAlone() {
		val ids = listOf(
			"a@www.example.org",
			"www.example.org@test.org",
			"@a:www.example.org",
			"#www.example.org:test.org",
		)
		val message = ids.joinToString(" ") + " example.org www. www.example xwww.example.org " +
			"www2.example.org foo.www.example.org /www.example.org www.example.orgé"
		assertFalse(ConnectorMessageLinks.hasWebLink(message))
		val spans = links(message)
		assertTrue(spans.none { it is URLSpan })
		assertEquals(if (BuildConfig.MATRIX_CONNECTOR_ENABLED) ids.size else 0, spans.size)
	}
}
