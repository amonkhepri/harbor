package org.briarproject.briar.android.contact

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import org.briarproject.briar.android.BriarApplication
import org.briarproject.briar.api.connector.ConnectorTextSender
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.TaskStackBuilder
import androidx.core.content.ContextCompat
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState.RUNNING
import org.briarproject.bramble.util.AndroidUtils.getImmutableFlags
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationActivity
import org.briarproject.briar.android.navdrawer.NavDrawerActivity
import org.briarproject.briar.android.util.BriarNotificationBuilder
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.Success
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorReadMarker
import org.briarproject.briar.api.connector.ConnectorRoomInvitationDecliner
import org.briarproject.briar.api.connector.ConnectorRoomInvitationDecliner.PreparedDecline
import org.briarproject.briar.api.connector.ConnectorRoomNotifications
import org.briarproject.briar.api.connector.ConnectorRoomNotifications.PreparedNotifications
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ConnectorUserIgnorer
import org.briarproject.briar.api.connector.ReadOnlyConnector
import java.util.Locale

/** Initial snapshots and repeated callbacks never alert. Failed reads leave the baseline intact. */
internal class MatrixNotificationBaseline {
	private var fence: Any? = null
	private val seen = HashMap<String, Set<String>>()
	private val latestOrder = HashMap<String, Long>()

	@Synchronized
	fun update(room: String, session: Any?, messages: List<ConnectorMessage>): List<ConnectorMessage> {
		if (fence !== session) {
			fence = session
			seen.clear()
			latestOrder.clear()
		}
		// Membership rows must neither alert nor move the cutoff past a later message.
		val alertable = messages.filter { it.type != ConnectorMessageType.MEMBERSHIP }
		val previous = seen[room]
		val cutoff = latestOrder[room] ?: Long.MIN_VALUE
		val latest = maxOf(cutoff, alertable.maxOfOrNull { it.sourceMessageOrder } ?: cutoff)
		latestOrder[room] = latest
		// Older events are excluded by the cutoff. Keep every ID at the cutoff:
		// Matrix timestamps have second precision, so a fixed ID cap can re-alert on replay.
		val boundaryIds = alertable.filter { it.sourceMessageOrder == latest }
			.mapTo(HashSet()) { it.messageId }
		if (latest == cutoff) boundaryIds.addAll(previous.orEmpty())
		seen[room] = boundaryIds
		if (previous == null) return emptyList()
		return alertable.filter {
			it.messageId !in previous &&
				it.sourceMessageOrder >= cutoff &&
				!it.isOutgoing &&
				it.type != ConnectorMessageType.DELETED
		}
	}

	@Synchronized
	fun retain(rooms: Set<String>) {
		seen.keys.retainAll(rooms)
		latestOrder.keys.retainAll(rooms)
	}
}

/** Initial invitation snapshots and repeated refreshes never alert. */
internal class MatrixInvitationBaseline {
	internal data class Update(val newInvitations: List<String>, val sessionChanged: Boolean)

	private var initialized = false
	private var fence: Any? = null
	private val seen = HashSet<String>()

	@Synchronized
	fun update(session: Any?, invitations: Set<String>): Update {
		val sessionChanged = initialized && fence !== session
		if (!initialized || sessionChanged) {
			initialized = true
			fence = session
			seen.clear()
			seen.addAll(invitations)
			return Update(emptyList(), sessionChanged)
		}
		// Invitation snapshots are capped and omit failed reads, so keep seen IDs for the session.
		val added = invitations.filter { it !in seen }
		seen.addAll(added)
		return Update(added, false)
	}
}

