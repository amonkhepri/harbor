package org.briarproject.briar.android.connector

import android.content.ClipDescription
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputContentInfo
import androidx.annotation.RequiresApi
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.view.ContentInfoCompat
import androidx.core.view.ViewCompat

/** Advertise edits only inside input dispatch, never setText or saved-state restoration. */
class ConnectorComposeText @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
	defStyleAttr: Int = androidx.appcompat.R.attr.editTextStyle,
) : AppCompatEditText(context, attrs, defStyleAttr) {
	var onUserEdit: ((Boolean) -> Unit)? = null
	internal var onImageInserted: ((Uri, ClipDescription, (() -> Unit)?) -> Boolean)? = null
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
		val split = payload.partition { it.uri != null }
		val uriContent = split.first ?: return payload
		val release = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
			Api25.permissionReleaser(payload.extras)
		} else {
			null
		}
		val uri = if (uriContent.clip.itemCount == 1) uriContent.clip.getItemAt(0).uri else null
		val accepted =
			payload.flags and ContentInfoCompat.FLAG_CONVERT_TO_PLAIN_TEXT == 0 &&
				uri != null &&
				onImageInserted?.invoke(uri, uriContent.clip.description, release) == true
		if (accepted) return split.second
		release?.invoke()
		return if (payload.source == ContentInfoCompat.SOURCE_INPUT_METHOD) payload else split.second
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
		private const val EXTRA_INPUT_CONTENT_INFO = "androidx.core.view.extra.INPUT_CONTENT_INFO"
	}

	@RequiresApi(Build.VERSION_CODES.N_MR1)
	private object Api25 {
		@Suppress("DEPRECATION")
		fun permissionReleaser(extras: Bundle?): (() -> Unit)? =
			extras?.getParcelable<InputContentInfo>(EXTRA_INPUT_CONTENT_INFO)?.let { info ->
				{ runCatching { info.releasePermission() } }
			}
	}
}
