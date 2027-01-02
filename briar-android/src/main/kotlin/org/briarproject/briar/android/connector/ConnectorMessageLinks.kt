package org.briarproject.briar.android.connector

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Selection
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.text.util.Linkify
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewParent
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.matrix.MatrixSetupActivity
import org.briarproject.briar.android.matrix.isDirectChatUserId
import org.briarproject.briar.android.matrix.isRoomJoinDestination
import org.briarproject.briar.android.matrix.matrixUriIdentifier
import org.briarproject.briar.android.widget.LinkDialogFragment
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources
import java.math.BigDecimal
import java.net.URI
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.abs

internal object ConnectorMessageLinks {

	private val SCHEME_NORMALIZER = Linkify.TransformFilter { _, url ->
		if (url.startsWith("http://", ignoreCase = true)) {
			"http://" + url.substring(7)
		} else if (url.startsWith("https://", ignoreCase = true)) {
			"https://" + url.substring(8)
		} else if (url.startsWith("www.", ignoreCase = true)) {
			"https://$url"
		} else {
			url
		}
	}

	// matrix.to links are matched whole: cutting one at '$' or a non-ASCII letter would turn
	// an event link or a longer server name into a different, valid-looking target.
	private const val MATRIX_TO_URL =
		"https://matrix\\.to/#/(?:[^\\s\\p{Z}<>\"]*" +
			"(?:[a-zA-Z0-9+&@#/%=~_|$]|[^\\x00-\\x7F\\p{Z}\\p{P}]))?"

	// Event IDs may end in '-', which the pattern above would cut off, naming another event.
	// The ID is matched atomically: backtracking over a run of dashes would take quadratic time.
	private const val MATRIX_TO_DASH_EVENT_URL =
		"https://matrix\\.to/#/[^\\s\\p{Z}<>\"/?]+/(?:\\$|%24)(?>[A-Za-z0-9_\\-]*)(?<=-)" +
			"(?=\\p{P}*(?:[\\s\\p{Z}<>]|$))"

	private const val WEB_URL_BODY =
		"(?:[a-zA-Z0-9+&@#/%?=~_|!:,.;\\-]|\\([a-zA-Z0-9+&@#/%?=~_|!:,.;\\-]*\\))*" +
			"(?:[a-zA-Z0-9+&@#/%=~_|]|\\([a-zA-Z0-9+&@#/%?=~_|!:,.;\\-]*\\))"

	private const val WWW_URL =
		"""(?<![^\s\p{Z}\p{Ps}\p{Pi}<>"',;*~`|])www\.""" +
			"""(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}""" +
			"""(?::[0-9]{1,5})?(?:(?=[/?#])$WEB_URL_BODY)?""" +
			"""(?=[.,!?;:'"\p{Pe}\p{Pf}*~`|>]*(?:[\s\p{Z}]|$))"""

	private val WEB_URL_PATTERN: Pattern = Pattern.compile(
		"$MATRIX_TO_DASH_EVENT_URL|$MATRIX_TO_URL|https?://$WEB_URL_BODY|$WWW_URL",
		Pattern.CASE_INSENSITIVE,
	)

	private const val MATRIX_TO_PREFIX = "https://matrix.to/#/"
	private const val MAX_MATRIX_ID_LENGTH = 255
	private val BROKEN_ESCAPE = Regex("%(?![0-9A-Fa-f]{2})")
	private val VIA_QUERY = Regex("via=[^&]*(&via=[^&]*)*")
	private val UNSAFE_ID_CHARACTER = Regex("[\\p{C}\\p{Z}\\s/\uFFFD]")
	private val SERVER_NAME = Regex("(\\[[0-9A-Fa-f:.]+]|[A-Za-z0-9.\\-]+)(:[0-9]{1,5})?")

