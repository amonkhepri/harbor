package org.briarproject.briar.android.contact

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.recyclerview.widget.DiffUtil.ItemCallback
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.RecyclerView.ViewHolder
import org.briarproject.briar.R

class InboxThreadAdapter(private val listener: OnInboxThreadClickListener) :
	ListAdapter<InboxThreadItem, ViewHolder>(InboxThreadCallback()) {

	private val connectorClickListener =
		OnContactClickListener<ConnectorInboxThreadItem> { view, item ->
			listener.onConnectorItemClick(view, item)
		}

	private val boundDrafts = HashMap<String, String?>()

	// Drafts live outside the list items, so DiffUtil cannot see them change.
	private val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
		if (hasFocus) rebindChangedDrafts()
	}

	private val attachListener = object : View.OnAttachStateChangeListener {
		override fun onViewAttachedToWindow(view: View) {
			view.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
		}

		override fun onViewDetachedFromWindow(view: View) {
			view.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
		}
	}

	override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
		recyclerView.addOnAttachStateChangeListener(attachListener)
		if (recyclerView.isAttachedToWindow) attachListener.onViewAttachedToWindow(recyclerView)
	}

	override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
		recyclerView.removeOnAttachStateChangeListener(attachListener)
		attachListener.onViewDetachedFromWindow(recyclerView)
	}

	private fun rebindChangedDrafts() {
		currentList.forEachIndexed { position, item ->
			if (item is ConnectorInboxThreadItem &&
				boundDrafts[item.stableId] != matrixDraftPreview(item)
			) {
				notifyItemChanged(position)
			}
		}
	}

	override fun getItemViewType(position: Int): Int = if (getItem(position).connectorSource == null) {
		VIEW_TYPE_BRIAR
	} else {
		VIEW_TYPE_CONNECTOR
	}

	override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
		val inflater = LayoutInflater.from(parent.context)
		return if (viewType == VIEW_TYPE_BRIAR) {
			val view = inflater.inflate(R.layout.list_item_contact, parent, false)
			InboxContactListItemViewHolder(view)
		} else {
			val view = inflater.inflate(
				R.layout.list_item_connector_thread,
				parent,
				false,
			)
			ConnectorInboxThreadViewHolder(view)
		}
	}

	override fun onBindViewHolder(holder: ViewHolder, position: Int) {
		val item = getItem(position)
		if (holder is InboxContactListItemViewHolder) {
			val briarItem = (item as BriarInboxThreadItem).item
			holder.bindInbox(briarItem) { view, clickedItem ->
				listener.onBriarItemClick(view, clickedItem)
			}
		} else {
			val connectorItem = item as ConnectorInboxThreadItem
			boundDrafts[connectorItem.stableId] = matrixDraftPreview(connectorItem)
			(holder as ConnectorInboxThreadViewHolder).bind(
				connectorItem,
				connectorClickListener,
				listener::onMarkConnectorThreadUnread,
				listener::canMarkConnectorThreadUnread,
				listener::onToggleConnectorThreadMute,
				listener::canToggleConnectorThreadMute,
				listener::onMarkConnectorThreadRead,
				listener::canMarkConnectorThreadRead,
				listener::onLeaveConnectorThread,
				listener::canLeaveConnectorThread,
				listener::onToggleConnectorThreadFavourite,
				listener::canToggleConnectorThreadFavourite,
			)
		}
	}

	internal class InboxThreadCallback : ItemCallback<InboxThreadItem>() {

		override fun areItemsTheSame(i1: InboxThreadItem, i2: InboxThreadItem): Boolean =
			i1.stableId == i2.stableId

		override fun areContentsTheSame(i1: InboxThreadItem, i2: InboxThreadItem): Boolean {
			if (i1.connectorSource != i2.connectorSource) return false
			if (i1 is ConnectorInboxThreadItem) {
				val t2 = i2 as ConnectorInboxThreadItem
				return i1.latestActivityMillis == t2.latestActivityMillis &&
					i1.title == t2.title &&
					i1.isLastMessageOutgoing == t2.isLastMessageOutgoing &&
					i1.previewType == t2.previewType &&
					i1.previewMediaKind == t2.previewMediaKind &&
					i1.previewText == t2.previewText &&
					i1.unreadCount == t2.unreadCount &&
					i1.isMarkedUnread == t2.isMarkedUnread &&
					i1.unreadMentionCount == t2.unreadMentionCount &&
					i1.isInvited == t2.isInvited &&
					i1.isDirect == t2.isDirect &&
					i1.isMuted == t2.isMuted &&
					i1.isFavourite == t2.isFavourite &&
					i1.previewSenderLabel == t2.previewSenderLabel
			}
			val c1 = (i1 as BriarInboxThreadItem).item
			val c2 = (i2 as BriarInboxThreadItem).item
			if (c1.isEmpty != c2.isEmpty) return false
			if (c1.unreadCount != c2.unreadCount) return false
			if (c1.timestamp != c2.timestamp) return false
			if (c1.isConnected != c2.isConnected) return false
			if (c1.contact.alias != c2.contact.alias) {
				return false
			}
			if (c1.authorInfo.status != c2.authorInfo.status) return false
			return c1.authorInfo.avatarHeader == c2.authorInfo.avatarHeader
		}
	}

	private class InboxContactListItemViewHolder(view: View) : ContactListItemViewHolder(view) {

		fun bindInbox(item: ContactListItem, listener: OnContactClickListener<ContactListItem>) {
			super.bind(item, listener)
		}
	}

	companion object {
		private const val VIEW_TYPE_BRIAR = 0
		private const val VIEW_TYPE_CONNECTOR = 1
	}
}
