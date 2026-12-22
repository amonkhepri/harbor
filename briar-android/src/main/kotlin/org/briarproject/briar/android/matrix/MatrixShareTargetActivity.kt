package org.briarproject.briar.android.matrix

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import dagger.Component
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
 * Share target for plain text (MX-089, MX-205, MX-214): the user picks and confirms a Matrix room,
 * the shared text becomes that room's draft and the room opens. Nothing is ever sent from here.
 */
class MatrixShareTargetActivity : BriarActivity() {
	@Inject lateinit var connectorRegistry: ConnectorRegistry

	@Inject @IoExecutor
	lateinit var ioExecutor: Executor

	private lateinit var status: TextView
	private lateinit var rooms: ListView
	private lateinit var retry: Button
	private var activeConfirmDialog: AlertDialog? = null
	private var selectedRoomId: String? = null
	private var loading = false
	private var loadGeneration = 0

	internal fun getActiveConfirmDialog(): AlertDialog? = activeConfirmDialog

	internal fun saveShareSelection(outState: Bundle) {
		selectedRoomId?.let { outState.putString(STATE_SELECTED_ROOM_ID, it) }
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
		setContentView(R.layout.activity_matrix_share_target)
		status = findViewById(R.id.matrixShareStatus)
		rooms = findViewById(R.id.matrixShareRooms)
		retry = findViewById(R.id.matrixShareRetry)
		retry.setOnClickListener { loadRooms(text) }
		loadRooms(text)
	}

	private fun loadRooms(text: String) {
		if (loading || isFinishing || isDestroyed) return
		loading = true
		val generation = ++loadGeneration
		status.setText(R.string.matrix_share_loading)
		retry.visibility = View.GONE
		retry.isEnabled = false
		try {
			ioExecutor.execute {
				// Null means signed out or unavailable; an exception means the rooms could not be read.
				val result = runCatching {
					connectorRegistry.connectors
						.firstOrNull { it.source.id == ConnectorSources.MATRIX_ID }
						?.takeIf { it.isEnabled() && it.isAuthorized() }
						?.getRecentThreads(ROOM_LIMIT)
						?.filterNot { it.isInvited }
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

	private fun showRooms(result: Result<List<ConnectorThread>?>, text: String) {
		activeConfirmDialog?.dismiss()
		activeConfirmDialog = null
		retry.visibility = if (result.isFailure) View.VISIBLE else View.GONE
		retry.isEnabled = result.isFailure
		val loadedThreads = result.getOrNull()
		val threads = loadedThreads.orEmpty()
		status.setText(
			when {
				result.isFailure -> R.string.matrix_share_failed
				loadedThreads == null -> R.string.matrix_share_signed_out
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
		if (threads.isEmpty()) {
			if (!result.isFailure) selectedRoomId = null
			return
		}

		findViewById<View>(R.id.matrixShareFilterBar).visibility = View.VISIBLE
		val filter = findViewById<EditText>(R.id.matrixShareFilter)
		val clear = findViewById<Button>(R.id.matrixShareClear)
		var displayedIndices = emptyList<Int>()
		fun updateRooms(input: String) {
			val query = input.trim()
			val matches = threads.indices.filter {
				labels[it].contains(query, ignoreCase = true) ||
					threads[it].threadId.contains(query, ignoreCase = true)
			}
			displayedIndices = matches
			clear.isEnabled = input.isNotEmpty()
			status.setText(
				if (matches.isEmpty()) {
					R.string.matrix_share_no_matches
				} else {
					R.string.matrix_share_choose_room
				},
			)
			rooms.clearChoices()
			adapter.setNotifyOnChange(false)
			adapter.clear()
			adapter.addAll(matches.map { labels[it] })
			adapter.notifyDataSetChanged()
			rooms.setOnItemClickListener { _, _, position, _ ->
				rooms.setItemChecked(position, true)
				confirmRoom(threads[matches[position]], text)
			}
		}
		clear.setOnClickListener { filter.text.clear() }
		filter.addTextChangedListener(object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
			override fun afterTextChanged(s: Editable?) = updateRooms(s.toString())
		})
		updateRooms(filter.text.toString())
		restoreSelection(threads, displayedIndices, text)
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
		val question = getString(R.string.matrix_share_confirm_message, confirmDestination(thread))
		val dialog = AlertDialog.Builder(this, R.style.BriarDialogTheme)
			.setTitle(R.string.matrix_share_confirm_title)
			.setMessage("$question\n\n${preview(text)}")
			.setPositiveButton(R.string.matrix_share_confirm_action) { _, _ ->
				if (!handled && !isFinishing && !isDestroyed) {
					handled = true
					activeConfirmDialog = null
					clearSelection()
					openRoom(thread, text)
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
		private const val ROOM_LIMIT = 100
		private const val PREVIEW_LIMIT = 160

		private fun confirmDestination(thread: ConnectorThread): String {
			val title = thread.title.takeUnless(::isBlankOrInvisible)
			return if (title == null || title == thread.threadId) {
				thread.threadId
			} else {
				"$title (${thread.threadId})"
			}
		}

		private fun preview(text: String): String {
			if (text.length <= PREVIEW_LIMIT) return text
			if (text.codePointCount(0, text.length) <= PREVIEW_LIMIT) return text
			return text.substring(0, text.offsetByCodePoints(0, PREVIEW_LIMIT)) + "…"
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
