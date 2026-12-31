package org.briarproject.briar.android.matrix

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.MimeTypeMap
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dagger.Component
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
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
import org.briarproject.briar.android.connector.ConnectorFileMetadataFormatter
import org.briarproject.briar.android.connector.ConnectorImageViewerActivity
import org.briarproject.briar.android.connector.ConnectorRoomShortcut
import org.briarproject.briar.android.connector.ConnectorThumbnailManager
import org.briarproject.briar.android.connector.sendConnectorFile
import org.briarproject.briar.android.connector.sendConnectorImage
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.briarproject.briar.api.connector.ConnectorImageSender
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread

/**
 * Share target for text, images and files. For text (MX-089, MX-205, MX-214, MX-232) the user
 * picks a Matrix room, may edit a copy while confirming, and that copy becomes the room's draft;
 * text is never sent from here. A shared single link is preceded by the subject, if usable, which
 * is how browsers pass the page title (MX-336).
 * An image (MX-267) is sent once, only after the user confirms the
 * room, which opens only if the send succeeds; after a failure each Retry tap sends it once more.
 * The confirmation previews the image (MX-306) when it can be decoded.
 * A single file of an application (MX-307), video, audio (MX-359) or text (MX-360) type is
 * confirmed, sent and retried the same way, within the connector's file size limit and under a
 * neutral name. A text share that also carries usable text is drafted as text instead.
 * Up to [MAX_IMAGES] images shared at once (MX-335) are confirmed once and sent in order without
 * Retry; failures are counted and reported. The confirmation shows a row of their thumbnails
 * (MX-362), leaving out any that cannot be decoded.
 * Document batches (MX-428) list names together and retry only failed items.
 * The share intent is never modified.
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
	private lateinit var sortOrder: CheckBox
	private var activeConfirmDialog: AlertDialog? = null
	private var selectedRoomId: String? = null

	// The confirmation's working text, only once edited; lives and dies with the selected room.
	private var editedText: String? = null
	private var selectedServer: String? = null

	// Null shows every room; rooms of unknown kind are only listed then.
	private var selectedDirect: Boolean? = null
	private var sortAlphabetical = false
	private var filterWatcher: TextWatcher? = null
	private var loading = false

	// Re-reads the draft markers of the listed rows.
	private var refreshRows: (() -> Unit)? = null
	private var loadGeneration = 0
	private lateinit var imageState: MatrixShareImageState
	private var imageDialog: AlertDialog? = null

	private data class LoadedRooms(val threads: List<ConnectorThread>, val reachedLimit: Boolean)

	internal fun getActiveConfirmDialog(): AlertDialog? = activeConfirmDialog

	internal fun saveShareSelection(outState: Bundle) {
		selectedRoomId?.let { outState.putString(STATE_SELECTED_ROOM_ID, it) }
		editedText?.let { outState.putString(STATE_EDITED_TEXT, it) }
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
		if (!setupOpened) {
			refreshRows?.invoke()
			return
		}
		setupOpened = false
		sharedContent()?.let(::loadRooms)
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		saveShareSelection(outState)
	}

	override fun onDestroy() {
		activeConfirmDialog?.dismiss()
		activeConfirmDialog = null
		imageDialog?.dismiss()
		imageDialog = null
		super.onDestroy()
	}

	internal fun showShareTarget(enabled: Boolean, savedInstanceState: Bundle? = null) {
		val content = sharedContent()
		if (!enabled || content == null) {
			selectedRoomId = null
			editedText = null
			finish()
			return
		}
		selectedRoomId = if (savedInstanceState == null) {
			ConnectorRoomShortcut.sharedRoom(this, intent)
		} else {
			savedInstanceState.getString(STATE_SELECTED_ROOM_ID)?.takeIf { it.isNotBlank() }
		}
		editedText = selectedRoomId?.let { savedInstanceState?.getString(STATE_EDITED_TEXT) }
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
		sortAlphabetical = false
		sortOrder = CheckBox(this).apply {
			id = R.id.matrixShareSortAlphabetical
			setText(R.string.matrix_share_sort_alphabetical)
			contentDescription = getString(R.string.matrix_share_sort_alphabetical_description)
			isSaveEnabled = false
		}
		val sortParams = LinearLayout.LayoutParams(
			LinearLayout.LayoutParams.WRAP_CONTENT,
			LinearLayout.LayoutParams.WRAP_CONTENT,
		).apply { gravity = Gravity.CENTER_VERTICAL }
		findViewById<LinearLayout>(R.id.matrixShareFilterBar).addView(sortOrder, sortParams)
		retry.setOnClickListener { loadRooms(content) }
		setUp = findViewById(R.id.matrixShareSetUp)
		setUp.setOnClickListener {
			if (!setupOpened) {
				setupOpened = true
				startActivity(Intent(this, MatrixSetupActivity::class.java))
			}
		}
		imageState = ViewModelProvider(this)[MatrixShareImageState::class.java]
		imageState.send.observe(this, ::showImageSend)
		loadRooms(content)
	}

	private fun sharedContent(): SharedContent? =
		sharedText(intent)?.let(SharedContent::Text) ?: sharedStream()

	/** `content:` images or files from another app; Harbor's own private files are refused. */
	private fun sharedStream(): SharedContent.Stream? {
		val type = intent?.type ?: return null
		val batch = intent.action == Intent.ACTION_SEND_MULTIPLE
		if (!batch && intent.action != Intent.ACTION_SEND) return null
		val isFile = FILE_TYPE_PREFIXES.any(type::startsWith)
		if (batch && isFile && intent.hasExtra(Intent.EXTRA_TEXT)) return null
		if (!isFile && !type.startsWith("image/")) return null
		// Another app fills the list, so its elements are not assumed to be Parcelable.
		@Suppress("DEPRECATION")
		val extras: List<*> = if (batch) {
			intent.getParcelableArrayListExtra<Parcelable>(Intent.EXTRA_STREAM).orEmpty()
		} else {
			listOf(intent.getParcelableExtra<Parcelable>(Intent.EXTRA_STREAM))
		}
		if (extras.size > MAX_IMAGES) {
			val limit = if (isFile) {
				R.string.matrix_share_too_many_files
			} else {
				R.string.matrix_share_too_many_images
			}
			val message = getString(limit, MAX_IMAGES)
			Toast.makeText(this, message, Toast.LENGTH_LONG).show()
			return null
		}
		// One unusable item refuses the whole share, so the confirmed count is never silently cut.
		val uris = extras.mapNotNull { (it as? Uri)?.takeIf(::isForeignContent) }
		if (uris.isEmpty() || uris.size != extras.size) return null
		return SharedContent.Stream(uris, type, isFile, batch)
	}

	private fun isForeignContent(uri: Uri): Boolean {
		if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
		// Our own process can read our providers without a grant, so a sender must not name them.
		val authority = uri.authority?.substringAfterLast('@') ?: return false
		return packageManager.resolveContentProvider(authority, 0)?.packageName != packageName
	}

	private fun loadRooms(content: SharedContent) {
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
						showRooms(result, content)
					}
				}
			}
		} catch (e: RuntimeException) {
			loading = false
			if (!isFinishing && !isDestroyed) showRooms(Result.failure(e), content)
		}
	}

	private fun showRooms(result: Result<LoadedRooms?>, content: SharedContent) {
		activeConfirmDialog?.dismiss()
		activeConfirmDialog = null
		retry.visibility = if (result.isFailure) View.VISIBLE else View.GONE
		retry.isEnabled = result.isFailure
		val loadedRooms = result.getOrNull()
		val threads = loadedRooms?.threads.orEmpty()
		val signedOut = result.isSuccess && loadedRooms == null
		setUp.visibility = if (signedOut) View.VISIBLE else View.GONE
		// A stream is never drafted, so its picker must not promise that nothing is sent.
		val choosePrompt = if (content is SharedContent.Stream) {
			R.string.matrix_share_stream_choose_room
		} else {
			R.string.matrix_share_choose_room
		}
		status.setText(
			when {
				result.isFailure -> R.string.matrix_share_failed
				loadedRooms == null -> R.string.matrix_share_signed_out
				threads.isEmpty() -> R.string.matrix_share_no_rooms
				else -> choosePrompt
			},
		)
		val names = threads.map { it.title.takeUnless(::isBlankOrInvisible) ?: it.threadId }
		val duplicates = names.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
		val labels = threads.mapIndexed { index, thread ->
			val name = names[index]
			if (name in duplicates) "$name (${thread.threadId})" else name
		}
		// Rows show the room kind; the text filter keeps matching the unmarked label.
		val rowLabels = threads.mapIndexed { index, thread ->
			when (thread.isDirect) {
				true -> getString(R.string.matrix_share_row_direct, labels[index])
				false -> groupLabel(labels[index], thread.memberCount)
				null -> labels[index]
			}
		}
		val adapter = ArrayAdapter<String>(this, android.R.layout.simple_list_item_activated_1)
		rooms.adapter = adapter
		rooms.clearChoices()
		refreshRows = null
		val filterBar = findViewById<View>(R.id.matrixShareFilterBar)
		val serverFilterLabel = findViewById<TextView>(R.id.matrixShareServerFilterLabel)
		val serverFilter = findViewById<Spinner>(R.id.matrixShareServerFilter)
		val kindFilterLabel = findViewById<TextView>(R.id.matrixShareKindFilterLabel)
		val kindFilter = findViewById<Spinner>(R.id.matrixShareKindFilter)
		if (threads.isEmpty()) {
			filterBar.visibility = View.GONE
			sortOrder.setOnCheckedChangeListener(null)
			bindFilter(serverFilterLabel, serverFilter, emptyList()) {}
			bindFilter(kindFilterLabel, kindFilter, emptyList()) {}
			roomCount.visibility = View.GONE
			roomCount.text = ""
			roomLimitNote.visibility = View.GONE
			roomLimitNote.text = ""
			// A failed load keeps the choices for the retry.
			if (!result.isFailure) {
				selectedRoomId = null
				editedText = null
				selectedServer = null
				selectedDirect = null
				sortAlphabetical = false
				sortOrder.isChecked = false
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
		val alphabeticalOrder = compareBy<Int>(
			{ names[it].lowercase(Locale.ROOT) },
			{ threads[it].threadId },
		)
		var displayedIndices = emptyList<Int>()

		// Only a text share is added to a draft, so only its rows are marked.
		fun fillRows() {
			adapter.setNotifyOnChange(false)
			adapter.clear()
			adapter.addAll(
				displayedIndices.map { index ->
					val label = rowLabels[index]
					if (content is SharedContent.Text && unsentDraft(threads[index]) != null) {
						getString(R.string.matrix_share_row_draft, label)
					} else {
						label
					}
				},
			)
			adapter.notifyDataSetChanged()
		}
		refreshRows = ::fillRows
		fun updateRooms() {
			val input = filter.text.toString()
			val query = input.trim()
			val matches = threads.indices.filter { index ->
				(selectedServer == null || threadDomains[index] == selectedServer) &&
					(selectedDirect == null || threads[index].isDirect == selectedDirect) &&
					(
						query.isEmpty() ||
							labels[index].contains(query, ignoreCase = true) ||
							threads[index].threadId.contains(query, ignoreCase = true) ||
							threads[index].canonicalAlias?.contains(query, ignoreCase = true) == true
						)
			}
			displayedIndices = if (sortAlphabetical) {
				matches.sortedWith(alphabeticalOrder)
			} else {
				matches
			}
			clear.isEnabled =
				input.isNotEmpty() ||
				selectedServer != null ||
				selectedDirect != null
			status.setText(
				if (matches.isEmpty()) {
					R.string.matrix_share_no_matches
				} else {
					choosePrompt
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
			fillRows()
			selectedRoomId?.let { id ->
				val checkedPosition = displayedIndices.indexOfFirst { threads[it].threadId == id }
				if (checkedPosition >= 0) rooms.setItemChecked(checkedPosition, true)
			}
		}
		fun chooseRoom(position: Int) {
			val threadIndex = displayedIndices.getOrNull(position) ?: return
			rooms.setItemChecked(position, true)
			confirmRoom(threads[threadIndex], content)
		}
		rooms.setOnItemClickListener { _, _, position, _ -> chooseRoom(position) }
		filter.imeOptions = EditorInfo.IME_ACTION_DONE
		fun submitFilter(): Boolean {
			if (displayedIndices.size != 1) return false
			if (activeConfirmDialog == null) chooseRoom(0)
			return true
		}
		filter.setOnEditorActionListener { _, action, event ->
			event == null && action == EditorInfo.IME_ACTION_DONE && submitFilter()
		}
		filter.setOnKeyListener { _, key, event ->
			val isEnter = key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER
			isEnter &&
				event.action == KeyEvent.ACTION_DOWN &&
				event.repeatCount == 0 &&
				submitFilter()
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
		sortOrder.setOnCheckedChangeListener(null)
		sortOrder.isChecked = sortAlphabetical
		sortOrder.setOnCheckedChangeListener { _, isChecked ->
			if (sortAlphabetical != isChecked) {
				sortAlphabetical = isChecked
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
		restoreSelection(threads, displayedIndices, content)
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
		content: SharedContent,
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
		confirmRoom(threads[threadIndex], content)
	}

	private fun clearSelection() {
		selectedRoomId = null
		editedText = null
		if (::rooms.isInitialized) {
			rooms.clearChoices()
			(rooms.adapter as? ArrayAdapter<*>)?.notifyDataSetChanged()
		}
	}

	private fun confirmRoom(thread: ConnectorThread, content: SharedContent) {
		if (isFinishing || isDestroyed || imageState.send.value != null) return
		activeConfirmDialog?.dismiss()
		activeConfirmDialog = null
		selectedRoomId = thread.threadId
		var handled = false
		val editor = (content as? SharedContent.Text)?.let { shareEditor(editedText ?: it.text) }
		val batch = (content as? SharedContent.Stream)?.takeIf { it.batch }
		val question = if (batch != null) {
			resources.getQuantityString(
				if (batch.isFile) {
					R.plurals.matrix_share_files_confirm_message
				} else {
					R.plurals.matrix_share_images_confirm_message
				},
				batch.uris.size,
				batch.uris.size,
				confirmDestination(thread),
			)
		} else {
			getString(
				when {
					content is SharedContent.Stream && content.isFile ->
						R.string.matrix_share_file_confirm_message
					editor == null -> R.string.matrix_share_image_confirm_message
					unsentDraft(thread) == null -> R.string.matrix_share_confirm_message
					else -> R.string.matrix_share_existing_draft_confirm_message
				},
				confirmDestination(thread),
			)
		}
		val action = if (editor == null) {
			R.string.matrix_share_image_confirm_action
		} else {
			R.string.matrix_share_confirm_action
		}
		val image = (content as? SharedContent.Stream)?.takeUnless { it.isFile || it.batch }
		val preview = image?.let { imagePreview() }
		val thumbnails = batch?.takeUnless { it.isFile }?.let { imageThumbnails(it.uris.size) }.orEmpty()
		val dismissed = AtomicBoolean()
		val builder = AlertDialog.Builder(this, R.style.BriarDialogTheme)
			.setTitle(R.string.matrix_share_confirm_title)
			.setMessage(withEncryption(question, thread))
			.setPositiveButton(action) { _, _ ->
				if (!handled && !isFinishing && !isDestroyed) {
					handled = true
					activeConfirmDialog = null
					clearSelection()
					when (content) {
						is SharedContent.Text -> addDraft(thread, editor?.text.toString())
						is SharedContent.Stream -> sendStream(thread, content)
					}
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
				dismissed.set(true)
				if (activeConfirmDialog === it) activeConfirmDialog = null
			}
		val row = thumbnails.takeIf { it.isNotEmpty() }?.let(::thumbnailRow)
		(editor ?: preview ?: row)?.let { builder.setView(padded(it)) }
		val dialog = builder.show()
		activeConfirmDialog = dialog
		editor?.let { rejectBlank(it, dialog.getButton(AlertDialog.BUTTON_POSITIVE)) }
		if (image != null && preview != null) {
			loadPreviews(image.uris, listOf(preview), dialog, dismissed)
		}
		if (batch != null && !batch.isFile) loadPreviews(batch.uris, thumbnails, dialog, dismissed)
		val file = (content as? SharedContent.Stream)?.takeIf { it.isFile }
		if (file != null && file.batch) {
			loadFileNames(file.uris, question, thread, dialog, dismissed)
		} else if (file != null) {
			loadFileDetails(file.uris[0], thread, dialog, dismissed)
		}
	}

	private fun loadFileNames(
		uris: List<Uri>,
		message: String,
		thread: ConnectorThread,
		dialog: AlertDialog,
		dismissed: AtomicBoolean,
	) {
		val resolver = applicationContext.contentResolver
		val send = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
		send.isEnabled = false
		val placeholders = uris.indices.map { getString(R.string.matrix_share_unnamed_file, it + 1) }
		fun display(names: List<String>) {
			if (!isFinishing && !isDestroyed && activeConfirmDialog === dialog) {
				val question = message + "\n\n" + names.joinToString("\n")
				dialog.setMessage(withEncryption(question, thread))
				send.isEnabled = true
			}
		}
		try {
			ioExecutor.execute {
				val names = uris.mapIndexed { index, uri ->
					if (dismissed.get()) return@execute
					runCatching { queryFileDetails(resolver, uri)?.first }.getOrNull()
						?: placeholders[index]
				}
				runOnUiThread { display(names) }
			}
		} catch (e: RuntimeException) {
			display(placeholders)
		}
	}

	/** Names the file off the UI thread; without an answer the generic question stays. */
	private fun loadFileDetails(
		uri: Uri,
		thread: ConnectorThread,
		dialog: AlertDialog,
		dismissed: AtomicBoolean,
	) {
		val resolver = applicationContext.contentResolver
		runCatching {
			ioExecutor.execute {
				if (dismissed.get()) return@execute
				val (name, size) = runCatching { queryFileDetails(resolver, uri) }.getOrNull()
					?: return@execute
				runOnUiThread {
					if (!isFinishing && !isDestroyed && activeConfirmDialog === dialog) {
						val room = confirmDestination(thread)
						val formatted = ConnectorFileMetadataFormatter.formatFileSize(this, size)
						val question = if (formatted == null) {
							getString(R.string.matrix_share_file_confirm_name, name, room)
						} else {
							getString(
								R.string.connector_attach_confirm_file_details,
								name,
								formatted,
								room,
							)
						}
						dialog.setMessage(withEncryption(question, thread))
					}
				}
			}
		}
	}

	/**
	 * Appends the destination's topic, if any, and what is known about its encryption; no statement
	 * about trust.
	 */
	private fun withEncryption(question: String, thread: ConnectorThread): String {
		val encryption = when (thread.isEncrypted) {
			true -> R.string.matrix_share_encryption_encrypted
			false -> R.string.matrix_share_encryption_plain
			null -> R.string.matrix_share_encryption_unknown
		}
		val topic = ConnectorConversationActivity.topicSubtitle(thread.topic)
			?.let { "\n\n" + getString(R.string.matrix_share_confirm_topic, it) }
			.orEmpty()
		return "$question$topic\n\n${getString(encryption)}"
	}

	/** Takes no room in the dialog until a thumbnail has been decoded. */
	private fun imagePreview() = ImageView(this).apply {
		id = R.id.matrixShareImagePreview
		adjustViewBounds = true
		maxHeight = (PREVIEW_MAX_HEIGHT_DP * resources.displayMetrics.density).toInt()
		contentDescription = getString(R.string.matrix_share_image_preview)
		visibility = View.GONE
	}

	/** One hidden view per shared image, each shown once its own thumbnail has been decoded. */
	private fun imageThumbnails(count: Int): List<ImageView> = List(count) { index ->
		ImageView(this).apply {
			scaleType = ImageView.ScaleType.CENTER_CROP
			contentDescription =
				getString(R.string.matrix_share_thumbnail_preview, index + 1, count)
			visibility = View.GONE
		}
	}

	/** Room for [MAX_IMAGES] equal cells, so a few thumbnails are not stretched across it. */
	private fun thumbnailRow(thumbnails: List<ImageView>) = LinearLayout(this).apply {
		id = R.id.matrixShareThumbnails
		weightSum = MAX_IMAGES.toFloat()
		val height = (THUMBNAIL_HEIGHT_DP * resources.displayMetrics.density).toInt()
		val gap = (THUMBNAIL_GAP_DP * resources.displayMetrics.density).toInt()
		thumbnails.forEach {
			val params = LinearLayout.LayoutParams(0, height, 1f)
			params.marginEnd = gap
			addView(it, params)
		}
	}

	/**
	 * Decodes [uris] into [previews] one at a time off the UI thread; a [dialog] that is gone or
	 * replaced gets no more pictures.
	 */
	private fun loadPreviews(
		uris: List<Uri>,
		previews: List<ImageView>,
		dialog: AlertDialog,
		dismissed: AtomicBoolean,
	) {
		val resolver = applicationContext.contentResolver
		// Without a preview the text-only confirmation still works, so failures are dropped.
		runCatching {
			ioExecutor.execute {
				for ((uri, preview) in uris.zip(previews)) {
					if (dismissed.get()) return@execute
					val bitmap = runCatching {
						resolver.openInputStream(uri)?.use(::decodePreview)
					}.getOrNull() ?: continue
					runOnUiThread {
						if (!isFinishing && !isDestroyed && activeConfirmDialog === dialog) {
							preview.setImageBitmap(bitmap)
							preview.visibility = View.VISIBLE
						}
					}
				}
			}
		}
	}

	private fun sendStream(
		thread: ConnectorThread,
		stream: SharedContent.Stream,
		total: Int = stream.uris.size,
	) {
		val state = imageState
		if (state.send.value != null) return
		val pending = ImageSend(thread, null, stream.isFile, stream.uris.size, stream.batch)
		state.send.value = pending
		val resolver = applicationContext.contentResolver
		val registry = connectorRegistry
		try {
			ioExecutor.execute {
				// One after another, so the room receives them in the shared order.
				val failed = stream.uris.filterNot { sendOne(registry, resolver, thread, stream, it) }
				state.send.postValue(pending.copy(total = total, sent = failed.isEmpty(), failedUris = failed))
			}
		} catch (e: RuntimeException) {
			state.send.value = pending.copy(total = total, sent = false, failedUris = stream.uris)
		}
	}

	/** A revoked grant, unreadable stream or connector error all count as not sent. */
	private fun sendOne(
		registry: ConnectorRegistry,
		resolver: ContentResolver,
		thread: ConnectorThread,
		stream: SharedContent.Stream,
		uri: Uri,
	): Boolean = runCatching {
		val connector = registry.connectors
			.firstOrNull { it.source.id == ConnectorSources.MATRIX_ID }
			?.takeIf { it.isEnabled() && it.isAuthorized() }
		val mimeType = resolver.getType(uri) ?: stream.type
		val open = { resolver.openInputStream(uri) }
		if (stream.isFile) {
			// The session is captured before the other app's stream is opened.
			val prepared = (connector as? ConnectorFileSender)?.prepareFileSend(thread.threadId)
			val fileType = if ('*' in mimeType) "application/octet-stream" else mimeType
			prepared != null && sendConnectorFile(prepared, fileType, openStream = open)
		} else {
			val sender = connector as? ConnectorImageSender
			val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
			val fileName = "image." + (extension ?: "jpg")
			sender != null &&
				'*' !in mimeType &&
				sendConnectorImage(sender, thread.threadId, mimeType, fileName, open)
		}
	}.getOrDefault(false)

	/** Blocks the picker while sending; observed, so a recreated activity never sends again. */
	private fun showImageSend(send: ImageSend?) {
		imageDialog?.dismiss()
		imageDialog = null
		if (send == null || isFinishing) return
		val builder = AlertDialog.Builder(this, R.style.BriarDialogTheme)
		when (send.sent) {
			true -> return openRoom(send.thread)
			null -> builder.setMessage(
				when {
					send.batch -> resources.getQuantityString(
						if (send.isFile) {
							R.plurals.matrix_share_files_sending
						} else {
							R.plurals.matrix_share_images_sending
						},
						send.total,
						send.total,
					)
					send.isFile -> getString(R.string.matrix_share_file_sending)
					else -> getString(R.string.matrix_share_image_sending)
				},
			).setCancelable(false)
			false -> {
				builder.setMessage(
					when {
						send.batch -> resources.getQuantityString(
							if (send.isFile) {
								R.plurals.matrix_share_files_failed
							} else {
								R.plurals.matrix_share_images_failed
							},
							send.total,
							send.failedUris.size,
							send.total,
						)
						send.isFile -> getString(R.string.matrix_share_file_failed)
						else -> getString(R.string.matrix_share_image_failed)
					},
				)
					.setNegativeButton(R.string.ok, null)
					.setOnDismissListener {
						// Not when replaced or destroyed: the failure must survive recreation.
						if (imageDialog !== it) return@setOnDismissListener
						imageState.send.value = null
						// Some arrived: leave the picker so they are not shared again by mistake.
						if (send.failedUris.size < send.total) openRoom(send.thread)
					}
				// Retrying a batch would send the images that already arrived a second time.
				if (!send.batch || send.isFile) {
					builder.setPositiveButton(R.string.matrix_share_image_retry) { _, _ ->
						retryImage(send)
					}
				}
			}
		}
		imageDialog = builder.show()
	}

	/** Ignores a tap on a dialog whose [failed] send was already retried or acknowledged. */
	private fun retryImage(failed: ImageSend) {
		val stream = sharedStream() ?: return
		if (isFinishing || isDestroyed || imageState.send.value !== failed) return
		imageState.send.value = null
		sendStream(failed.thread, stream.copy(uris = failed.failedUris), failed.total)
	}

	internal fun getImageDialog(): AlertDialog? = imageDialog

	/** A plain-text working copy; edits are kept until the confirmation is answered. */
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
		fun check(text: CharSequence?) {
			val blank = text.isNullOrBlank()
			confirm.isEnabled = !blank
			editor.error = if (blank) getString(R.string.matrix_share_text_blank) else null
		}
		// A restored edit may already be blank.
		check(editor.text)
		editor.addTextChangedListener(object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
			override fun afterTextChanged(s: Editable?) {
				editedText = s?.toString()
				check(s)
			}
		})
	}

	private fun addDraft(thread: ConnectorThread, text: String) {
		// Keep whatever the user had already typed in that room and add the shared text after it.
		val existing = unsentDraft(thread)
		val draft = if (existing == null) text else "$existing\n$text"
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, thread.threadId, draft)
		openRoom(thread)
	}

	private fun unsentDraft(thread: ConnectorThread): String? =
		ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, thread.threadId)
			?.takeIf { it.isNotEmpty() }

	private fun openRoom(thread: ConnectorThread) {
		startActivity(
			Intent(this, ConnectorConversationActivity::class.java)
				.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
				.putExtra(ConnectorConversationActivity.THREAD_ID, thread.threadId)
				.putExtra(ConnectorConversationActivity.THREAD_TITLE, thread.title),
		)
		finish()
	}

	private fun groupLabel(name: String, count: Int?): String {
		val group = getString(R.string.matrix_share_row_group, name)
		if (count == null || count < 0) return group
		val members = resources.getQuantityString(
			R.plurals.connector_conversation_members,
			count,
			count,
		)
		return getString(R.string.connector_forward_group_audience, group, members)
	}

	internal companion object {
		internal const val STATE_SELECTED_ROOM_ID = "matrixShareSelectedRoomId"
		internal const val STATE_EDITED_TEXT = "matrixShareEditedText"
		internal const val STATE_SELECTED_SERVER = "matrixShareSelectedServer"
		internal const val STATE_SELECTED_DIRECT = "matrixShareSelectedDirect"
		internal const val ROOM_LIMIT = 100
		internal const val MAX_IMAGES = 5
		private const val EDITOR_MAX_LINES = 6
		private val FILE_TYPE_PREFIXES = listOf("application/", "video/", "audio/", "text/")
		internal const val MAX_TITLE_LENGTH = 300
		private val SINGLE_LINK = Regex("https?://[^\\s/?#]\\S*", RegexOption.IGNORE_CASE)

		// Not a regex \R: Android 5 cannot compile it.
		private const val LINE_BREAKS = "\n\u000B\u000C\r\u0085\u2028\u2029"
		internal const val PREVIEW_MAX_DIMENSION = 480
		private const val PREVIEW_MAX_HEIGHT_DP = 200
		private const val THUMBNAIL_HEIGHT_DP = 56
		private const val THUMBNAIL_GAP_DP = 4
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

		/** The provider's sanitized display name and, if reported, size; null without a name. */
		private fun queryFileDetails(resolver: ContentResolver, uri: Uri): Pair<String, Long?>? {
			val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
			return resolver.query(uri, columns, null, null, null)?.use { cursor ->
				if (!cursor.moveToFirst()) return@use null
				val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
				if (nameColumn < 0) return@use null
				val name = ConnectorFileMetadataFormatter
					.sanitizeFileName(cursor.getString(nameColumn), "")
				if (name.isEmpty()) return@use null
				val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
				val known = sizeColumn >= 0 && !cursor.isNull(sizeColumn)
				name to if (known) cursor.getLong(sizeColumn) else null
			}
		}

		/** An upright, downsampled thumbnail, or null for unusable or too large to send input. */
		private fun decodePreview(input: InputStream): Bitmap? {
			val output = ByteArrayOutputStream()
			val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
			while (output.size() <= ConnectorImageSender.MAX_IMAGE_BYTES) {
				val read = input.read(buffer)
				if (read < 0) break
				output.write(buffer, 0, read)
			}
			val bytes = output.toByteArray()
			val bitmap = ConnectorThumbnailManager.decodeBoundedBitmap(
				bytes,
				PREVIEW_MAX_DIMENSION,
				PREVIEW_MAX_DIMENSION,
			) ?: return null
			val orientation = runCatching {
				ExifInterface(bytes.inputStream()).getAttributeInt(
					ExifInterface.TAG_ORIENTATION,
					ExifInterface.ORIENTATION_NORMAL,
				)
			}.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
			return ConnectorImageViewerActivity.orient(bitmap, orientation)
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

		/**
		 * The shared text, with the page title above a lone link, or null when the intent is not a
		 * share of a text type with usable text.
		 */
		fun sharedText(intent: Intent?): String? {
			if (intent?.action != Intent.ACTION_SEND || intent.type?.startsWith("text/") != true) {
				return null
			}
			val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
				?.takeIf { it.isNotBlank() } ?: return null
			val link = text.trim()
			if (!SINGLE_LINK.matches(link)) return text
			val title = linkTitle(intent, link) ?: return text
			return "$title\n$link"
		}

		/** A short one-line subject that adds something to [link]; anything else is ignored. */
		private fun linkTitle(intent: Intent, link: String): String? {
			val title = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString()?.trim()
				?: return null
			val usable = title.length <= MAX_TITLE_LENGTH &&
				!isBlankOrInvisible(title) &&
				title.none { it in LINE_BREAKS }
			// A subject that is or quotes the link would only repeat it.
			val repeats = title.equals(link, ignoreCase = true) || title.contains(link)
			return title.takeIf { usable && !repeats }
		}
	}
}

private sealed interface SharedContent {
	data class Text(val text: String) : SharedContent

	/** [batch] is a multiple share; otherwise [uris] holds exactly one item. */
	data class Stream(
		val uris: List<Uri>,
		val type: String,
		val isFile: Boolean,
		val batch: Boolean,
	) : SharedContent
}

/** A send of [total] items to [thread]; [sent] is null while it is in flight. */
internal data class ImageSend(
	val thread: ConnectorThread,
	val sent: Boolean?,
	val isFile: Boolean,
	val total: Int,
	val batch: Boolean,
	val failedUris: List<Uri> = emptyList(),
)

/** Keeps the one in-flight or unacknowledged stream send across recreation. */
internal class MatrixShareImageState : ViewModel() {
	val send = MutableLiveData<ImageSend?>()
}

/** Kotlin entry point so Dagger also injects the inherited activity lifecycle dependencies. */
@ActivityScope
@Component(modules = [ActivityModule::class], dependencies = [AndroidComponent::class])
internal interface MatrixShareComponent {
	fun inject(activity: MatrixShareTargetActivity)
}