/** Uses the inbox's existing event-driven refreshes; owns no sync loop or background service. */
internal class MatrixActiveNotifications(
	private val app: Application,
	private val actionExecutor: Executor = Executor { Thread(it, "MatrixAlertAction").start() },
	private val onUiThread: (() -> Unit) -> Unit,
) : Application.ActivityLifecycleCallbacks {
	private val baseline = MatrixNotificationBaseline()
	private val invitationBaseline = MatrixInvitationBaseline()
	private var resumed: Activity? = null

	@Volatile private var closed = false

	init {
		app.registerActivityLifecycleCallbacks(this)
	}

	// Called by the inbox IO load. Final eligibility is checked again on the main thread.
	fun update(
		connector: ReadOnlyConnector,
		fence: Any?,
		threads: List<ConnectorThread>,
		isCurrent: () -> Boolean,
	) {
		if (closed || connector.source != ConnectorSources.MATRIX || !isCurrent()) return
		val (invitations, rooms) = threads.partition { it.isInvited }
		val invitedIds = invitations.mapTo(LinkedHashSet()) { it.threadId }
		val inviteUpdate = synchronized(invitationBaseline) {
			if (closed || !isCurrent()) return
			invitationBaseline.update(fence, invitedIds)
		}
		if (closed || !isCurrent()) return
		if (inviteUpdate.sessionChanged) {
			MatrixPostedNotifications.cancelInvites()
		} else {
			rooms.forEach { MatrixPostedNotifications.cancelInvite(it.threadId) }
		}
		if (inviteUpdate.newInvitations.isNotEmpty()) {
			val decliner = connector as? ConnectorRoomInvitationDecliner
			val pending = inviteUpdate.newInvitations.map { it to decliner?.prepareDeclineInvitation(it) }
			onUiThread {
				if (!closed && isCurrent()) {
					pending.forEach { (roomId, prepared) ->
						if (prepared == null || prepared.isCurrent()) {
							postInvite(roomId, prepared?.let(::declineWrite))
						}
					}
				}
			}
		}
		synchronized(baseline) {
			if (closed || !isCurrent()) return
			baseline.retain(rooms.mapTo(HashSet()) { it.threadId })
		}
		(connector as? ConnectorUserIgnorer)?.prepareUserIgnore()?.let {
			it.takeIf { it.isCurrent() }?.ignoredUsers() ?: return // Reconciles the set.
		}
		rooms.forEach { room ->
			if (closed || !isCurrent()) return
			val result = connector.getRecentMessageReadResult(room.threadId, 50) as? Success
				?: return@forEach
			val incoming = synchronized(baseline) {
				if (closed || !isCurrent()) return
				baseline.update(room.threadId, fence, result.messages)
			}
			if (incoming.isEmpty()) {
				// Read elsewhere. A null count is unknown, so the alert stays.
				if (room.unreadCount == 0) MatrixPostedNotifications.cancel(room.threadId)
				return@forEach
			}
			val preferences = (connector as? ConnectorRoomNotifications)
				?.prepareRoomNotifications(room.threadId) ?: return@forEach
			if (preferences.readMuted() != false) return@forEach
			// Outlives this notifier, so it is fenced by the session rather than this refresh.
			val markRead = (connector as? ConnectorReadMarker)?.let { marker ->
				MatrixAlertWrite(actionExecutor) {
					preferences.isCurrent() &&
						marker.markThreadRead(room.threadId) &&
						preferences.isCurrent()
				}
			}
			val mute = muteWrite(preferences)
			onUiThread {
				val hidden = (connector as? ConnectorUserIgnorer)?.confirmedIgnored().orEmpty()
				val count = incoming.count { it.senderId?.let(::normalizeMatrixUserId) !in hidden }
				if (count > 0 && !closed && isCurrent() && preferences.isCurrent()) {
					val reply = if (Build.VERSION.SDK_INT >= 24 &&
						connector is ConnectorTextSender &&
						app is BriarApplication
					) {
						MatrixNotificationReply(
							app.applicationComponent,
							room.threadId,
							connector,
							preferences::isCurrent,
						)
					} else {
						null
					}
					post(room, count, markRead, reply, mute)
				}
			}
		}
	}

	// Repeated taps write once; a failed write can be retried.
	private fun singleFlightWrite(write: () -> Boolean): MatrixAlertWrite {
		val claimed = AtomicBoolean()
		return MatrixAlertWrite(actionExecutor) {
			if (!claimed.compareAndSet(false, true)) return@MatrixAlertWrite false
			var written = false
			try {
				written = write()
				written
			} finally {
				if (!written) claimed.set(false)
			}
		}
	}

	private fun declineWrite(prepared: PreparedDecline): MatrixAlertWrite {
		val application = app
		return singleFlightWrite {
			isMatrixAlertSignedIn(application, requireUnlocked = true) &&
				prepared.isCurrent() &&
				prepared.decline() &&
				isMatrixAlertSignedIn(application) &&
				prepared.isCurrent()
		}
	}

	private fun muteWrite(preferences: PreparedNotifications): MatrixAlertWrite = singleFlightWrite {
		preferences.isCurrent() && preferences.setMuted(true) == true && preferences.isCurrent()
	}

	// One room-scoped notification per burst; it replaces any earlier alert for the room.
	private fun post(
		room: ConnectorThread,
		count: Int,
		markRead: MatrixAlertWrite?,
		reply: MatrixNotificationReply?,
		mute: MatrixAlertWrite,
	) {
		val activity = resumed ?: return
		val openRoom = if (activity is ConnectorConversationActivity &&
			activity.intent.getStringExtra(ConnectorConversationActivity.SOURCE_ID) ==
			ConnectorSources.MATRIX_ID
		) {
			activity.intent.getStringExtra(ConnectorConversationActivity.THREAD_ID)
		} else {
			null
		}
		val manager = NotificationManagerCompat.from(app)
		if (!shouldNotifyMatrixRoom(room.threadId, openRoom, manager.areNotificationsEnabled())) return
		val pending = createMatrixRoomPendingIntent(app, room.threadId, room.title)
		val builder = matrixAlertBuilder(app)
			.setSmallIcon(R.drawable.notification_private_message)
			.setContentTitle(app.getString(R.string.app_name))
			.setCategory(NotificationCompat.CATEGORY_MESSAGE)
			.setOnlyAlertOnce(true)
			.setContentIntent(pending)
		if (markRead != null) {
			builder.addAction(
				R.drawable.notification_private_message,
				app.getString(R.string.matrix_alert_mark_read),
				createMatrixMarkReadPendingIntent(app, room.threadId),
			)
		}
		if (reply != null) builder.addAction(reply.action(app))
		builder.addAction(
			R.drawable.notification_private_message,
			app.getString(R.string.matrix_alert_mute),
			createMatrixMutePendingIntent(app, room.threadId),
		)
		MatrixPostedNotifications.postBurst(app, room, count, builder, markRead, reply, mute)
	}

	private fun postInvite(roomId: String, decline: MatrixAlertWrite? = null) {
		if (resumed == null) return
		val manager = NotificationManagerCompat.from(app)
		if (!manager.areNotificationsEnabled()) return
		val builder = matrixAlertBuilder(app)
			.setSmallIcon(R.drawable.notification_private_message)
			.setContentTitle(app.getString(R.string.app_name))
			.setContentText(app.getString(R.string.matrix_room_invitation_notification_text))
			.setContentIntent(createMatrixInvitationPendingIntent(app))
		val declineAction = decline?.let {
			val prefix = "$MATRIX_DECLINE_INVITE_ACTION_PREFIX${java.util.UUID.randomUUID()}:"
			builder.addAction(createMatrixDeclineInviteAction(app, prefix, roomId))
			"$prefix$roomId"
		}
		MatrixPostedNotifications.postInvite(app, roomId, builder.build(), declineAction, decline)
	}

	fun close() {
		closed = true
		resumed = null
		app.unregisterActivityLifecycleCallbacks(this)
	}

	override fun onActivityResumed(activity: Activity) {
		resumed = activity
	}
	override fun onActivityPaused(activity: Activity) {
		if (resumed === activity) resumed = null
	}
	override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
	override fun onActivityStarted(activity: Activity) = Unit
	override fun onActivityStopped(activity: Activity) = Unit
	override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
	override fun onActivityDestroyed(activity: Activity) = Unit
}