	// The ID must stand alone: text before it would make it part of an address, and cutting it
	// short of an unexpected letter would name a different server.
	private val ID_IN_TEXT = Pattern.compile(
		"""(?<![^\s\p{Z}\p{Ps}\p{Pi}<>"',;*~`|])(?:@[A-Za-z0-9._=\-/+]+|""" +
			"""#[\p{L}\p{M}\p{N}._=\-/+]+):""" +
			"""(\[[0-9A-Fa-f:.]+]|[A-Za-z0-9.\-]*[A-Za-z0-9])(?::([0-9]{1,5}))?""" +
			"""(?=[\p{P}<>~`|]*(?:[\s\p{Z}]|$))""",
	)
	private val MATRIX_URI_IN_TEXT = Regex(
		"""(?<![^\s\p{Z}\p{Ps}\p{Pi}<>"',;*~`|])(?i:matrix):[^\s\p{Z}<>"]+""",
	)
	private val GEO_URI_IN_TEXT = Regex(
		"""(?<![^\s\p{Z}\p{Ps}\p{Pi}<>"',;*~`|])(?i:geo):[^\s\p{Z}<>"]+""",
	)
	private val GEO_NUMBER = Regex("-?[0-9]+(?:\\.[0-9]+)?")
	private val GEO_UNCERTAINTY = Regex("[0-9]+(?:\\.[0-9]+)?")
	private val GEO_PARAM_NAME = Regex("[A-Za-z0-9\\-]+")
	private const val MAX_GEO_URI_LENGTH = 256
	private val GEO_PARAM_VALUE = Regex("(?:[A-Za-z0-9\\-_.!~*'()\\[\\]:&+$]|%[0-9A-Fa-f]{2})+")
	private val TRAILING_PUNCTUATION = Regex("""[\p{P}~`|]""")
	private val DOTTED_NUMBER = Regex("[0-9.]+")

	// Match the entire token except for prose wrappers. Never truncate dial controls.
	private val PHONE_URI_IN_TEXT = Regex(
		"""(?<![^\s\p{Z}])[\p{Ps}\p{Pi}<"']*((?i:(tel|sms)):(\+[1-9][0-9]{6,14}))""" +
			"""(?=[\p{Pe}\p{Pf}>"'!.]*(?:[\s\p{Z}]|$))""",
	)

	private const val MAX_EMAIL_LENGTH = 254
	private val EMAIL_IN_TEXT = Pattern.compile(
		"""(?<![^\s\p{Z}\p{Ps}\p{Pi}<>"',;*~`|])[A-Za-z0-9_][A-Za-z0-9._%+\-']*@""" +
			"""(?:[A-Za-z0-9](?:[A-Za-z0-9\-]*[A-Za-z0-9])?\.)+[A-Za-z]{2,}""" +
			"""(?=[\p{P}<>~`|]*(?:[\s\p{Z}]|$))""",
	)

