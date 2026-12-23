package org.briarproject.briar.android.matrix

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import dagger.Component
import java.util.Locale
import java.util.concurrent.Executor
import javax.inject.Inject
import org.briarproject.bramble.api.lifecycle.IoExecutor
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.AndroidComponent
import org.briarproject.briar.android.BriarApplication
import org.briarproject.briar.android.activity.ActivityComponent
import org.briarproject.briar.android.activity.ActivityModule
import org.briarproject.briar.android.activity.ActivityScope
import org.briarproject.briar.android.activity.BriarActivity
import org.briarproject.briar.android.connector.ConnectorConversationActivity
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread

/**
 * Share target for plain text (MX-089, MX-205, MX-214, MX-232): the user picks a Matrix room, may
 * edit a copy of the shared text while confirming, and that copy becomes the room's draft before the
 * room opens. The share intent is never modified and nothing is ever sent from here.
 */
class MatrixShareTargetActivity : BriarActivity() {
	@Inject lateinit var connectorRegistry: ConnectorRegistry

	@Inject @IoExecutor
	lateinit var ioExecutor: Executor

	private lateinit var status: TextView
	private lateinit var rooms: ListView
	private lateinit var retry: Button
	private lateinit var setUp: Button
	private var setupOpened = false
	private lateinit var roomCount: TextView
	private lateinit var roomLimitNote: TextView
	private var activeConfirmDialog: AlertDialog? = null
	private var selectedRoomId: String? = null
	private var selectedServer: String? = null

	// Null shows every room; rooms of unknown kind are only listed then.
	private var selectedDirect: Boolean? = null
	private var filterWatcher: TextWatcher? = null
	private var loading = false
	private var loadGeneration = 0

	private data class LoadedRooms(val threads: List<ConnectorThread>, val reachedLimit: Boolean)

	internal fun getActiveConfirmDialog(): AlertDialog? = activeConfirmDialog

	internal fun saveShareSelection(outState: Bundle) {
		selectedRoomId?.let { outState.putString(STATE_SELECTED_ROOM_ID, it) }
		selectedServer?.let { outState.putString(STATE_SELECTED_SERVER, it) }
		selectedDirect?.let { outState.putBoolean(STATE_SELECTED_DIRECT, it) }
	}

	override fun injectActivity(component: ActivityComponent) {
		DaggerMatrixShareComponent.builder()
			.androidComponent((application as BriarApplication).applicationComponent)
			.activityModule(ActivityModule(this))
			.build().inject(this)
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		showShareTarget(BuildConfig.MATRIX_CONNECTOR_ENABLED, savedInstanceState)
	}

	override fun onResume() {
		super.onResume()
		if (!setupOpened) return
		setupOpened = false
		sharedText(intent)?.let(::loadRooms)
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		saveShareSelection(outState)
	}

	override fun onDestroy() {
		activeConfirmDialog?.dismiss()
		activeConfirmDialog = null
		super.onDestroy()
	}

	internal fun showShareTarget(enabled: Boolean, savedInstanceState: Bundle? = null) {
		val text = sharedText(intent)
		if (!enabled || text == null) {
			selectedRoomId = null
			finish()
			return
		}
		selectedRoomId = savedInstanceState
			?.getString(STATE_SELECTED_ROOM_ID)
			?.takeIf { it.isNotBlank() }
		selectedServer = savedInstanceState?.getString(STATE_SELECTED_SERVER)
		selectedDirect = savedInstanceState
			?.takeIf { it.containsKey(STATE_SELECTED_DIRECT) }
			?.getBoolean(STATE_SELECTED_DIRECT)
		setContentView(R.layout.activity_matrix_share_target)
		status = findViewById(R.id.matrixShareStatus)
		rooms = findViewById(R.id.matrixShareRooms)
		retry = findViewById(R.id.matrixShareRetry)
		roomCount = findViewById(R.id.matrixShareRoomCount)
		roomLimitNote = findViewById(R.id.matrixShareRoomLimitNote)
		retry.setOnClickListener { loadRooms(text) }
		setUp = findViewById(R.id.matrixShareSetUp)
		setUp.setOnClickListener {
			if (!setupOpened) {
				setupOpened = true
				startActivity(Intent(this, MatrixSetupActivity::class.java))
			}
		}
		loadRooms(text)
	}

