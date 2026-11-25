package org.briarproject.briar.android.connector

import android.content.Context
import androidx.appcompat.app.AlertDialog
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread

internal object ConnectorForwardTargetPicker {
	const val ROOM_LIMIT = 100

	fun filterTargets(threads: List<ConnectorThread>, sourceRoomId: String): List<ConnectorThread> =
		threads.filter {
			it.threadId != sourceRoomId &&
				!it.isInvited &&
				it.source.id == ConnectorSources.MATRIX_ID
		}

	fun showTargetPickerDialog(
		context: Context,
		targets: List<ConnectorThread>,
		onTargetSelected: (ConnectorThread) -> Unit,
		onCancel: (() -> Unit)? = null,
	): AlertDialog {
		var handled = false
		val labels = targets.map { it.title.ifEmpty { it.threadId } }.toTypedArray()
		return AlertDialog.Builder(context, R.style.BriarDialogTheme)
			.setTitle(R.string.connector_forward_target_title)
			.setItems(labels) { _, which ->
				handled = true
				onTargetSelected(targets[which])
			}
			.setNegativeButton(R.string.cancel) { _, _ ->
				if (!handled) {
					handled = true
					onCancel?.invoke()
				}
			}
			.setOnCancelListener {
				if (!handled) {
					handled = true
					onCancel?.invoke()
				}
			}
			.show()
	}

	fun showConfirmDialog(
		context: Context,
		target: ConnectorThread,
		onConfirm: () -> Unit,
		onCancel: (() -> Unit)? = null,
	): AlertDialog {
		var handled = false
		val targetName = target.title.ifEmpty { target.threadId }
		return AlertDialog.Builder(context, R.style.BriarDialogTheme)
			.setTitle(R.string.connector_conversation_forward)
			.setMessage(
				context.getString(R.string.connector_forward_confirm_message, targetName),
			)
			.setPositiveButton(R.string.connector_conversation_forward) { _, _ ->
				handled = true
				onConfirm()
			}
			.setNegativeButton(R.string.cancel) { _, _ ->
				if (!handled) {
					handled = true
					onCancel?.invoke()
				}
			}
			.setOnCancelListener {
				if (!handled) {
					handled = true
					onCancel?.invoke()
				}
			}
			.show()
	}
}
