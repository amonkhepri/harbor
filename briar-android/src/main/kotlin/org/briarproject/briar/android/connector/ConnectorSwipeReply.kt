package org.briarproject.briar.android.connector

import android.annotation.SuppressLint
import android.view.MotionEvent
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.RecyclerView.ViewHolder
import kotlin.math.abs

/**
 * A start-to-end swipe on a message row selects it as the reply target (MX-366). The row is never
 * dismissed: [ItemTouchHelper] springs it back once released.
 */
internal class ConnectorSwipeReply(
	private val adapter: ConnectorConversationAdapter,
	private val canReply: (ConnectorConversationMessageItem) -> Boolean,
	private val reply: (ConnectorConversationMessageItem) -> Unit,
) : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.END) {

	private var selected: ViewHolder? = null

	@SuppressLint("ClickableViewAccessibility") // Reply stays available from the message menu.
	fun attach(recyclerView: RecyclerView) {
		ItemTouchHelper(this).attachToRecyclerView(recyclerView)
		// Observe release before ItemTouchHelper starts recovery. Ignore cancellation.
		recyclerView.setOnTouchListener { _, event ->
			val holder = selected
			if (event.actionMasked == MotionEvent.ACTION_UP && holder != null) {
				val row = holder.itemView
				if (abs(row.translationX) >= row.width / 4f) {
					itemOf(holder)?.let(reply)
				}
			}
			false
		}
	}

	private fun itemOf(holder: ViewHolder): ConnectorConversationMessageItem? {
		val row = adapter.currentList.getOrNull(holder.adapterPosition)
		return (row as? ConnectorConversationRow.Message)?.item
	}

	override fun getSwipeDirs(recyclerView: RecyclerView, viewHolder: ViewHolder): Int =
		if (itemOf(viewHolder)?.let(canReply) == true) ItemTouchHelper.END else 0

	// Neither distance nor velocity may dismiss the row.
	override fun getSwipeThreshold(viewHolder: ViewHolder): Float = Float.MAX_VALUE

	override fun getSwipeEscapeVelocity(defaultValue: Float): Float = Float.MAX_VALUE

	override fun onSelectedChanged(viewHolder: ViewHolder?, actionState: Int) {
		super.onSelectedChanged(viewHolder, actionState)
		selected = viewHolder
	}

	override fun onMove(list: RecyclerView, source: ViewHolder, target: ViewHolder) = false

	override fun onSwiped(viewHolder: ViewHolder, direction: Int) = Unit
}
