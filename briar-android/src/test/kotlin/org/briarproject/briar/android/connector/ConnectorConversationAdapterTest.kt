package org.briarproject.briar.android.connector

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.graphics.Typeface
import android.os.Looper
import android.provider.Settings
import android.text.Spannable
import android.text.TextUtils
import android.text.style.URLSpan
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.os.ConfigurationCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.time.Duration
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorLocalEchoStatus.FAILED
import org.briarproject.briar.android.connector.ConnectorLocalEchoStatus.PENDING
import org.briarproject.briar.android.connector.ConnectorLocalEchoStatus.SENT
import org.briarproject.briar.android.util.UiUtils
import org.briarproject.briar.android.widget.LinkDialogFragment
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReceiptState
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorReactionSummary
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
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorConversationAdapterTest {

	@Test
	fun undecryptableRowShowsExplicitStateAndOnlySupportedRetry() {
		val context = RuntimeEnvironment.getApplication()
		val adapter = ConnectorConversationAdapter()
		val item = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"room",
			"event",
			1_000L,
			false,
			"",
			ConnectorMessageType.UNDECRYPTABLE,
			decryptionSessionId = "session",
		)
		adapter.submitList(listOf(ConnectorConversationRow.Message(item)))
		val holder = adapter.onCreateViewHolder(FrameLayout(context), adapter.getItemViewType(0))
		var retried: String? = null
		adapter.onDecryptClicked = { retried = it.decryptionSessionId }
		adapter.onBindViewHolder(holder, 0)
		val text = holder.itemView.findViewById<TextView>(R.id.connectorMessageText)
		val retry = holder.itemView.findViewById<View>(R.id.connectorDecryptRetry)
		assertEquals(context.getString(R.string.connector_message_undecryptable), text.text.toString())
		assertEquals(View.VISIBLE, retry.visibility)
		retry.performClick()
		assertEquals("session", retried)
		adapter.onDecryptClicked = null
		adapter.onBindViewHolder(holder, 0)
		assertEquals(View.GONE, retry.visibility)
	}

	@Test
	fun timestampTapShowsCurrentMatrixDateAndClearsOnReuse() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val date = view.findViewById<TextView>(R.id.connectorMessageDate)
		val item = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"room",
			"event",
			1_000L,
			false,
			"hello",
			ConnectorMessageType.TEXT,
		)
		holder.bind(item)
		assertTrue(date.performClick())
		assertEquals(
			ConnectorTimestampFormatter.format(
				item.dateMillis,
				ConfigurationCompat.getLocales(context.resources.configuration)[0]!!,
			),
			ShadowToast.getTextOfLatestToast(),
		)
		val next = item.copy(dateMillis = 2_000L)
		holder.bind(next)
		assertTrue(date.performClick())
		assertEquals(
			ConnectorTimestampFormatter.format(
				next.dateMillis,
				ConfigurationCompat.getLocales(context.resources.configuration)[0]!!,
			),
			ShadowToast.getTextOfLatestToast(),
		)
		holder.bind(item.copy(connectorSource = ConnectorSources.TELEGRAM))
		assertFalse(date.isClickable)
		holder.bind(item.copy(dateMillis = 0))
		assertFalse(date.isClickable)
		holder.bind(item)
		holder.recycle()
		assertFalse(date.isClickable)
	}

	@Test
	fun exactTimesToggleAppliesAndClearsAcrossRecycledRows() {
		val context = RuntimeEnvironment.getApplication()
		Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
		val incoming = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"room",
			"in",
			1_000L,
			false,
			"hello",
			ConnectorMessageType.TEXT,
		)
		val outgoing =
			incoming.copy(connectorMessageId = "out", dateMillis = 50_000_000L, isOutgoing = true)
		val other = incoming.copy(
			connectorSource = ConnectorSources.TELEGRAM,
			connectorMessageId = "other",
		)
		val items = listOf(incoming, outgoing, other)
		val adapter = ConnectorConversationAdapter()
		adapter.submitList(items.map { ConnectorConversationRow.Message(it) })
		val holder = adapter.onCreateViewHolder(FrameLayout(context), adapter.getItemViewType(0))
		val date = holder.itemView.findViewById<TextView>(R.id.connectorMessageDate)
		fun shownAt(position: Int): String {
			adapter.onViewRecycled(holder)
			adapter.onBindViewHolder(holder, position)
			return date.text.toString()
		}
		fun exact(millis: Long) = SimpleDateFormat("HH:mm", Locale.US).format(Date(millis))
		val relative = items.map { UiUtils.formatDate(context, it.dateMillis) }

		assertEquals(relative, items.indices.map(::shownAt))
		adapter.showExactTimes = true
		assertEquals(
			listOf(exact(incoming.dateMillis), exact(outgoing.dateMillis), relative[2]),
			items.indices.map(::shownAt),
		)
		adapter.showExactTimes = false
		assertEquals(relative, items.indices.map(::shownAt))
	}

	@Test
	fun noticeStylingAndLabelAreResetWhenRowIsReused() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val text = view.findViewById<TextView>(R.id.connectorMessageText)
		val defaultColors = text.textColors
		val message = ConnectorMessage(
			ConnectorSources.MATRIX, "room", "event", 1, false, "hello", 1L,
			ConnectorMessageType.TEXT, isNotice = true,
		)
		val item = ConnectorConversationMessageItem.from(message)
		assertTrue(item.isNotice)
		holder.bind(item)
		assertEquals("Notice: hello", text.text.toString())
		assertEquals(Typeface.ITALIC, text.typeface?.style)
		val attrs = activity.obtainStyledAttributes(intArrayOf(android.R.attr.textColorSecondary))
		val secondary = attrs.getColorStateList(0)
		attrs.recycle()
		assertEquals(secondary, text.textColors)
		holder.bind(item.copy(connectorSource = ConnectorSources.TELEGRAM, isNotice = false))
		assertEquals("hello", text.text.toString())
		assertEquals(Typeface.NORMAL, text.typeface?.style ?: Typeface.NORMAL)
		assertEquals(defaultColors, text.textColors)
	}

	@Test
	fun mentionHighlightIsClearedWhenRowIsReused() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val text = view.findViewById<TextView>(R.id.connectorMessageText)
		val item = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"room",
			"event",
			1000L,
			false,
			"hello",
			ConnectorMessageType.TEXT,
			isHighlighted = true,
		)
		holder.bind(item)
		assertEquals("Mentioned you: hello", text.contentDescription.toString())
		assertTrue(
			(view.background as android.graphics.drawable.ColorDrawable).color !=
				android.graphics.Color.TRANSPARENT,
		)
		holder.bind(item.copy(isOutgoing = true))
		assertNull(text.contentDescription)
		assertEquals(
			android.graphics.Color.TRANSPARENT,
			(view.background as android.graphics.drawable.ColorDrawable).color,
		)
	}

	@Test
	fun mentionMappingAndRebindingPreserveIncomingAndDeletedStates() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val text = view.findViewById<TextView>(R.id.connectorMessageText)
		val message = ConnectorMessage(
			source = ConnectorSources.MATRIX,
			threadId = "room",
			messageId = "event",
			dateSeconds = 1000,
			isOutgoing = false,
			text = "hello",
			sourceMessageOrder = 1L,
			type = ConnectorMessageType.TEXT,
			isHighlighted = true,
		)
		val item = ConnectorConversationMessageItem.from(message)
		assertTrue(item.isHighlighted)
		holder.bind(item)
		assertEquals("Mentioned you: hello", text.contentDescription.toString())
		holder.bind(item.copy(isHighlighted = false))
		assertNull(text.contentDescription)
		assertEquals(
			android.graphics.Color.TRANSPARENT,
			(view.background as android.graphics.drawable.ColorDrawable).color,
		)
		holder.bind(item)
		holder.bind(item.copy(type = ConnectorMessageType.DELETED))
		assertNull(text.contentDescription)
		assertEquals(
			android.graphics.Color.TRANSPARENT,
			(view.background as android.graphics.drawable.ColorDrawable).color,
		)
	}

	@Test
	fun submitListNotifiesChangeWhenOnlyHighlightStateFlips() {
		val adapter = ConnectorConversationAdapter()
		val changedRanges = mutableListOf<Pair<Int, Int>>()
		adapter.registerAdapterDataObserver(
			object : RecyclerView.AdapterDataObserver() {
				override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
					changedRanges.add(positionStart to itemCount)
				}
			},
		)
		val base = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$event",
			1_000L,
			false,
			"hello",
			ConnectorMessageType.TEXT,
			isHighlighted = false,
		)
		fun submitAndAwait(item: ConnectorConversationMessageItem) {
			val committed = AtomicBoolean(false)
			adapter.submitList(listOf(ConnectorConversationRow.Message(item))) {
				committed.set(true)
			}
			val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
			while (!committed.get() && System.nanoTime() < deadline) {
				shadowOf(Looper.getMainLooper()).idle()
				if (!committed.get()) Thread.sleep(10)
			}
			assertTrue("submitList did not commit in time", committed.get())
		}

		submitAndAwait(base)
		changedRanges.clear()

		submitAndAwait(base.copy(isHighlighted = true))
		assertEquals(listOf(0 to 1), changedRanges)
		changedRanges.clear()

		submitAndAwait(base.copy(isHighlighted = true))
		assertTrue(changedRanges.isEmpty())

		submitAndAwait(base.copy(isHighlighted = false))
		assertEquals(listOf(0 to 1), changedRanges)
		changedRanges.clear()

		submitAndAwait(base.copy(sender = "Alice"))
		assertEquals(listOf(0 to 1), changedRanges)
		changedRanges.clear()
		submitAndAwait(base.copy(sender = "Alice", isEmote = true))
		assertEquals(listOf(0 to 1), changedRanges)
	}

	@Test
	fun senderBindingRendersLabelForIncomingAndHidesWhenNullOrOutgoing() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val senderView = view.findViewById<TextView>(R.id.connectorMessageSender)

		val incomingWithName = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$1",
			1_000L,
			false,
			"incoming with name",
			ConnectorMessageType.TEXT,
			sender = "Alice",
		)
		holder.bind(incomingWithName)
		assertEquals(View.VISIBLE, senderView.visibility)
		assertEquals("Alice", senderView.text)

		val incomingWithIdFallback = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$2",
			2_000L,
			false,
			"incoming with fallback id",
			ConnectorMessageType.TEXT,
			sender = "@bob:example.org",
		)
		holder.bind(incomingWithIdFallback)
		assertEquals(View.VISIBLE, senderView.visibility)
		assertEquals("@bob:example.org", senderView.text)

		val incomingNullSender = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$3",
			3_000L,
			false,
			"incoming with null sender",
			ConnectorMessageType.TEXT,
			sender = null,
		)
		holder.bind(incomingNullSender)
		assertEquals(View.GONE, senderView.visibility)
		assertEquals("", senderView.text)

		val incomingBlankSender = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$3b",
			3_500L,
			false,
			"incoming with blank sender",
			ConnectorMessageType.TEXT,
			sender = "   ",
		)
		holder.bind(incomingBlankSender)
		assertEquals(View.GONE, senderView.visibility)
		assertEquals("", senderView.text)

		val outgoingWithName = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$4",
			4_000L,
			true,
			"outgoing row",
			ConnectorMessageType.TEXT,
			sender = "Alice",
		)
		holder.bind(outgoingWithName)
		assertEquals(View.GONE, senderView.visibility)
		assertEquals("", senderView.text)

		holder.bind(incomingWithName)
		assertEquals(View.VISIBLE, senderView.visibility)
		holder.recycle()
		assertEquals(View.GONE, senderView.visibility)
		assertEquals("", senderView.text)
	}

	@Test
	fun emoteBindingRendersActorInActionLineWithItalicAndHidesSenderHeader() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val senderView = view.findViewById<TextView>(R.id.connectorMessageSender)
		val textView = view.findViewById<TextView>(R.id.connectorMessageText)

		// 1. Incoming emote with sender display name
		val incomingEmoteWithName = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$1",
			1_000L,
			isOutgoing = false,
			text = "waves",
			type = ConnectorMessageType.TEXT,
			sender = "Alice",
			isEmote = true,
		)
		holder.bind(incomingEmoteWithName)
		assertEquals(View.GONE, senderView.visibility)
		assertEquals("", senderView.text)
		assertEquals("* Alice waves", textView.text.toString())
		assertEquals(Typeface.ITALIC, textView.typeface?.style)

		// 2. Incoming emote with sender ID fallback
		val incomingEmoteWithId = incomingEmoteWithName.copy(
			connectorMessageId = "\$2",
			sender = "@bob:example.org",
			text = "smiles",
		)
		holder.bind(incomingEmoteWithId)
		assertEquals(View.GONE, senderView.visibility)
		assertEquals("", senderView.text)
		assertEquals("* @bob:example.org smiles", textView.text.toString())
		assertEquals(Typeface.ITALIC, textView.typeface?.style)

		// 3. Incoming emote with null sender
		val incomingEmoteNullSender = incomingEmoteWithName.copy(
			connectorMessageId = "\$3",
			sender = null,
			text = "nods",
		)
		holder.bind(incomingEmoteNullSender)
		assertEquals(View.GONE, senderView.visibility)
		assertEquals("", senderView.text)
		assertEquals("* nods", textView.text.toString())
		assertEquals(Typeface.ITALIC, textView.typeface?.style)

		// 4. Incoming emote with blank sender
		val incomingEmoteBlankSender = incomingEmoteWithName.copy(
			connectorMessageId = "\$3b",
			sender = "   ",
			text = "bows",
		)
		holder.bind(incomingEmoteBlankSender)
		assertEquals(View.GONE, senderView.visibility)
		assertEquals("", senderView.text)
		assertEquals("* bows", textView.text.toString())
		assertEquals(Typeface.ITALIC, textView.typeface?.style)

		// 5. Outgoing emote
		val outgoingEmote = incomingEmoteWithName.copy(
			connectorMessageId = "\$4",
			isOutgoing = true,
			sender = "Alice",
			text = "leaves",
		)
		holder.bind(outgoingEmote)
		assertEquals(View.GONE, senderView.visibility)
		assertEquals("", senderView.text)
		assertEquals("* Alice leaves", textView.text.toString())
		assertEquals(Typeface.ITALIC, textView.typeface?.style)

		// 6. Normal text message is NOT italic and retains sender header
		val normalText = incomingEmoteWithName.copy(
			connectorMessageId = "\$5",
			isEmote = false,
			text = "hello world",
		)
		holder.bind(normalText)
		assertEquals(View.VISIBLE, senderView.visibility)
		assertEquals("Alice", senderView.text)
		assertEquals("hello world", textView.text.toString())
		assertEquals(Typeface.NORMAL, textView.typeface?.style ?: Typeface.NORMAL)

		// 7. Recycling resets typeface to normal
		holder.bind(incomingEmoteWithName)
		assertEquals(Typeface.ITALIC, textView.typeface?.style)
		holder.recycle()
		assertEquals(Typeface.NORMAL, textView.typeface?.style ?: Typeface.NORMAL)
	}

	@Test
	fun reactionLongPressShowsBoundedSendersAndRebindingClearsChips() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val item = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$event",
			1_000L,
			false,
			"body",
			ConnectorMessageType.TEXT,
			reactions = listOf(
				ConnectorReactionSummary(
					"👍",
					52,
					senderIds = List(50) { "@user$it:example.org" },
				),
			),
		)
		holder.bind(item)
		val chips = view.findViewById<ViewGroup>(R.id.connectorReactionChips)
		assertEquals(1, chips.childCount)
		assertTrue(chips.getChildAt(0).performLongClick())
		val dialog = ShadowDialog.getLatestDialog() as AlertDialog
		assertTrue(dialog.isShowing)
		assertEquals("@user0:example.org", dialog.listView.adapter.getItem(0))
		assertEquals("@user49:example.org", dialog.listView.adapter.getItem(49))
		assertEquals(
			activity.getString(R.string.connector_reaction_more_senders, 2),
			dialog.listView.adapter.getItem(50),
		)
		dialog.dismiss()
		holder.bind(item.copy(type = ConnectorMessageType.FILE))
		assertEquals(1, chips.childCount)
		val fileLayout = view.findViewById<View>(R.id.connectorFileLayout)
		assertTrue(fileLayout.contentDescription.toString().contains("👍 52"))
		holder.bind(
			item.copy(
				reactions = List(10) {
					ConnectorReactionSummary("k$it", 1, senderIds = listOf("@a:example.org"))
				},
			),
		)
		view.measure(
			View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
		)
		view.layout(0, 0, view.measuredWidth, view.measuredHeight)
		assertEquals(10, chips.childCount)
		assertEquals(chips.getChildAt(0).top, chips.getChildAt(1).top)
		assertTrue(chips.getChildAt(1).left >= chips.getChildAt(0).right)
		assertTrue(chips.getChildAt(9).top > chips.getChildAt(0).top)
		assertTrue(chips.getChildAt(9).right <= chips.width)
		assertTrue(chips.height < 10 * chips.getChildAt(0).height)
		holder.bind(item.copy(reactions = emptyList()))
		assertEquals(0, chips.childCount)
		assertEquals(View.GONE, chips.visibility)
		holder.bind(item.copy(connectorSource = ConnectorSources.TELEGRAM))
		assertEquals(0, chips.childCount)
		assertEquals(View.GONE, chips.visibility)
		assertTrue(view.findViewById<TextView>(R.id.connectorMessageText).text.contains("52"))
	}

	@Test
	fun reactionChipTapsFollowCapabilityEchoStateAndRecycling() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val item = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$event",
			1_000L,
			false,
			"body",
			ConnectorMessageType.TEXT,
			reactions = listOf(
				ConnectorReactionSummary("👍", 1, isOwn = true),
				ConnectorReactionSummary("party", 1, senderIds = listOf("@a:example.org")),
			),
		)
		val chips = view.findViewById<ViewGroup>(R.id.connectorReactionChips)
		val taps = mutableListOf<String>()
		var rowLongPresses = 0
		holder.onReactClicked = { rowLongPresses++ }

		holder.bind(item)
		assertFalse(chips.getChildAt(0).isClickable)
		assertFalse(chips.getChildAt(1).isClickable)

		holder.onReactionAddClicked = { target, key -> taps.add("add ${target.connectorMessageId} $key") }
		holder.bind(item)
		assertFalse(chips.getChildAt(0).isClickable)
		assertTrue(chips.getChildAt(1).performClick())

		holder.onReactionRemoveClicked = { target, key ->
			taps.add("remove ${target.connectorMessageId} $key")
		}
		holder.bind(item)
		val staleChip = chips.getChildAt(0)
		assertTrue(staleChip.performClick())
		assertEquals(listOf("add \$event party", "remove \$event 👍"), taps)
		assertTrue(staleChip.performLongClick())
		assertEquals(1, rowLongPresses)

		holder.recycle()
		assertEquals(0, chips.childCount)
		assertFalse(staleChip.hasOnClickListeners())

		listOf(
			item.copy(localEchoStatus = ConnectorLocalEchoStatus.PENDING),
			item.copy(type = ConnectorMessageType.DELETED),
			item.copy(connectorMessageId = ""),
		).forEach { inert ->
			holder.bind(inert)
			assertFalse(chips.getChildAt(0).isClickable)
			assertFalse(chips.getChildAt(1).isClickable)
		}
	}

	@Test
	fun daySeparatorsUseTheirOwnViewTypeAndRenderTheDate() {
		val context = RuntimeEnvironment.getApplication()
		val adapter = ConnectorConversationAdapter()
		val day = 86_400_000L
		val rows = listOf(
			ConnectorConversationMessageItem(
				ConnectorSources.MATRIX,
				"!room:example.org",
				"\$a",
				5 * day,
				false,
				"one",
				ConnectorMessageType.TEXT,
			),
			ConnectorConversationMessageItem(
				ConnectorSources.MATRIX,
				"!room:example.org",
				"\$b",
				6 * day,
				false,
				"two",
				ConnectorMessageType.TEXT,
			),
		).toTimelineRows()
		adapter.submitList(rows)

		assertEquals(4, adapter.itemCount)
		assertEquals(
			listOf(true, false, true, false),
			(0 until 4).map { adapter.getItemViewType(it) == adapter.getItemViewType(0) },
		)
		val parent = FrameLayout(context)
		val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
		adapter.onBindViewHolder(holder, 0)
		val label = holder.itemView.findViewById<TextView>(R.id.connectorDaySeparatorText)
		assertEquals(
			org.briarproject.briar.android.util.UiUtils.formatDateFull(
				context,
				(rows[0] as ConnectorConversationRow.DaySeparator).dayStartMillis,
			),
			label.text.toString(),
		)
		assertTrue(
			adapter.onCreateViewHolder(
				parent,
				adapter.getItemViewType(1),
			) is ConnectorConversationAdapter.MessageViewHolder,
		)
	}

	@Test
	fun daySeparatorLabelsTodayAndYesterdayByLocalCalendarDayAtBindTime() {
		val context = RuntimeEnvironment.getApplication()
		val previousZone = TimeZone.getDefault()
		TimeZone.setDefault(TimeZone.getTimeZone("Europe/Warsaw"))
		try {
			val holder = ConnectorConversationAdapter.DaySeparatorViewHolder(
				LayoutInflater.from(context)
					.inflate(R.layout.list_item_connector_day_separator, null),
			)
			val label = holder.itemView.findViewById<TextView>(R.id.connectorDaySeparatorText)
			val today = context.getString(R.string.connector_day_today)
			val yesterday = context.getString(R.string.connector_day_yesterday)
			fun at(text: String): Long = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse(text)!!.time
			fun assertLabel(expected: String?, message: String, now: String) {
				val row = listOf(
					ConnectorConversationMessageItem(
						ConnectorSources.MATRIX,
						"!room:example.org",
						"\$event",
						at(message),
						false,
						"synthetic",
						ConnectorMessageType.TEXT,
					),
				).toTimelineRows().first() as ConnectorConversationRow.DaySeparator
				// A fresh adapter applies its first list synchronously.
				val adapter = ConnectorConversationAdapter()
				adapter.clock = { at(now) }
				adapter.submitList(listOf(row))
				adapter.onBindViewHolder(holder, 0)
				assertEquals(
					"$message at $now",
					expected ?: UiUtils.formatDateFull(context, row.dayStartMillis),
					label.text.toString(),
				)
			}

			// Midnight: the same message ages as the clock advances.
			assertLabel(today, "2026-06-10 23:59", "2026-06-10 23:59")
			assertLabel(yesterday, "2026-06-10 23:59", "2026-06-11 00:00")
			assertLabel(null, "2026-06-10 23:59", "2026-06-12 00:00")
			// Month and year boundaries.
			assertLabel(yesterday, "2026-02-28 12:00", "2026-03-01 08:00")
			assertLabel(yesterday, "2026-12-31 12:00", "2027-01-01 08:00")
			assertLabel(null, "2026-01-01 12:00", "2027-01-01 08:00")
			// Days of 23 and 25 hours.
			assertLabel(yesterday, "2026-03-29 00:00", "2026-03-30 23:59")
			assertLabel(null, "2026-03-28 23:59", "2026-03-30 00:00")
			assertLabel(yesterday, "2026-10-25 00:00", "2026-10-26 23:59")
			assertLabel(null, "2026-10-24 23:59", "2026-10-26 00:00")
			// Future timestamps: later today is still today, later days show the date.
			assertLabel(today, "2026-06-10 18:00", "2026-06-10 09:00")
			assertLabel(null, "2026-06-11 00:00", "2026-06-10 23:59")
			assertLabel(null, "2027-06-10 12:00", "2026-06-10 12:00")
		} finally {
			TimeZone.setDefault(previousZone)
		}
	}

	@Test
	fun recycledMessageHolderUsesCurrentConnectorActions() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val adapter = ConnectorConversationAdapter(
			onDeleteClicked = { },
			onReplyClicked = { },
			onReactClicked = { },
			editsOwnText = true,
			onCopyClicked = { },
		)
		val item = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$1",
			1_000L,
			true,
			"hello",
			ConnectorMessageType.TEXT,
		)
		adapter.submitList(listOf(ConnectorConversationRow.Message(item)))
		val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
			as ConnectorConversationAdapter.MessageViewHolder
		parent.addView(holder.itemView)
		adapter.onBindViewHolder(holder, 0)
		assertTrue(holder.itemView.performLongClick())
		var menu = holder.latestPopupMenu!!.menu
		assertNotNull(menu.findItem(ConnectorConversationAdapter.MessageViewHolder.ACTION_REPLY))
		assertNotNull(menu.findItem(ConnectorConversationAdapter.MessageViewHolder.ACTION_REACT))
		assertEquals(
			activity.getString(R.string.connector_conversation_edit),
			menu.findItem(ConnectorConversationAdapter.MessageViewHolder.ACTION_OWN).title,
		)

		adapter.onReplyClicked = null
		adapter.onReactClicked = null
		adapter.editsOwnText = false
		adapter.onViewRecycled(holder)
		adapter.onBindViewHolder(holder, 0)
		assertTrue(holder.itemView.performLongClick())
		menu = holder.latestPopupMenu!!.menu
		assertNull(menu.findItem(ConnectorConversationAdapter.MessageViewHolder.ACTION_REPLY))
		assertNull(menu.findItem(ConnectorConversationAdapter.MessageViewHolder.ACTION_REACT))
		assertEquals(
			activity.getString(R.string.delete),
			menu.findItem(ConnectorConversationAdapter.MessageViewHolder.ACTION_OWN).title,
		)

		adapter.onReplyClicked = { }
		adapter.onReactClicked = { }
		adapter.editsOwnText = true
		adapter.onViewRecycled(holder)
		adapter.onBindViewHolder(holder, 0)
		assertTrue(holder.itemView.performLongClick())
		menu = holder.latestPopupMenu!!.menu
		assertNotNull(menu.findItem(ConnectorConversationAdapter.MessageViewHolder.ACTION_REPLY))
		assertNotNull(menu.findItem(ConnectorConversationAdapter.MessageViewHolder.ACTION_REACT))
		assertEquals(
			activity.getString(R.string.connector_conversation_edit),
			menu.findItem(ConnectorConversationAdapter.MessageViewHolder.ACTION_OWN).title,
		)
	}

	@Test
	fun testEditedMessageRendersVisibleMarker() {
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		holder.bind(
			ConnectorConversationMessageItem(
				connectorSource = ConnectorSources.MATRIX,
				connectorThreadId = "!room:example.org",
				connectorMessageId = "\$event:example.org",
				dateMillis = 1_000L,
				isOutgoing = false,
				text = "updated body",
				type = ConnectorMessageType.TEXT,
				isEdited = true,
			),
		)

		assertEquals(
			"updated body (edited)",
			view.findViewById<TextView>(R.id.connectorMessageText).text.toString(),
		)
	}

	@Test
	fun testReplyMessageRendersVisibleMarker() {
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		holder.bind(
			ConnectorConversationMessageItem(
				connectorSource = ConnectorSources.MATRIX,
				connectorThreadId = "!room:example.org",
				connectorMessageId = "\$event:example.org",
				dateMillis = 1_000L,
				isOutgoing = false,
				text = "reply body",
				type = ConnectorMessageType.TEXT,
				isReply = true,
			),
		)

		assertEquals(
			"↩ reply body",
			view.findViewById<TextView>(R.id.connectorMessageText).text.toString(),
		)
	}

	@Test
	fun testReactionSummariesRenderKeysAndAggregateCounts() {
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		holder.bind(
			ConnectorConversationMessageItem(
				connectorSource = ConnectorSources.MATRIX,
				connectorThreadId = "!room:example.org",
				connectorMessageId = "\$event:example.org",
				dateMillis = 1_000L,
				isOutgoing = false,
				text = "body",
				type = ConnectorMessageType.TEXT,
				reactions = listOf(
					ConnectorReactionSummary("👍", 2),
					ConnectorReactionSummary("😂", 1),
				),
			),
		)

		assertEquals(
			"body\n👍 2  😂 1",
			view.findViewById<TextView>(R.id.connectorMessageText).text.toString(),
		)
	}

	@Test
	fun testDeleteAffordanceOnlyOnOwnSentMessages() {
		val context = RuntimeEnvironment.getApplication()
		val parent = android.widget.FrameLayout(context)
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, parent, false)
		parent.addView(view)
		
		var clickedItem: ConnectorConversationMessageItem? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(view) {
			clickedItem = it
		}

		// Received message: no action
		val received = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room",
			connectorMessageId = "\$1",
			dateMillis = 1000L,
			isOutgoing = false,
			text = "hello",
			type = ConnectorMessageType.TEXT,
		)
		holder.bind(received)
		assertEquals(false, view.performLongClick())
		assertEquals(null, clickedItem)

		// Pending local echo: no action
		val pending = received.copy(isOutgoing = true, localEchoStatus = ConnectorLocalEchoStatus.PENDING)
		holder.bind(pending)
		assertEquals(false, view.performLongClick())
		assertEquals(null, clickedItem)

		// Sent local echo: no action
		val sentEcho = received.copy(isOutgoing = true, localEchoStatus = ConnectorLocalEchoStatus.SENT)
		holder.bind(sentEcho)
		assertEquals(false, view.performLongClick())
		assertEquals(null, clickedItem)

		// Failed local echo: no action
		val failed = received.copy(isOutgoing = true, localEchoStatus = ConnectorLocalEchoStatus.FAILED)
		holder.bind(failed)
		assertEquals(false, view.performLongClick())
		assertEquals(null, clickedItem)

		// Deleted message placeholder: no action
		val deleted = received.copy(isOutgoing = true, type = ConnectorMessageType.DELETED)
		holder.bind(deleted)
		assertEquals(false, view.performLongClick())
		assertEquals(null, clickedItem)

		// Own sent message: triggers callback
		val sent = received.copy(isOutgoing = true)
		holder.bind(sent)
		assertEquals(true, view.performLongClick())
		assertEquals(sent, clickedItem)

		// Sent message with non-$ connectorMessageId: triggers callback without connector-specific id gating
		val nonDollarId = received.copy(isOutgoing = true, connectorMessageId = "m.local.123")
		holder.bind(nonDollarId)
		assertEquals(true, view.performLongClick())
		assertEquals(nonDollarId, clickedItem)

		// Sent message from another connector (Telegram): triggers callback connector-neutrally
		val telegramSent = received.copy(
			connectorSource = ConnectorSources.TELEGRAM,
			connectorMessageId = "42",
			isOutgoing = true,
		)
		holder.bind(telegramSent)
		assertEquals(true, view.performLongClick())
		assertEquals(telegramSent, clickedItem)

		// Connector without delete capability: no action
		val holderNoDeleter = ConnectorConversationAdapter.MessageViewHolder(view, null)
		holderNoDeleter.bind(sent)
		assertEquals(false, view.performLongClick())
	}

	@Test
	fun testReactAffordanceOnConfirmedMessagesWhenSupported() {
		val parent = FrameLayout(RuntimeEnvironment.getApplication())
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_message, parent, false)
		parent.addView(view)

		var reactedItem: ConnectorConversationMessageItem? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			view,
			onDeleteClicked = null,
			onRetrySendClicked = null,
			onFileClicked = null,
			thumbnailManager = null,
			onReplyClicked = null,
			editsOwnText = false,
			onReactClicked = { reactedItem = it },
		)

		val received = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room",
			connectorMessageId = "\$1",
			dateMillis = 1000L,
			isOutgoing = false,
			text = "hello",
			type = ConnectorMessageType.TEXT,
		)
		holder.bind(received)
		assertEquals(true, view.performLongClick())
		assertEquals(received, reactedItem)

		// Pending local echo: no react action
		val pending = received.copy(isOutgoing = true, localEchoStatus = ConnectorLocalEchoStatus.PENDING)
		holder.bind(pending)
		reactedItem = null
		assertEquals(false, view.performLongClick())
		assertNull(reactedItem)

		// Deleted message placeholder: no react action
		val deleted = received.copy(type = ConnectorMessageType.DELETED)
		holder.bind(deleted)
		reactedItem = null
		assertEquals(false, view.performLongClick())
		assertNull(reactedItem)
	}

	@Test
	fun removeFailedActionIsOfferedForFailedMatrixTextAndAttachments() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_message, parent, false)
		parent.addView(view)
		var removed: ConnectorConversationMessageItem? = null
		var retried: ConnectorConversationMessageItem? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			view,
			onDeleteClicked = null,
			onRetrySendClicked = { retried = it },
			onFileClicked = null,
			thumbnailManager = null,
		)
		holder.onRemoveFailedClicked = { removed = it }
		val failed = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "local",
			dateMillis = 1_000L,
			isOutgoing = true,
			text = "synthetic",
			type = ConnectorMessageType.TEXT,
			localEchoStatus = ConnectorLocalEchoStatus.FAILED,
		)
		val action = ConnectorConversationAdapter.MessageViewHolder.ACTION_REMOVE_FAILED

		holder.bind(failed)
		view.performClick()
		assertEquals(failed, retried)
		assertTrue(view.performLongClick())
		assertNull(removed)
		val menu = holder.latestPopupMenu!!.menu
		assertEquals(
			activity.getString(R.string.connector_conversation_remove_failed),
			menu.findItem(action).title,
		)
		menu.performIdentifierAction(action, 0)
		assertEquals(failed, removed)

		for (type in listOf(ConnectorMessageType.PHOTO, ConnectorMessageType.FILE)) {
			holder.recycle()
			val attachment = failed.copy(type = type, text = "")
			holder.bind(attachment)
			assertTrue(view.performLongClick())
			assertTrue(holder.latestPopupMenu!!.menu.performIdentifierAction(action, 0))
			assertEquals(attachment, removed)
		}

		val others = listOf(
			failed.copy(localEchoStatus = ConnectorLocalEchoStatus.PENDING),
			failed.copy(localEchoStatus = ConnectorLocalEchoStatus.SENT),
			failed.copy(localEchoStatus = null),
		)
		for (item in others) {
			holder.recycle()
			holder.bind(item)
			view.performLongClick()
			assertNull(holder.latestPopupMenu?.menu?.findItem(action))
		}
	}

	@Test
	fun copySenderIdIsOfferedForIncomingRowsAndMarksTheClipSensitive() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_message, parent, false).also(parent::addView)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view, onDeleteClicked = null)
		val incoming = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$m",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "synthetic",
			type = ConnectorMessageType.TEXT,
			sender = "Alice",
			senderId = "@alice:example.org",
		)
		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		val action = ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY_SENDER_ID

		val ineligible = listOf(
			incoming.copy(isOutgoing = true),
			incoming.copy(type = ConnectorMessageType.DELETED),
			incoming.copy(senderId = null),
			incoming.copy(senderId = " "),
		)
		for (item in ineligible) {
			holder.bind(item)
			assertFalse(view.performLongClick())
		}
		assertNull(clipboard.primaryClip)

		ShadowLog.clear()
		// A single action runs directly, without a menu.
		holder.bind(incoming)
		assertTrue(view.performLongClick())
		assertNull(holder.latestPopupMenu)
		assertEquals("@alice:example.org", clipboard.primaryClip?.getItemAt(0)?.text.toString())

		clipboard.setPrimaryClip(ClipData.newPlainText(null, "other"))
		holder.onReplyClicked = { }
		holder.bind(incoming)
		assertTrue(view.performLongClick())
		val menu = holder.latestPopupMenu!!.menu
		assertEquals(
			activity.getString(R.string.connector_message_copy_sender_id),
			menu.findItem(action).title,
		)
		menu.performIdentifierAction(action, 0)
		assertEquals("@alice:example.org", clipboard.primaryClip?.getItemAt(0)?.text.toString())
		assertTrue(ShadowLog.getLogs().none { it.msg.contains("@alice:example.org") })
	}

	@Test
	@Config(sdk = [28])
	fun copiedSenderIdIsFlaggedSensitive() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		activity.setTheme(R.style.BriarTheme)
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_message, FrameLayout(activity), false)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view, onDeleteClicked = null)
		holder.bind(
			ConnectorConversationMessageItem(
				connectorSource = ConnectorSources.MATRIX,
				connectorThreadId = "!room:example.org",
				connectorMessageId = "\$m",
				dateMillis = 1_000L,
				isOutgoing = false,
				text = "synthetic",
				type = ConnectorMessageType.TEXT,
				senderId = "@alice:example.org",
			),
		)

		assertTrue(view.performLongClick())

		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		val extras = clipboard.primaryClip!!.description.extras
		assertTrue(extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
	}

	@Test
	fun testCopyAffordancePresentForTextAndAbsentForDeletedPhotoAndFile() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_message, parent, false)
		parent.addView(view)
		var copiedItem: ConnectorConversationMessageItem? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			view,
			onDeleteClicked = { },
			onRetrySendClicked = null,
			onFileClicked = null,
			thumbnailManager = null,
			onReplyClicked = { },
			editsOwnText = false,
			onReactClicked = null,
			onCopyClicked = { copiedItem = it },
		)
		val incomingText = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$1",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "hello incoming",
			type = ConnectorMessageType.TEXT,
		)
		holder.bind(incomingText)
		assertTrue(view.performLongClick())
		assertNotNull(holder.latestPopupMenu)
		val incomingMenu = holder.latestPopupMenu!!.menu
		val copyAction =
			incomingMenu.findItem(ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY)
		assertNotNull(copyAction)
		assertEquals(
			activity.getString(R.string.connector_conversation_copy_text),
			copyAction.title,
		)
		incomingMenu.performIdentifierAction(
			ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY,
			0,
		)
		assertEquals(incomingText, copiedItem)

		val outgoingText = incomingText.copy(
			connectorMessageId = "\$2",
			isOutgoing = true,
			text = "hello outgoing",
		)
		copiedItem = null
		holder.bind(outgoingText)
		assertTrue(view.performLongClick())
		assertNotNull(holder.latestPopupMenu)
		val outgoingMenu = holder.latestPopupMenu!!.menu
		assertNotNull(
			outgoingMenu.findItem(ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY),
		)
		outgoingMenu.performIdentifierAction(
			ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY,
			0,
		)
		assertEquals(outgoingText, copiedItem)

		// Deleted: Copy absent
		val deleted = incomingText.copy(type = ConnectorMessageType.DELETED)
		holder.latestPopupMenu = null
		holder.bind(deleted)
		assertFalse(view.performLongClick())
		assertNull(
			holder.latestPopupMenu?.menu?.findItem(
				ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY,
			),
		)

		// Photo: Copy absent
		val photo = outgoingText.copy(
			type = ConnectorMessageType.PHOTO,
			attachment = ConnectorAttachmentMetadata(fileName = "photo.jpg", size = 100),
		)
		holder.latestPopupMenu = null
		holder.bind(photo)
		assertTrue(view.performLongClick())
		assertNotNull(holder.latestPopupMenu)
		assertNull(
			holder.latestPopupMenu!!.menu.findItem(
				ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY,
			),
		)

		// File: Copy absent
		val file = outgoingText.copy(
			type = ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(fileName = "doc.pdf", size = 200),
		)
		holder.latestPopupMenu = null
		holder.bind(file)
		assertTrue(view.performLongClick())
		assertNotNull(holder.latestPopupMenu)
		assertNull(
			holder.latestPopupMenu!!.menu.findItem(
				ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY,
			),
		)

		// Emote: Copy present and delivers item with original unmodified body text
		val emote = incomingText.copy(
			connectorMessageId = "\$3",
			text = "waves happily",
			isEmote = true,
			sender = "Alice",
		)
		copiedItem = null
		holder.latestPopupMenu = null
		holder.bind(emote)
		val emoteTextView = view.findViewById<TextView>(R.id.connectorMessageText)
		assertEquals("* Alice waves happily", emoteTextView.text.toString())
		assertTrue(view.performLongClick())
		assertNotNull(holder.latestPopupMenu)
		val emoteMenu = holder.latestPopupMenu!!.menu
		assertNotNull(
			emoteMenu.findItem(ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY),
		)
		emoteMenu.performIdentifierAction(
			ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY,
			0,
		)
		assertEquals(emote, copiedItem)
		assertEquals("waves happily", copiedItem?.text)
	}

	@Test
	fun selectTextShowsExactBodySelectableAndOnlyForTextRows() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_message, parent, false)
		parent.addView(view)
		var copied: ConnectorConversationMessageItem? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(view, { })
		holder.onCopyClicked = { copied = it }
		val action = ConnectorConversationAdapter.MessageViewHolder.ACTION_SELECT_TEXT
		val body = "  code 1234\nhttps://example.org/a  "
		val item = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$1",
			dateMillis = 1_000L,
			isOutgoing = true,
			text = body,
			type = ConnectorMessageType.TEXT,
			isEdited = true,
		)

		holder.bind(item)
		assertTrue(view.performLongClick())
		val menu = holder.latestPopupMenu!!.menu
		assertEquals(
			activity.getString(R.string.connector_conversation_select_text),
			menu.findItem(action).title,
		)
		menu.performIdentifierAction(action, 0)
		shadowOf(Looper.getMainLooper()).idle()
		val dialog = ShadowDialog.getLatestDialog() as AlertDialog
		val message = dialog.findViewById<TextView>(android.R.id.message)!!
		assertEquals(body, message.text.toString())
		assertTrue(message.isTextSelectable)
		assertNull(copied)
		dialog.dismiss()

		val others = listOf(
			item.copy(type = ConnectorMessageType.DELETED),
			item.copy(type = ConnectorMessageType.PHOTO),
			item.copy(type = ConnectorMessageType.FILE),
			item.copy(type = ConnectorMessageType.UNDECRYPTABLE),
		)
		for (other in others) {
			holder.recycle()
			holder.bind(other)
			view.performLongClick()
			assertNull(holder.latestPopupMenu?.menu?.findItem(action))
		}
	}

	@Test
	fun testForwardAffordancePresentForTextAndAbsentForDeletedPhotoAndFile() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_message, parent, false)
		parent.addView(view)
		var forwardedItem: ConnectorConversationMessageItem? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			view,
			onDeleteClicked = { },
			onReplyClicked = { },
			onForwardClicked = { forwardedItem = it },
		)
		val incomingText = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$1",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "hello incoming",
			type = ConnectorMessageType.TEXT,
		)
		holder.bind(incomingText)
		assertTrue(view.performLongClick())
		assertNotNull(holder.latestPopupMenu)
		val actionForward = ConnectorConversationAdapter.MessageViewHolder.ACTION_FORWARD
		val forwardAction = holder.latestPopupMenu!!.menu.findItem(actionForward)
		assertNotNull(forwardAction)
		assertEquals(
			activity.getString(R.string.connector_conversation_forward),
			forwardAction.title,
		)
		holder.latestPopupMenu!!.menu.performIdentifierAction(actionForward, 0)
		assertEquals(incomingText, forwardedItem)

		val outgoingText = incomingText.copy(connectorMessageId = "\$2", isOutgoing = true)
		forwardedItem = null
		holder.bind(outgoingText)
		assertTrue(view.performLongClick())
		assertNotNull(holder.latestPopupMenu!!.menu.findItem(actionForward))
		holder.latestPopupMenu!!.menu.performIdentifierAction(actionForward, 0)
		assertEquals(outgoingText, forwardedItem)

		// Deleted, Photo, File: Forward absent
		for (nonText in listOf(
			incomingText.copy(type = ConnectorMessageType.DELETED),
			outgoingText.copy(type = ConnectorMessageType.PHOTO),
			outgoingText.copy(type = ConnectorMessageType.FILE),
		)) {
			holder.latestPopupMenu = null
			holder.bind(nonText)
			view.performLongClick()
			assertNull(holder.latestPopupMenu?.menu?.findItem(actionForward))
		}
	}

	@Test
	fun testRetrySendAffordanceOnlyOnFailedOutgoingEchoes() {
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_message, null)
		var retryItem: ConnectorConversationMessageItem? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			view,
			onDeleteClicked = null,
			onRetrySendClicked = { retryItem = it },
		)
		val base = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room",
			"$1",
			1000L,
			false,
			"hello",
			ConnectorMessageType.TEXT,
		)
		val nonRetry = listOf(
			base,
			base.copy(localEchoStatus = FAILED),
			base.copy(isOutgoing = true),
			base.copy(isOutgoing = true, localEchoStatus = PENDING),
			base.copy(isOutgoing = true, localEchoStatus = SENT),
			base.copy(isOutgoing = true, localEchoStatus = FAILED, type = ConnectorMessageType.PHOTO),
			base.copy(isOutgoing = true, localEchoStatus = FAILED, type = ConnectorMessageType.FILE),
		)
		nonRetry.forEach {
			holder.bind(it)
			assertFalse(view.performClick())
			assertNull(retryItem)
		}

		val failed = base.copy(isOutgoing = true, localEchoStatus = FAILED)
		holder.bind(failed)
		assertTrue(view.performClick())
		assertEquals(failed, retryItem)

		retryItem = null
		ConnectorConversationAdapter.MessageViewHolder(view).bind(failed)
		assertFalse(view.performClick())
		assertNull(retryItem)
	}

	@Test
	fun testFileMessageWithMetadataRendersBoundedAccessibleRow() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val item = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$event:example.org",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "document",
			type = ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				fileName = "quarterly_report.pdf",
				mimeType = "application/pdf",
				size = 1024L * 1024L,
			),
		)
		holder.bind(item)

		val fileLayout = view.findViewById<View>(R.id.connectorFileLayout)
		val fileName = view.findViewById<TextView>(R.id.connectorFileName)
		val fileDetails = view.findViewById<TextView>(R.id.connectorFileDetails)
		val text = view.findViewById<TextView>(R.id.connectorMessageText)

		assertEquals(View.VISIBLE, fileLayout.visibility)
		assertEquals("quarterly_report.pdf", fileName.text.toString())
		assertEquals(View.VISIBLE, fileDetails.visibility)
		assertTrue(fileDetails.text.toString().contains("application/pdf"))
		assertTrue(fileDetails.text.toString().contains("MB"))
		assertEquals(View.GONE, text.visibility)
		val desc = fileLayout.contentDescription.toString()
		assertTrue(desc.contains("quarterly_report.pdf"))
		assertTrue(desc.contains("application/pdf"))
	}

	@Test
	fun testVideoPlaceholderDoesNotLoadMediaAndRecycles() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context).inflate(R.layout.list_item_connector_message, null)
		var thumbnailRequests = 0
		var downloads = 0
		val manager = ConnectorThumbnailManager({ _, _, _, _, _ ->
			thumbnailRequests++
			null
		}, java.util.concurrent.Executor { it.run() })
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			view,
			onFileClicked = { downloads++ },
			thumbnailManager = manager,
		)
		val video = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"room",
			"event",
			1000L,
			false,
			"clip",
			ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				fileName = "clip.mp4",
				mimeType = "Video/mp4",
				durationMillis = 42_000,
			),
		)
		val details = view.findViewById<TextView>(R.id.connectorFileDetails)
		val file = view.findViewById<View>(R.id.connectorFileLayout)
		holder.bind(video)
		assertTrue(details.text.toString().contains("Video"))
		assertTrue(details.text.toString().contains("0:42"))
		assertTrue(file.contentDescription.toString().contains("Video"))
		assertEquals(View.GONE, view.findViewById<View>(R.id.connectorMessageThumbnail).visibility)
		assertEquals(0, thumbnailRequests)
		assertEquals(0, downloads)
		assertTrue(file.performClick())
		assertEquals(1, downloads)
		holder.bind(video.copy(attachment = video.attachment!!.copy(durationMillis = null)))
		assertTrue(details.text.toString().contains("Video"))
		assertFalse(details.text.toString().contains("0:42"))
		holder.bind(video.copy(attachment = ConnectorAttachmentMetadata(mimeType = "application/pdf")))
		assertFalse(details.text.toString().contains("Video"))
		assertTrue(details.text.toString().contains("application/pdf"))
		holder.bind(video.copy(type = ConnectorMessageType.TEXT, attachment = null))
		assertEquals(View.GONE, file.visibility)
		assertEquals(0, thumbnailRequests)
		assertEquals(1, downloads)
	}

	@Test
	fun testMatrixAudioRowAndRecycledFileRow() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val audio = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "room",
			connectorMessageId = "event",
			dateMillis = 1000L,
			isOutgoing = false,
			text = "voice",
			type = ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				fileName = "voice.ogg",
				isAudio = true,
				durationMillis = 42000,
			),
		)
		holder.bind(audio)
		assertTrue(
			view.findViewById<TextView>(R.id.connectorFileDetails).text.toString().contains("0:42"),
		)
		assertTrue(
			view.findViewById<View>(R.id.connectorFileLayout).contentDescription.toString().contains("0:42"),
		)
		val icon = view.findViewById<android.widget.ImageView>(R.id.connectorFileIcon)
		val audioIcon = org.robolectric.Shadows.shadowOf(icon.drawable).createdFromResId
		assertEquals(R.drawable.ic_audio, audioIcon)
		holder.bind(
			audio.copy(
				connectorSource = ConnectorSources.TELEGRAM,
				attachment = ConnectorAttachmentMetadata(fileName = "file"),
			),
		)
		assertEquals(R.drawable.ic_file, org.robolectric.Shadows.shadowOf(icon.drawable).createdFromResId)
		assertEquals(View.GONE, view.findViewById<TextView>(R.id.connectorFileDetails).visibility)
	}

	@Test
	fun matrixAttachmentIconsStayDistinctAcrossRecycling() {
		val context = RuntimeEnvironment.getApplication()
		fun newView() = LayoutInflater.from(context).inflate(R.layout.list_item_connector_message, null)
		fun item(mimeType: String, isAudio: Boolean = false) = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"room",
			"event",
			1_000L,
			false,
			"attachment",
			ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				fileName = "attachment",
				mimeType = mimeType,
				isAudio = isAudio,
			),
		)
		val video = item("video/mp4")
		val audio = item("audio/ogg", isAudio = true)
		val pdf = item("application/pdf")
		var downloads = 0
		val view = newView()
		val holder =
			ConnectorConversationAdapter.MessageViewHolder(view, onFileClicked = { downloads++ })
		val icon = view.findViewById<android.widget.ImageView>(R.id.connectorFileIcon)
		val file = view.findViewById<View>(R.id.connectorFileLayout)

		listOf(
			video to R.drawable.ic_connector_video,
			audio to R.drawable.ic_audio,
			video to R.drawable.ic_connector_video,
			pdf to R.drawable.ic_file,
			video to R.drawable.ic_connector_video,
		).forEach { (row, expectedIcon) ->
			val freshView = newView()
			ConnectorConversationAdapter.MessageViewHolder(freshView).bind(row)
			holder.bind(row)
			assertEquals(expectedIcon, shadowOf(icon.drawable).createdFromResId)
			assertEquals(
				freshView.findViewById<View>(R.id.connectorFileLayout).contentDescription.toString(),
				file.contentDescription.toString(),
			)
		}
		assertEquals(0, downloads)
	}

	@Test
	fun testFileMessageWithMissingNameFallsBackSafely() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val fallbackExpected = context.getString(R.string.connector_message_file)

		val missingName = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$event:example.org",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "",
			type = ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				fileName = null,
				mimeType = "application/pdf",
				size = 500L,
			),
		)
		holder.bind(missingName)
		assertEquals(
			fallbackExpected,
			view.findViewById<TextView>(R.id.connectorFileName).text.toString(),
		)

		val whitespaceOnlyName = missingName.copy(
			attachment = ConnectorAttachmentMetadata(fileName = "   \t\n  "),
		)
		holder.bind(whitespaceOnlyName)
		assertEquals(
			fallbackExpected,
			view.findViewById<TextView>(R.id.connectorFileName).text.toString(),
		)
	}

	@Test
	fun testFileMessageWithOversizedAndMaliciousNameSanitized() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)

		// Path traversal stripped
		val pathItem = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$1",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "",
			type = ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				fileName = "../../secret/passwords.txt",
				mimeType = "text/plain",
				size = 120L,
			),
		)
		holder.bind(pathItem)
		assertEquals("passwords.txt", view.findViewById<TextView>(R.id.connectorFileName).text.toString())

		// Control chars and bidi override stripped
		val maliciousItem = pathItem.copy(
			attachment = ConnectorAttachmentMetadata(
				fileName = "normal\u202Efdp.exe",
				mimeType = "application/octet-stream",
			),
		)
		holder.bind(maliciousItem)
		assertEquals("normalfdp.exe", view.findViewById<TextView>(R.id.connectorFileName).text.toString())

		// Unpaired surrogates stripped
		val loneSurrogateItem = pathItem.copy(
			attachment = ConnectorAttachmentMetadata(
				fileName = "file\uD800name\uDC00.txt",
				mimeType = "text/plain",
			),
		)
		holder.bind(loneSurrogateItem)
		assertEquals("filename.txt", view.findViewById<TextView>(R.id.connectorFileName).text.toString())

		// Oversized name bounded to MAX_FILENAME_LENGTH while preserving extension
		val longName = "a".repeat(150) + ".pdf"
		val oversizedItem = pathItem.copy(
			attachment = ConnectorAttachmentMetadata(
				fileName = longName,
				mimeType = "application/pdf",
			),
		)
		holder.bind(oversizedItem)
		val renderedName = view.findViewById<TextView>(R.id.connectorFileName).text.toString()
		assertTrue(renderedName.length <= ConnectorFileMetadataFormatter.MAX_FILENAME_LENGTH)
		assertTrue(renderedName.endsWith("….pdf"))

		// Oversized name with surrogate pair at cut boundary avoids dangling surrogate
		// available = 100 - 4 (.pdf) - 1 (…) = 95
		// 94 'a's + emoji surrogate pair (\uD83D\uDE00) -> cut at 95 lands on high surrogate
		val surrogateName = "a".repeat(94) + "\uD83D\uDE00" + "b".repeat(50) + ".pdf"
		val surrogateItem = pathItem.copy(
			attachment = ConnectorAttachmentMetadata(
				fileName = surrogateName,
				mimeType = "application/pdf",
			),
		)
		holder.bind(surrogateItem)
		val renderedSurrogateName = view.findViewById<TextView>(R.id.connectorFileName).text.toString()
		assertTrue(renderedSurrogateName.length <= ConnectorFileMetadataFormatter.MAX_FILENAME_LENGTH)
		assertTrue(renderedSurrogateName.endsWith("….pdf"))
		// Verify no dangling high surrogate at truncation point
		assertFalse(
			Character.isHighSurrogate(renderedSurrogateName[renderedSurrogateName.indexOf('…') - 1]),
		)
	}

	@Test
	fun testFileMessageWithUnavailableSizeRendersSafely() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)

		// Size is null
		val noSize = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$1",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "",
			type = ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				fileName = "notes.txt",
				mimeType = "text/plain",
				size = null,
			),
		)
		holder.bind(noSize)
		val details = view.findViewById<TextView>(R.id.connectorFileDetails)
		assertEquals(View.VISIBLE, details.visibility)
		assertEquals("text/plain", details.text.toString())

		// Negative size treated as unavailable
		val negSize = noSize.copy(
			attachment = ConnectorAttachmentMetadata(
				fileName = "notes.txt",
				mimeType = "text/plain",
				size = -10L,
			),
		)
		holder.bind(negSize)
		assertEquals("text/plain", details.text.toString())

		// Neither mime nor size
		val noDetails = noSize.copy(
			attachment = ConnectorAttachmentMetadata(
				fileName = "notes.txt",
				mimeType = null,
				size = null,
			),
		)
		holder.bind(noDetails)
		assertEquals(View.GONE, details.visibility)
	}

	@Test
	fun testRecycledRowsResetFileStateAcrossRebinds() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)

		val fileItem = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room",
			connectorMessageId = "\$file1",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "",
			type = ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				fileName = "data.csv",
				mimeType = "text/csv",
				size = 2048L,
			),
		)

		val textItem = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room",
			connectorMessageId = "\$text1",
			dateMillis = 2_000L,
			isOutgoing = true,
			text = "Plain message",
			type = ConnectorMessageType.TEXT,
		)

		val deletedItem = textItem.copy(
			connectorMessageId = "\$del1",
			type = ConnectorMessageType.DELETED,
		)

		val emptyFileItem = fileItem.copy(
			connectorMessageId = "\$file2",
			attachment = null,
		)

		val fileItemWithReactions = fileItem.copy(
			connectorMessageId = "\$file3",
			reactions = listOf(ConnectorReactionSummary("🔥", 5)),
		)

		val fileLayout = view.findViewById<View>(R.id.connectorFileLayout)
		val fileName = view.findViewById<TextView>(R.id.connectorFileName)
		val fileDetails = view.findViewById<TextView>(R.id.connectorFileDetails)
		val text = view.findViewById<TextView>(R.id.connectorMessageText)

		// 1. Bind file item
		holder.bind(fileItem)
		assertEquals(View.VISIBLE, fileLayout.visibility)
		assertEquals("data.csv", fileName.text.toString())
		assertEquals(View.VISIBLE, fileDetails.visibility)
		assertEquals(View.GONE, text.visibility)
		assertTrue(fileLayout.contentDescription != null)

		// 2. Rebind same ViewHolder to text item (recycling test)
		holder.bind(textItem)
		assertEquals(View.GONE, fileLayout.visibility)
		assertNull(fileLayout.contentDescription)
		assertEquals("", fileName.text.toString())
		assertEquals("", fileDetails.text.toString())
		assertEquals(View.GONE, fileDetails.visibility)
		assertEquals(View.VISIBLE, text.visibility)
		assertEquals("Plain message", text.text.toString())

		// 3. Rebind to file item with missing metadata: ensures previous file's metadata does not leak
		holder.bind(emptyFileItem)
		assertEquals(View.VISIBLE, fileLayout.visibility)
		assertEquals(context.getString(R.string.connector_message_file), fileName.text.toString())
		assertEquals("", fileDetails.text.toString())
		assertEquals(View.GONE, fileDetails.visibility)
		assertEquals(View.GONE, text.visibility)

		// 4. Rebind to deleted message
		holder.bind(deletedItem)
		assertEquals(View.GONE, fileLayout.visibility)
		assertNull(fileLayout.contentDescription)
		assertEquals(View.VISIBLE, text.visibility)
		assertEquals(context.getString(R.string.connector_message_deleted), text.text.toString())

		// 5. Rebind to file item with reactions
		holder.bind(fileItemWithReactions)
		assertEquals(View.VISIBLE, fileLayout.visibility)
		assertEquals("data.csv", fileName.text.toString())
		assertEquals(View.VISIBLE, text.visibility)
		assertEquals("🔥 5", text.text.toString())
		assertTrue(fileLayout.contentDescription.toString().contains("🔥 5"))

		// 6. Rebind back to file item without reactions: ensures reactions view resets to GONE and empty
		holder.bind(fileItem)
		assertEquals(View.VISIBLE, fileLayout.visibility)
		assertEquals("data.csv", fileName.text.toString())
		assertEquals(View.GONE, text.visibility)
		assertEquals("", text.text.toString())
		assertFalse(fileLayout.contentDescription.toString().contains("🔥 5"))
	}

	@Test
	fun testFileMessageWithReactionsRendersReactionsAndAccessibility() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)

		val item = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$file:example.org",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "",
			type = ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				fileName = "report.pdf",
				mimeType = "application/pdf",
				size = 1024L * 1024L,
			),
			reactions = listOf(
				ConnectorReactionSummary("👍", 2),
				ConnectorReactionSummary("🎉", 1),
			),
		)
		holder.bind(item)

		val fileLayout = view.findViewById<View>(R.id.connectorFileLayout)
		val fileName = view.findViewById<TextView>(R.id.connectorFileName)
		val fileDetails = view.findViewById<TextView>(R.id.connectorFileDetails)
		val text = view.findViewById<TextView>(R.id.connectorMessageText)

		assertEquals(View.VISIBLE, fileLayout.visibility)
		assertEquals("report.pdf", fileName.text.toString())
		assertEquals(View.VISIBLE, fileDetails.visibility)
		assertEquals(View.VISIBLE, text.visibility)
		assertEquals("👍 2  🎉 1", text.text.toString())
		val desc = fileLayout.contentDescription.toString()
		assertTrue(desc.contains("report.pdf"))
		assertTrue(desc.contains("application/pdf"))
		assertTrue(desc.contains("👍 2  🎉 1"))
	}

	@Test
	fun testFileMessageWithReplyAndEditedStateRendersInFileNameAndAccessibility() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)

		val item = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$file:example.org",
			dateMillis = 1_000L,
			isOutgoing = false,
			isReply = true,
			isEdited = true,
			text = "",
			type = ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				fileName = "notes.txt",
				mimeType = "text/plain",
				size = 512L,
			),
			reactions = listOf(ConnectorReactionSummary("❤️", 1)),
		)
		holder.bind(item)

		val fileLayout = view.findViewById<View>(R.id.connectorFileLayout)
		val fileName = view.findViewById<TextView>(R.id.connectorFileName)
		val text = view.findViewById<TextView>(R.id.connectorMessageText)

		assertEquals(View.VISIBLE, fileLayout.visibility)
		val expectedReply = context.getString(R.string.connector_message_reply, "notes.txt")
		val expectedEdited = context.getString(R.string.connector_message_edited, expectedReply)
		assertEquals(expectedEdited, fileName.text.toString())
		assertEquals(View.VISIBLE, text.visibility)
		assertEquals("❤️ 1", text.text.toString())

		val desc = fileLayout.contentDescription.toString()
		assertTrue(desc.contains(expectedEdited))
		assertTrue(desc.contains("text/plain"))
		assertTrue(desc.contains("❤️ 1"))
	}

	@Test
	fun testPhotoCaptionAndDownloadStatusSurviveRebinding() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			itemView = view,
			onDeleteClicked = null,
			onRetrySendClicked = null,
		)
		val photo = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.TELEGRAM,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$photo",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "A caption",
			type = ConnectorMessageType.PHOTO,
		)
		val text = view.findViewById<TextView>(R.id.connectorMessageText)
		val label = context.getString(R.string.connector_message_photo)
		val caption = context.getString(R.string.connector_file_details, label, photo.text)

		holder.bind(photo)
		assertEquals(caption, text.text.toString())

		holder.bind(photo.copy(downloadState = ConnectorDownloadState.FAILED))
		assertEquals(
			context.getString(
				R.string.connector_file_details,
				caption,
				context.getString(R.string.connector_file_download_failed),
			),
			text.text.toString(),
		)

		holder.recycle()
		holder.bind(photo.copy(text = "  "))
		assertEquals(label, text.text.toString())
		holder.bind(photo.copy(text = ""))
		assertEquals(label, text.text.toString())
		holder.bind(photo.copy(connectorSource = ConnectorSources.MATRIX, text = "image.png"))
		assertEquals(label, text.text.toString())
	}

	@Test
	fun testFileMessageRendersExplicitDownloadState() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, null)
		var clickedItem: ConnectorConversationMessageItem? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			itemView = view,
			onDeleteClicked = null,
			onRetrySendClicked = null,
			onFileClicked = { clickedItem = it },
		)

		val baseItem = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$msg1",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "",
			type = ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				fileName = "archive.zip",
				mimeType = "application/zip",
				size = 1024L,
			),
		)

		// 1. Idle state: file layout is clickable and invokes onFileClicked
		holder.bind(baseItem)
		val fileLayout = view.findViewById<View>(R.id.connectorFileLayout)
		val fileDetails = view.findViewById<TextView>(R.id.connectorFileDetails)
		assertTrue(fileLayout.isClickable)
		fileLayout.performClick()
		assertEquals(baseItem, clickedItem)
		assertFalse(fileDetails.text.toString().contains("Downloading"))

		// 2. Downloading state: renders downloading status
		val downloadingItem = baseItem.copy(downloadState = ConnectorDownloadState.DOWNLOADING)
		holder.bind(downloadingItem)
		val downloadingText = context.getString(R.string.connector_file_downloading_cancel)
		assertTrue(fileDetails.text.toString().contains(downloadingText))
		assertTrue(fileLayout.contentDescription.toString().contains(downloadingText))
		fileLayout.performClick()
		assertEquals(downloadingItem, clickedItem)

		// 3. Downloaded state: renders downloaded status
		val downloadedItem = baseItem.copy(downloadState = ConnectorDownloadState.DOWNLOADED)
		holder.bind(downloadedItem)
		val downloadedText = context.getString(R.string.connector_file_downloaded)
		assertTrue(fileDetails.text.toString().contains(downloadedText))
		assertTrue(fileLayout.contentDescription.toString().contains(downloadedText))

		// 4. Failed state: renders download failed status
		val failedItem = baseItem.copy(downloadState = ConnectorDownloadState.FAILED)
		holder.bind(failedItem)
		val failedText = context.getString(R.string.connector_file_download_failed)
		assertTrue(fileDetails.text.toString().contains(failedText))
		assertTrue(fileLayout.contentDescription.toString().contains(failedText))
	}

	@Test
	fun testOutgoingMessageRendersReadReceiptState() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val direction = view.findViewById<TextView>(R.id.connectorMessageDirection)

		val baseItem = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$msg:example.org",
			dateMillis = 1_000L,
			isOutgoing = true,
			text = "hello",
			type = ConnectorMessageType.TEXT,
		)

		// 1. Unknown receipt state renders Outgoing
		holder.bind(baseItem.copy(receiptState = ConnectorMessageReceiptState.UNKNOWN))
		assertEquals(
			context.getString(R.string.connector_conversation_direction_outgoing),
			direction.text.toString(),
		)

		// 2. Unread receipt state renders Unread
		holder.bind(baseItem.copy(receiptState = ConnectorMessageReceiptState.UNREAD))
		assertEquals(context.getString(R.string.connector_message_unread), direction.text.toString())

		// 3. Read receipt state renders Read
		holder.bind(baseItem.copy(receiptState = ConnectorMessageReceiptState.READ))
		assertEquals(context.getString(R.string.connector_message_read), direction.text.toString())

		// 4. Incoming message always renders Incoming
		holder.bind(baseItem.copy(isOutgoing = false, receiptState = ConnectorMessageReceiptState.READ))
		assertEquals(
			context.getString(R.string.connector_conversation_direction_incoming),
			direction.text.toString(),
		)

		// 5. Local echo status takes priority over receipt state
		holder.bind(
			baseItem.copy(localEchoStatus = PENDING, receiptState = ConnectorMessageReceiptState.READ),
		)
		assertEquals(context.getString(R.string.connector_message_sending), direction.text.toString())
	}

	@Test
	fun testTextMessageWithWebLinksIsLinkified() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val text = view.findViewById<TextView>(R.id.connectorMessageText)

		val item = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$msg:example.org",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "Check out https://matrix.org for details",
			type = ConnectorMessageType.TEXT,
		)
		holder.bind(item)

		val spannable = text.text as? Spannable
		assertNotNull("Text should be Spannable", spannable)
		val spans = spannable!!.getSpans(0, spannable.length, URLSpan::class.java)
		assertEquals(1, spans.size)
		assertEquals("https://matrix.org", spans[0].url)
		assertNotNull("MovementMethod should be active for linked text", text.movementMethod)
	}

	@Test
	fun testTextMessageWithoutWebLinksHasNoSpansOrMovementMethod() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val text = view.findViewById<TextView>(R.id.connectorMessageText)

		val item = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$msg:example.org",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "Plain message without links",
			type = ConnectorMessageType.TEXT,
		)
		holder.bind(item)

		val spannable = text.text as? Spannable
		val spans = spannable?.getSpans(0, spannable.length, URLSpan::class.java) ?: emptyArray()
		assertEquals(0, spans.size)
		assertNull("MovementMethod should be null for plain text", text.movementMethod)
	}

	@Test
	fun testRecycledViewHolderResetsLinksOnNonTextMessage() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val text = view.findViewById<TextView>(R.id.connectorMessageText)

		val textItem = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$msg1:example.org",
			dateMillis = 1_000L,
			isOutgoing = false,
			text = "Check https://matrix.org",
			type = ConnectorMessageType.TEXT,
		)
		holder.bind(textItem)
		assertNotNull(text.movementMethod)

		holder.recycle()
		assertNull(text.movementMethod)

		val photoItem = textItem.copy(
			connectorMessageId = "\$msg2:example.org",
			type = ConnectorMessageType.PHOTO,
			attachment = ConnectorAttachmentMetadata(
				uri = "content://media/photo",
				fileName = "test.png",
				size = 1024L,
				mimeType = "image/png",
			),
		)
		holder.bind(photoItem)
		assertNull("MovementMethod should be null for photo item", text.movementMethod)
	}

	@Test
	fun testTextMessageWithLinkPreservesLongPressAndFailedRetryClick() {
		val context = RuntimeEnvironment.getApplication()
		val parent = FrameLayout(context)
		val view = LayoutInflater.from(context)
			.inflate(R.layout.list_item_connector_message, parent, false)
		parent.addView(view)

		var retryItem: ConnectorConversationMessageItem? = null
		var deletedItem: ConnectorConversationMessageItem? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			itemView = view,
			onDeleteClicked = { deletedItem = it },
			onRetrySendClicked = { retryItem = it },
		)

		val failedItem = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$msg:example.org",
			dateMillis = 1_000L,
			isOutgoing = true,
			localEchoStatus = FAILED,
			text = "Failed send with link https://matrix.org",
			type = ConnectorMessageType.TEXT,
		)
		holder.bind(failedItem)

		// Failed send retry click works
		assertTrue(view.performClick())
		assertEquals(failedItem, retryItem)

		val sentItem = failedItem.copy(localEchoStatus = null)
		holder.bind(sentItem)

		// Delete / message action long-press works on sent message with link
		assertTrue(view.performLongClick())
		assertEquals(sentItem, deletedItem)
	}

	@Test
	fun testFailedMessageTouchDispatchesRetryClickViaTextTouch() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_message, parent, false)
		parent.addView(view)
		activity.setContentView(parent)

		var retryItem: ConnectorConversationMessageItem? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			itemView = view,
			onRetrySendClicked = { retryItem = it },
		)

		val failedItem = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$msg:example.org",
			dateMillis = 1_000L,
			isOutgoing = true,
			localEchoStatus = FAILED,
			text = "Plain failed send body without links",
			type = ConnectorMessageType.TEXT,
		)
		holder.bind(failedItem)

		activity.window.decorView.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
		)
		activity.window.decorView.layout(0, 0, 1000, 500)

		val text = view.findViewById<TextView>(R.id.connectorMessageText)
		assertTrue(text.width > 0 && text.height > 0)

		val x = (text.left + 10).toFloat()
		val y = (text.top + 10).toFloat()
		val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0)
		val up = MotionEvent.obtain(0, 50, MotionEvent.ACTION_UP, x, y, 0)

		view.dispatchTouchEvent(down)
		view.dispatchTouchEvent(up)
		shadowOf(Looper.getMainLooper()).idle()

		assertEquals(failedItem, retryItem)
	}

	@Test
	fun testFailedMessageWithLinkTouchOutsideLinkDispatchesRetryClick() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_message, parent, false)
		parent.addView(view)
		activity.setContentView(parent)

		var retryItem: ConnectorConversationMessageItem? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			itemView = view,
			onRetrySendClicked = { retryItem = it },
		)

		val failedItem = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$msg:example.org",
			dateMillis = 1_000L,
			isOutgoing = true,
			localEchoStatus = FAILED,
			text = "https://matrix.org failed message body with text at end",
			type = ConnectorMessageType.TEXT,
		)
		holder.bind(failedItem)

		activity.window.decorView.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
		)
		activity.window.decorView.layout(0, 0, 1000, 500)

		val text = view.findViewById<TextView>(R.id.connectorMessageText)
		val x = (text.right - 20).toFloat()
		val y = (text.top + 10).toFloat()
		val down = MotionEvent.obtain(100, 100, MotionEvent.ACTION_DOWN, x, y, 0)
		val up = MotionEvent.obtain(100, 150, MotionEvent.ACTION_UP, x, y, 0)

		view.dispatchTouchEvent(down)
		view.dispatchTouchEvent(up)
		shadowOf(Looper.getMainLooper()).idle()

		assertEquals(failedItem, retryItem)
	}

	@Test
	fun testTextMessageTouchDispatchesLongPressToActionMenu() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_message, parent, false)
		parent.addView(view)
		activity.setContentView(parent)

		var deletedItem: ConnectorConversationMessageItem? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			itemView = view,
			onDeleteClicked = { deletedItem = it },
		)

		val sentItem = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$msg:example.org",
			dateMillis = 1_000L,
			isOutgoing = true,
			localEchoStatus = null,
			text = "Plain sent message without links",
			type = ConnectorMessageType.TEXT,
		)
		holder.bind(sentItem)

		activity.window.decorView.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
		)
		activity.window.decorView.layout(0, 0, 1000, 500)

		val text = view.findViewById<TextView>(R.id.connectorMessageText)
		val x = (text.left + 10).toFloat()
		val y = (text.top + 10).toFloat()
		val down = MotionEvent.obtain(200, 200, MotionEvent.ACTION_DOWN, x, y, 0)
		view.dispatchTouchEvent(down)

		shadowOf(Looper.getMainLooper()).idleFor(
			Duration.ofMillis(ViewConfiguration.getLongPressTimeout().toLong() + 100),
		)

		val up = MotionEvent.obtain(200, 800, MotionEvent.ACTION_UP, x, y, 0)
		view.dispatchTouchEvent(up)
		shadowOf(Looper.getMainLooper()).idle()

		assertEquals(sentItem, deletedItem)
	}

	@Test
	fun testTextMessageLinkTapShowsLinkDialogFragmentByDefault() {
		val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_message, parent, false)
		parent.addView(view)
		activity.setContentView(parent)

		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val textItem = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$msg:example.org",
			dateMillis = 1_000L,
			isOutgoing = false,
			localEchoStatus = null,
			text = "https://matrix.org",
			type = ConnectorMessageType.TEXT,
		)
		holder.bind(textItem)

		activity.window.decorView.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
		)
		activity.window.decorView.layout(0, 0, 1000, 500)

		val text = view.findViewById<TextView>(R.id.connectorMessageText)
		val x = (text.left + 10).toFloat()
		val y = (text.top + 10).toFloat()
		val down = MotionEvent.obtain(10, 10, MotionEvent.ACTION_DOWN, x, y, 0)
		val up = MotionEvent.obtain(10, 60, MotionEvent.ACTION_UP, x, y, 0)

		view.dispatchTouchEvent(down)
		view.dispatchTouchEvent(up)
		shadowOf(Looper.getMainLooper()).idle()
		activity.supportFragmentManager.executePendingTransactions()

		val tag = LinkDialogFragment.newInstance("https://matrix.org").uniqueTag
		val dialog = activity.supportFragmentManager.findFragmentByTag(tag)
		assertNotNull("LinkDialogFragment should be displayed", dialog)
		assertTrue(dialog is LinkDialogFragment)
	}

	@Test
	fun testTextMessageLinkTapDispatchesCustomOnLinkClicked() {
		val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_message, parent, false)
		parent.addView(view)
		activity.setContentView(parent)

		var clickedUrl: String? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(view).apply {
			onLinkClicked = { clickedUrl = it }
		}
		val textItem = ConnectorConversationMessageItem(
			connectorSource = ConnectorSources.MATRIX,
			connectorThreadId = "!room:example.org",
			connectorMessageId = "\$msg:example.org",
			dateMillis = 1_000L,
			isOutgoing = false,
			localEchoStatus = null,
			text = "https://matrix.org",
			type = ConnectorMessageType.TEXT,
		)
		holder.bind(textItem)

		activity.window.decorView.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
		)
		activity.window.decorView.layout(0, 0, 1000, 500)

		val text = view.findViewById<TextView>(R.id.connectorMessageText)
		val x = (text.left + 10).toFloat()
		val y = (text.top + 10).toFloat()
		val down = MotionEvent.obtain(20, 20, MotionEvent.ACTION_DOWN, x, y, 0)
		val up = MotionEvent.obtain(20, 70, MotionEvent.ACTION_UP, x, y, 0)

		view.dispatchTouchEvent(down)
		view.dispatchTouchEvent(up)
		shadowOf(Looper.getMainLooper()).idle()

		assertEquals("https://matrix.org", clickedUrl)
	}

	@Test
	fun saveCopyActionOnlyAppearsForCompletedDownloads() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_message, parent, false).also(parent::addView)
		var saved: ConnectorConversationMessageItem? = null
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			view,
			onReplyClicked = { },
			onSaveCopyClicked = { saved = it },
		)
		val file = java.io.File("/tmp/cached.pdf")
		val base = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!r",
			"\$f",
			1_000L,
			false,
			"report.pdf",
			ConnectorMessageType.FILE,
		)
		val actionId = ConnectorConversationAdapter.MessageViewHolder.ACTION_SAVE_COPY
		val done = base.copy(downloadState = ConnectorDownloadState.DOWNLOADED, downloadedFile = file)
		val ineligible = ConnectorDownloadState.values().map { base.copy(downloadState = it) } +
			base + done.copy(type = ConnectorMessageType.TEXT) +
			done.copy(type = ConnectorMessageType.DELETED)
		for (item in ineligible) {
			holder.latestPopupMenu = null
			holder.bind(item)
			view.performLongClick()
			assertNull(holder.latestPopupMenu?.menu?.findItem(actionId))
		}
		holder.bind(done)
		assertTrue(view.findViewById<View>(R.id.connectorFileLayout).performLongClick())
		val menu = holder.latestPopupMenu!!.menu
		assertEquals(activity.getString(R.string.connector_file_save_copy), menu.findItem(actionId).title)
		menu.performIdentifierAction(actionId, 0)
		assertEquals(done, saved)
		holder.bind(done.copy(type = ConnectorMessageType.PHOTO))
		assertTrue(view.performLongClick())
		assertNotNull(holder.latestPopupMenu?.menu?.findItem(actionId))
		assertFalse(view.findViewById<View>(R.id.connectorFileLayout).isLongClickable)
	}

	@Test
	fun copyFileNameActionRequiresFileRowWithUsableName() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		val view = LayoutInflater.from(activity)
			.inflate(R.layout.list_item_connector_message, parent, false).also(parent::addView)
		val copied = mutableListOf<ConnectorConversationMessageItem>()
		val holder = ConnectorConversationAdapter.MessageViewHolder(view, onDeleteClicked = null)
		holder.onCopyFileNameClicked = { copied.add(it) }
		val file = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!r",
			"\$f",
			1_000L,
			false,
			"",
			ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(fileName = "report.pdf"),
		)
		val actionId = ConnectorConversationAdapter.MessageViewHolder.ACTION_COPY_FILE_NAME
		val ineligible = listOf(null, "", "   ", "\u202E\u0000", "dir/").map {
			file.copy(attachment = ConnectorAttachmentMetadata(fileName = it))
		} + file.copy(attachment = null) +
			listOf(
				ConnectorMessageType.TEXT,
				ConnectorMessageType.PHOTO,
				ConnectorMessageType.DELETED,
			).map { file.copy(type = it) }
		for (item in ineligible) {
			holder.bind(item)
			assertFalse(view.performLongClick())
		}
		assertTrue(copied.isEmpty())

		// A single action runs directly, without a menu.
		holder.bind(file)
		assertTrue(view.findViewById<View>(R.id.connectorFileLayout).performLongClick())
		assertNull(holder.latestPopupMenu)
		assertEquals(listOf(file), copied)

		holder.onReplyClicked = { }
		holder.bind(file)
		assertTrue(view.performLongClick())
		val menu = holder.latestPopupMenu!!.menu
		assertEquals(
			activity.getString(R.string.connector_conversation_copy_file_name),
			menu.findItem(actionId).title,
		)
		menu.performIdentifierAction(actionId, 0)
		assertEquals(listOf(file, file), copied)
	}

	@Test
	fun longMatrixBodyExpandsInPlaceStaysKeyedAcrossRecycleAndCopiesFullText() {
		val context = RuntimeEnvironment.getApplication()
		val parent = FrameLayout(context)
		val copied = mutableListOf<ConnectorConversationMessageItem>()
		val adapter = ConnectorConversationAdapter(onCopyClicked = { copied.add(it) })
		val longFirstText = "a".repeat(ConnectorConversationAdapter.COLLAPSE_CHAR_THRESHOLD + 40)
		val longSecondText = (1..ConnectorConversationAdapter.COLLAPSED_MAX_LINES + 2)
			.joinToString("\n") { "line $it" }
		val first = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!roomA:example.org",
			"\$first",
			1_000L,
			false,
			longFirstText,
			ConnectorMessageType.TEXT,
		)
		val second = first.copy(
			connectorMessageId = "\$second",
			dateMillis = 2_000L,
			text = longSecondText,
		)
		val sameEventOtherRoom = first.copy(connectorThreadId = "!roomB:example.org")
		adapter.submitList(
			listOf(
				ConnectorConversationRow.Message(first),
				ConnectorConversationRow.Message(second),
				ConnectorConversationRow.Message(sameEventOtherRoom),
			),
		)

		val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
			as ConnectorConversationAdapter.MessageViewHolder
		val textView = holder.itemView.findViewById<TextView>(R.id.connectorMessageText)
		val toggle = holder.itemView.findViewById<TextView>(R.id.connectorMessageExpandToggle)

		adapter.onBindViewHolder(holder, 0)
		assertEquals(ConnectorConversationAdapter.COLLAPSED_MAX_LINES, textView.maxLines)
		assertEquals(TextUtils.TruncateAt.END, textView.ellipsize)
		assertEquals(View.VISIBLE, toggle.visibility)
		assertEquals(context.getString(R.string.connector_message_show_more), toggle.text.toString())
		assertTrue(holder.itemView.performLongClick())
		assertEquals(longFirstText, copied.last().text)

		assertTrue(toggle.performClick())
		assertEquals(Int.MAX_VALUE, textView.maxLines)
		assertNull(textView.ellipsize)
		assertEquals(View.VISIBLE, toggle.visibility)
		assertEquals(context.getString(R.string.connector_message_show_less), toggle.text.toString())

		adapter.onViewRecycled(holder)
		assertEquals(Int.MAX_VALUE, textView.maxLines)
		assertNull(textView.ellipsize)
		assertEquals(View.GONE, toggle.visibility)
		assertFalse(toggle.isClickable)

		adapter.onBindViewHolder(holder, 1)
		assertEquals(ConnectorConversationAdapter.COLLAPSED_MAX_LINES, textView.maxLines)
		assertEquals(TextUtils.TruncateAt.END, textView.ellipsize)
		assertEquals(View.VISIBLE, toggle.visibility)
		assertEquals(context.getString(R.string.connector_message_show_more), toggle.text.toString())
		assertTrue(holder.itemView.performLongClick())
		assertEquals(longSecondText, copied.last().text)

		adapter.onBindViewHolder(holder, 2)
		assertEquals(ConnectorConversationAdapter.COLLAPSED_MAX_LINES, textView.maxLines)
		assertEquals(TextUtils.TruncateAt.END, textView.ellipsize)
		assertEquals(context.getString(R.string.connector_message_show_more), toggle.text.toString())

		adapter.onBindViewHolder(holder, 0)
		assertEquals(Int.MAX_VALUE, textView.maxLines)
		assertNull(textView.ellipsize)
		assertEquals(context.getString(R.string.connector_message_show_less), toggle.text.toString())

		assertTrue(toggle.performClick())
		assertEquals(ConnectorConversationAdapter.COLLAPSED_MAX_LINES, textView.maxLines)
		assertEquals(TextUtils.TruncateAt.END, textView.ellipsize)
		assertEquals(context.getString(R.string.connector_message_show_more), toggle.text.toString())
	}

	@Test
	fun shortNonMatrixAndNonTextBodiesStayUncollapsedWithoutToggle() {
		val context = RuntimeEnvironment.getApplication()
		val view = LayoutInflater.from(context).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		val textView = view.findViewById<TextView>(R.id.connectorMessageText)
		val toggle = view.findViewById<TextView>(R.id.connectorMessageExpandToggle)

		val longBody = "b".repeat(ConnectorConversationAdapter.COLLAPSE_CHAR_THRESHOLD + 20)
		val longMatrix = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$long",
			1_000L,
			false,
			longBody,
			ConnectorMessageType.TEXT,
		)
		val exactCharLimit = "x".repeat(ConnectorConversationAdapter.COLLAPSE_CHAR_THRESHOLD)
		val exactLineLimit = (1..ConnectorConversationAdapter.COLLAPSED_MAX_LINES)
			.joinToString("\n") { "line $it" }
		val ineligible = listOf(
			longMatrix.copy(connectorMessageId = "\$shortChars", text = exactCharLimit),
			longMatrix.copy(connectorMessageId = "\$shortLines", text = exactLineLimit),
			longMatrix.copy(connectorSource = ConnectorSources.TELEGRAM, connectorMessageId = "42"),
			longMatrix.copy(connectorMessageId = "\$file", type = ConnectorMessageType.FILE),
			longMatrix.copy(connectorMessageId = "\$photo", type = ConnectorMessageType.PHOTO),
			longMatrix.copy(connectorMessageId = "\$deleted", type = ConnectorMessageType.DELETED),
			longMatrix.copy(connectorMessageId = "   "),
		)

		for (item in ineligible) {
			holder.bind(longMatrix)
			assertEquals(View.VISIBLE, toggle.visibility)
			holder.bind(item)
			assertEquals(Int.MAX_VALUE, textView.maxLines)
			assertNull(textView.ellipsize)
			assertEquals(View.GONE, toggle.visibility)
			assertFalse(toggle.isClickable)
		}
	}

	@Test
	fun longPressSecondLinkShowsLiteralTargetAndOpensOnlyOnExplicitAction() {
		ShadowDialog.reset()
		ShadowToast.reset()
		ShadowLog.clear()
		val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
		val parent = FrameLayout(activity)
		activity.setContentView(parent)
		val firstUrl = "https://first.example/overview"
		val secondUrl =
			"https://second.example:8443/path/to/doc?ref=1&next=https%3A%2F%2Fother.test#details"
		val openedUrls = mutableListOf<String>()
		val adapter = ConnectorConversationAdapter(
			onReplyClicked = { },
			onCopyClicked = { },
			onLinkClicked = { openedUrls.add(it) },
		)
		val item = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$links",
			1_000L,
			false,
			"Compare $firstUrl and $secondUrl",
			ConnectorMessageType.TEXT,
		)
		adapter.submitList(listOf(ConnectorConversationRow.Message(item)))
		val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
			as ConnectorConversationAdapter.MessageViewHolder
		parent.addView(holder.itemView)
		adapter.onBindViewHolder(holder, 0)

		activity.window.decorView.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
		)
		activity.window.decorView.layout(0, 0, 1000, 500)

		val text = holder.itemView.findViewById<TextView>(R.id.connectorMessageText)
		val secondStart = text.text.indexOf(secondUrl)
		assertTrue(secondStart > 0)
		val secondLine = text.layout.getLineForOffset(secondStart)
		val x = text.left + text.totalPaddingLeft +
			text.layout.getPrimaryHorizontal(secondStart) + 2f
		val y = text.top + text.totalPaddingTop +
			(text.layout.getLineTop(secondLine) + text.layout.getLineBottom(secondLine)) / 2f

		fun longPressAt(baseTime: Long, targetX: Float, targetY: Float) {
			val down = MotionEvent.obtain(baseTime, baseTime, MotionEvent.ACTION_DOWN, targetX, targetY, 0)
			holder.itemView.dispatchTouchEvent(down)
			down.recycle()
			shadowOf(Looper.getMainLooper()).idleFor(
				Duration.ofMillis(ViewConfiguration.getLongPressTimeout().toLong() + 100),
			)
			val up = MotionEvent.obtain(
				baseTime,
				baseTime + 700,
				MotionEvent.ACTION_UP,
				targetX,
				targetY,
				0,
			)
			holder.itemView.dispatchTouchEvent(up)
			up.recycle()
			shadowOf(Looper.getMainLooper()).idle()
		}

		longPressAt(100L, x, y)
		activity.supportFragmentManager.executePendingTransactions()

		val dialog = ShadowDialog.getLatestDialog() as? AlertDialog
		assertNotNull("Expected URL inspection dialog", dialog)
		assertTrue(dialog!!.isShowing)
		val messageView = dialog.findViewById<TextView>(android.R.id.message)
		assertNotNull(messageView)
		assertEquals(secondUrl, messageView!!.text.toString())
		assertEquals(Typeface.MONOSPACE, messageView.typeface)
		assertTrue(messageView.isTextSelectable)
		assertTrue(activity.supportFragmentManager.fragments.isEmpty())
		assertNull(shadowOf(activity).nextStartedActivity)
		assertNull(holder.latestPopupMenu)
		assertTrue(openedUrls.isEmpty())

		val copyButton = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
		assertEquals(
			activity.getString(R.string.connector_link_inspect_copy),
			copyButton.text.toString(),
		)
		copyButton.performClick()
		shadowOf(Looper.getMainLooper()).idle()

		val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		assertEquals(secondUrl, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
		assertEquals(
			activity.getString(R.string.connector_link_copied_toast),
			ShadowToast.getTextOfLatestToast(),
		)
		assertNull(shadowOf(activity).nextStartedActivity)
		assertFalse(
			ShadowLog.getLogs().any { it.msg.contains(secondUrl) || it.tag.contains(secondUrl) },
		)

		clipboard.setPrimaryClip(ClipData.newPlainText(null, "keep-me"))
		ShadowToast.reset()
		longPressAt(2_000L, x, y)
		val secondDialog = ShadowDialog.getLatestDialog() as AlertDialog
		assertTrue(secondDialog.isShowing)
		secondDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals("keep-me", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
		assertNull(shadowOf(activity).nextStartedActivity)
		assertTrue("Copy link and Close must not open", openedUrls.isEmpty())

		longPressAt(3_000L, x, y)
		val openDialog = ShadowDialog.getLatestDialog() as AlertDialog
		val openButton = openDialog.getButton(DialogInterface.BUTTON_NEUTRAL)
		assertEquals(
			activity.getString(R.string.connector_link_inspect_open),
			openButton.text.toString(),
		)
		assertTrue(openedUrls.isEmpty())
		openButton.performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals(listOf(secondUrl), openedUrls)
		assertFalse(openDialog.isShowing)

		adapter.onLinkClicked = null
		adapter.onBindViewHolder(holder, 0)
		longPressAt(4_000L, x, y)
		assertTrue(activity.supportFragmentManager.fragments.isEmpty())
		(ShadowDialog.getLatestDialog() as AlertDialog)
			.getButton(DialogInterface.BUTTON_NEUTRAL)
			.performClick()
		shadowOf(Looper.getMainLooper()).idle()
		activity.supportFragmentManager.executePendingTransactions()
		val fallback = activity.supportFragmentManager.fragments.single() as LinkDialogFragment
		assertEquals(secondUrl, fallback.arguments?.getString("url"))
		assertEquals(listOf(secondUrl), openedUrls)

		ShadowToast.reset()
		ConnectorConversationAdapter.copyLinkToClipboard(activity, secondUrl, sdkInt = 33)
		assertEquals(secondUrl, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
		assertNull(ShadowToast.getTextOfLatestToast())
	}

	@Test
	fun longPressOutsideLinksOpensMessageActionsAndRebindCancelsPendingInspect() {
		ShadowDialog.reset()
		val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
		val parent = FrameLayout(activity)
		activity.setContentView(parent)
		val firstUrl = "https://first.example/one"
		val secondUrl = "https://second.example/two"
		val thirdUrl = "https://third.example/three"
		val adapter = ConnectorConversationAdapter(
			onReplyClicked = { },
			onCopyClicked = { },
		)
		val firstItem = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$first",
			1_000L,
			false,
			"Compare $firstUrl and $secondUrl",
			ConnectorMessageType.TEXT,
		)
		val nextItem = firstItem.copy(
			connectorMessageId = "\$second",
			dateMillis = 2_000L,
			text = "Now see $thirdUrl",
		)
		adapter.submitList(
			listOf(
				ConnectorConversationRow.Message(firstItem),
				ConnectorConversationRow.Message(nextItem),
			),
		)
		val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
			as ConnectorConversationAdapter.MessageViewHolder
		parent.addView(holder.itemView)
		adapter.onBindViewHolder(holder, 0)

		activity.window.decorView.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
		)
		activity.window.decorView.layout(0, 0, 1000, 500)

		val text = holder.itemView.findViewById<TextView>(R.id.connectorMessageText)
		val plainX = text.left + text.totalPaddingLeft + 2f
		val plainY = text.top + text.totalPaddingTop + 10f
		val plainDown = MotionEvent.obtain(10L, 10L, MotionEvent.ACTION_DOWN, plainX, plainY, 0)
		holder.itemView.dispatchTouchEvent(plainDown)
		plainDown.recycle()
		shadowOf(Looper.getMainLooper()).idleFor(
			Duration.ofMillis(ViewConfiguration.getLongPressTimeout().toLong() + 100),
		)
		val plainUp = MotionEvent.obtain(10L, 700L, MotionEvent.ACTION_UP, plainX, plainY, 0)
		holder.itemView.dispatchTouchEvent(plainUp)
		plainUp.recycle()
		shadowOf(Looper.getMainLooper()).idle()

		assertNotNull("Expected row message action menu outside links", holder.latestPopupMenu)
		assertNull(ShadowDialog.getLatestDialog())

		val secondStart = text.text.indexOf(secondUrl)
		val secondLine = text.layout.getLineForOffset(secondStart)
		val linkX = text.left + text.totalPaddingLeft +
			text.layout.getPrimaryHorizontal(secondStart) + 2f
		val linkY = text.top + text.totalPaddingTop +
			(text.layout.getLineTop(secondLine) + text.layout.getLineBottom(secondLine)) / 2f
		val staleDown = MotionEvent.obtain(1_000L, 1_000L, MotionEvent.ACTION_DOWN, linkX, linkY, 0)
		holder.itemView.dispatchTouchEvent(staleDown)
		staleDown.recycle()

		adapter.onBindViewHolder(holder, 1)
		shadowOf(Looper.getMainLooper()).idleFor(
			Duration.ofMillis(ViewConfiguration.getLongPressTimeout().toLong() + 100),
		)
		assertNull("Rebind must cancel stale pending link inspection", ShadowDialog.getLatestDialog())
	}

	@Test
	fun reactionChipsAnnouncePluralizedCountAndOwnStateAndClearOnRecycle() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val ownState = activity.getString(R.string.connector_reaction_own_state)
		val item = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$chips",
			1_000L,
			false,
			"hello",
			ConnectorMessageType.TEXT,
			reactions = listOf(
				ConnectorReactionSummary("👍", 1, isOwn = true, senderIds = listOf("@me:example.org")),
				ConnectorReactionSummary("🎉", 3, senderIds = listOf("@a:example.org")),
				ConnectorReactionSummary("🔥", 1, senderIds = listOf("@b:example.org")),
				ConnectorReactionSummary("❤️", 3, isOwn = true, senderIds = listOf("@me:example.org")),
			),
		)
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		holder.bind(item)
		val chips = view.findViewById<ViewGroup>(R.id.connectorReactionChips)

		fun chip(index: Int) = chips.getChildAt(index) as TextView
		assertEquals("👍, 1 reaction, You reacted", chip(0).contentDescription.toString())
		assertEquals("🎉, 3 reactions", chip(1).contentDescription.toString())
		assertEquals("🔥, 1 reaction", chip(2).contentDescription.toString())
		assertEquals("❤️, 3 reactions, You reacted", chip(3).contentDescription.toString())
		assertEquals("👍 1", chip(0).text.toString())
		assertTrue(chip(0).isSelected)
		assertEquals(ownState, ViewCompat.getStateDescription(chip(0))?.toString())
		assertFalse(chip(1).isSelected)
		assertNull(ViewCompat.getStateDescription(chip(1)))
		assertTrue(chip(1).isLongClickable)

		holder.bind(item.copy(reactions = emptyList()))
		assertEquals(0, chips.childCount)
		assertEquals(View.GONE, chips.visibility)

		holder.bind(item)
		assertEquals(4, chips.childCount)
		holder.bind(
			item.copy(
				reactions = listOf(ConnectorReactionSummary("🎉", 3, senderIds = listOf("@a:example.org"))),
			),
		)
		assertEquals(1, chips.childCount)
		assertEquals("🎉, 3 reactions", chip(0).contentDescription.toString())
		assertFalse(chip(0).isSelected)
		assertNull(ViewCompat.getStateDescription(chip(0)))
	}

	@Test
	fun ownedAndRemoteReactionChipsOfEqualCountStayDistinctAfterRecycling() {
		val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
		val parent = FrameLayout(activity)
		activity.setContentView(parent)
		val adapter = ConnectorConversationAdapter()
		val accentColor = ContextCompat.getColor(activity, R.color.briar_accent)
		val ownState = activity.getString(R.string.connector_reaction_own_state)

		val firstItem = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			"!room:example.org",
			"\$first",
			1_000L,
			false,
			"hello",
			ConnectorMessageType.TEXT,
			reactions = listOf(
				ConnectorReactionSummary(
					"👍",
					2,
					isOwn = true,
					senderIds = listOf("@me:example.org", "@bob:example.org"),
				),
				ConnectorReactionSummary(
					"❤️",
					2,
					isOwn = false,
					senderIds = listOf("@alice:example.org", "@bob:example.org"),
				),
			),
		)
		val reversedItem = firstItem.copy(
			connectorMessageId = "\$second",
			dateMillis = 2_000L,
			reactions = listOf(
				ConnectorReactionSummary(
					"👍",
					2,
					isOwn = false,
					senderIds = listOf("@alice:example.org", "@bob:example.org"),
				),
				ConnectorReactionSummary(
					"❤️",
					2,
					isOwn = true,
					senderIds = listOf("@me:example.org", "@bob:example.org"),
				),
			),
		)
		val ownWithoutSendersItem = firstItem.copy(
			connectorMessageId = "\$third",
			dateMillis = 3_000L,
			reactions = listOf(
				ConnectorReactionSummary("🎉", 1, isOwn = true),
				ConnectorReactionSummary("🔥", 1, isOwn = false),
			),
		)

		fun submitRowsAndAwait(rows: List<ConnectorConversationRow>) {
			val committed = AtomicBoolean(false)
			adapter.submitList(rows) { committed.set(true) }
			val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
			while (!committed.get() && System.nanoTime() < deadline) {
				shadowOf(Looper.getMainLooper()).idle()
				if (!committed.get()) Thread.sleep(10)
			}
			assertTrue("submitList did not commit in time", committed.get())
		}

		submitRowsAndAwait(
			listOf(
				ConnectorConversationRow.Message(firstItem),
				ConnectorConversationRow.Message(reversedItem),
				ConnectorConversationRow.Message(ownWithoutSendersItem),
			),
		)

		val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
			as ConnectorConversationAdapter.MessageViewHolder
		parent.addView(holder.itemView)
		val chips = holder.itemView.findViewById<ViewGroup>(R.id.connectorReactionChips)
		val defaultTextColor =
			holder.itemView.findViewById<TextView>(R.id.connectorMessageText).currentTextColor

		fun assertOwnedChip(chip: TextView, expectedText: String) {
			assertEquals(expectedText, chip.text.toString())
			assertTrue(chip.isSelected)
			assertEquals(ownState, ViewCompat.getStateDescription(chip)?.toString())
			val node = AccessibilityNodeInfoCompat.wrap(chip.createAccessibilityNodeInfo())
			assertTrue(node.isSelected)
			assertEquals(ownState, node.stateDescription?.toString())
			assertEquals(accentColor, chip.currentTextColor)
			assertEquals(Typeface.BOLD, chip.typeface?.style)
			assertNotNull(chip.background)
		}

		fun assertRemoteChip(chip: TextView, expectedText: String) {
			assertEquals(expectedText, chip.text.toString())
			assertFalse(chip.isSelected)
			assertNull(ViewCompat.getStateDescription(chip))
			val node = AccessibilityNodeInfoCompat.wrap(chip.createAccessibilityNodeInfo())
			assertFalse(node.isSelected)
			assertNull(node.stateDescription)
			assertEquals(defaultTextColor, chip.currentTextColor)
			assertTrue(chip.currentTextColor != accentColor)
			assertEquals(Typeface.NORMAL, chip.typeface?.style ?: Typeface.NORMAL)
			assertNotNull(chip.background)
		}

		adapter.onBindViewHolder(holder, 0)
		assertEquals(View.VISIBLE, chips.visibility)
		assertEquals(2, chips.childCount)
		assertOwnedChip(chips.getChildAt(0) as TextView, "👍 2")
		assertRemoteChip(chips.getChildAt(1) as TextView, "❤️ 2")

		adapter.onViewRecycled(holder)
		assertEquals(0, chips.childCount)
		assertEquals(View.GONE, chips.visibility)

		adapter.onBindViewHolder(holder, 1)
		assertEquals(View.VISIBLE, chips.visibility)
		assertEquals(2, chips.childCount)
		assertRemoteChip(chips.getChildAt(0) as TextView, "👍 2")
		assertOwnedChip(chips.getChildAt(1) as TextView, "❤️ 2")

		adapter.onViewRecycled(holder)
		adapter.onBindViewHolder(holder, 2)
		assertEquals(View.VISIBLE, chips.visibility)
		assertEquals(2, chips.childCount)
		val ownWithoutSendersChip = chips.getChildAt(0) as TextView
		val remoteWithoutSendersChip = chips.getChildAt(1) as TextView
		assertOwnedChip(ownWithoutSendersChip, "🎉 1")
		assertFalse(ownWithoutSendersChip.isLongClickable)
		assertRemoteChip(remoteWithoutSendersChip, "🔥 1")
		assertFalse(remoteWithoutSendersChip.isLongClickable)

		val changedRanges = mutableListOf<Pair<Int, Int>>()
		adapter.registerAdapterDataObserver(
			object : RecyclerView.AdapterDataObserver() {
				override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
					changedRanges.add(positionStart to itemCount)
				}
			},
		)
		val toggledItem = firstItem.copy(
			reactions = firstItem.reactions.mapIndexed { index, summary ->
				if (index == 0) summary.copy(isOwn = false) else summary
			},
		)
		submitRowsAndAwait(listOf(ConnectorConversationRow.Message(firstItem)))
		changedRanges.clear()
		submitRowsAndAwait(listOf(ConnectorConversationRow.Message(toggledItem)))
		assertEquals(listOf(0 to 1), changedRanges)
	}
}
