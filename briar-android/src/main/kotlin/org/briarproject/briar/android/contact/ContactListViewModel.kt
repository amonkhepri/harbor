package org.briarproject.briar.android.contact

import android.app.Application
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.annotation.UiThread
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationActivity
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.briarproject.briar.android.viewmodel.LiveEvent
import org.briarproject.briar.android.viewmodel.MutableLiveEvent
import org.briarproject.bramble.api.connection.ConnectionRegistry
import org.briarproject.bramble.api.contact.ContactManager
import org.briarproject.bramble.api.contact.event.PendingContactAddedEvent
import org.briarproject.bramble.api.contact.event.PendingContactRemovedEvent
import org.briarproject.bramble.api.db.DatabaseExecutor
import org.briarproject.bramble.api.db.DbException
import org.briarproject.bramble.api.db.TransactionManager
import org.briarproject.bramble.api.event.Event
import org.briarproject.bramble.api.event.EventBus
import org.briarproject.bramble.api.lifecycle.IoExecutor
import org.briarproject.bramble.api.lifecycle.LifecycleManager
import org.briarproject.bramble.api.system.AndroidExecutor
import org.briarproject.briar.api.android.AndroidNotificationManager
import org.briarproject.briar.api.connector.ConnectorRoomInvitationDecliner
import org.briarproject.briar.api.connector.ConnectorRoomInvitationAccepter
import org.briarproject.briar.api.connector.ConnectorRoomFavouriter
import org.briarproject.briar.api.connector.ConnectorRoomLeaver
import org.briarproject.briar.api.connector.ConnectorRoomNotifications
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorReadMarker
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorUnreadMarker
import org.briarproject.briar.api.connector.ConnectorUserIgnorer
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.conversation.ConversationManager
import org.briarproject.briar.api.identity.AuthorManager
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.ACCOUNT_UNAVAILABLE
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.EMPTY
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.LOAD_FAILED
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.LOADING
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.NONE
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.SESSION_EXPIRED
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import javax.inject.Inject

