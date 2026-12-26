package org.briarproject.briar.android.contact

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import java.util.UUID
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState.RUNNING
import org.briarproject.briar.R
import org.briarproject.briar.android.AndroidComponent
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.briarproject.briar.api.connector.ConnectorSources.MATRIX_ID
import org.briarproject.briar.api.connector.ConnectorTextSender

internal class MatrixNotificationReply(
	private val component: AndroidComponent,
	private val room: String,
	private val sender: ConnectorTextSender,
	private val current: () -> Boolean,
) {
	val id = "matrix-reply:" + UUID.randomUUID()
	private var claimed = false

	// Called under the posted-alert lock. A replacement gets a fresh PendingIntent identity.
	fun claim(): Boolean {
		if (claimed) return false
		claimed = true
		return true
	}

	fun action(context: Context): NotificationCompat.Action {
		val title = context.getString(R.string.matrix_alert_reply)
		val intent = Intent(context, MatrixNotificationActionReceiver::class.java).apply {
			action = id
			putExtra(MatrixNotificationActionReceiver.THREAD_ID, room)
		}
		// System UI needs a mutable explicit broadcast to attach RemoteInput.
		val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_MUTABLE)
		return NotificationCompat.Action.Builder(R.drawable.notification_private_message, title, pending)
			.addRemoteInput(RemoteInput.Builder(INPUT).setLabel(title).build())
			.setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
			.setAuthenticationRequired(true)
			.build()
	}

	private fun activeSession() = component.lifecycleManager().lifecycleState == RUNNING &&
		component.accountManager().hasDatabaseKey() &&
		current()

	private fun canSend() = activeSession() && !component.lockManager().isLocked

	private fun saveDraft(text: String, number: Int) = synchronized(ConnectorDraftStore) {
		if (!activeSession()) return@synchronized
		val draft = ConnectorDraftStore.getDraft(MATRIX_ID, room)
		if (draft == null) {
			ConnectorDraftStore.restoreUnsentDraft(MATRIX_ID, room, text, number)
		} else {
			// A room may already have a draft and reply target when the alert arrives.
			ConnectorDraftStore.setDraft(MATRIX_ID, room, "$draft\n$text")
		}
	}

	fun send(text: String, done: () -> Unit) {
		val number = ConnectorDraftStore.nextSend()
		val main = Handler(Looper.getMainLooper())
		fun complete(sent: Boolean) {
			try {
				if (!sent) saveDraft(text, number)
			} finally {
				done()
			}
		}
		if (!canSend()) return complete(false)
		try {
			component.ioExecutor().execute {
				val sent = try {
					canSend() && sender.sendText(room, text.trim())
				} catch (_: RuntimeException) {
					false
				}
				main.post { complete(sent) }
			}
		} catch (_: RuntimeException) {
			complete(false)
		}
	}

	companion object {
		const val INPUT = "matrix.reply"
	}
}