/** A server write captured for one room alert; [write] is false once its session is stale. */
internal class MatrixAlertWrite(val executor: Executor, val write: () -> Boolean)

/**
 * Remembers which room alerts this process posted, so they can be dismissed once stale. It outlives
 * the inbox-scoped notifier: tapping an alert rebuilds the task and closes that notifier.
 */
internal object MatrixPostedNotifications : Application.ActivityLifecycleCallbacks {
	private const val ROOM_TAG_PREFIX = "matrix:"
	private const val INVITE_TAG_PREFIX = "matrix-invite:"
	private const val FAILED_TAG_PREFIX = "matrix-reply-failed:"

	private var app: Application? = null
	private val tags = HashSet<String>()

	// In memory only: an alert that outlived its process has no session to act in.
	private val replies = HashMap<String, MutableList<MatrixNotificationReply>>()
	private val markReadActions = HashMap<String, MatrixAlertWrite>()
	private val muteActions = HashMap<String, MatrixAlertWrite>()
	private val declineInviteActions = HashMap<String, DeclineInviteAction>()
	private var logouts = 0

	private class DeclineInviteAction(val action: String, val write: MatrixAlertWrite)

	private class Alert {
		var total = 0L // Includes messages covered by earlier reads until this alert is removed.
		var count = 0
		lateinit var dismissal: String
		lateinit var builder: NotificationCompat.Builder
	}