	private fun loadRooms(text: String) {
		if (loading || isFinishing || isDestroyed) return
		loading = true
		val generation = ++loadGeneration
		status.setText(R.string.matrix_share_loading)
		retry.visibility = View.GONE
		retry.isEnabled = false
		setUp.visibility = View.GONE
		roomCount.visibility = View.GONE
		roomCount.text = ""
		roomLimitNote.visibility = View.GONE
		roomLimitNote.text = ""
		try {
			ioExecutor.execute {
				// Null means signed out or unavailable; an exception means the rooms could not be read.
				val result = runCatching {
					connectorRegistry.connectors
						.firstOrNull { it.source.id == ConnectorSources.MATRIX_ID }
						?.takeIf { it.isEnabled() && it.isAuthorized() }
						?.getRecentThreads(ROOM_LIMIT)
						?.let { rawThreads ->
							LoadedRooms(
								threads = rawThreads.filterNot { it.isInvited },
								reachedLimit = rawThreads.size >= ROOM_LIMIT,
							)
						}
				}
				runOnUiThread {
					if (!isFinishing && !isDestroyed && generation == loadGeneration) {
						loading = false
						showRooms(result, text)
					}
				}
			}
		} catch (e: RuntimeException) {
			loading = false
			if (!isFinishing && !isDestroyed) showRooms(Result.failure(e), text)
		}
	}

