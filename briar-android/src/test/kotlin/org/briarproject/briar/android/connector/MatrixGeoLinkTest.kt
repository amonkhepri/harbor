package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Looper
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.widget.LinkDialogFragment
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources.MATRIX
import org.briarproject.briar.api.connector.ConnectorSources.TELEGRAM
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixGeoLinkTest {
	private val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
	private val view = TextView(activity)

	private fun links(msg: String, src: ConnectorSource = MATRIX): List<ClickableSpan> {
		view.text = msg
		ConnectorMessageLinks.linkify(view)
		ConnectorMessageLinks.linkifyMatrixIds(view, src)
		assertEquals(msg, view.text.toString())
		val text = view.text as? Spanned ?: return emptyList()
		return text.getSpans(0, text.length, ClickableSpan::class.java).sortedBy(text::getSpanStart)
	}

	private fun ranges(msg: String, src: ConnectorSource = MATRIX): List<String> =
		links(msg, src).map {
			val text = view.text as Spanned
			msg.substring(text.getSpanStart(it), text.getSpanEnd(it))
		}

	@Test fun linkifiesValidGeoUrisParametersAndExcludesPunctuation() {
		val valid = listOf(
			"geo:-90,-180",
			"geo:90,180",
			"geo:48.198634,16.371648,-12.5",
			"GEO:52.52,13.405;u=35",
			"geo:52.52,13.405;CRS=WGS84;u=40.5;foo=bar%20baz",
			"geo:52.52,13.405;label=home(1);box=[1];flag",
		)
		val message = "(${valid[0]}), [${valid[1]}]. <${valid[2]}>! „${valid[3]}“ " +
			"«${valid[4]}» At ${valid[5]}: ok?"
		assertEquals(if (BuildConfig.MATRIX_CONNECTOR_ENABLED) valid else emptyList(), ranges(message))
	}

	@Test fun rejectsOutOfRangeAndMalformedGeoUris() {
		for (uri in listOf(
			"geo:90.0001,0", "geo:-90.0001,0", "geo:90.00000000000000001,0",
			"geo:0,180.0001", "geo:0,-180.0001", "geo:", "geo:52.52", "geo:52.52,13.4,1,2",
			"geo:+52.52,13.4", "geo:.5,13.4", "geo:52.,13.4", "geo:1e2,13.4",
			"geo://52.52,13.4", "geo:52.52,13.4/", "geo:52.52,13.4#frag", "geo:52.52,13.4?z=15",
			"pregeo:52.52,13.4", "example.org/(geo:52.52,13.4)", "geo:52.52,13.4;u=-1",
			"geo:52.52,13.4;u=abc", "geo:52.52,13.4;u=", "geo:52.52,13.4;crs=mars",
			"geo:52.52,13.4;u=5;crs=wgs84", "geo:52.52,13.4;a=1;u=5", "geo:52.52,13.4;a=1;A=2",
			"geo:52.52,13.4;a=", "geo:52.52,13.4;;u=5", "geo:52.52,13.4;a=%2",
			"geo:52.52,13.4;a=%。", "geo:52.52,13.4;a=%0A",
		)) {
			assertEquals(uri, 0, links(uri).size)
		}
	}

	@Test fun preservesWebAndMatrixLinksAndIgnoresTelegram() {
		val web = listOf("https://example.org/(geo:52.52,13.405)", "https://matrix.to/#/#r:a.org")
		val matrix = listOf("@alice:example.org", "a@example.org", "matrix:r/room:example.org")
		val geo = "geo:52.52,13.405;u=35"
		val message = "${web[0]} ${web[1]} ${matrix.joinToString(" ")} **$geo**."
		val expected = if (BuildConfig.MATRIX_CONNECTOR_ENABLED) web + matrix + geo else web
		assertEquals(expected, ranges(message))
		assertEquals(emptyList<String>(), ranges(geo, TELEGRAM))
	}

	@Test fun tapConfirmsAndOpensMapAppOrReportsUnavailable() {
		activity.setTheme(R.style.BriarTheme)
		val normalized = "geo:52.52,13.405;u=35"
		val spans = links("Meet at <GEO:52.52,13.405;u=35>.")
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			assertEquals(0, spans.size)
			return
		}
		fun openDialog(): View {
			spans.single().onClick(view)
			shadowOf(Looper.getMainLooper()).idle()
			return activity.supportFragmentManager.fragments
				.filterIsInstance<LinkDialogFragment>().single().requireView()
		}

		val noMap = openDialog()
		assertEquals(normalized, noMap.findViewById<TextView>(R.id.urlView).text.toString())
		assertEquals(View.GONE, noMap.findViewById<Button>(R.id.openInHarborButton).visibility)
		assertNull(shadowOf(activity).nextStartedActivity)
		noMap.findViewById<Button>(R.id.openButton).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertNull(shadowOf(activity).nextStartedActivity)
		val unavailable = activity.getString(R.string.error_start_activity)
		assertEquals(unavailable, ShadowToast.getTextOfLatestToast())

		val info = ResolveInfo().apply { activityInfo = ActivityInfo() }
		info.activityInfo.packageName = "org.example.maps"
		info.activityInfo.name = "Map"
		val target = Uri.parse(normalized)
		shadowOf(activity.packageManager)
			.addResolveInfoForIntent(Intent(Intent.ACTION_VIEW, target), info)
		openDialog().findViewById<Button>(R.id.openButton).performClick()
		val started = shadowOf(activity).nextStartedActivity
		assertEquals(Intent.ACTION_VIEW, started.action)
		assertEquals(target, started.data)
	}
}