	private val alerts = HashMap<String, Alert>()

	private fun Application.countText(n: Int) =
		resources.getQuantityString(R.plurals.matrix_message_notification_text, n, n)

	@Synchronized
	fun postBurst(
		application: Application,
		thread: ConnectorThread,
		burst: Int,
		builder: NotificationCompat.Builder,
		markRead: MatrixAlertWrite?,
		reply: MatrixNotificationReply?,
		mute: MatrixAlertWrite,
	) {
		val room = thread.threadId
		val tag = "$ROOM_TAG_PREFIX$room"
		val alert = alerts[tag]?.takeIf { app === application } ?: Alert()
		val limit = thread.unreadCount?.takeIf { it >= burst } ?: Int.MAX_VALUE
		val count = minOf(alert.count + burst, limit)
		val dismissal = "$MATRIX_DISMISS_ACTION_PREFIX${java.util.UUID.randomUUID()}:"
		builder.setDeleteIntent(createMatrixActionPendingIntent(application, dismissal, room))
		builder.setContentText(application.countText(count))
		if (!post(application, room, builder.build(), markRead, reply, mute)) return
		alert.total += burst
		alert.count = count
		alert.dismissal = dismissal
		alert.builder = builder
		alerts[tag] = alert
	}

	// A delayed swipe callback must never clear a replacement alert.
	@Synchronized
	fun dismissed(room: String, action: String?) {
		val tag = "$ROOM_TAG_PREFIX$room"
		val alert = alerts[tag] ?: return
		if (action == "${alert.dismissal}$room") forgetTag(tag)
	}

	@Synchronized
	fun post(
		application: Application,
		room: String,
		notification: Notification,
		markRead: MatrixAlertWrite? = null,
		reply: MatrixNotificationReply? = null,
		mute: MatrixAlertWrite? = null,
	): Boolean {
		val tag = "$ROOM_TAG_PREFIX$room"
		if (!postTag(application, tag, notification)) return false
		alerts.remove(tag)
		reply?.open = notification.contentIntent
		// A replaced or removed alert's reply may still arrive, so replies last until logout.
		if (reply != null) replies.getOrPut(tag) { mutableListOf() }.add(reply)
		// An alert without an action must not inherit the one it replaces.
		if (markRead == null) markReadActions.remove(tag) else markReadActions[tag] = markRead
		if (mute == null) muteActions.remove(tag) else muteActions[tag] = mute
		return true
	}

