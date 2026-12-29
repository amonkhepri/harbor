package org.briarproject.briar.android.contact

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

/** Handles actions on a Matrix room alert. A new process knows no alerts and does nothing. */
class MatrixNotificationActionReceiver : BroadcastReceiver() {

	override fun onReceive(context: Context, intent: Intent) {
		val room = intent.getStringExtra(THREAD_ID) ?: return
		if (intent.action?.startsWith(MATRIX_DISMISS_ACTION_PREFIX) == true) {
			MatrixPostedNotifications.dismissed(room, intent.action)
			return
		}
		// Null when invoked outside a real broadcast.
		val pending: PendingResult? = goAsync()
		val done = finishOnceWithin { pending?.finish() }
		if (intent.action == "$MATRIX_MARK_READ_ACTION_PREFIX$room") {
			MatrixPostedNotifications.markRead(room, done)
			return
		}
		if (intent.action == "$MATRIX_MUTE_ACTION_PREFIX$room") {
			MatrixPostedNotifications.mute(room, done)
			return
		}
		if (intent.action?.startsWith(MATRIX_DECLINE_INVITE_ACTION_PREFIX) == true) {
			MatrixPostedNotifications.declineInvite(room, intent.action, done)
			return
		}
		val text = RemoteInput.getResultsFromIntent(intent)
			?.getCharSequence(MatrixNotificationReply.INPUT)?.toString()
		if (text.isNullOrBlank()) return done()
		MatrixPostedNotifications.reply(room, intent.action, text, done)
	}

	companion object {
		internal const val THREAD_ID = "matrix.THREAD_ID"

		// Below the 10 s broadcast ANR limit; a stalled network call can take far longer.
		private const val FINISH_TIMEOUT_MS = 8_000L

		/** Runs [finish] once: on the returned callback, or at the timeout if that is earlier. */
		internal fun finishOnceWithin(finish: () -> Unit): () -> Unit {
			val finished = AtomicBoolean()
			val once = Runnable { if (finished.compareAndSet(false, true)) finish() }
			Handler(Looper.getMainLooper()).postDelayed(once, FINISH_TIMEOUT_MS)
			return once::run
		}
	}
}
