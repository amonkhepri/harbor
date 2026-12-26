package org.briarproject.briar.android.contact

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

/** Handles "Mark read" on a Matrix room alert. A new process knows no alerts and does nothing. */
class MatrixNotificationActionReceiver : BroadcastReceiver() {

	override fun onReceive(context: Context, intent: Intent) {
		val room = intent.getStringExtra(THREAD_ID) ?: return
		// Null when invoked outside a real broadcast.
		val pending: PendingResult? = goAsync()
		MatrixPostedNotifications.markRead(room, finishOnceWithin { pending?.finish() })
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
