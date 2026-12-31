package org.briarproject.briar.android.connector

import android.content.Context
import android.content.res.Configuration
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.briarproject.briar.R
import org.briarproject.briar.android.matrix.MatrixShareTargetActivity.Companion.roomServerDomain
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import java.text.Collator

internal object ConnectorForwardTargetPicker {
	const val ROOM_LIMIT = 100
	private const val PREVIEW_LIMIT = 160

	/** Kind filter values in Spinner order: all, direct, group. */
	private val KINDS = listOf(null, true, false)

	/** What the picker is filtered by; a null [server] or [direct] means all. */
	data class ForwardFilters(
		val query: String = "",
		val server: String? = null,
		val direct: Boolean? = null,
		val encryptedOnly: Boolean = false,
		/** Row order, not a filter: by name instead of the snapshot order. */
		val sortByName: Boolean = false,
	)

	/** Reads the filters of an open picker, or null if [dialog] is not a picker. */
	fun currentFilters(dialog: AlertDialog): ForwardFilters? {
		val search = dialog.findViewById<EditText>(android.R.id.input) ?: return null
		val server = dialog.findViewById<Spinner>(R.id.connectorForwardServerFilter)
		val kind = dialog.findViewById<Spinner>(R.id.connectorForwardKindFilter)
		val encrypted = dialog.findViewById<CheckBox>(R.id.connectorForwardEncryptedOnly)
		val byName = dialog.findViewById<CheckBox>(R.id.connectorForwardSortByName)
		return ForwardFilters(
			search.text.toString(),
			server?.takeIf { it.selectedItemPosition > 0 }?.selectedItem as String?,
			kind?.let { KINDS.getOrNull(it.selectedItemPosition) },
			encrypted?.isChecked == true,
			byName?.isChecked == true,
		)
	}

	fun filterTargets(threads: List<ConnectorThread>, sourceRoomId: String): List<ConnectorThread> =
		threads.filter {
			it.threadId != sourceRoomId &&
				!it.isInvited &&
				it.source.id == ConnectorSources.MATRIX_ID
		}

	/** True when the lookup reached its bound, so more rooms may exist (exactly the bound is possible too). */
	fun mayHaveMore(threads: List<ConnectorThread>) = threads.size >= ROOM_LIMIT

	private fun isBlankOrInvisible(title: String): Boolean {
		var index = 0
		while (index < title.length) {
			val codePoint = title.codePointAt(index)
			if (!isBlankOrInvisible(codePoint)) return false
			index += Character.charCount(codePoint)
		}
		return true
	}