	fun reply(room: String, action: String?, text: String, done: () -> Unit) {
		val tag = "$ROOM_TAG_PREFIX$room"
		val (reply, logout) = synchronized(this) {
			replies[tag]?.firstOrNull { it.id == action && it.claim() }?.let { it to logouts }
		} ?: return done()
		reply.send(text) { sent ->
			try {
				synchronized(this) {
					// Only an explicit logout may discard the outcome.
					if (logout != logouts) return@synchronized
					// A newer alert stays; the failure notice is separate from it.
					if (replies[tag]?.lastOrNull() === reply) cancelTag(tag)
					val application = app
					if (!sent && application != null) {
						val failed = reply.failedAlert(application)
						postTag(application, "$FAILED_TAG_PREFIX$room", failed)
					}
				}
			} finally {
				done()
			}
		}
	}

	/** Dismisses the alert only on success. [done] always runs once the attempt is over. */
	fun markRead(room: String, done: () -> Unit) {
		val tag = "$ROOM_TAG_PREFIX$room"
		val (action, tapped, total) = synchronized(this) {
			val alert = alerts[tag]
			Triple(markReadActions[tag], alert, alert?.total ?: 0L)
		}
		if (action == null) return done()
		run(action, done) {
			if (markReadActions[tag] === action) return@run cancelTag(tag)
			if (tapped == null || alerts[tag] !== tapped) return@run
			val remaining = tapped.total - total
			if (remaining >= tapped.count) return@run
			tapped.count = remaining.toInt()
			val application = app ?: return@run
			tapped.builder.setContentText(application.countText(tapped.count))
			postTag(application, tag, tapped.builder.build())
		}
	}

	/** Like [markRead], but success also silences any alert that replaced this one. */
	fun mute(room: String, done: () -> Unit) {
		val tag = "$ROOM_TAG_PREFIX$room"
		val (action, logout) = synchronized(this) {
			muteActions[tag]?.let { it to logouts }
		} ?: return done()
		run(action, done) { if (logout == logouts) cancelTag(tag) }
	}

	// [onSuccess] runs under this object's lock.
	private fun run(action: MatrixAlertWrite, done: () -> Unit, onSuccess: () -> Unit) {
		try {
			action.executor.execute {
				try {
					val written = try {
						action.write()
					} catch (_: RuntimeException) {
						false
					}
					if (written) synchronized(this) { onSuccess() }
				} finally {
					done()
				}
			}
		} catch (_: RuntimeException) {
			done()
		}
	}

	/** Dismisses the invite alert only on success. [done] always runs once the attempt is over. */
	fun declineInvite(room: String, action: String?, done: () -> Unit) {
		val tag = "$INVITE_TAG_PREFIX$room"
		val (entry, logout) = synchronized(this) {
			declineInviteActions[tag]?.takeIf { it.action == action }?.let { it to logouts }
		} ?: return done()
		run(entry.write, done) {
			if (logout == logouts && declineInviteActions[tag] === entry) cancelTag(tag)
		}
	}

	@Synchronized
	fun postInvite(
		application: Application,
		room: String,
		notification: Notification,
		declineAction: String? = null,
		decline: MatrixAlertWrite? = null,
	) {
		val tag = "$INVITE_TAG_PREFIX$room"
		if (!postTag(application, tag, notification)) return
		val entry = declineAction?.let { a -> decline?.let { DeclineInviteAction(a, it) } }
		if (entry == null) declineInviteActions.remove(tag) else declineInviteActions[tag] = entry
	}

