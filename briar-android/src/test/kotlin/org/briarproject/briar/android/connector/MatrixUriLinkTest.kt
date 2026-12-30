package org.briarproject.briar.android.connector

import android.app.Application
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.matrix.MatrixSetupActivity
import org.briarproject.briar.android.widget.LinkDialogFragment
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixUriLinkTest {
	private val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
	private val view = TextView(activity)

	private fun links(message: String): List<ClickableSpan> {
		view.text = message
		ConnectorMessageLinks.linkify(view)
		ConnectorMessageLinks.linkifyMatrixIds(view, ConnectorSources.MATRIX)
		assertEquals(message, view.text.toString())
		val text = view.text as? Spanned ?: return emptyList()
		return text.getSpans(0, text.length, ClickableSpan::class.java).sortedBy(text::getSpanStart)
	}

	@Test fun preservesOtherLinksAndExcludesPunctuation() {
		val web = "https://example.org/(matrix:r/room:example.org)"
		val others = listOf(web, "a@example.org", "@bob:example.org")
		val uris = listOf("MATRIX:u/a+b:example.org", "matrix:roomid/abc:example.org?via=x.test")
		val message = others.joinToString(" ") + " (${uris[0]}), **${uris[1]}**."
		val spans = links(message)
		val text = view.text as Spanned
		val ranges = spans.map { message.substring(text.getSpanStart(it), text.getSpanEnd(it)) }
		assertEquals(if (BuildConfig.MATRIX_CONNECTOR_ENABLED) others + uris else listOf(web), ranges)
	}

	@Test fun excludesUnicodePunctuationAndColonsButKeepsIpv6Brackets() {
		val uri = "matrix:r/a:example.org"
		val ipv6 = "matrix:r/a:[2001:db8::1]"
		val message = "„$uri“ «$uri» $uri。 Join $uri: now [$uri] [Join $uri.] " +
			"«$ipv6» [$ipv6] [$ipv6:8448]."
		val spans = links(message)
		val ranges = spans.map {
			val text = view.text as Spanned
			message.substring(text.getSpanStart(it), text.getSpanEnd(it))
		}
		val expected = List(6) { uri } + listOf(ipv6, ipv6, "$ipv6:8448")
		assertEquals(if (BuildConfig.MATRIX_CONNECTOR_ENABLED) expected else emptyList(), ranges)
	}

	@Test fun rejectsMalformedOrEmbeddedTargetsWithoutLinkingPrefixes() {
		for (uri in listOf(
			"prematrix:r/a:example.org",
			"matrix://r/a:example.org",
			"matrix:r/a:example.org/e/msg",
			"matrix:r/a:example.org#fragment",
			"matrix:r/a:example.org%2",
			"matrix:r/a:example.org%。",
			"matrix:r/a:example.org/",
			"matrix:r/a:example.org#",
			"matrix:r/a:example.org-",
			"matrix:u/%0Auser:example.org",
			"matrix:u/name:example.org:65536",
			"matrix:roomid/a:example.orgé",
		)) {
			assertEquals(uri, 0, links(uri).size)
		}
	}

	@Test fun tapRequiresDialogChoiceBeforePrefillingSetup() {
		activity.setTheme(R.style.BriarTheme)
		val uri = "matrix:r/caf%C3%A9%3Aexample.org"
		val spans = links("See <$uri>.")
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			assertEquals(0, spans.size)
			return
		}
		spans.single().onClick(view)
		val manager = activity.supportFragmentManager
		manager.executePendingTransactions()
		val dialog = manager.fragments.filterIsInstance<LinkDialogFragment>().single()
		assertEquals(uri, dialog.requireView().findViewById<TextView>(R.id.urlView).text.toString())
		assertNull(shadowOf(activity).nextStartedActivity)
		val button = dialog.requireView().findViewById<Button>(R.id.openInHarborButton)
		assertEquals(View.VISIBLE, button.visibility)
		button.performClick()
		val intent = shadowOf(activity).nextStartedActivity
		assertEquals(MatrixSetupActivity::class.java.name, intent.component?.className)
		assertEquals("#café:example.org", intent.getStringExtra("roomIdentifier"))
	}
}
