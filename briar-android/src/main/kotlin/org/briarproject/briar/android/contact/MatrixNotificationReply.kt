package org.briarproject.briar.android.contact

import android.app.Notification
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
import org.briarproject.briar.android.util.BriarNotificationBuilder
import org.briarproject.briar.api.android.AndroidNotificationManager.CONTACT_CHANNEL_ID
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
	var open: PendingIntent? = null

	// Taken when the alert is prepared, so a later logout also drops a reply typed after it.
	private val number = ConnectorDraftStore.nextSend()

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

	fun failedAlert(context: Context): Notification =
		BriarNotificationBuilder(context, CONTACT_CHANNEL_ID)
			.setSmallIcon(R.drawable.notification_private_message)
			.setContentTitle(context.getString(R.string.app_name))
			.setContentText(context.getString(R.string.matrix_alert_reply_failed))
			.setContentIntent(open)
			.setOnlyAlertOnce(true)
			.build()

	// An expired Matrix session may not send, but its text is still kept.
	private fun signedIn() = component.lifecycleManager().lifecycleState == RUNNING &&
		component.accountManager().hasDatabaseKey()

	private fun canSend() = signedIn() && current() && !component.lockManager().isLocked

	/** [done] is told whether the text was not sent and is now the room's draft. */
	fun send(text: String, done: (Boolean) -> Unit) {
		val main = Handler(Looper.getMainLooper())
		fun complete(sent: Boolean) {
			val kept = !sent && signedIn()
			try {
				if (kept) ConnectorDraftStore.appendUnsentDraft(MATRIX_ID, room, text, number)
			} finally {
				done(kept)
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