	private fun postTag(application: Application, tag: String, notification: Notification): Boolean {
		if (app !== application) {
			app?.unregisterActivityLifecycleCallbacks(this)
			application.registerActivityLifecycleCallbacks(this)
			app = application
			tags.clear()
			alerts.clear()
			markReadActions.clear()
			muteActions.clear()
			declineInviteActions.clear()
			replies.clear()
		}
		try {
			NotificationManagerCompat.from(application).notify(tag, 0, notification)
			tags.add(tag)
			return true
		} catch (e: SecurityException) {
			// Permission can be revoked between the check and notify().
			return false
		}
	}

	@Synchronized
	fun cancelAll() {
		logouts++
		replies.clear()
		declineInviteActions.clear()
		tags.toList().forEach(::cancelTag)
	}

	@Synchronized
	fun cancel(room: String) {
		cancelTag("$ROOM_TAG_PREFIX$room")
	}

	@Synchronized
	fun cancelInvite(room: String) {
		cancelTag("$INVITE_TAG_PREFIX$room")
	}

	@Synchronized
	fun cancelInvites() {
		tags.filter { it.startsWith(INVITE_TAG_PREFIX) }.forEach(::cancelTag)
	}

	private fun cancelTag(tag: String) {
		val application = app ?: return
		if (forgetTag(tag)) NotificationManagerCompat.from(application).cancel(tag, 0)
	}

	private fun forgetTag(tag: String): Boolean {
		alerts.remove(tag)
		markReadActions.remove(tag)
		muteActions.remove(tag)
		declineInviteActions.remove(tag)
		return tags.remove(tag)
	}

	@Synchronized
	override fun onActivityResumed(activity: Activity) {
		if (activity !is ConnectorConversationActivity) return
		val intent = activity.intent
		if (intent.getStringExtra(ConnectorConversationActivity.SOURCE_ID) !=
			ConnectorSources.MATRIX_ID
		) {
			return
		}
		intent.getStringExtra(ConnectorConversationActivity.THREAD_ID)?.let {
			cancelTag("$ROOM_TAG_PREFIX$it")
			cancelTag("$INVITE_TAG_PREFIX$it")
			cancelTag("$FAILED_TAG_PREFIX$it")
		}
	}

	override fun onActivityPaused(activity: Activity) = Unit
	override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
	override fun onActivityStarted(activity: Activity) = Unit
	override fun onActivityStopped(activity: Activity) = Unit
	override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
	override fun onActivityDestroyed(activity: Activity) = Unit
}

internal const val MATRIX_CHANNEL_ID = "matrix-messages"

/**
 * Every Matrix alert is built here, so its channel exists before it is posted. The channel is
 * separate from Briar's and starts with default settings; nothing is copied from the contact one.
 */
internal fun matrixAlertBuilder(context: Context): BriarNotificationBuilder {
	if (Build.VERSION.SDK_INT >= 26) {
		val channel = NotificationChannel(
			MATRIX_CHANNEL_ID,
			context.getString(R.string.matrix_notification_channel_name),
			NotificationManager.IMPORTANCE_DEFAULT,
		)
		channel.lockscreenVisibility = Notification.VISIBILITY_SECRET
		channel.enableVibration(true)
		channel.enableLights(true)
		channel.lightColor = ContextCompat.getColor(context, R.color.briar_lime_400)
		context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
	}
	return BriarNotificationBuilder(context, MATRIX_CHANNEL_ID)
}

internal const val MATRIX_ROOM_ACTION_PREFIX = "matrix-room:"
internal const val MATRIX_INVITATION_ACTION = "matrix-invite"
internal const val MATRIX_MARK_READ_ACTION_PREFIX = "matrix-mark-read:"
internal const val MATRIX_DISMISS_ACTION_PREFIX = "matrix-dismiss:"
internal const val MATRIX_MUTE_ACTION_PREFIX = "matrix-mute:"
internal const val MATRIX_DECLINE_INVITE_ACTION_PREFIX = "matrix-decline-invite:"

