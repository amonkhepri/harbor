package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Looper
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.widget.LinkDialogFragment
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources.MATRIX
import org.briarproject.briar.api.connector.ConnectorSources.TELEGRAM
import org.briarproject.briar.matrix.DisabledMatrixConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import org.robolectric.util.ReflectionHelpers.callInstanceMethod
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixLocationMessageTest {
	private val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
		.apply { setTheme(R.style.BriarTheme) }
	private val adapter = ConnectorConversationAdapter(onCopyClicked = {})
	private val holder = adapter.onCreateViewHolder(FrameLayout(activity), 0)
		as ConnectorConversationAdapter.MessageViewHolder

	// Accessibility actions and the link dialog both need the row in a window.
	init {
		activity.setContentView(holder.itemView)
	}
	private val openInMaps = activity.getString(R.string.connector_message_open_in_maps)

	private fun message(
		body: String = "Meeting point",
		uri: String? = "geo:52.52,13.405;u=35",
		type: ConnectorMessageType = ConnectorMessageType.TEXT,
	) = ConnectorMessage(
		MATRIX, "room", "\$event", 1, false, body, 1L, type,
		isLocation = true, locationUri = uri,
	)

	private fun item(message: ConnectorMessage = message()) =
		ConnectorConversationMessageItem.fromMessages(listOf(message)).single()

	private fun actions() = holder.itemView.createAccessibilityNodeInfo().actionList
		.filter { it.label != null }.associate { it.label.toString() to it.id }

	private fun shownText() =
		holder.itemView.findViewById<TextView>(R.id.connectorMessageText).text.toString()

	@Test fun labelsLocationsAndKeepsBlankBodies() {
		holder.bind(item())
		assertEquals(
			activity.getString(R.string.connector_message_location_row, "Meeting point"),
			shownText(),
		)
		holder.bind(item(message(body = " ", uri = null)))
		assertEquals(activity.getString(R.string.connector_message_location), shownText())
		assertFalse(activity.getString(R.string.connector_conversation_copy_text) in actions())
	}

	@Test fun searchHighlightMarksTheBodyNotTheLabel() {
		val found = item(message(body = "cat"))
		holder.bind(found, false, false, 0..2)
		val shown = holder.itemView.findViewById<TextView>(R.id.connectorMessageText).text as Spanned
		val span = shown.getSpans(0, shown.length, BackgroundColorSpan::class.java).single()
		assertEquals(shown.toString().lastIndexOf("cat"), shown.getSpanStart(span))
		assertEquals(shown.length, shown.getSpanEnd(span))
	}

	@Test fun previewsAndResultListsLabelABlankLocation() {
		val blank = item(message(body = " "))
		val label = activity.getString(R.string.connector_message_location)
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val room = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
			.apply { setTheme(R.style.BriarTheme) }
		setField(room, "connector", DisabledMatrixConnector())
		setField(room, "threadId", "room")
		setField(room, "composeBar", View(room))
		setField(room, "replyTarget", ConnectorReplyTarget(blank.connectorMessageId, "old"))

		callInstanceMethod<Unit>(
			room,
			"reconcileReplyTarget",
			from(List::class.java, listOf(blank)),
		)
		assertEquals(label, getField<ConnectorReplyTarget>(room, "replyTarget").preview)

		val result = callInstanceMethod<String>(
			room,
			"formatFindResultLabel",
			from(ConnectorConversationMessageItem::class.java, blank),
		)
		assertTrue(result, result.endsWith(label))
		val named = item()
		assertSame(named, named.withLocationLabel(activity.resources))
	}

	@Test fun offersMapsOnlyForValidBoundedMatrixUris() {
		val longest = "geo:1,2;a=" + "b".repeat(246)
		val valid = item()
		val expected = if (BuildConfig.MATRIX_CONNECTOR_ENABLED) "geo:52.52,13.405;u=35" else null
		assertEquals(expected, ConnectorMessageLinks.locationMapUri(valid))
		assertEquals(
			BuildConfig.MATRIX_CONNECTOR_ENABLED,
			ConnectorMessageLinks.locationMapUri(valid.copy(locationUri = longest)) != null,
		)
		val rejected = listOf(
			null,
			"",
			"geo:",
			"geo:91,0",
			"geo:1,2?q=3",
			"https://example.org",
			"geo:1,2 ",
			longest + "b",
		)
		for (uri in rejected) {
			holder.bind(valid.copy(locationUri = uri))
			assertFalse(uri.toString(), openInMaps in actions())
		}
		for (other in listOf(valid.copy(isLocation = false), valid.copy(connectorSource = TELEGRAM))) {
			assertNull(ConnectorMessageLinks.locationMapUri(other))
		}
	}

	@Test fun deletedLocationDropsItsUri() {
		val deleted = item(message(type = ConnectorMessageType.DELETED))
		assertFalse(deleted.isLocation)
		assertNull(deleted.locationUri)
		val merged = ConnectorConversationMessageItem.fromMessages(
			listOf(message(), message(type = ConnectorMessageType.DELETED)),
		).single()
		assertNull(merged.locationUri)
	}

	@Test fun openInMapsConfirmsBeforeHandoffAndLogsNoCoordinates() {
		ShadowLog.clear()
		holder.bind(item(message(body = "")))
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			assertFalse(openInMaps in actions())
			return
		}
		val target = Uri.parse("geo:52.52,13.405;u=35")
		fun openDialog(): Button {
			val action = actions().getValue(openInMaps)
			assertTrue(holder.itemView.performAccessibilityAction(action, null))
			shadowOf(Looper.getMainLooper()).idle()
			assertNull(shadowOf(activity).nextStartedActivity)
			return activity.supportFragmentManager.fragments
				.filterIsInstance<LinkDialogFragment>().single().requireView()
				.findViewById(R.id.openButton)
		}
		openDialog().performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertNull(shadowOf(activity).nextStartedActivity)
		assertEquals(
			activity.getString(R.string.error_start_activity),
			ShadowToast.getTextOfLatestToast(),
		)

		val info = ResolveInfo().apply { activityInfo = ActivityInfo() }
		info.activityInfo.packageName = "org.example.maps"
		info.activityInfo.name = "Map"
		shadowOf(activity.packageManager)
			.addResolveInfoForIntent(Intent(Intent.ACTION_VIEW, target), info)
		openDialog().performClick()
		assertEquals(target, shadowOf(activity).nextStartedActivity.data)
		assertTrue(ShadowLog.getLogs().none { "52.52" in "${it.msg} ${it.throwable}" })
	}
}
