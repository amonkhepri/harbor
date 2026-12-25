package org.briarproject.briar.android.connector

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Looper
import android.text.Spannable
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.matrix.MatrixSetupActivity
import org.briarproject.briar.android.widget.LinkDialogFragment
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorMessageLinksTest {

	@Test
	fun testHttpAndHttpsUrlsGetSpans() {
		val context = RuntimeEnvironment.getApplication()
		val samples = mapOf(
			"https://example.com" to listOf("https://example.com"),
			"http://example.org/path?arg=1#hash" to listOf("http://example.org/path?arg=1#hash"),
			"HTTP://EXAMPLE.COM/UPPER" to listOf("http://EXAMPLE.COM/UPPER"),
			"HTTPS://SECURE.ORG" to listOf("https://SECURE.ORG"),
			"hTtPs://mixed.case.com/path" to listOf("https://mixed.case.com/path"),
			"Check https://example.com." to listOf("https://example.com"),
			"Visit (https://example.com/test) today!" to listOf("https://example.com/test"),
			"See https://en.wikipedia.org/wiki/Foo_(bar) now" to
				listOf("https://en.wikipedia.org/wiki/Foo_(bar)"),
			"(https://en.wikipedia.org/wiki/Foo_(bar))." to
				listOf("https://en.wikipedia.org/wiki/Foo_(bar)"),
			"https://example.com/a) text" to listOf("https://example.com/a"),
			"https://example.com/a(b" to listOf("https://example.com/a"),
			"Two links: http://first.org and https://second.org/doc" to
				listOf("http://first.org", "https://second.org/doc"),
		)

		for ((sample, expected) in samples) {
			val textView = TextView(context)
			textView.text = sample
			ConnectorMessageLinks.linkify(textView)

			val spannable = textView.text as? Spannable
			assertNotNull("Text should be Spannable for '$sample'", spannable)
			val spans = spannable!!.getSpans(0, spannable.length, URLSpan::class.java)
			val urls = spans.map { it.url }
			assertEquals("URLs matched for '$sample'", expected, urls)
			assertNotNull("MovementMethod should be set for '$sample'", textView.movementMethod)
			assertTrue("hasWebLink should match for '$sample'", ConnectorMessageLinks.hasWebLink(sample))
		}
	}

	@Test
	fun testDisallowedSchemesAndMatrixTextDoNotGetSpans() {
		val context = RuntimeEnvironment.getApplication()
		val samples = listOf(
			"javascript:alert(1)",
			"intent://scan/#Intent;scheme=zxing;end",
			"file:///etc/passwd",
			"content://media/external/images/media/1",
			"matrix:r/room:example.org",
			"bare matrix: text",
			"!roomid:matrix.org",
			"@alice:example.com",
			"#channel:matrix.org",
			"user@example.com",
			"+1234567890",
			"plain text with no link at all",
		)

		for (sample in samples) {
			val textView = TextView(context)
			textView.text = sample
			ConnectorMessageLinks.linkify(textView)

			val spannable = textView.text as? Spannable
			val spans = spannable?.getSpans(0, spannable.length, URLSpan::class.java) ?: emptyArray()
			assertEquals("No spans expected for '$sample'", 0, spans.size)
			assertNull("MovementMethod should be null for '$sample'", textView.movementMethod)
			assertFalse("hasWebLink should be false for '$sample'", ConnectorMessageLinks.hasWebLink(sample))
		}
	}

	@Test
	fun testAllTouchScenarios() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val textView = TextView(activity)
		parent.addView(textView)
		activity.setContentView(parent)

		var parentClicked = false
		var parentLongClicked = false
		parent.setOnClickListener { parentClicked = true }
		parent.setOnLongClickListener {
			parentLongClicked = true
			true
		}

		var clickedUrl: String? = null
		textView.text = "https://example.com other text"
		ConnectorMessageLinks.linkify(textView) { clickedUrl = it }

		activity.window.decorView.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
		)
		activity.window.decorView.layout(0, 0, 1000, 100)

		// 1. Short tap on link triggers link click
		val downLink = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
		val upLink = MotionEvent.obtain(0, 50, MotionEvent.ACTION_UP, 10f, 10f, 0)
		parent.dispatchTouchEvent(downLink)
		parent.dispatchTouchEvent(upLink)
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals("https://example.com", clickedUrl)
		assertFalse("Parent click should not fire", parentClicked)
		assertFalse("Parent long click should not fire", parentLongClicked)

		// 2. Long press on link triggers action menu on parent and does NOT click link
		clickedUrl = null
		parentClicked = false
		parentLongClicked = false
		val downLink2 = MotionEvent.obtain(100, 100, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
		parent.dispatchTouchEvent(downLink2)
		shadowOf(Looper.getMainLooper()).idleFor(
			Duration.ofMillis(ViewConfiguration.getLongPressTimeout().toLong() + 100),
		)
		val upLink2 = MotionEvent.obtain(100, 700, MotionEvent.ACTION_UP, 10f, 10f, 0)
		parent.dispatchTouchEvent(upLink2)
		shadowOf(Looper.getMainLooper()).idle()
		assertNull("Link should not be clicked after long press", clickedUrl)
		assertTrue("Parent long click should fire on link long press", parentLongClicked)
		assertFalse("Parent click should not fire", parentClicked)

		// 3. Short tap outside link triggers parent click (e.g. retry failed send)
		clickedUrl = null
		parentClicked = false
		parentLongClicked = false
		val downOutside = MotionEvent.obtain(1000, 1000, MotionEvent.ACTION_DOWN, 800f, 10f, 0)
		val upOutside = MotionEvent.obtain(1000, 1050, MotionEvent.ACTION_UP, 800f, 10f, 0)
		parent.dispatchTouchEvent(downOutside)
		parent.dispatchTouchEvent(upOutside)
		shadowOf(Looper.getMainLooper()).idle()
		assertNull("Link should not be clicked", clickedUrl)
		assertTrue("Parent click should fire", parentClicked)
		assertFalse("Parent long click should not fire", parentLongClicked)

		// 4. Long press outside link triggers parent long click
		clickedUrl = null
		parentClicked = false
		parentLongClicked = false
		val downOutside2 = MotionEvent.obtain(2000, 2000, MotionEvent.ACTION_DOWN, 800f, 10f, 0)
		parent.dispatchTouchEvent(downOutside2)
		shadowOf(Looper.getMainLooper()).idleFor(
			Duration.ofMillis(ViewConfiguration.getLongPressTimeout().toLong() + 100),
		)
		val upOutside2 = MotionEvent.obtain(2000, 2700, MotionEvent.ACTION_UP, 800f, 10f, 0)
		parent.dispatchTouchEvent(upOutside2)
		shadowOf(Looper.getMainLooper()).idle()
		assertNull("Link should not be clicked", clickedUrl)
		assertTrue("Parent long click should fire", parentLongClicked)

		// 5. Drag/scroll does not click link
		clickedUrl = null
		parentClicked = false
		parentLongClicked = false
		val slop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
		val downDrag = MotionEvent.obtain(3000, 3000, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
		val moveDrag = MotionEvent.obtain(3000, 3050, MotionEvent.ACTION_MOVE, 10f + slop + 10f, 10f, 0)
		val upDrag = MotionEvent.obtain(3000, 3100, MotionEvent.ACTION_UP, 10f + slop + 10f, 10f, 0)
		parent.dispatchTouchEvent(downDrag)
		parent.dispatchTouchEvent(moveDrag)
		parent.dispatchTouchEvent(upDrag)
		shadowOf(Looper.getMainLooper()).idle()
		assertNull("Link should not be clicked after drag", clickedUrl)
	}

	@Test
	fun testMismatchedAndStrayReleasesDoNotClick() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val textView = TextView(activity)
		activity.setContentView(textView)
		val clicked = mutableListOf<String>()
		textView.text = "https://a.org https://b.org"
		ConnectorMessageLinks.linkify(textView) { clicked.add(it) }
		textView.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
		)
		textView.layout(0, 0, 1000, 100)
		val buffer = textView.text as Spannable
		val secondX = textView.layout.getPrimaryHorizontal(textView.text.indexOf("https://b")) + 2f
		val movement = textView.movementMethod
		fun touch(action: Int, x: Float) {
			val event = MotionEvent.obtain(0, 0, action, x, 10f, 0)
			movement.onTouchEvent(textView, buffer, event)
			event.recycle()
		}

		touch(MotionEvent.ACTION_DOWN, 2f)
		touch(MotionEvent.ACTION_UP, secondX)
		touch(MotionEvent.ACTION_UP, secondX)
		assertTrue("Mismatched and stray releases must not click", clicked.isEmpty())
	}

	@Test
	fun testSecondDownCancelsFirstViewsLongPress() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val first = TextView(activity)
		val second = TextView(activity)
		parent.addView(first)
		parent.addView(second)
		activity.setContentView(parent)
		var longClicks = 0
		parent.setOnLongClickListener {
			longClicks++
			true
		}
		for (view in listOf(first, second)) {
			view.text = "https://example.com"
			ConnectorMessageLinks.linkify(view)
			view.measure(
				View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
			)
			view.layout(0, 0, 1000, 100)
		}
		fun touch(view: TextView, action: Int) {
			val event = MotionEvent.obtain(0, 0, action, 10f, 10f, 0)
			view.movementMethod.onTouchEvent(view, view.text as Spannable, event)
			event.recycle()
		}
		touch(first, MotionEvent.ACTION_DOWN)
		touch(second, MotionEvent.ACTION_DOWN)
		touch(second, MotionEvent.ACTION_CANCEL)
		shadowOf(Looper.getMainLooper()).idleFor(
			Duration.ofMillis(ViewConfiguration.getLongPressTimeout().toLong() + 100),
		)
		assertEquals("First view must not retain a stale long press", 0, longClicks)
	}

	@Test
	fun testLinkTapShowsLinkDialogFragmentByDefault() {
		val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val textView = TextView(activity)
		parent.addView(textView)
		activity.setContentView(parent)

		textView.text = "https://matrix.org"
		ConnectorMessageLinks.linkify(textView)

		activity.window.decorView.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
		)
		activity.window.decorView.layout(0, 0, 1000, 100)

		val downLink = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
		val upLink = MotionEvent.obtain(0, 50, MotionEvent.ACTION_UP, 10f, 10f, 0)
		parent.dispatchTouchEvent(downLink)
		parent.dispatchTouchEvent(upLink)
		shadowOf(Looper.getMainLooper()).idle()
		activity.supportFragmentManager.executePendingTransactions()

		val tag = LinkDialogFragment.newInstance("https://matrix.org").uniqueTag
		val dialog = activity.supportFragmentManager.findFragmentByTag(tag)
		assertNotNull("LinkDialogFragment should be shown", dialog)
		assertTrue(dialog is LinkDialogFragment)
	}

	@Test
	fun testVerticalTouchOutsideLineBoundsDoesNotClickLink() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val textView = TextView(activity)
		textView.setPadding(0, 40, 0, 40)
		parent.addView(textView)
		activity.setContentView(parent)

		var parentClicked = false
		parent.setOnClickListener { parentClicked = true }

		var clickedUrl: String? = null
		textView.text = "https://example.com"
		ConnectorMessageLinks.linkify(textView) { clickedUrl = it }

		activity.window.decorView.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
		)
		activity.window.decorView.layout(0, 0, 1000, 200)

		// Tap in top padding (y = 10, while padding is 40)
		val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
		val up = MotionEvent.obtain(0, 50, MotionEvent.ACTION_UP, 10f, 10f, 0)
		parent.dispatchTouchEvent(down)
		parent.dispatchTouchEvent(up)
		shadowOf(Looper.getMainLooper()).idle()

		assertNull("Link should not be clicked when tapping vertical padding", clickedUrl)
		assertTrue("Parent click should fire for touch in padding", parentClicked)
	}

	@Test
	fun testDetachedViewDuringPendingLongPressDoesNotTriggerAction() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val textView = TextView(activity)
		parent.addView(textView)
		activity.setContentView(parent)

		var parentLongClicked = false
		parent.setOnLongClickListener {
			parentLongClicked = true
			true
		}

		var clickedUrl: String? = null
		textView.text = "https://example.com"
		ConnectorMessageLinks.linkify(textView) { clickedUrl = it }

		activity.window.decorView.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
		)
		activity.window.decorView.layout(0, 0, 1000, 100)

		val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
		parent.dispatchTouchEvent(down)

		// Detach view before long press triggers
		parent.removeView(textView)

		shadowOf(Looper.getMainLooper()).idleFor(
			Duration.ofMillis(ViewConfiguration.getLongPressTimeout().toLong() + 100),
		)

		val up = MotionEvent.obtain(0, 600, MotionEvent.ACTION_UP, 10f, 10f, 0)
		parent.dispatchTouchEvent(up)
		shadowOf(Looper.getMainLooper()).idle()

		assertNull("Link should not be clicked after detachment", clickedUrl)
		assertFalse("Parent long click should not fire when view was detached", parentLongClicked)
	}

	@Test
	fun testMatrixToRoomAndUserLinksYieldTheirIdentifier() {
		val accepted = mapOf(
			"https://matrix.to/#/#room:example.org" to "#room:example.org",
			"https://matrix.to/#/%23room%3Aexample.org" to "#room:example.org",
			"https://MATRIX.TO/#/!abc:example.org?via=a.org&via=b.org" to "!abc:example.org",
			"https://matrix.to/#/@bob:example.org:8448/" to "@bob:example.org:8448",
			"https://matrix.to/#/%40bob%3Aexample.org" to "@bob:example.org",
		)
		for ((url, expected) in accepted) {
			assertEquals(url, expected, ConnectorMessageLinks.matrixToIdentifier(url))
		}
	}

	@Test
	fun testEventLookAlikeAndMalformedLinksAreNotOffered() {
		val rejected = listOf(
			"http://matrix.to/#/#room:example.org",
			"https://matrix.to.evil.org/#/#room:example.org",
			"https://evilmatrix.to/#/#room:example.org",
			"https://matrix.to@evil.org/#/#room:example.org",
			"https://evil.org/https://matrix.to/#/#room:example.org",
			"https://matrix.to:444/#/#room:example.org",
			"https://matrix.to/?x=1#/#room:example.org",
			"https://matrix.to/#/",
			"https://matrix.to/#/room:example.org",
			"https://matrix.to/#/#room",
			"https://matrix.to/#/!abc:example.org/\$event",
			"https://matrix.to/#/!abc:example.org%2F\$event",
			"https://matrix.to/#/#room:example.org?action=join",
			"https://matrix.to/#/#room:example.org?via=a.org&x=1",
			"https://matrix.to/#/%23room%3Aexample.org%3Fx",
			"https://matrix.to/#/%2523room:example.org",
			"https://matrix.to/#/#ro%20om:example.org",
			"https://matrix.to/#/#ro%E2%80%AEom:example.org",
			"https://matrix.to/#/#room%:example.org",
			"https://matrix.to/#/#room%FF:example.org",
			"https://matrix.to/#/#" + "a".repeat(255) + ":example.org",
		)
		for (url in rejected) {
			assertNull(url, ConnectorMessageLinks.matrixToIdentifier(url))
		}
	}

	@Test
	fun testMatrixToLinksInMessageTextAreNotCutIntoAnotherTarget() {
		fun clickedUrls(message: String): List<String> {
			val textView = TextView(RuntimeEnvironment.getApplication())
			textView.text = message
			val clicked = mutableListOf<String>()
			ConnectorMessageLinks.linkify(textView) { clicked.add(it) }
			val text = textView.text as Spannable
			text.getSpans(0, text.length, URLSpan::class.java).forEach { it.onClick(textView) }
			return clicked
		}

		val notOffered = listOf(
			"https://matrix.to/#/!abc:example.org/\$ev123?via=a.org",
			"https://matrix.to/#/#room:example.org/\$ev123",
			"https://matrix.to/#/#room:ex\u00e4mple.org",
			"https://matrix.to/#/#room:ex\uD83D\uDE00.org",
			"https://matrix.to/#/#room:ex\u200Bample.org",
			"https://matrix.to/#/#room:example.org^x",
			"https://matrix.to/#/#room:example.org?via=a.org&x=$1",
		)
		for (url in notOffered) {
			val clicked = clickedUrls("see $url now")
			assertEquals(listOf(url), clicked)
			assertNull(url, ConnectorMessageLinks.matrixToIdentifier(clicked.single()))
		}
		val room = "https://matrix.to/#/#room:example.org"
		for (message in listOf("see $room.", "($room)", "<$room>", "\"$room\"", "**$room**")) {
			assertEquals(message, listOf(room), clickedUrls(message))
		}
	}

	@Test
	fun testLinkDialogOpensMatrixLinkInHarborOnlyWhenOffered() {
		val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
		activity.setTheme(R.style.BriarTheme)
		fun harborButton(url: String): Button {
			val dialog = LinkDialogFragment.newInstance(url)
			dialog.showNow(activity.supportFragmentManager, url)
			return dialog.requireView().findViewById(R.id.openInHarborButton)
		}

		assertEquals(View.GONE, harborButton("https://example.org").visibility)
		val button = harborButton("https://matrix.to/#/#room:example.org")
		val offered = BuildConfig.MATRIX_CONNECTOR_ENABLED
		assertEquals(if (offered) View.VISIBLE else View.GONE, button.visibility)
		assertNull(shadowOf(activity).nextStartedActivity)
		if (offered) {
			button.performClick()
			val started = shadowOf(activity).nextStartedActivity
			assertEquals(MatrixSetupActivity::class.java.name, started.component?.className)
			assertEquals("#room:example.org", started.getStringExtra("roomIdentifier"))
		}
	}

	@Test
	fun testWellFormedUserIdsInMatrixTextBecomeTappable() {
		val accepted = mapOf(
			"@alice:example.org" to "@alice:example.org",
			"ask @alice:example.org." to "@alice:example.org",
			"(@a.b_c=d-e/f+g:sub.example.org), ok?" to "@a.b_c=d-e/f+g:sub.example.org",
			"\u201c@alice:example.org\u201d" to "@alice:example.org",
			"@alice:example.org: hi" to "@alice:example.org",
			"@alice:localhost:8448!" to "@alice:localhost:8448",
			"@alice:192.168.0.1:65535" to "@alice:192.168.0.1:65535",
			"@alice:[2001:db8::1]:8448." to "@alice:[2001:db8::1]:8448",
		)
		for ((message, expected) in accepted) {
			val ids = if (BuildConfig.MATRIX_CONNECTOR_ENABLED) listOf(expected) else emptyList()
			assertEquals(message, ids, tappedIds(message))
		}
	}

	@Test
	fun testLookAlikesAndUserIdsInsideAddressesStayPlain() {
		val rejected = listOf(
			"alice@example.org:8448",
			"mail@alice:example.org",
			"https://example.org/@alice:example.org",
			"https://example.org/?u=(@alice:example.org)",
			"https://matrix.to/#/@alice:example.org",
			"example.org/'@alice:example.org'",
			"@alice:ex\u00e4mple.org",
			"@alice:ex\u200Bample.org",
			"@alice:example_org",
			"@alice:example..org",
			"@alice:-example.org",
			"@alice:example.org:0",
			"@alice:example.org:65536",
			"@alice:example.org:123456",
			"@alice:999.1.1.1",
			"@alice:1.2.3",
			"@alice:[1:2]",
			"@alice:[2001:db8::1",
			"@:example.org",
			"@alice",
			"@" + "a".repeat(250) + ":example.org",
		)
		for (message in rejected) {
			assertEquals(message, emptyList<String>(), tappedIds(message))
		}
	}

	@Test
	fun testRoomAliasesInMatrixTextBecomeTappable() {
		val accepted = mapOf(
			"#room:example.org" to "#room:example.org",
			"join #room:example.org." to "#room:example.org",
			"(#a.b_c=d-e/f+g:sub.example.org:8448), ok?" to
				"#a.b_c=d-e/f+g:sub.example.org:8448",
			"#caf\u00e9:example.org!" to "#caf\u00e9:example.org",
		)
		for ((message, expected) in accepted) {
			val ids = if (BuildConfig.MATRIX_CONNECTOR_ENABLED) listOf(expected) else emptyList()
			assertEquals(message, ids, tappedIds(message))
		}
	}

	@Test
	fun testHashtagsAndUrlFragmentsStayPlain() {
		val rejected = listOf(
			"#harbor",
			"#harbor: news",
			"issue #12:30",
			"C#room:example.org",
			"##room:example.org",
			"https://example.org/#room:example.org",
			"https://example.org/page#room:example.org",
			"https://example.org/?tag=(#room:example.org)",
			"https://matrix.to/#/#room:example.org",
			"#room:ex\u00e4mple.org",
			"#ro\u200Bom:example.org",
			"#" + "\u00e9".repeat(130) + ":example.org",
		)
		for (message in rejected) {
			assertEquals(message, emptyList<String>(), tappedIds(message))
		}
	}

	@Test
	fun testTelegramTextKeepsOnlyItsWebLinks() {
		val message = "@alice:example.org #room:example.org https://example.org"
		assertEquals(emptyList<String>(), tappedIds(message, ConnectorSources.TELEGRAM))
	}

	@Test
	fun testLongPressOnUserIdGoesToTheRow() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val textView = TextView(activity)
		parent.addView(textView)
		activity.setContentView(parent)
		var longClicks = 0
		parent.setOnLongClickListener {
			longClicks++
			true
		}
		textView.text = "@alice:example.org"
		ConnectorMessageLinks.linkify(textView)
		ConnectorMessageLinks.linkifyMatrixIds(textView, ConnectorSources.MATRIX)
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) return
		textView.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
		)
		textView.layout(0, 0, 1000, 100)
		fun touch(action: Int) {
			val event = MotionEvent.obtain(0, 0, action, 10f, 10f, 0)
			textView.movementMethod.onTouchEvent(textView, textView.text as Spannable, event)
			event.recycle()
		}

		touch(MotionEvent.ACTION_DOWN)
		shadowOf(Looper.getMainLooper()).idleFor(
			Duration.ofMillis(ViewConfiguration.getLongPressTimeout().toLong() + 100),
		)
		touch(MotionEvent.ACTION_UP)

		assertEquals(1, longClicks)
		assertNull(shadowOf(activity).nextStartedActivity)
	}

	@Test
	fun testEmailAddressesConfirmTheFullAddressBeforeOpeningMail() {
		val accepted = mapOf(
			"alice@example.org" to "alice@example.org",
			"write to alice@example.org." to "alice@example.org",
			"(a.b+c_d%e-f@mail.example.co.uk), ok?" to "a.b+c_d%e-f@mail.example.co.uk",
			"<o'brien@example.org>!" to "o'brien@example.org",
			"'bob@example.org': hi" to "bob@example.org",
		)
		for ((message, address) in accepted) {
			val (activity, spans, textView) = emailSpans(message)
			if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) {
				assertEquals(message, 0, spans.size)
				continue
			}
			spans.single().onClick(textView)
			val dialog = ShadowDialog.getLatestDialog() as AlertDialog
			shadowOf(Looper.getMainLooper()).idle()
			assertEquals(
				"Write an email to $address?",
				dialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
			)
			assertNull("Nothing opens before confirming", shadowOf(activity).nextStartedActivity)
			dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
			shadowOf(Looper.getMainLooper()).idle()
			val started = shadowOf(activity).nextStartedActivity
			assertEquals(message, Intent.ACTION_SENDTO, started.action)
			assertEquals(message, "mailto", started.data!!.scheme)
			assertEquals(message, address, started.data!!.schemeSpecificPart)
		}
	}

	@Test
	fun testMatrixIdsUrlsAndMalformedAddressesAreNotEmailLinks() {
		val rejected = listOf(
			"@alice:example.org",
			"#room:example.org",
			"mail@alice:example.org",
			"alice@example.org:8448",
			"https://alice@example.org",
			"https://example.org/?to=(alice@example.org)",
			"example.org/alice@example.org",
			"mailto:alice@example.org",
			"a*alice@example.org",
			"jos\u00e9@example.org",
			"alice@ex\u00e4mple.org",
			"alice@example.org\u200B.evil",
			"alice@localhost",
			"alice@-example.org",
			"alice..b@example.org",
			"alice.@example.org",
			"a".repeat(250) + "@example.org",
		)
		for (message in rejected) {
			val textView = TextView(RuntimeEnvironment.getApplication())
			textView.text = message
			ConnectorMessageLinks.linkifyMatrixIds(textView, ConnectorSources.MATRIX)
			val text = textView.text as? Spannable
			val spans = text?.getSpans(0, text.length, ClickableSpan::class.java).orEmpty()
			assertFalse(message, spans.any { it.javaClass.simpleName == "EmailSpan" })
		}
		assertEquals(0, emailSpans("alice@example.org", ConnectorSources.TELEGRAM).second.size)
	}

	@Test
	fun testMissingMailAppShowsAnError() {
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) return
		val (activity, spans, textView) = emailSpans("alice@example.org")
		shadowOf(RuntimeEnvironment.getApplication()).checkActivities(true)
		spans.single().onClick(textView)
		val dialog = ShadowDialog.getLatestDialog() as AlertDialog
		dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertNull(shadowOf(activity).nextStartedActivity)
		assertEquals(
			activity.getString(R.string.error_start_activity),
			ShadowToast.getTextOfLatestToast(),
		)
	}

	private fun emailSpans(
		message: String,
		source: ConnectorSource = ConnectorSources.MATRIX,
	): Triple<Activity, List<ClickableSpan>, TextView> {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val textView = TextView(activity)
		textView.text = message
		ConnectorMessageLinks.linkifyMatrixIds(textView, source)
		val text = textView.text as? Spannable
		val spans = text?.getSpans(0, text.length, ClickableSpan::class.java).orEmpty()
		return Triple(activity, spans.toList(), textView)
	}

	/** Taps every Matrix ID span and returns the IDs Matrix setup was opened with. */
	private fun tappedIds(
		message: String,
		source: ConnectorSource = ConnectorSources.MATRIX,
	): List<String> {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val textView = TextView(activity)
		textView.text = message
		ConnectorMessageLinks.linkify(textView)
		ConnectorMessageLinks.linkifyMatrixIds(textView, source)
		val text = textView.text as? Spannable ?: return emptyList()
		return text.getSpans(0, text.length, ClickableSpan::class.java)
			.filter { it !is URLSpan }
			.map {
				it.onClick(textView)
				val started = shadowOf(activity).nextStartedActivity
				assertEquals(MatrixSetupActivity::class.java.name, started.component?.className)
				started.getStringExtra(MatrixSetupActivity.EXTRA_DIRECT_CHAT_USER_ID)
					?: started.getStringExtra("roomIdentifier")!!
			}
	}
}
