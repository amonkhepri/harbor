package org.briarproject.briar.android.contact

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles "Mark read" on a Matrix room alert. A new process knows no alerts and does nothing. */
class MatrixNotificationActionReceiver : BroadcastReceiver() {

	override fun onReceive(context: Context, intent: Intent) {
		val room = intent.getStringExtra(THREAD_ID) ?: return
		// Null when invoked outside a real broadcast.
		val pending: PendingResult? = goAsync()
		MatrixPostedNotifications.markRead(room) { pending?.finish() }
	}

	companion object {
		internal const val THREAD_ID = "matrix.THREAD_ID"
	}
}