internal class ContactListViewModel @Inject constructor(
	application: Application,
	@DatabaseExecutor dbExecutor: Executor,
	lifecycleManager: LifecycleManager,
	db: TransactionManager,
	androidExecutor: AndroidExecutor,
	contactManager: ContactManager,
	authorManager: AuthorManager,
	conversationManager: ConversationManager,
	connectionRegistry: ConnectionRegistry,
	eventBus: EventBus,
	private val notificationManager: AndroidNotificationManager,
	private val connectorRegistry: ConnectorRegistry,
	@IoExecutor private val ioExecutor: Executor,
	private val matrixAuthSession: MatrixAuthSession,
	private val preferences: SharedPreferences,
) : ContactsViewModel(
	application,
	dbExecutor,
	lifecycleManager,
	db,
	androidExecutor,
	contactManager,
	authorManager,
	conversationManager,
	connectionRegistry,
	eventBus,
) {

	private val _hasPendingContacts = MutableLiveData<Boolean>()
	private class InboxSnapshot(
		val generation: Long,
		val epoch: Int,
		items: List<ConnectorInboxThreadItem>,
	) : ArrayList<ConnectorInboxThreadItem>(items)

	/** A written favourite mark which sync may not have delivered to the SDK yet. */
	private class ConfirmedFavourite(
		val value: Boolean,
		val settlesOnMatch: Boolean,
		val isCurrent: () -> Boolean,
	) {
		val expiresAt = SystemClock.elapsedRealtime() + CONFIRMED_FAVOURITE_MS
	}

	private val confirmedFavourites = ConcurrentHashMap<String, ConfirmedFavourite>()

	// LiveData can deliver an already posted snapshot after an ignore clears the inbox.
	private val _connectorThreadItems =
		object : MutableLiveData<List<ConnectorInboxThreadItem>>(emptyList()) {
			override fun setValue(value: List<ConnectorInboxThreadItem>?) {
				if (value is InboxSnapshot) {
					if (value.generation != loadGeneration || roomObservers.isClosed) return
					val items = withConfirmedFavourites(value)
					return super.setValue(
						if (value.epoch != ignoreEpoch) withoutMatrixPreviews(items) else items,
					)
				}
				super.setValue(value)
			}
		}
	private val _connectorAvailabilityStates =
		MutableLiveData<Map<ConnectorSource, ConnectorInboxAvailabilityState>>(emptyMap())
	private val _sourceFilter = MutableLiveData(
		InboxSourceFilter.restore(
			preferences.getString(PREF_SOURCE_FILTER, null),
			connectorRegistry.connectors.filter { it.isEnabled() }.map { it.source.id },
		),
	)
	private val _connectorMuteFeedback = MutableLiveEvent<Int>()

	val hasPendingContacts: LiveData<Boolean> = _hasPendingContacts
	val connectorThreadItems: LiveData<List<ConnectorInboxThreadItem>> = _connectorThreadItems
	val connectorAvailabilityStates:
		LiveData<Map<ConnectorSource, ConnectorInboxAvailabilityState>> =
		_connectorAvailabilityStates
	val sourceFilter: LiveData<InboxSourceFilter> = _sourceFilter
	val connectorMuteFeedback: LiveEvent<Int> = _connectorMuteFeedback

	private val matrixNotifications = MatrixActiveNotifications(application) {
		androidExecutor.runOnUiThread(Runnable(it))
	}

	private val roomObservers = ConnectorInboxRoomObservers(::onRemoteConnectorActivity)

	/** Set on the UI thread when remote activity arrives while a load is in flight. */
	private var remoteRefreshPending = false

	private val itemsPublishLock = Any()

	@Volatile
	private var loadGeneration = 0L
	private var lastMatrixMuteFence: Any? = null

	private fun bumpLoadGeneration(clearMatrixFence: Boolean = false): Long =
		synchronized(itemsPublishLock) {
			if (clearMatrixFence) lastMatrixMuteFence = null
			++loadGeneration
		}

	/** Counts ignore list changes. A preview read before the latest one is withheld. */
	@Volatile
	private var ignoreEpoch = 0

	/** The change the published items have caught up with. UI thread only. */
	private var shownEpoch = 0

	private val ignoreObservations = connectorRegistry.connectors
		.filterIsInstance<ConnectorUserIgnorer>()
		.map { it.observeIgnored(::onIgnoredChanged) }

	private fun onIgnoredChanged() {
		synchronized(itemsPublishLock) { ignoreEpoch++ }
		androidExecutor.runOnUiThread(
			Runnable {
				shownEpoch = ignoreEpoch
				_connectorThreadItems.value =
					withoutMatrixPreviews(_connectorThreadItems.value.orEmpty())
				refreshAfterRemoteActivity()
			},
		)
	}

	/** Call with [itemsPublishLock] held. [epoch] is the change [items] were read after. */
	private fun postItems(generation: Long, items: List<ConnectorInboxThreadItem>, epoch: Int) =
		_connectorThreadItems.postValue(InboxSnapshot(generation, epoch, items))

	/** Cached previews do not name their sender's ID, so none survives a change. */
	private fun withoutMatrixPreviews(items: List<ConnectorInboxThreadItem>) = items.map {
		(it as? GenericConnectorInboxThreadItem)
			?.takeIf { item -> item.connectorSource == ConnectorSources.MATRIX }
			?.copy(
				previewText = "",
				previewType = ConnectorMessageType.TEXT,
				previewMediaKind = null,
				previewSenderLabel = null,
			) ?: it
	}

	private fun withConfirmedFavourites(items: List<ConnectorInboxThreadItem>) = items.map {
		val item = it as? GenericConnectorInboxThreadItem
		if (item == null || item.isInvited || item.connectorSource != ConnectorSources.MATRIX) {
			return@map it
		}
		val confirmed = confirmedFavourites[item.connectorThreadId] ?: return@map it
		if (SystemClock.elapsedRealtime() < confirmed.expiresAt && confirmed.isCurrent()) {
			item.copy(isFavourite = confirmed.value)
		} else {
			confirmedFavourites.remove(item.connectorThreadId, confirmed)
			it
		}
	}

	/** Takes values as read from the SDK, never as published. */
	private fun settleConfirmedFavourite(roomId: String, loaded: Boolean?) {
		val confirmed = confirmedFavourites[roomId] ?: return
		if (confirmed.settlesOnMatch && confirmed.value == loaded) {
			confirmedFavourites.remove(roomId, confirmed)
		}
	}

	fun setSourceFilter(filter: InboxSourceFilter) {
		preferences.edit().putString(PREF_SOURCE_FILTER, filter.id).apply()
		if (_sourceFilter.value != filter) {
			_sourceFilter.value = filter
		}
	}

	override fun onCleared() {
		super.onCleared()
		bumpLoadGeneration(clearMatrixFence = true)
		ignoreObservations.forEach { it.close() }
		pendingMarkUnread.clear()
		pendingMuteToggle.clear()
		pendingFavourite.clear()
		roomObservers.close()
		matrixNotifications.close()
	}

	override fun eventOccurred(event: Event) {
		super.eventOccurred(event)
		if (event is PendingContactAddedEvent || event is PendingContactRemovedEvent) {
			checkForPendingContacts()
		}
	}

	private var acceptingInvitation = false

	// Shared by Mark read, Mark unread and Leave, so one room never has two in flight.
	private val pendingMarkUnread = HashMap<String, () -> Boolean>()
	private val pendingMuteToggle = HashMap<String, () -> Boolean>()
	private val pendingFavourite = HashMap<String, () -> Boolean>()

	private fun isMatrixActive(c: ReadOnlyConnector): Boolean =
		!roomObservers.isClosed && c.isEnabled() && !c.isSessionExpired() && c.isAuthorized()

	private fun matrixUnreadMarker(): ReadOnlyConnector? = connectorRegistry.connectors.firstOrNull {
		it.source == ConnectorSources.MATRIX && it is ConnectorUnreadMarker && isMatrixActive(it)
	}

	private fun matrixNotifications(): ReadOnlyConnector? = connectorRegistry.connectors.firstOrNull {
		it.source == ConnectorSources.MATRIX && it is ConnectorRoomNotifications && isMatrixActive(it)
	}

	private fun isMarkUnreadEligible(item: ConnectorInboxThreadItem): Boolean = !item.isInvited &&
		item.connectorSource == ConnectorSources.MATRIX &&
		item.connectorThreadId.isNotBlank() &&
		pendingMarkUnread[item.connectorThreadId]?.invoke() != true

	fun canMarkUnread(item: ConnectorInboxThreadItem): Boolean =
		isMarkUnreadEligible(item) && matrixUnreadMarker() != null

	fun markThreadUnread(
		item: ConnectorInboxThreadItem,
		onComplete: androidx.core.util.Consumer<Boolean>,
	) {
		if (roomObservers.isClosed || !isMarkUnreadEligible(item)) return
		val roomId = item.connectorThreadId
		val connector = matrixUnreadMarker() ?: return onComplete.accept(false)
		val fence = sessionFence(ConnectorSources.MATRIX)
		val prepared = try {
			(connector as ConnectorUnreadMarker).prepareMarkUnread(roomId)
		} catch (_: RuntimeException) {
			null
		} ?: return onComplete.accept(false)
		val isCurrent = {
			isMatrixActive(connector) &&
				prepared.isCurrent() &&
				sessionFence(ConnectorSources.MATRIX) === fence
		}
		pendingMarkUnread[roomId] = isCurrent
		try {
			ioExecutor.execute {
				val success = try {
					isCurrent() && prepared.markUnread() && isCurrent()
				} catch (_: RuntimeException) {
					false
				}
				androidExecutor.runOnUiThread {
					if (pendingMarkUnread[roomId] === isCurrent) pendingMarkUnread.remove(roomId)
					if (!isCurrent()) return@runOnUiThread
					if (success) refreshAfterRemoteActivity()
					onComplete.accept(success)
				}
			}
		} catch (_: RuntimeException) {
			if (pendingMarkUnread[roomId] === isCurrent) pendingMarkUnread.remove(roomId)
			if (isCurrent()) onComplete.accept(false)
		}
	}

	private fun matrixReadMarker(): ReadOnlyConnector? = connectorRegistry.connectors.firstOrNull {
		it.source == ConnectorSources.MATRIX && it is ConnectorReadMarker && isMatrixActive(it)
	}

	fun canMarkRead(item: ConnectorInboxThreadItem): Boolean = isMarkUnreadEligible(item) &&
		((item.unreadCount ?: 0) > 0 || item.isMarkedUnread == true) &&
		matrixReadMarker() != null

	fun markThreadRead(item: ConnectorInboxThreadItem) {
		if (roomObservers.isClosed || !isMarkUnreadEligible(item)) return
		fun fail() = _connectorMuteFeedback.setEvent(R.string.connector_mark_read_failed)
		val roomId = item.connectorThreadId
		val connector = matrixReadMarker() ?: return fail()
		val fence = sessionFence(ConnectorSources.MATRIX)
		val isCurrent = {
			isMatrixActive(connector) && sessionFence(ConnectorSources.MATRIX) === fence
		}
		pendingMarkUnread[roomId] = isCurrent
		try {
			ioExecutor.execute {
				val success = try {
					isCurrent() && (connector as ConnectorReadMarker).markThreadRead(roomId)
				} catch (_: RuntimeException) {
					false
				}
				androidExecutor.runOnUiThread {
					if (pendingMarkUnread[roomId] === isCurrent) pendingMarkUnread.remove(roomId)
					if (!isCurrent()) return@runOnUiThread
					if (success) {
						MatrixPostedNotifications.cancel(roomId)
						refreshAfterRemoteActivity()
					} else {
						fail()
					}
				}
			}
		} catch (_: RuntimeException) {
			pendingMarkUnread.remove(roomId)
			if (isCurrent()) fail()
		}
	}

	private fun matrixRoomLeaver(): ReadOnlyConnector? = connectorRegistry.connectors.firstOrNull {
		it.source == ConnectorSources.MATRIX && it is ConnectorRoomLeaver && isMatrixActive(it)
	}

	fun canLeaveRoom(item: ConnectorInboxThreadItem): Boolean =
		isMarkUnreadEligible(item) && matrixRoomLeaver() != null

	class LeaveRoomRequest(val roomName: String, val confirm: Runnable)

	/** Captures the session now; [LeaveRoomRequest.confirm] leaves once the user agrees. */
	fun prepareLeaveRoom(item: ConnectorInboxThreadItem): LeaveRoomRequest? {
		if (roomObservers.isClosed || !isMarkUnreadEligible(item)) return null
		fun fail() = _connectorMuteFeedback.setEvent(R.string.connector_leave_room_failed)
		val roomId = item.connectorThreadId
		val connector = matrixRoomLeaver()
		val fence = sessionFence(ConnectorSources.MATRIX)
		val prepared = try {
			(connector as? ConnectorRoomLeaver)?.prepareLeave(roomId)
		} catch (_: RuntimeException) {
			null
		}
		if (connector == null || prepared == null) {
			fail()
			return null
		}
		val isCurrent = {
			isMatrixActive(connector) &&
				prepared.isCurrent() &&
				sessionFence(ConnectorSources.MATRIX) === fence
		}
		val roomName = ConnectorConversationActivity.topicSubtitle(item.title) ?: roomId
		return LeaveRoomRequest(roomName) {
			if (!isMarkUnreadEligible(item) || !isCurrent()) return@LeaveRoomRequest
			pendingMarkUnread[roomId] = isCurrent
			try {
				ioExecutor.execute {
					val success = try {
						isCurrent() && prepared.leave()
					} catch (_: RuntimeException) {
						false
					}
					androidExecutor.runOnUiThread {
						if (pendingMarkUnread[roomId] === isCurrent) pendingMarkUnread.remove(roomId)
						if (!isCurrent()) return@runOnUiThread
						if (success) {
							ConnectorDraftStore.clearDraft(ConnectorSources.MATRIX_ID, roomId)
							MatrixPostedNotifications.cancel(roomId)
							refreshAfterRemoteActivity()
						} else {
							fail()
						}
					}
				}
			} catch (_: RuntimeException) {
				pendingMarkUnread.remove(roomId)
				if (isCurrent()) fail()
			}
		}
	}

	fun canToggleMute(item: ConnectorInboxThreadItem): Boolean = !item.isInvited &&
		item.connectorSource == ConnectorSources.MATRIX &&
		item.connectorThreadId.isNotBlank() &&
		item.isMuted != null &&
		pendingMuteToggle[item.connectorThreadId]?.invoke() != true &&
		matrixNotifications() != null

	fun toggleThreadMute(item: ConnectorInboxThreadItem) {
		val connector = if (canToggleMute(item)) matrixNotifications() else null
		connector ?: return
		val targetMuted = !(item.isMuted ?: return)
		val roomId = item.connectorThreadId
		val fence = sessionFence(ConnectorSources.MATRIX)
		val sameSession = { isMatrixActive(connector) && sessionFence(ConnectorSources.MATRIX) === fence }
		fun fail() = _connectorMuteFeedback.setEvent(R.string.connector_room_notifications_failed)
		val prepared = try {
			(connector as ConnectorRoomNotifications).prepareRoomNotifications(roomId)
		} catch (_: RuntimeException) {
			null
		} ?: return if (sameSession()) fail() else Unit
		val isCurrent = { sameSession() && prepared.isCurrent() }
		if (!isCurrent()) return
		pendingMuteToggle[roomId] = isCurrent
		try {
			ioExecutor.execute {
				val confirmed = try {
					if (isCurrent()) prepared.setMuted(targetMuted)?.takeIf { isCurrent() } else null
				} catch (_: RuntimeException) {
					null
				}
				androidExecutor.runOnUiThread {
					if (pendingMuteToggle[roomId] === isCurrent) pendingMuteToggle.remove(roomId)
					if (!isCurrent()) return@runOnUiThread
					if (confirmed != null) {
						if (confirmed) MatrixPostedNotifications.cancel(roomId)
						val changed = applyConfirmedMuteState(roomId, confirmed)
						if (confirmed == targetMuted || changed) refreshAfterRemoteActivity()
					}
					if (confirmed != targetMuted) fail()
				}
			}
		} catch (_: RuntimeException) {
			if (pendingMuteToggle[roomId] === isCurrent) pendingMuteToggle.remove(roomId)
			if (isCurrent()) fail()
		}
	}

	@UiThread
	private fun applyConfirmedMuteState(roomId: String, confirmed: Boolean): Boolean =
		updateMatrixRow(roomId) { it.copy(isMuted = confirmed) }

	/** Updates a joined Matrix row in place, keeping its position; false if nothing changed. */
	@UiThread
	private fun updateMatrixRow(
		roomId: String,
		change: (GenericConnectorInboxThreadItem) -> GenericConnectorInboxThreadItem,
	): Boolean {
		val current = _connectorThreadItems.value.orEmpty()
		val updated = current.map { item ->
			val match = item is GenericConnectorInboxThreadItem &&
				!item.isInvited &&
				item.connectorSource == ConnectorSources.MATRIX &&
				item.connectorThreadId == roomId
			if (match) change(item as GenericConnectorInboxThreadItem) else item
		}
		if (updated == current) return false
		_connectorThreadItems.value = updated
		return true
	}

	private fun matrixFavouriter(): ReadOnlyConnector? = connectorRegistry.connectors.firstOrNull {
		it.source == ConnectorSources.MATRIX && it is ConnectorRoomFavouriter && isMatrixActive(it)
	}

	fun canToggleFavourite(item: ConnectorInboxThreadItem): Boolean = !item.isInvited &&
		item.connectorSource == ConnectorSources.MATRIX &&
		item.isFavourite != null &&
		pendingFavourite[item.connectorThreadId]?.invoke() != true &&
		matrixFavouriter() != null

	fun toggleThreadFavourite(item: ConnectorInboxThreadItem) {
		val connector = if (canToggleFavourite(item)) matrixFavouriter() else null
		connector ?: return
		val target = !(item.isFavourite ?: return)
		val roomId = item.connectorThreadId
		val fence = sessionFence(ConnectorSources.MATRIX)
		val sameSession = { isMatrixActive(connector) && sessionFence(ConnectorSources.MATRIX) === fence }
		fun fail() = _connectorMuteFeedback.setEvent(R.string.connector_favourite_failed)
		val prepared = try {
			(connector as ConnectorRoomFavouriter).prepareFavourite(roomId)
		} catch (_: RuntimeException) {
			null
		} ?: return fail()
		val isCurrent = { sameSession() && prepared.isCurrent() }
		pendingFavourite[roomId] = isCurrent
		try {
			ioExecutor.execute {
				val success = try {
					isCurrent() && prepared.setFavourite(target)
				} catch (_: RuntimeException) {
					false
				}
				androidExecutor.runOnUiThread {
					if (pendingFavourite[roomId] === isCurrent) pendingFavourite.remove(roomId)
					if (!isCurrent()) return@runOnUiThread
					if (!success) return@runOnUiThread fail()
					// The SDK learns the tag from a later sync, so hold the value over reloads.
					// Replacing an unsynced write, a match may be the older value: let it expire.
					val settlesOnMatch = !confirmedFavourites.containsKey(roomId)
					confirmedFavourites[roomId] = ConfirmedFavourite(target, settlesOnMatch, isCurrent)
					updateMatrixRow(roomId) { it.copy(isFavourite = target) }
				}
			}
		} catch (_: RuntimeException) {
			pendingFavourite.remove(roomId)
			if (isCurrent()) fail()
		}
	}

	private class MatrixPreparedAccept(
		val roomId: String,
		private val delegate: ConnectorRoomInvitationAccepter.PreparedAccept,
	) : ConnectorRoomInvitationAccepter.PreparedAccept by delegate

	private class MatrixPreparedDecline(
		val roomId: String,
		private val delegate: ConnectorRoomInvitationDecliner.PreparedDecline,
	) : ConnectorRoomInvitationDecliner.PreparedDecline by delegate

	fun prepareAcceptInvitation(
		item: ConnectorInboxThreadItem,
	): ConnectorRoomInvitationAccepter.PreparedAccept? {
		if (!item.isInvited || acceptingInvitation) return null
		val connector = connectorRegistry.connectors.firstOrNull {
			it.source == item.connectorSource && it.isEnabled() && it.isAuthorized()
		} as? ConnectorRoomInvitationAccepter ?: return null
		val prepared = connector.prepareAcceptInvitation(item.connectorThreadId) ?: return null
		return if (item.connectorSource == ConnectorSources.MATRIX) {
			MatrixPreparedAccept(item.connectorThreadId, prepared)
		} else {
			prepared
		}
	}

	/** Owned by the retained ViewModel so rotation cannot enqueue another join. */
	fun acceptInvitation(
		prepared: ConnectorRoomInvitationAccepter.PreparedAccept,
		onComplete: androidx.core.util.Consumer<Boolean>,
	) {
		if (acceptingInvitation) return
		acceptingInvitation = true
		try {
			ioExecutor.execute {
				val success = try {
					prepared.isCurrent() && prepared.accept()
				} catch (e: RuntimeException) {
					false
				}
				androidExecutor.runOnUiThread {
					acceptingInvitation = false
					val current = success && prepared.isCurrent()
					if (current) {
						if (prepared is MatrixPreparedAccept) {
							MatrixPostedNotifications.cancelInvite(prepared.roomId)
						}
						refreshAfterRemoteActivity()
					}
					onComplete.accept(current)
				}
			}
		} catch (_: RuntimeException) {
			acceptingInvitation = false
			onComplete.accept(false)
		}
	}

	fun prepareDeclineInvitation(
		item: ConnectorInboxThreadItem,
	): ConnectorRoomInvitationDecliner.PreparedDecline? {
		if (!item.isInvited || acceptingInvitation) return null
		val connector = connectorRegistry.connectors.firstOrNull {
			it.source == item.connectorSource && it.isEnabled() && it.isAuthorized()
		} as? ConnectorRoomInvitationDecliner ?: return null
		val prepared = connector.prepareDeclineInvitation(item.connectorThreadId) ?: return null
		return if (item.connectorSource == ConnectorSources.MATRIX) {
			MatrixPreparedDecline(item.connectorThreadId, prepared)
		} else {
			prepared
		}
	}

	/** Owned by the retained ViewModel so rotation cannot enqueue another membership change. */
	fun declineInvitation(
		prepared: ConnectorRoomInvitationDecliner.PreparedDecline,
		onComplete: androidx.core.util.Consumer<Boolean>,
	) {
		if (acceptingInvitation) return
		acceptingInvitation = true
		try {
			ioExecutor.execute {
				val success = try {
					prepared.isCurrent() && prepared.decline()
				} catch (e: RuntimeException) {
					false
				}
				androidExecutor.runOnUiThread {
					acceptingInvitation = false
					val current = success && prepared.isCurrent()
					if (current) {
						if (prepared is MatrixPreparedDecline) {
							MatrixPostedNotifications.cancelInvite(prepared.roomId)
						}
						refreshAfterRemoteActivity()
					}
					onComplete.accept(current)
				}
			}
		} catch (_: RuntimeException) {
			acceptingInvitation = false
			onComplete.accept(false)
		}
	}

	fun isAnyConnectorEnabled(): Boolean = connectorRegistry.connectors.any { it.isEnabled() }

	fun checkForPendingContacts() {
		runOnDbThread {
			try {
				_hasPendingContacts.postValue(contactManager.pendingContacts.isNotEmpty())
			} catch (e: DbException) {
				handleException(e)
			}
		}
	}

	fun clearAllContactNotifications() = notificationManager.clearAllContactNotifications()

	fun clearAllContactAddedNotifications() = notificationManager.clearAllContactAddedNotifications()

	fun loadConnectorThreads() {
		if (_connectorAvailabilityStates.value.orEmpty().values.any { it == LOADING }) return
		val (connectors, disabled) = connectorRegistry.connectors.partition { it.isEnabled() }
		disabled.forEach { roomObservers.clear(it.source) }
		if (connectors.isEmpty()) {
			bumpLoadGeneration(clearMatrixFence = true)
			_connectorAvailabilityStates.value = emptyMap()
			_connectorThreadItems.value = emptyList()
			if (_sourceFilter.value != InboxSourceFilter.All) {
				_sourceFilter.value = InboxSourceFilter.All
			}
			return
		}
		val epoch = shownEpoch
		val previousItems = _connectorThreadItems.value.orEmpty().groupBy {
			it.connectorSource
		}
		val generation = bumpLoadGeneration(
			clearMatrixFence = disabled.any { it.source == ConnectorSources.MATRIX },
		)
		_connectorAvailabilityStates.value = connectors.associate {
			it.source to LOADING
		}
		try {
			ioExecutor.execute {
				val items = ArrayList<ConnectorInboxThreadItem>()
				val states = LinkedHashMap<ConnectorSource, ConnectorInboxAvailabilityState>()
				var matrixLoad: Pair<ReadOnlyConnector, Any?>? = null
				connectors.forEach { connector ->
					try {
						if (connector.source == ConnectorSources.MATRIX) matrixAuthSession.start()
						if (connector.isSessionExpired()) {
							states[connector.source] = SESSION_EXPIRED
							roomObservers.clear(connector.source)
							return@forEach
						}
						if (!connector.isAuthorized()) {
							states[connector.source] = ACCOUNT_UNAVAILABLE
							roomObservers.clear(connector.source)
							return@forEach
						}
						val fence = sessionFence(connector.source)
						val threads = connector.getRecentThreads(20)
						states[connector.source] = when {
							threads.isNotEmpty() -> NONE
							connector.isSessionExpired() -> SESSION_EXPIRED
							else -> EMPTY
						}
						val prevMuted = if (connector.source == ConnectorSources.MATRIX &&
							connector is ConnectorRoomNotifications &&
							fence != null &&
							synchronized(itemsPublishLock) { fence === lastMatrixMuteFence }
						) {
							previousItems[connector.source].orEmpty()
								.associate { it.connectorThreadId to it.isMuted }
						} else {
							emptyMap()
						}
						threads.mapTo(items) { t ->
							if (connector.source == ConnectorSources.MATRIX) {
								settleConfirmedFavourite(t.threadId, t.isFavourite)
							}
							GenericConnectorInboxThreadItem(t, if (t.isInvited) null else prevMuted[t.threadId])
						}
						roomObservers.update(connector, fence, threads)
						try {
							matrixNotifications.update(connector, fence, threads) {
								generation == loadGeneration &&
									!roomObservers.isClosed &&
									connector.isAuthorized() &&
									sessionFence(connector.source) === fence
							}
						} catch (e: RuntimeException) {
							// Notification failure must not discard the loaded inbox.
						}
						if (connector.source == ConnectorSources.MATRIX) {
							matrixLoad = connector to fence
						}
					} catch (e: RuntimeException) {
						states[connector.source] = LOAD_FAILED
						items.addAll(previousItems[connector.source].orEmpty())
					}
				}
				val published = synchronized(itemsPublishLock) {
					if (generation != loadGeneration || roomObservers.isClosed) return@synchronized false
					when (states[ConnectorSources.MATRIX]) {
						SESSION_EXPIRED, ACCOUNT_UNAVAILABLE -> lastMatrixMuteFence = null
						else -> matrixLoad?.let { lastMatrixMuteFence = it.second }
					}
					postItems(generation, items, epoch)
					_connectorAvailabilityStates.postValue(states)
					true
				}
				if (!published) return@execute
				// Queued after the posted values, so the LOADING guard is already cleared.
				androidExecutor.runOnUiThread(Runnable(::runPendingRemoteRefresh))
				matrixLoad?.let { (connector, fence) ->
					(connector as? ConnectorRoomNotifications)?.let {
						loadMatrixMutedStates(generation, epoch, items, connector, fence, it)
					}
				}
			}
		} catch (_: RuntimeException) {
			_connectorAvailabilityStates.value = connectors.associate { it.source to LOAD_FAILED }
			remoteRefreshPending = false
		}
	}

	private fun loadMatrixMutedStates(
		generation: Long,
		epoch: Int,
		initialItems: List<ConnectorInboxThreadItem>,
		connector: ReadOnlyConnector,
		fence: Any?,
		notifications: ConnectorRoomNotifications,
	) {
		val currentItems = ArrayList(initialItems)
		for (index in currentItems.indices) {
			val item = currentItems[index] as? GenericConnectorInboxThreadItem ?: continue
			if (item.connectorSource != ConnectorSources.MATRIX || item.isInvited) continue
			if (!isMuteReadCurrent(generation, connector, fence)) return
			val muted = try {
				notifications.prepareRoomNotifications(item.connectorThreadId)
					?.takeIf { it.isCurrent() }
					?.let { prepared -> prepared.readMuted()?.takeIf { prepared.isCurrent() } }
			} catch (_: RuntimeException) {
				null
			}
			if (item.isMuted == muted) continue
			currentItems[index] = item.copy(isMuted = muted)
			val snapshot = ArrayList(currentItems)
			val posted = synchronized(itemsPublishLock) {
				if (!isMuteReadCurrent(generation, connector, fence)) return@synchronized false
				postItems(generation, snapshot, epoch)
				true
			}
			if (!posted) return
		}
	}

	private fun isMuteReadCurrent(
		generation: Long,
		connector: ReadOnlyConnector,
		fence: Any?,
	): Boolean = generation == loadGeneration &&
		!roomObservers.isClosed &&
		connector.isEnabled() &&
		!connector.isSessionExpired() &&
		connector.isAuthorized() &&
		sessionFence(ConnectorSources.MATRIX) === fence

	/**
	 * Identity of the current Matrix auth snapshot. Every sign-in, restore or expiry
	 * installs a new snapshot instance, so subscriptions made under an older session are
	 * replaced instead of silently outliving it. Sign-out is fenced by the unauthorized path.
	 */
	private fun sessionFence(source: ConnectorSource): Any? =
		if (source == ConnectorSources.MATRIX) matrixAuthSession.getSnapshot() else null

	/** Called from SDK callback threads; coalesces onto the UI thread. */
	private fun onRemoteConnectorActivity() {
		androidExecutor.runOnUiThread(Runnable(::refreshAfterRemoteActivity))
	}

	@UiThread
	private fun refreshAfterRemoteActivity() {
		if (roomObservers.isClosed) return
		if (_connectorAvailabilityStates.value.orEmpty().values.any { it == LOADING }) {
			remoteRefreshPending = true
		} else {
			loadConnectorThreads()
		}
	}

	@UiThread
	private fun runPendingRemoteRefresh() {
		if (!remoteRefreshPending) return
		remoteRefreshPending = false
		if (!roomObservers.isClosed) loadConnectorThreads()
	}

	private companion object {
		const val PREF_SOURCE_FILTER = "inboxSourceFilter"
		const val CONFIRMED_FAVOURITE_MS = 60_000L
	}
}
