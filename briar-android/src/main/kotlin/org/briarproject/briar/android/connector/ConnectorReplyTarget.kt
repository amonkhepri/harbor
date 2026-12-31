package org.briarproject.briar.android.connector

import android.content.res.Resources
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources

/**
 * The message selected for a composed reply (MX-057): its connector message id plus a bounded,
 * single-line preview shown above the composer. The preview is display-only and never logged.
 */
internal data class ConnectorReplyTarget(val messageId: String, val preview: String) {
	companion object {
		const val MAX_PREVIEW_CODE_POINTS = 80

		fun canReplyTo(item: ConnectorConversationMessageItem): Boolean = item.localEchoStatus == null &&
			item.type != ConnectorMessageType.DELETED &&
			item.type != ConnectorMessageType.MEMBERSHIP &&
			item.connectorMessageId.isNotBlank()

		fun from(item: ConnectorConversationMessageItem, res: Resources): ConnectorReplyTarget {
			val text = when (item.type) {
				ConnectorMessageType.PHOTO -> {
					val photo = res.getString(R.string.connector_message_photo)
					if (item.connectorSource == ConnectorSources.TELEGRAM && item.text.isNotBlank()) {
						res.getString(R.string.connector_file_details, photo, item.text)
					} else {
						photo
					}
				}
				ConnectorMessageType.UNDECRYPTABLE ->
					res.getString(R.string.connector_message_undecryptable)
				ConnectorMessageType.STICKER -> res.getString(R.string.connector_message_sticker)
				ConnectorMessageType.POLL -> if (item.text.isBlank()) {
					res.getString(R.string.connector_message_poll)
				} else {
					res.getString(R.string.connector_message_poll_preview, item.text)
				}
				ConnectorMessageType.FILE -> ConnectorFileMetadataFormatter.sanitizeFileName(
					item.attachment?.fileName,
					res.getString(fileLabel(item.attachment)),
				)
				else -> item.text
			}
			return ConnectorReplyTarget(item.connectorMessageId, boundedPreview(text))
		}

		private fun fileLabel(attachment: ConnectorAttachmentMetadata?): Int {
			if (attachment?.isAudio == true) return R.string.connector_message_audio_preview
			val mimeType = ConnectorFileMetadataFormatter.sanitizeMimeType(attachment?.mimeType)
			return if (mimeType?.startsWith("video/", ignoreCase = true) == true) {
				R.string.connector_message_video
			} else {
				R.string.connector_message_file
			}
		}

		/** Collapses whitespace to one line and truncates to [MAX_PREVIEW_CODE_POINTS]. */
		fun boundedPreview(text: String): String {
			val singleLine = text.trim().replace(Regex("\\s+"), " ")
			val count = singleLine.codePointCount(0, singleLine.length)
			if (count <= MAX_PREVIEW_CODE_POINTS) return singleLine
			val end = singleLine.offsetByCodePoints(0, MAX_PREVIEW_CODE_POINTS)
			return singleLine.substring(0, end) + "…"
		}
	}
}
