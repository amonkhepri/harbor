package org.briarproject.briar.android.connector

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Looper
import android.text.Spannable
import android.text.style.ClickableSpan
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixDialAnExplicitTelLinkTest {
	private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
	private val view by lazy { TextView(activity) }
	private val number = "+12025550123"

	private fun spans(
		message: String,
		source: ConnectorSource = ConnectorSources.MATRIX,
	): List<ClickableSpan> {
		view.text = message
		ConnectorMessageLinks.linkifyMatrixIds(view, source)
		val text = view.text as? Spannable ?: return emptyList()
		return text.getSpans(0, text.length, ClickableSpan::class.java).toList()
	}

	private fun confirm(button: Int) {
		val dialog = ShadowDialog.getLatestDialog() as AlertDialog
		assertEquals(
			activity.getString(R.string.connector_dial_confirm, number),
			dialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
		)
		assertNull(shadowOf(activity).nextStartedActivity)
		dialog.getButton(button).performClick()
		shadowOf(Looper.getMainLooper()).idle()
	}

	@Test
	fun onlyConfirmedMatrixLinkOpensDialer() {
		val link = "TEL:$number"
		assertTrue(spans(link, ConnectorSources.TELEGRAM).isEmpty())
		val links = spans("Phone ($link).")
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			assertTrue(links.isEmpty())
			return
		}
		val span = links.single()
		val text = view.text as Spannable
		assertEquals(link, text.substring(text.getSpanStart(span), text.getSpanEnd(span)))
		span.onClick(view)
		confirm(AlertDialog.BUTTON_NEGATIVE)
		assertNull(shadowOf(activity).nextStartedActivity)
		span.onClick(view)
		confirm(AlertDialog.BUTTON_POSITIVE)
		val intent = shadowOf(activity).nextStartedActivity
		assertEquals(Intent.ACTION_DIAL, intent.action)
		assertEquals("tel:$number", intent.dataString)
	}

	@Test
	fun rejectsBareMalformedServiceAndEmbeddedNumbers() {
		for (message in listOf(
			number, "tel:12025550123", "tel:+0123456789", "tel:+123456", "tel:+1234567890123456",
			"tel:*123#", "tel:**21*$number#", "tel:$number#", "tel:$number%23", "tel:$number,123",
			"tel:$number;ext=42", "tel:$number?x", "tel:$number/1", "tel:$number\u200B",
			"xtel:$number", "https://example.org/(tel:$number)", "foo?to=(tel:$number)",
		)) {
			assertTrue(message, spans(message).isEmpty())
		}
	}

	@Test
	fun missingDialerShowsError() {
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) return
		val span = spans("tel:$number").single()
		shadowOf(RuntimeEnvironment.getApplication()).checkActivities(true)
		span.onClick(view)
		confirm(AlertDialog.BUTTON_POSITIVE)
		assertNull(shadowOf(activity).nextStartedActivity)
		assertEquals(
			activity.getString(R.string.error_start_activity),
			ShadowToast.getTextOfLatestToast(),
		)
	}
}
