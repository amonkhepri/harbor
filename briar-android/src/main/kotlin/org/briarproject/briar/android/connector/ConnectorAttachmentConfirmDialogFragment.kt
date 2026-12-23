package org.briarproject.briar.android.connector

import android.app.Dialog
import android.content.DialogInterface
import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import org.briarproject.briar.R

/** Asks before a picked attachment is read. Only the selection survives recreation. */
class ConnectorAttachmentConfirmDialogFragment : DialogFragment() {
	companion object {
		const val TAG = "ConnectorAttachmentConfirmDialogFragment"
		private const val ARG_THREAD_ID = "threadId"
		private const val ARG_ROOM_NAME = "roomName"
		private const val ARG_URI = "uri"
		private const val ARG_IS_IMAGE = "isImage"

		fun newInstance(threadId: String, roomName: String, uri: Uri, isImage: Boolean) =
			ConnectorAttachmentConfirmDialogFragment().apply {
				arguments = Bundle().apply {
					putString(ARG_THREAD_ID, threadId)
					putString(ARG_ROOM_NAME, roomName)
					putString(ARG_URI, uri.toString())
					putBoolean(ARG_IS_IMAGE, isImage)
				}
			}
	}

	private val isImage get() = requireArguments().getBoolean(ARG_IS_IMAGE)

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		val activity = requireActivity() as ConnectorConversationActivity
		val args = requireArguments()
		val message = if (isImage) {
			R.string.connector_attach_confirm_image
		} else {
			R.string.connector_attach_confirm_file
		}
		return AlertDialog.Builder(activity, R.style.BriarDialogTheme)
			.setMessage(getString(message, args.getString(ARG_ROOM_NAME)))
			.setPositiveButton(R.string.connector_attach_confirm_send) { _, _ ->
				activity.onAttachmentConfirmed(
					args.getString(ARG_THREAD_ID)!!,
					Uri.parse(args.getString(ARG_URI)),
					isImage,
				)
			}
			.setNegativeButton(R.string.cancel) { dialog, _ -> dialog.cancel() }
			.create()
	}

	override fun onCancel(dialog: DialogInterface) {
		super.onCancel(dialog)
		(activity as? ConnectorConversationActivity)?.onAttachmentCancelled(isImage)
	}
}