	private fun showRooms(result: Result<LoadedRooms?>, text: String) {
		activeConfirmDialog?.dismiss()
		activeConfirmDialog = null
		retry.visibility = if (result.isFailure) View.VISIBLE else View.GONE
		retry.isEnabled = result.isFailure
		val loadedRooms = result.getOrNull()
		val threads = loadedRooms?.threads.orEmpty()
		val signedOut = result.isSuccess && loadedRooms == null
		setUp.visibility = if (signedOut) View.VISIBLE else View.GONE
		status.setText(
			when {
				result.isFailure -> R.string.matrix_share_failed
				loadedRooms == null -> R.string.matrix_share_signed_out
				threads.isEmpty() -> R.string.matrix_share_no_rooms
				else -> R.string.matrix_share_choose_room
			},
		)
		val names = threads.map { it.title.takeUnless(::isBlankOrInvisible) ?: it.threadId }
		val duplicates = names.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
		val labels = threads.mapIndexed { index, thread ->
			val name = names[index]
			if (name in duplicates) "$name (${thread.threadId})" else name
		}
		val adapter = ArrayAdapter<String>(this, android.R.layout.simple_list_item_activated_1)
		rooms.adapter = adapter
		rooms.clearChoices()
		val filterBar = findViewById<View>(R.id.matrixShareFilterBar)
		val serverFilterLabel = findViewById<TextView>(R.id.matrixShareServerFilterLabel)
		val serverFilter = findViewById<Spinner>(R.id.matrixShareServerFilter)
		val kindFilterLabel = findViewById<TextView>(R.id.matrixShareKindFilterLabel)
		val kindFilter = findViewById<Spinner>(R.id.matrixShareKindFilter)
		if (threads.isEmpty()) {
			filterBar.visibility = View.GONE
			bindFilter(serverFilterLabel, serverFilter, emptyList()) {}
			bindFilter(kindFilterLabel, kindFilter, emptyList()) {}
			roomCount.visibility = View.GONE
			roomCount.text = ""
			roomLimitNote.visibility = View.GONE
			roomLimitNote.text = ""
			// A failed load keeps the choices for the retry.
			if (!result.isFailure) {
				selectedRoomId = null
				selectedServer = null
				selectedDirect = null
			}
			return
		}

		filterBar.visibility = View.VISIBLE
		if (loadedRooms?.reachedLimit == true) {
			roomLimitNote.text = getString(R.string.matrix_share_room_limit_note, ROOM_LIMIT)
			roomLimitNote.visibility = View.VISIBLE
		} else {
			roomLimitNote.visibility = View.GONE
			roomLimitNote.text = ""
		}
		val filter = findViewById<EditText>(R.id.matrixShareFilter)
		val clear = findViewById<Button>(R.id.matrixShareClear)
		val threadDomains = threads.map { roomServerDomain(it.threadId) }
		val servers = threadDomains.filterNotNull().distinct().sorted()
		var displayedIndices = emptyList<Int>()
		fun updateRooms() {
			val input = filter.text.toString()
			val query = input.trim()
			val matches = threads.indices.filter { index ->
				(selectedServer == null || threadDomains[index] == selectedServer) &&
					(selectedDirect == null || threads[index].isDirect == selectedDirect) &&
					(
						query.isEmpty() ||
							labels[index].contains(query, ignoreCase = true) ||
							threads[index].threadId.contains(query, ignoreCase = true)
						)
			}
			displayedIndices = matches
			clear.isEnabled =
				input.isNotEmpty() ||
				selectedServer != null ||
				selectedDirect != null
			status.setText(
				if (matches.isEmpty()) {
					R.string.matrix_share_no_matches
				} else {
					R.string.matrix_share_choose_room
				},
			)
			roomCount.text = resources.getQuantityString(
				R.plurals.matrix_share_room_count,
				threads.size,
				matches.size,
				threads.size,
			)
			roomCount.visibility = View.VISIBLE
			rooms.clearChoices()
			adapter.setNotifyOnChange(false)
			adapter.clear()
			adapter.addAll(matches.map { labels[it] })
			adapter.notifyDataSetChanged()
		}
		rooms.setOnItemClickListener { _, _, position, _ ->
			val threadIndex = displayedIndices.getOrNull(position) ?: return@setOnItemClickListener
			rooms.setItemChecked(position, true)
			confirmRoom(threads[threadIndex], text)
		}
		val serverOptions = if (servers.size > 1) {
			listOf(getString(R.string.matrix_share_all_servers)) + servers
		} else {
			emptyList()
		}
		// A choice survives a reload only while it is still offered.
		selectedServer = selectedServer?.takeIf { serverOptions.isNotEmpty() && it in servers }
		val serverPosition = selectedServer?.let { servers.indexOf(it) + 1 } ?: 0
		bindFilter(serverFilterLabel, serverFilter, serverOptions, serverPosition) { position ->
			val nextServer = servers.getOrNull(position - 1)
			if (nextServer != selectedServer) {
				selectedServer = nextServer
				updateRooms()
			}
		}
		val hasBothKinds =
			threads.any { it.isDirect == true } && threads.any { it.isDirect == false }
		val kindOptions = if (hasBothKinds) {
			listOf(
				getString(R.string.matrix_share_all_rooms),
				getString(R.string.matrix_share_direct_chats),
				getString(R.string.matrix_share_group_rooms),
			)
		} else {
			emptyList()
		}
		// Same order as the options above: all, direct, group.
		val kinds = listOf(null, true, false)
		if (!hasBothKinds) selectedDirect = null
		val kindPosition = kinds.indexOf(selectedDirect)
		bindFilter(kindFilterLabel, kindFilter, kindOptions, kindPosition) { position ->
			val nextDirect = kinds.getOrNull(position)
			if (nextDirect != selectedDirect) {
				selectedDirect = nextDirect
				updateRooms()
			}
		}
		clear.setOnClickListener {
			selectedServer = null
			selectedDirect = null
			listOf(serverFilter, kindFilter)
				.filter { it.selectedItemPosition > 0 }
				.forEach { it.setSelection(0) }
			if (filter.text.isNotEmpty()) {
				filter.text.clear()
			} else {
				updateRooms()
			}
		}
		filterWatcher?.let(filter::removeTextChangedListener)
		val watcher = object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
			override fun afterTextChanged(s: Editable?) = updateRooms()
		}
		filterWatcher = watcher
		filter.addTextChangedListener(watcher)
		updateRooms()
		restoreSelection(threads, displayedIndices, text)
	}

	/** Shows [spinner] with [options], or hides it and its label when there are none. */
	private fun bindFilter(
		label: View,
		spinner: Spinner,
		options: List<String>,
		selection: Int = 0,
		onSelected: (Int) -> Unit,
	) {
		spinner.onItemSelectedListener = null
		// View state restores by position, which may name another option after a reload.
		spinner.isSaveEnabled = false
		val visibility = if (options.isEmpty()) View.GONE else View.VISIBLE
		label.visibility = visibility
		spinner.visibility = visibility
		if (options.isEmpty()) {
			spinner.adapter = null
			return
		}
		val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, options)
		adapter.setDropDownViewResource(android.R.layout.simple_list_item_activated_1)
		spinner.adapter = adapter
		spinner.setSelection(selection)
		spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
			override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) =
				onSelected(position)

			override fun onNothingSelected(parent: AdapterView<*>?) = onSelected(0)
		}
	}

	private fun restoreSelection(
		threads: List<ConnectorThread>,
		displayedIndices: List<Int>,
		text: String,
	) {
		val pendingRoomId = selectedRoomId ?: return
		val threadIndex = threads.indexOfFirst { it.threadId == pendingRoomId }
		if (threadIndex < 0) {
			clearSelection()
			status.setText(R.string.matrix_share_selected_room_unavailable)
			return
		}
		val visiblePosition = displayedIndices.indexOf(threadIndex)
		if (visiblePosition >= 0) {
			rooms.setItemChecked(visiblePosition, true)
			rooms.setSelection(visiblePosition)
		}
		confirmRoom(threads[threadIndex], text)
	}

	private fun clearSelection() {
		selectedRoomId = null
		if (::rooms.isInitialized) {
			rooms.clearChoices()
			(rooms.adapter as? ArrayAdapter<*>)?.notifyDataSetChanged()
		}
	}

	private fun confirmRoom(thread: ConnectorThread, text: String) {
		if (isFinishing || isDestroyed) return
		activeConfirmDialog?.dismiss()
		activeConfirmDialog = null
		selectedRoomId = thread.threadId
		var handled = false
		val editor = shareEditor(text)
		val question = getString(R.string.matrix_share_confirm_message, confirmDestination(thread))
		val dialog = AlertDialog.Builder(this, R.style.BriarDialogTheme)
			.setTitle(R.string.matrix_share_confirm_title)
			.setMessage(question)
			.setView(padded(editor))
			.setPositiveButton(R.string.matrix_share_confirm_action) { _, _ ->
				if (!handled && !isFinishing && !isDestroyed) {
					handled = true
					activeConfirmDialog = null
					clearSelection()
					openRoom(thread, editor.text.toString())
				}
			}
			.setNegativeButton(R.string.cancel) { _, _ ->
				if (!handled) {
					handled = true
					activeConfirmDialog = null
					clearSelection()
				}
			}
			.setOnCancelListener {
				if (!handled) {
					handled = true
					activeConfirmDialog = null
					clearSelection()
				}
			}
			.setOnDismissListener {
				if (activeConfirmDialog === it) activeConfirmDialog = null
			}
			.show()
		activeConfirmDialog = dialog
		rejectBlank(editor, dialog.getButton(AlertDialog.BUTTON_POSITIVE))
	}

	/** A plain-text working copy that lives only as long as the confirmation dialog. */
	private fun shareEditor(text: String) = EditText(this).apply {
		id = R.id.matrixShareText
		inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
		maxLines = EDITOR_MAX_LINES
		setHint(R.string.matrix_share_text_hint)
		isSaveEnabled = false
		setText(text)
	}

	private fun padded(view: View) = FrameLayout(this).apply {
		val side = resources.getDimensionPixelSize(R.dimen.margin_large)
		setPadding(side, 0, side, 0)
		addView(view)
	}

	private fun rejectBlank(editor: EditText, confirm: Button) {
		editor.addTextChangedListener(object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
			override fun afterTextChanged(s: Editable?) {
				val blank = s.isNullOrBlank()
				confirm.isEnabled = !blank
				editor.error = if (blank) getString(R.string.matrix_share_text_blank) else null
			}
		})
	}

	private fun openRoom(thread: ConnectorThread, text: String) {
		// Keep whatever the user had already typed in that room and add the shared text after it.
		val existing = ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, thread.threadId)
		val draft = if (existing.isNullOrEmpty()) text else "$existing\n$text"
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, thread.threadId, draft)
		startActivity(
			Intent(this, ConnectorConversationActivity::class.java)
				.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
				.putExtra(ConnectorConversationActivity.THREAD_ID, thread.threadId)
				.putExtra(ConnectorConversationActivity.THREAD_TITLE, thread.title),
		)
		finish()
	}

	internal companion object {
		internal const val STATE_SELECTED_ROOM_ID = "matrixShareSelectedRoomId"
		internal const val STATE_SELECTED_SERVER = "matrixShareSelectedServer"
		internal const val STATE_SELECTED_DIRECT = "matrixShareSelectedDirect"
		internal const val ROOM_LIMIT = 100
		private const val EDITOR_MAX_LINES = 6
		private val SERVER_NAME_PATTERN =
			Regex("(?:[A-Za-z0-9.-]+|\\[[0-9A-Fa-f:.]+\\])(?::[0-9]+)?")

		internal fun roomServerDomain(roomId: String): String? {
			if (!roomId.startsWith("!")) return null
			val separator = roomId.indexOf(':')
			if (separator <= 1 || separator >= roomId.lastIndex) return null
			val domain = roomId.substring(separator + 1)
			if (!SERVER_NAME_PATTERN.matches(domain) || domain.none(Char::isLetterOrDigit)) {
				return null
			}
			return domain.lowercase(Locale.ROOT)
		}

		private fun confirmDestination(thread: ConnectorThread): String {
			val title = thread.title.takeUnless(::isBlankOrInvisible)
			return if (title == null || title == thread.threadId) {
				thread.threadId
			} else {
				"$title (${thread.threadId})"
			}
		}

		private fun isBlankOrInvisible(title: String): Boolean {
			var index = 0
			while (index < title.length) {
				val codePoint = title.codePointAt(index)
				val type = Character.getType(codePoint).toByte()
				if (!Character.isWhitespace(codePoint) &&
					!Character.isSpaceChar(codePoint) &&
					type != Character.CONTROL &&
					type != Character.FORMAT &&
					type != Character.SURROGATE
				) {
					return false
				}
				index += Character.charCount(codePoint)
			}
			return true
		}

		/** The shared plain text, or null when the intent is not a usable `text/plain` share. */
		fun sharedText(intent: Intent?): String? {
			if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return null
			return intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
		}
	}
}

/** Kotlin entry point so Dagger also injects the inherited activity lifecycle dependencies. */
@ActivityScope
@Component(modules = [ActivityModule::class], dependencies = [AndroidComponent::class])
internal interface MatrixShareComponent {
	fun inject(activity: MatrixShareTargetActivity)
}