	/**
	 * Makes user IDs and room aliases written in a Matrix message open Matrix setup with the ID
	 * typed in, and email addresses ask before opening a mail app. Long press is left to the row,
	 * and IDs or email addresses that are part of an address stay with the address.
	 */
	fun linkifyMatrixIds(textView: TextView, connectorSource: ConnectorSource) {
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) return
		if (connectorSource != ConnectorSources.MATRIX) return
		val spannable = SpannableString(textView.text)
		val matcher = ID_IN_TEXT.matcher(spannable)
		var found = false
		while (matcher.find()) {
			var index = matcher.start()
			while (index > 0 && !spannable[index - 1].isWhitespace()) index--
			if ('/' in spannable.substring(index, matcher.start())) continue
			val id = matcher.group()
			// The Matrix limit is in bytes, and aliases need not be ASCII.
			if (id.toByteArray().size > MAX_MATRIX_ID_LENGTH) continue
			if (!isValidServer(matcher.group(1)!!, matcher.group(2))) continue
			spannable.setSpan(
				MatrixIdSpan(id),
				matcher.start(),
				matcher.end(),
				Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
			)
			found = true
		}
		if (addEmailSpans(spannable)) found = true
		if (addMatrixUriSpans(spannable)) found = true
		if (addGeoUriSpans(spannable)) found = true
		for (match in PHONE_URI_IN_TEXT.findAll(spannable)) {
			val range = match.groups[1]!!.range
			val end = range.last + 1
			if (spannable.getSpans(range.first, end, ClickableSpan::class.java).isNotEmpty()) continue
			val sms = match.groupValues[2].equals("sms", ignoreCase = true)
			spannable.setSpan(
				PhoneSpan(match.groupValues[3], sms),
				range.first,
				end,
				Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
			)
			found = true
		}
		if (!found) return
		textView.text = spannable
		textView.movementMethod = LinkTouchMovementMethod.getInstance()
		textView.isFocusable = false
		textView.isClickable = false
		textView.isLongClickable = false
	}

	private fun addMatrixUriSpans(text: Spannable): Boolean {
		var found = false
		for (match in MATRIX_URI_IN_TEXT.findAll(text)) {
			val candidate = match.value
			// Only unmatched closing brackets are prose. Keep IPv6 literals intact.
			var extraClosers = candidate.count { it == ']' } - candidate.count { it == '[' }
			val uri = candidate.trimEnd {
				if (it == ']') {
					extraClosers-- > 0
				} else {
					// Leave URI delimiters, escapes and possible server characters for validation.
					it !in "/#%[@_-\\" && TRAILING_PUNCTUATION.matches(it.toString())
				}
			}
			val start = match.range.first
			val end = start + uri.length
			if (text.getSpans(start, end, ClickableSpan::class.java).isNotEmpty()) continue
			if (messageUriIdentifier(uri) == null) continue
			text.setSpan(WebUrlSpan(uri), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
			found = true
		}
		return found
	}

	private fun addGeoUriSpans(text: Spannable): Boolean {
		var found = false
		for (match in GEO_URI_IN_TEXT.findAll(text)) {
			val start = match.range.first
			var tokenStart = start
			while (tokenStart > 0 && !text[tokenStart - 1].isWhitespace()) tokenStart--
			if (text.substring(tokenStart, start).any { it.isLetterOrDigit() || it == '/' }) continue
			val candidate = match.value
			var extraParens = candidate.count { it == ')' } - candidate.count { it == '(' }
			var extraBrackets = candidate.count { it == ']' } - candidate.count { it == '[' }
			val uri = candidate.trimEnd {
				when (it) {
					')' -> extraParens-- > 0
					']' -> extraBrackets-- > 0
					else -> it !in "/#%[@(_-\\" && TRAILING_PUNCTUATION.matches(it.toString())
				}
			}
			val end = start + uri.length
			if (text.getSpans(start, end, ClickableSpan::class.java).isNotEmpty()) continue
			val normalized = normalizeGeoUri(uri) ?: continue
			text.setSpan(WebUrlSpan(normalized), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
			found = true
		}
		return found
	}

	/** The URI Open in maps may hand off for a location message, or null if it has none. */
	fun locationMapUri(item: ConnectorConversationMessageItem): String? {
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) return null
		if (item.connectorSource != ConnectorSources.MATRIX || !item.isLocation) return null
		val uri = item.locationUri?.takeIf { it.length <= MAX_GEO_URI_LENGTH } ?: return null
		return normalizeGeoUri(uri)
	}

	private fun normalizeGeoUri(uri: String): String? {
		if (!uri.startsWith("geo:", ignoreCase = true)) return null
		val body = uri.substring(4)
		val parts = body.split(';')
		val coords = parts[0].split(',')
		if (coords.size !in 2..3 || coords.any { !GEO_NUMBER.matches(it) }) return null
		if (BigDecimal(coords[0]).abs() > BigDecimal(90)) return null
		if (BigDecimal(coords[1]).abs() > BigDecimal(180)) return null
		val seen = HashSet<String>()
		for (index in 1 until parts.size) {
			val param = parts[index]
			val rawName = param.substringBefore('=')
			if (!GEO_PARAM_NAME.matches(rawName)) return null
			val name = rawName.lowercase(Locale.ROOT)
			if (!seen.add(name)) return null
			val value = if ('=' in param) param.substringAfter('=') else null
			val expectedU = if ("crs" in seen) 2 else 1
			val ok = when (name) {
				"crs" -> index == 1 && value.equals("wgs84", ignoreCase = true)
				"u" -> index == expectedU && value != null && GEO_UNCERTAINTY.matches(value)
				else -> value == null || isValidGeoParamValue(value)
			}
			if (!ok) return null
		}
		return "geo:$body"
	}

	private fun isValidGeoParamValue(value: String): Boolean = GEO_PARAM_VALUE.matches(value) &&
		Uri.decode(value).none { Character.isISOControl(it) || it == '\uFFFD' }

	private fun messageUriIdentifier(uri: String): String? {
		val id = matrixUriIdentifier(uri) ?: return null
		if (id.toByteArray().size > MAX_MATRIX_ID_LENGTH) return null
		val server = SERVER_NAME.matchEntire(id.substringAfter(':')) ?: return null
		return id.takeIf { isValidServer(server.groupValues[1], server.groups[2]?.value?.drop(1)) }
	}

	private fun addEmailSpans(spannable: Spannable): Boolean {
		val matcher = EMAIL_IN_TEXT.matcher(spannable)
		var found = false
		while (matcher.find()) {
			var index = matcher.start()
			while (index > 0 && !spannable[index - 1].isWhitespace()) index--
			// Anything wordlike earlier in the token means this is only part of an address.
			val prefix = spannable.substring(index, matcher.start())
			if (prefix.any { it.isLetterOrDigit() || it == '/' }) continue
			val address = matcher.group()
			val localPart = address.substringBefore('@')
			if (address.length > MAX_EMAIL_LENGTH) continue
			if (localPart.endsWith('.') || ".." in localPart) continue
			spannable.setSpan(
				EmailSpan(address),
				matcher.start(),
				matcher.end(),
				Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
			)
			found = true
		}
		return found
	}

	private class PhoneSpan(private val number: String, private val sms: Boolean) : ClickableSpan() {
		override fun onClick(widget: View) {
			val context = widget.context
			val confirm = if (sms) R.string.connector_sms_confirm else R.string.connector_dial_confirm
			val open = if (sms) R.string.connector_sms_open else R.string.connector_dial_open
			AlertDialog.Builder(context, R.style.BriarDialogTheme)
				.setMessage(context.getString(confirm, number))
				.setPositiveButton(open) { _, _ ->
					val intent = if (sms) {
						Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number"))
					} else {
						Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number"))
					}
					try {
						context.startActivity(intent)
					} catch (e: ActivityNotFoundException) {
						Toast.makeText(context, R.string.error_start_activity, Toast.LENGTH_SHORT).show()
					}
				}
				.setNegativeButton(R.string.cancel, null)
				.show()
		}
	}

	private class EmailSpan(private val address: String) : ClickableSpan() {
		override fun onClick(widget: View) {
			val context = widget.context
			AlertDialog.Builder(context, R.style.BriarDialogTheme)
				.setMessage(context.getString(R.string.connector_email_link_confirm, address))
				.setPositiveButton(R.string.connector_email_link_open) { _, _ ->
					openMailApp(context, address)
				}
				.setNegativeButton(R.string.cancel, null)
				.show()
		}

		private fun openMailApp(context: Context, address: String) {
			val uri = Uri.parse("mailto:" + Uri.encode(address, "@"))
			try {
				context.startActivity(Intent(Intent.ACTION_SENDTO, uri))
			} catch (e: ActivityNotFoundException) {
				Toast.makeText(context, R.string.error_start_activity, Toast.LENGTH_SHORT).show()
			}
		}
	}

	private fun isValidServer(host: String, port: String?): Boolean {
		if (port != null && port.toInt() !in 1..65535) return false
		if (host.startsWith("[")) return runCatching { URI("https://$host").host }.getOrNull() != null
		val labels = host.split('.')
		if (DOTTED_NUMBER.matches(host)) {
			return labels.size == 4 && labels.all { (it.toIntOrNull() ?: -1) in 0..255 }
		}
		return labels.all { it.isNotEmpty() && !it.startsWith('-') && !it.endsWith('-') }
	}

	private class MatrixIdSpan(private val id: String) : ClickableSpan() {
		override fun onClick(widget: View) {
			val context = widget.context
			context.startActivity(
				if (id.startsWith('@')) {
					MatrixSetupActivity.directChatIntent(context, id)
				} else {
					MatrixSetupActivity.identifierIntent(context, id)
				},
			)
		}
	}

	/**
	 * The room alias, room ID or user ID that a matrix.to [url] points at, or null for anything
	 * else, including event links. Via servers are accepted but not used.
	 */
	internal fun matrixToIdentifier(url: String): String? {
		if (!url.startsWith(MATRIX_TO_PREFIX, ignoreCase = true)) return null
		val target = url.substring(MATRIX_TO_PREFIX.length)
		val query = target.substringAfter('?', "")
		if (query.isNotEmpty() && !VIA_QUERY.matches(query)) return null
		val encoded = target.substringBefore('?').removeSuffix("/")
		// A literal slash starts an event ID.
		if ('/' in encoded || BROKEN_ESCAPE.containsMatchIn(encoded)) return null
		val id = Uri.decode(encoded)
		if (id.length > MAX_MATRIX_ID_LENGTH || UNSAFE_ID_CHARACTER.containsMatchIn(id)) return null
		if (!isRoomJoinDestination(id) && !isDirectChatUserId(id)) return null
		return id.takeIf { SERVER_NAME.matches(it.substringAfter(':')) }
	}

	/**
	 * The room ID or alias and the event ID that a matrix.to event link points at, or null for
	 * anything else. The room is only for comparing with one already open. Via servers are
	 * accepted but not used.
	 */
	internal fun matrixToEvent(url: String): Pair<String, String>? {
		if (!url.startsWith(MATRIX_TO_PREFIX, ignoreCase = true)) return null
		val target = url.substring(MATRIX_TO_PREFIX.length)
		val query = target.substringAfter('?', "")
		if (query.isNotEmpty() && !VIA_QUERY.matches(query)) return null
		val parts = target.substringBefore('?').removeSuffix("/").split('/')
		if (parts.size != 2 || parts.any { BROKEN_ESCAPE.containsMatchIn(it) }) return null
		val (room, event) = parts.map { Uri.decode(it) }
		if (listOf(room, event).any { it.toByteArray().size > MAX_MATRIX_ID_LENGTH }) return null
		if (event.length < 2 || !event.startsWith('$')) return null
		// Older event IDs are base64 and may contain a slash, which arrives escaped.
		if (UNSAFE_ID_CHARACTER.containsMatchIn(event.replace("/", ""))) return null
		return room to event
	}

	/** Shows the link dialog's in-app [button] when Harbor can take [url] itself. */
	@JvmStatic
	fun bindOpenInHarbor(dialog: DialogFragment, button: Button, url: String) {
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) return
		val conversation = dialog.activity as? ConnectorConversationActivity
		if (conversation?.linkedEventId(url) != null) {
			button.setText(R.string.connector_show_linked_message)
			button.visibility = View.VISIBLE
			button.setOnClickListener {
				dialog.dismiss()
				conversation.showLinkedMessage(url)
			}
			return
		}
		val identifier = matrixToIdentifier(url) ?: messageUriIdentifier(url) ?: return
		button.visibility = View.VISIBLE
		button.setOnClickListener {
			dialog.startActivity(
				MatrixSetupActivity.identifierIntent(dialog.requireContext(), identifier),
			)
			dialog.dismiss()
		}
	}

	fun hasWebLink(text: CharSequence): Boolean = WEB_URL_PATTERN.matcher(text).find()

	fun linkify(textView: TextView, onLinkClicked: ((String) -> Unit)? = null) {
		linkify(textView, onLinkClicked, null)
	}

	fun linkify(
		textView: TextView,
		onLinkClicked: ((String) -> Unit)?,
		onLinkLongClicked: ((String) -> Unit)?,
	) {
		val text = textView.text ?: return
		val spannable = if (text is Spannable) text else SpannableString(text)
		val hasLinks = Linkify.addLinks(
			spannable,
			WEB_URL_PATTERN,
			null,
			null,
			SCHEME_NORMALIZER,
		)
		if (hasLinks) {
			val existingUrlSpans = spannable.getSpans(0, spannable.length, URLSpan::class.java)
			for (span in existingUrlSpans) {
				val start = spannable.getSpanStart(span)
				val end = spannable.getSpanEnd(span)
				val flags = spannable.getSpanFlags(span)
				val url = span.url
				spannable.removeSpan(span)
				spannable.setSpan(
					WebUrlSpan(url, onLinkClicked, onLinkLongClicked),
					start,
					end,
					flags,
				)
			}
			if (text !is Spannable) {
				textView.text = spannable
			}
			textView.movementMethod = LinkTouchMovementMethod.getInstance()
		} else {
			textView.movementMethod = null
		}
		textView.isFocusable = false
		textView.isClickable = false
		textView.isLongClickable = false
	}

	internal open class WebUrlSpan(
		url: String,
		private val onLinkClicked: ((String) -> Unit)? = null,
		private val onLinkLongClicked: ((String) -> Unit)? = null,
	) : URLSpan(url) {
		override fun onClick(widget: View) {
			if (onLinkClicked != null) {
				onLinkClicked.invoke(url)
			} else {
				showLinkDialog(widget, url)
			}
		}

		open fun onLongClick(widget: View): Boolean {
			val handler = onLinkLongClicked ?: return false
			handler.invoke(url)
			return true
		}
	}

	internal fun showLinkDialog(view: View, url: String) {
		val activity = findFragmentActivity(view.context) ?: return
		val fm = activity.supportFragmentManager
		if (!fm.isStateSaved && !fm.isDestroyed) {
			val dialog = LinkDialogFragment.newInstance(url)
			dialog.show(fm, dialog.uniqueTag)
		}
	}

	private fun findFragmentActivity(context: Context): FragmentActivity? {
		var ctx: Context? = context
		while (ctx is ContextWrapper) {
			if (ctx is FragmentActivity) return ctx
			ctx = ctx.baseContext
		}
		return null
	}

	internal class LinkTouchMovementMethod private constructor() : LinkMovementMethod() {

		private val handler = Handler(Looper.getMainLooper())
		private var pendingLongClick: Runnable? = null
		private var pressedWidget: TextView? = null
		private var pressedSpan: ClickableSpan? = null
		private var longClickPerformed = false
		private var downX = 0f
		private var downY = 0f
		private var isDragging = false

		override fun onTouchEvent(widget: TextView, buffer: Spannable, event: MotionEvent): Boolean {
			val action = event.actionMasked
			if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) {
				var x = event.x.toInt()
				var y = event.y.toInt()

				x -= widget.totalPaddingLeft
				y -= widget.totalPaddingTop

				x += widget.scrollX
				y += widget.scrollY

				val layout = widget.layout ?: run {
					cancelPress()
					return false
				}
				val line = layout.getLineForVertical(y)
				if (y < layout.getLineTop(line) || y > layout.getLineBottom(line)) {
					cancelPress()
					Selection.removeSelection(buffer)
					return false
				}
				val off = layout.getOffsetForHorizontal(line, x.toFloat())

				val links = buffer.getSpans(off, off, ClickableSpan::class.java)

				if (links.isNotEmpty()) {
					val lineLeft = layout.getLineLeft(line)
					val lineRight = layout.getLineRight(line)
					if (x < lineLeft || x > lineRight) {
						cancelPress()
						Selection.removeSelection(buffer)
						return false
					}

					val link = links[0]
					val spanStart = buffer.getSpanStart(link)
					val spanEnd = buffer.getSpanEnd(link)
					if (off < spanStart || off > spanEnd) {
						cancelPress()
						Selection.removeSelection(buffer)
						return false
					}

					if (action == MotionEvent.ACTION_DOWN) {
						cancelPress()
						pressedWidget = widget
						pressedSpan = link
						downX = event.rawX
						downY = event.rawY
						isDragging = false
						longClickPerformed = false
						Selection.setSelection(buffer, spanStart, spanEnd)
						val runnable = Runnable {
							if (!widget.isAttachedToWindow ||
								pressedWidget !== widget ||
								pressedSpan !== link
							) {
								cancelPress()
								return@Runnable
							}
							val currentText = widget.text as? Spannable
							if (currentText !== buffer || currentText.getSpanStart(link) == -1) {
								cancelPress()
								return@Runnable
							}
							pendingLongClick = null
							longClickPerformed = true
							Selection.removeSelection(buffer)
							if ((link as? WebUrlSpan)?.onLongClick(widget) == true) {
								return@Runnable
							}
							var current: ViewParent? = widget.parent
							var handled = false
							while (current != null) {
								val view = current as? View
								if (view != null && view.performLongClick()) {
									handled = true
									break
								}
								current = current.parent
							}
							if (!handled) {
								widget.performLongClick()
							}
						}
						pendingLongClick = runnable
						handler.postDelayed(runnable, ViewConfiguration.getLongPressTimeout().toLong())
						return true
					} else if (action == MotionEvent.ACTION_UP) {
						val shouldClick = widget === pressedWidget &&
							link === pressedSpan &&
							!longClickPerformed &&
							!isDragging
						cancelPress()
						Selection.removeSelection(buffer)
						if (shouldClick) {
							link.onClick(widget)
						}
						return true
					}
				} else {
					cancelPress()
					Selection.removeSelection(buffer)
					return false
				}
			} else if (action == MotionEvent.ACTION_MOVE) {
				val slop = ViewConfiguration.get(widget.context).scaledTouchSlop
				val dx = abs(event.rawX - downX)
				val dy = abs(event.rawY - downY)
				if (dx > slop || dy > slop) {
					isDragging = true
					cancelPress()
					Selection.removeSelection(buffer)
				}
			} else if (action == MotionEvent.ACTION_CANCEL) {
				cancelPress()
				Selection.removeSelection(buffer)
				return false
			}

			return false
		}

		private fun cancelPress() {
			pressedWidget = null
			pressedSpan = null
			pendingLongClick?.let {
				handler.removeCallbacks(it)
				pendingLongClick = null
			}
		}

		companion object {
			private val instance = LinkTouchMovementMethod()

			fun getInstance(): LinkTouchMovementMethod = instance
		}
	}
}