private fun isMatrixAlertSignedIn(app: Application, requireUnlocked: Boolean = false): Boolean {
	val component = (app as? BriarApplication)?.applicationComponent ?: return true
	return component.lifecycleManager().lifecycleState == RUNNING &&
		component.accountManager().hasDatabaseKey() &&
		(!requireUnlocked || !component.lockManager().isLocked)
}

internal fun createMatrixInvitationNotificationIntent(context: Context): Intent =
	Intent(context, NavDrawerActivity::class.java).apply {
		action = MATRIX_INVITATION_ACTION
		flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
		data = NavDrawerActivity.CONTACT_URI
	}

internal fun createMatrixInvitationPendingIntent(context: Context): PendingIntent {
	val intent = createMatrixInvitationNotificationIntent(context)
	return checkNotNull(
		PendingIntent.getActivity(
			context,
			MATRIX_INVITATION_ACTION.hashCode(),
			intent,
			getImmutableFlags(PendingIntent.FLAG_UPDATE_CURRENT),
		),
	)
}

internal fun createMatrixRoomNotificationIntent(
	context: Context,
	threadId: String,
	threadTitle: String?,
): Intent = Intent(context, ConnectorConversationActivity::class.java).apply {
	action = "$MATRIX_ROOM_ACTION_PREFIX$threadId"
	flags = Intent.FLAG_ACTIVITY_CLEAR_TOP
	putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
	putExtra(ConnectorConversationActivity.THREAD_ID, threadId)
	putExtra(ConnectorConversationActivity.THREAD_TITLE, threadTitle)
}

internal fun createMatrixRoomPendingIntent(
	context: Context,
	threadId: String,
	threadTitle: String?,
): PendingIntent {
	val intent = createMatrixRoomNotificationIntent(context, threadId, threadTitle)
	return checkNotNull(
		TaskStackBuilder.create(context)
			.addParentStack(ConnectorConversationActivity::class.java)
			.addNextIntent(intent)
			.getPendingIntent(
				threadId.hashCode(),
				PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
			),
	)
}

internal fun createMatrixMarkReadPendingIntent(context: Context, threadId: String): PendingIntent =
	createMatrixActionPendingIntent(context, MATRIX_MARK_READ_ACTION_PREFIX, threadId)

internal fun createMatrixMutePendingIntent(context: Context, threadId: String): PendingIntent =
	createMatrixActionPendingIntent(context, MATRIX_MUTE_ACTION_PREFIX, threadId)

internal fun createMatrixDeclineInviteAction(
	context: Context,
	prefix: String,
	threadId: String,
): NotificationCompat.Action = NotificationCompat.Action.Builder(
	R.drawable.notification_private_message,
	context.getString(R.string.matrix_alert_decline),
	createMatrixActionPendingIntent(context, prefix, threadId),
).setAuthenticationRequired(true).build()

private fun createMatrixActionPendingIntent(
	context: Context,
	prefix: String,
	threadId: String,
): PendingIntent {
	val intent = Intent(context, MatrixNotificationActionReceiver::class.java).apply {
		action = "$prefix$threadId"
		putExtra(MatrixNotificationActionReceiver.THREAD_ID, threadId)
	}
	return checkNotNull(
		PendingIntent.getBroadcast(
			context,
			threadId.hashCode(),
			intent,
			getImmutableFlags(PendingIntent.FLAG_UPDATE_CURRENT),
		),
	)
}

internal fun shouldNotifyMatrixRoom(room: String, openRoom: String?, permitted: Boolean): Boolean =
	permitted && room != openRoom

internal fun normalizeMatrixUserId(userId: String): String = userId.trim().let { id ->
	val i = id.indexOf(':')
	if (i > 0) "${id.substring(0, i)}:${id.substring(i + 1).lowercase(Locale.ROOT)}" else id
}
