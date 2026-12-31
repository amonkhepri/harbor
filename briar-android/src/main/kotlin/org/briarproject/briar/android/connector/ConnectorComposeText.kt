package org.briarproject.briar.android.connector

import android.content.ClipDescription
import android.content.Context
import android.net.Uri
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.view.ContentInfoCompat
import androidx.core.view.ViewCompat

/** Advertise edits only inside input dispatch, never setText or saved-state restoration. */
class ConnectorComposeText @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
	defStyleAttr: Int = androidx.appcompat.R.attr.editTextStyle,
) : AppCompatEditText(context, attrs, defStyleAttr) {
	internal enum class ImageInsertResult { ACCEPTED, REJECTED_IMAGE, NOT_IMAGE }

	var onUserEdit: ((Boolean) -> Unit)? = null
	internal var onImageInserted:
		((Uri, ClipDescription, ConnectorImageGrant) -> ImageInsertResult)? = null
		set(value) {
			val changed = (field != null) != (value != null)
			field = value
			if (changed) {
				ViewCompat.setOnReceiveContentListener(
					this,
					if (value != null) IMAGE_MIME_TYPES else null,
					if (value != null) ::onReceiveRichContent else null,
				)
			}
		}

	/** Offered one pasted URI that is not an accepted image; true consumes the paste. */
	internal var onDocumentPasted: ((Uri) -> Boolean)? = null
	private var inputDepth = 0

	override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
		super.onTextChanged(text, start, before, count)
		if (text.isNullOrBlank()) onUserEdit?.invoke(false)
	}

	private fun input(action: () -> Boolean): Boolean {
		if (onUserEdit == null) return action()
		val before = text?.toString()
		inputDepth++
		try {
			return action()
		} finally {
			inputDepth--
			if (inputDepth == 0 && before != text?.toString()) {
				onUserEdit?.invoke(!text.isNullOrBlank())
			}
		}
	}

	private fun onReceiveRichContent(
		@Suppress("UNUSED_PARAMETER") view: View,
		payload: ContentInfoCompat,
	): ContentInfoCompat? {
		if (payload.flags and ContentInfoCompat.FLAG_CONVERT_TO_PLAIN_TEXT != 0) {
			return payload
		}
		val split = payload.partition { it.uri != null }
		val uriContent = split.first ?: return payload
		val grant = ConnectorImageGrant(payload)
		val uri = if (uriContent.clip.itemCount == 1) uriContent.clip.getItemAt(0).uri else null
		val result = if (uri != null) {
			onImageInserted?.invoke(uri, uriContent.clip.description, grant)
				?: ImageInsertResult.NOT_IMAGE
		} else {
			ImageInsertResult.NOT_IMAGE
		}
		if (result == ImageInsertResult.ACCEPTED) return split.second
		grant.release()
		if (result == ImageInsertResult.NOT_IMAGE &&
			uri != null &&
			isBareClipboardUri(payload) &&
			onDocumentPasted?.invoke(uri) == true
		) {
			return null
		}
		return if (result == ImageInsertResult.REJECTED_IMAGE &&
			payload.source != ContentInfoCompat.SOURCE_INPUT_METHOD
		) {
			split.second
		} else {
			payload
		}
	}

	/** A single clipboard item without text of its own, so no text paste is taken over. */
	private fun isBareClipboardUri(payload: ContentInfoCompat): Boolean {
		if (payload.source != ContentInfoCompat.SOURCE_CLIPBOARD) return false
		val item = payload.clip.takeIf { it.itemCount == 1 }?.getItemAt(0) ?: return false
		return item.text == null && item.htmlText == null
	}

	override fun dispatchKeyEvent(event: KeyEvent) = input { super.dispatchKeyEvent(event) }
	override fun onTextContextMenuItem(id: Int) = input { super.onTextContextMenuItem(id) }
	override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
		val target = super.onCreateInputConnection(outAttrs) ?: return null
		return object : InputConnectionWrapper(target, false) {
			override fun commitText(text: CharSequence?, newCursorPosition: Int) =
				input { super.commitText(text, newCursorPosition) }
			override fun setComposingText(text: CharSequence?, newCursorPosition: Int) =
				input { super.setComposingText(text, newCursorPosition) }
			override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
				input { super.deleteSurroundingText(beforeLength, afterLength) }
			override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) =
				input { super.deleteSurroundingTextInCodePoints(beforeLength, afterLength) }
		}
	}

	private companion object {
		private val IMAGE_MIME_TYPES = arrayOf("image/*")
	}
}