	private fun isBlankOrInvisible(codePoint: Int): Boolean {
		if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) return true
		val type = Character.getType(codePoint).toByte()
		return type == Character.FORMAT || type == Character.CONTROL || type == Character.SURROGATE
	}

	private fun visibleTitle(thread: ConnectorThread): String? =
		thread.title.takeUnless(::isBlankOrInvisible)

	fun displayName(thread: ConnectorThread) = visibleTitle(thread) ?: thread.threadId

	private fun confirmName(thread: ConnectorThread) =
		visibleTitle(thread)?.let { "$it (${thread.threadId})" } ?: thread.threadId

	/** Labels are the title, plus the room ID when another target displays the same label. */
	private fun pickerLabels(targets: List<ConnectorThread>): List<String> {
		val duplicates = targets.groupingBy { displayName(it) }.eachCount().filterValues { it > 1 }.keys
		return targets.map {
			val visible = visibleTitle(it)
			val name = visible ?: it.threadId
			if (name in duplicates && visible != null) "$visible (${it.threadId})" else name
		}
	}

	/** Snapshot indices in displayed name order; equal names are ordered by room ID. */
	private fun nameOrder(targets: List<ConnectorThread>): List<Int> {
		val collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
		return targets.indices.sortedWith(
			Comparator<Int> { a, b ->
				collator.compare(displayName(targets[a]), displayName(targets[b]))
			}.thenBy { targets[it].threadId },
		)
	}

	private fun groupLabel(context: Context, name: String, count: Int?): String {
		val group = context.getString(R.string.matrix_share_row_group, name)
		if (count == null || count < 0) return group
		val members = context.resources.getQuantityString(
			R.plurals.connector_conversation_members,
			count,
			count,
		)
		return context.getString(R.string.connector_forward_group_audience, group, members)
	}

	fun showTargetPickerDialog(
		context: Context,
		targets: List<ConnectorThread>,
		onTargetSelected: (ConnectorThread) -> Unit,
		onCancel: (() -> Unit)? = null,
		mayHaveMore: Boolean = false,
		initialFilters: ForwardFilters = ForwardFilters(),
	): AlertDialog {
		var handled = false
		val snapshot = targets.toList()
		val labels = pickerLabels(snapshot)
		// Rows show the room kind; the text filter keeps matching the unmarked label.
		val rowLabels = snapshot.mapIndexed { index, thread ->
			when (thread.isDirect) {
				true -> context.getString(R.string.matrix_share_row_direct, labels[index])
				false -> groupLabel(context, labels[index], thread.memberCount)
				null -> labels[index]
			}
		}
		var visibleTargets = snapshot
		val domains = snapshot.map { roomServerDomain(it.threadId) }
		val servers = domains.filterNotNull().distinct().sorted()
		var selectedServer = initialFilters.server?.takeIf { servers.size > 1 && it in servers }
		val hasBothKinds =
			snapshot.any { it.isDirect == true } && snapshot.any { it.isDirect == false }
		var selectedDirect = initialFilters.direct?.takeIf { hasBothKinds }
		var encryptedOnly = initialFilters.encryptedOnly
		val alphabetical = nameOrder(snapshot)
		var sortByName = initialFilters.sortByName && snapshot.size > 1
		val search = EditText(context).apply {
			setSingleLine()
			imeOptions = EditorInfo.IME_ACTION_DONE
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
		// A live region, so screen readers announce the count when a filter changes it.
		val roomCount = TextView(context).apply {
			id = R.id.connectorForwardRoomCount
			accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
		}
		// Clear lives in the dialog's button bar, so it takes no height from the list.
		var clear: Button? = null
		fun updateClear(query: String) {
			val filtered =
				query.isNotEmpty() || selectedServer != null || selectedDirect != null || encryptedOnly
			clear?.visibility = if (filtered) View.VISIBLE else View.GONE
		}
		fun updateResults(query: String) {
			updateClear(query)
			val order = if (sortByName) alphabetical else snapshot.indices.toList()
			val visible = order.filter {
				(selectedServer == null || domains[it] == selectedServer) &&
					(selectedDirect == null || snapshot[it].isDirect == selectedDirect) &&
					(!encryptedOnly || snapshot[it].isEncrypted == true) &&
					(
						labels[it].contains(query, ignoreCase = true) ||
							snapshot[it].threadId.contains(query, ignoreCase = true) ||
							snapshot[it].canonicalAlias?.trim()?.contains(query, ignoreCase = true) == true
						)
			}
			visibleTargets = visible.map { snapshot[it] }
			roomCount.text = context.resources.getQuantityString(
				R.plurals.connector_forward_room_count,
				snapshot.size,
				visible.size,
				snapshot.size,
			)
			adapter.clear()
			if (visibleTargets.isEmpty()) {
				adapter.add(context.getString(R.string.connector_forward_filter_no_matches))
			} else {
				adapter.addAll(visible.map { rowLabels[it] })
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
		search.setText(initialFilters.query)
		search.setSelection(search.length())
		val list = ListView(context).apply {
			id = android.R.id.list
			this.adapter = adapter
		}
		val encryptedFilter = CheckBox(context).apply {
			id = R.id.connectorForwardEncryptedOnly
			setText(R.string.connector_forward_encrypted_only)
			minimumHeight = (48 * resources.displayMetrics.density).toInt()
			isChecked = encryptedOnly
			setOnCheckedChangeListener { _, checked ->
				if (checked != encryptedOnly) {
					encryptedOnly = checked
					updateResults(search.text.toString())
				}
			}
		}
		val sortFilter = CheckBox(context).apply {
			id = R.id.connectorForwardSortByName
			setText(R.string.connector_forward_sort_by_name)
			minimumHeight = (48 * resources.displayMetrics.density).toInt()
			isChecked = sortByName
			setOnCheckedChangeListener { _, checked ->
				sortByName = checked
				updateResults(search.text.toString())
			}
		}
		val content = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			val config = context.resources.configuration
			if (config.orientation == Configuration.ORIENTATION_LANDSCAPE &&
				config.screenWidthDp >= 480
			) {
				addView(
					LinearLayout(context).apply {
						orientation = LinearLayout.HORIZONTAL
						gravity = Gravity.CENTER_VERTICAL
						val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
						addView(search, LinearLayout.LayoutParams(0, wrap, 1f))
						addView(encryptedFilter, LinearLayout.LayoutParams(0, wrap, 1f))
						if (snapshot.size > 1) {
							addView(sortFilter, LinearLayout.LayoutParams(0, wrap, 1f))
						}
					},
				)
			} else {
				addView(search)
				addView(encryptedFilter)
				if (snapshot.size > 1) addView(sortFilter)
			}
			if (servers.size > 1) {
				addFilter(
					this,
					R.id.connectorForwardServerFilter,
					R.string.matrix_share_server_filter,
					listOf(context.getString(R.string.matrix_share_all_servers)) + servers,
					servers.indexOf(selectedServer) + 1,
				) { position ->
					val server = servers.getOrNull(position - 1)
					if (server != selectedServer) {
						selectedServer = server
						updateResults(search.text.toString())
					}
				}
			}
			if (hasBothKinds) {
				addFilter(
					this,
					R.id.connectorForwardKindFilter,
					R.string.matrix_share_kind_filter,
					listOf(
						R.string.matrix_share_all_rooms,
						R.string.matrix_share_direct_chats,
						R.string.matrix_share_group_rooms,
					).map(context::getString),
					KINDS.indexOf(selectedDirect),
				) { position ->
					val direct = KINDS.getOrNull(position)
					if (direct != selectedDirect) {
						selectedDirect = direct
						updateResults(search.text.toString())
					}
				}
			}
			addView(roomCount)
			addView(
				list,
				LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.MATCH_PARENT,
					0,
					1f,
				),
			)
			if (mayHaveMore) {
				addView(
					TextView(context).apply {
						setText(R.string.connector_forward_limit_note)
						importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
						setPadding(0, 16, 0, 0)
					},
				)
			}
		}
		val dialog = AlertDialog.Builder(context, R.style.BriarDialogTheme)
			.setTitle(R.string.connector_forward_target_title)
			.setView(content)
			.setNeutralButton(R.string.connector_forward_clear, null)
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
			.create()
		fun selectTarget(target: ConnectorThread) {
			if (handled || !dialog.isShowing) return
			handled = true
			dialog.dismiss()
			onTargetSelected(target)
		}
		list.setOnItemClickListener { _, _, position, _ ->
			visibleTargets.getOrNull(position)?.let(::selectTarget)
		}
		search.setOnEditorActionListener { _, action, _ ->
			if (action != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
			visibleTargets.singleOrNull()?.let(::selectTarget)
			true
		}
		dialog.show()
		// Set after show() so that clearing does not dismiss the picker.
		clear = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
		clear?.setOnClickListener {
			// Spinner callbacks arrive later, so reset the filter state before the text.
			selectedServer = null
			selectedDirect = null
			encryptedOnly = false
			content.findViewById<Spinner>(R.id.connectorForwardServerFilter)?.setSelection(0)
			content.findViewById<Spinner>(R.id.connectorForwardKindFilter)?.setSelection(0)
			encryptedFilter.isChecked = false
			search.setText("")
		}
		updateClear(search.text.toString())
		return dialog
	}

	/** Adds a labelled Spinner; [onSelected] receives the position, where 0 means no filter. */
	private fun addFilter(
		parent: LinearLayout,
		spinnerId: Int,
		labelRes: Int,
		options: List<String>,
		initialPosition: Int,
		onSelected: (Int) -> Unit,
	) {
		val context = parent.context
		val adapter = ArrayAdapter(context, android.R.layout.simple_list_item_1, options)
		adapter.setDropDownViewResource(android.R.layout.simple_list_item_activated_1)
		val spinner = Spinner(context).apply {
			id = spinnerId
			prompt = context.getString(labelRes)
			minimumHeight = (48 * resources.displayMetrics.density).toInt()
			this.adapter = adapter
			setSelection(initialPosition)
			onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
				override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) =
					onSelected(position)

				override fun onNothingSelected(parent: AdapterView<*>?) = onSelected(0)
			}
		}
		parent.addView(
			TextView(context).apply {
				setText(labelRes)
				labelFor = spinner.id
			},
		)
		parent.addView(spinner)
	}

	private fun preview(text: String): String {
		if (text.length <= PREVIEW_LIMIT) return text
		if (text.codePointCount(0, text.length) <= PREVIEW_LIMIT) return text
		return text.substring(0, text.offsetByCodePoints(0, PREVIEW_LIMIT)) + "…"
	}

	fun showConfirmDialog(
		context: Context,
		target: ConnectorThread,
		onConfirm: () -> Unit,
		onCancel: (() -> Unit)? = null,
		messageText: String? = null,
		onBack: (() -> Unit)? = null,
	): AlertDialog {
		var handled = false
		val question = context.getString(R.string.connector_forward_confirm_message, confirmName(target))
		// The warning precedes the preview so long messages cannot push it out of view.
		val warning = when (target.isEncrypted) {
			true -> null
			false -> context.getString(R.string.connector_forward_warning_not_encrypted)
			null -> context.getString(R.string.connector_forward_warning_encryption_unknown)
		}
		val message = listOfNotNull(question, warning, messageText?.let(::preview)).joinToString("\n\n")
		return AlertDialog.Builder(context, R.style.BriarDialogTheme)
			.setTitle(R.string.connector_conversation_forward)
			.setMessage(message)
			.setPositiveButton(R.string.connector_conversation_forward) { _, _ ->
				if (!handled) {
					handled = true
					onConfirm()
				}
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
			.apply {
				if (onBack != null) {
					setNeutralButton(R.string.connector_forward_back) { _, _ ->
						if (!handled) {
							handled = true
							onBack()
						}
					}
				}
			}
			.show()
	}
}
