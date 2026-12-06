package org.briarproject.briar.android.connector

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.widget.ArrayAdapter
import android.widget.EditText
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
		val snapshot = targets.toList()
		var visibleTargets = snapshot
		val search = EditText(context).apply {
			setSingleLine()
			id = android.R.id.input
			setHint(R.string.connector_forward_filter_hint)
		}
		val adapter = object : ArrayAdapter<String>(
			context,
			android.R.layout.simple_list_item_1,
		) {
			override fun areAllItemsEnabled() = false
			override fun isEnabled(position: Int) = visibleTargets.isNotEmpty()
		}
		fun updateResults(query: String) {
			visibleTargets = snapshot.filter { it.title.contains(query, ignoreCase = true) }
			adapter.clear()
			if (visibleTargets.isEmpty()) {
				adapter.add(context.getString(R.string.connector_forward_filter_no_matches))
			} else {
				adapter.addAll(visibleTargets.map { it.title.ifEmpty { it.threadId } })
			}
		}
		updateResults("")
		search.addTextChangedListener(object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
				updateResults(s?.toString().orEmpty())
			}
			override fun afterTextChanged(s: Editable?) = Unit
		})
		return AlertDialog.Builder(context, R.style.BriarDialogTheme)
			.setTitle(R.string.connector_forward_target_title)
			.setView(search)
			.setAdapter(adapter) { _, which ->
				handled = true
				onTargetSelected(visibleTargets[which])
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
