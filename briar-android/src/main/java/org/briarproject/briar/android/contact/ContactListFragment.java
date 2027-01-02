package org.briarproject.briar.android.contact;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.android.material.snackbar.Snackbar;

import org.briarproject.bramble.api.contact.ContactId;
import org.briarproject.briar.R;
import org.briarproject.briar.android.activity.ActivityComponent;
import org.briarproject.briar.android.connector.ConnectorConversationActivity;
import org.briarproject.briar.android.contact.add.nearby.AddNearbyContactActivity;
import org.briarproject.briar.android.contact.add.remote.AddContactActivity;
import org.briarproject.briar.android.contact.add.remote.PendingContactListActivity;
import org.briarproject.briar.android.conversation.ConversationActivity;
import org.briarproject.briar.android.fragment.BaseFragment;
import org.briarproject.briar.android.matrix.MatrixSetupActivity;
import org.briarproject.briar.android.util.BriarSnackbarBuilder;
import org.briarproject.briar.android.view.BriarRecyclerView;
import org.briarproject.briar.api.connector.ConnectorRoomInvitationAccepter.PreparedAccept;
import org.briarproject.briar.api.connector.ConnectorSource;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;
import javax.inject.Inject;

import androidx.annotation.UiThread;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import io.github.kobakei.materialfabspeeddial.FabSpeedDial;
import io.github.kobakei.materialfabspeeddial.FabSpeedDial.OnMenuItemClickListener;

import static com.google.android.material.snackbar.BaseTransientBottomBar.LENGTH_INDEFINITE;
import static java.util.Collections.emptyList;
import static org.briarproject.briar.android.conversation.ConversationActivity.CONTACT_ID;

@MethodsNotNullByDefault
@ParametersNotNullByDefault
public class ContactListFragment extends BaseFragment
		implements OnMenuItemClickListener,
		OnInboxThreadClickListener {

	public static final String TAG = ContactListFragment.class.getName();
	private static final long CONNECTOR_REFRESH_INTERVAL_MS = 15_000;

	@Inject
	ViewModelProvider.Factory viewModelFactory;

	private ContactListViewModel viewModel;
	private final InboxThreadAdapter adapter = new InboxThreadAdapter(this);
	private BriarRecyclerView list;
	private FabSpeedDial speedDial;
	private List<ContactListItem> briarItems = emptyList();
	private List<ConnectorInboxThreadItem> connectorItems = emptyList();
	private ConnectorInboxAvailabilityState connectorAvailabilityState =
			ConnectorInboxAvailabilityState.NONE;
	private InboxSourceFilter currentFilter = InboxSourceFilter.All.INSTANCE;

	/**
	 * The Snackbar is non-null when shown and null otherwise.
	 * Use {@link #showSnackBar()} and {@link #dismissSnackBar()} to interact.
	 */
	@Nullable
	private Snackbar snackbar = null;

	public static ContactListFragment newInstance() {
		Bundle args = new Bundle();
		ContactListFragment fragment = new ContactListFragment();
		fragment.setArguments(args);
		return fragment;
	}

	@Override
	public String getUniqueTag() {
		return TAG;
	}

	@Override
	public void injectFragment(ActivityComponent component) {
		component.inject(this);
		viewModel = new ViewModelProvider(this, viewModelFactory)
				.get(ContactListViewModel.class);
	}

	@Nullable
	@Override
	public View onCreateView(LayoutInflater inflater,
			@Nullable ViewGroup container,
			@Nullable Bundle savedInstanceState) {
		requireActivity().setTitle(R.string.contact_list_button);

		View contentView = inflater.inflate(R.layout.fragment_contact_list,
				container, false);

		speedDial = contentView.findViewById(R.id.speedDial);
		speedDial.addOnMenuItemClickListener(this);

		list = contentView.findViewById(R.id.list);
		list.setLayoutManager(new LinearLayoutManager(requireContext()));
		list.setAdapter(adapter);
		list.setEmptyImage(R.drawable.il_empty_state_contact_list);
		list.setEmptyText(getString(R.string.no_contacts));
		list.setEmptyAction(getString(R.string.no_contacts_action));
		list.setEmptyActionListener(v -> {
			if (connectorAvailabilityState == ConnectorInboxAvailabilityState.SESSION_EXPIRED) {
				startActivity(new Intent(getContext(), MatrixSetupActivity.class));
			}
		});

		viewModel.getContactListItems()
				.observe(getViewLifecycleOwner(), result -> {
					result.onError(this::handleException).onSuccess(items -> {
						briarItems = items;
						submitInboxItems();
					});
				});
		viewModel.getConnectorThreadItems()
				.observe(getViewLifecycleOwner(), items -> {
					connectorItems = items;
					submitInboxItems();
				});
		viewModel.getConnectorAvailabilityStates()
				.observe(getViewLifecycleOwner(), states -> {
					connectorAvailabilityState = aggregateAvailabilityState(states);
					updateEmptyState();
					requireActivity().invalidateOptionsMenu();
				});
		viewModel.getSourceFilter()
				.observe(getViewLifecycleOwner(), filter -> {
					currentFilter = filter;
					submitInboxItems();
					requireActivity().invalidateOptionsMenu();
				});
		viewModel.getHasPendingContacts()
				.observe(getViewLifecycleOwner(), hasPending -> {
					if (hasPending) showSnackBar();
					else dismissSnackBar();
				});
		observeConnectorMuteFeedback(getViewLifecycleOwner());

		return contentView;
	}

	void observeConnectorMuteFeedback(LifecycleOwner owner) {
		viewModel.getConnectorMuteFeedback().observeEvent(owner, res -> {
			if (getView() != null) Snackbar.make(getView(), res, Snackbar.LENGTH_LONG).show();
		});
	}

	@Override
	public void onBriarItemClick(View view, ContactListItem item) {
		Intent i = new Intent(getActivity(), ConversationActivity.class);
		ContactId contactId = item.getContact().getId();
		i.putExtra(CONTACT_ID, contactId.getInt());
		startActivity(i);
	}

	@Override
	public void onConnectorItemClick(View view, ConnectorInboxThreadItem item) {
		if (item.isInvited()) {
			PreparedAccept prepared = viewModel.prepareAcceptInvitation(item);
			if (prepared == null) return;
			new AlertDialog.Builder(requireContext())
					.setMessage(R.string.connector_accept_invitation_confirm)
					.setNegativeButton(R.string.cancel, null)
					.setNeutralButton(R.string.connector_decline_invitation_action, (d, w) -> {
						var decline = viewModel.prepareDeclineInvitation(item);
						if (decline == null) return;
						new AlertDialog.Builder(requireContext())
								.setMessage(R.string.connector_decline_invitation_confirm)
								.setNegativeButton(R.string.cancel, null)
								.setPositiveButton(R.string.connector_decline_invitation_action,
										(dialog, which) -> viewModel.declineInvitation(decline, success -> {
											if (!success && isAdded() && getView() != null) {
												Snackbar.make(getView(), R.string.connector_decline_invitation_failed,
														Snackbar.LENGTH_LONG).show();
											}
										})).show();
					})
					.setPositiveButton(R.string.connector_accept_invitation_action,
							(dialog, which) -> viewModel.acceptInvitation(prepared, success -> {
								if (!isAdded() || getView() == null) return;
								if (success) {
									Intent i = new Intent(requireContext(),
											ConnectorConversationActivity.class);
									i.putExtra(ConnectorConversationActivity.SOURCE_ID,
											item.getConnectorSource().getId());
									i.putExtra(ConnectorConversationActivity.THREAD_ID,
											item.getConnectorThreadId());
									i.putExtra(ConnectorConversationActivity.THREAD_TITLE, item.getTitle());
									startActivity(i);
								} else {
									Snackbar.make(getView(), R.string.connector_accept_invitation_failed,
											Snackbar.LENGTH_LONG).show();
								}
							}))
					.show();
			return;
		}
		Intent i = createConnectorConversationIntent(getActivity(), item);
		if (i != null) {
			startActivity(i);
		}
	}

	@Override
	public boolean canMarkConnectorThreadUnread(ConnectorInboxThreadItem item) {
		return viewModel != null && viewModel.canMarkUnread(item);
	}

	@Override
	public void onMarkConnectorThreadUnread(ConnectorInboxThreadItem item) {
		if (viewModel == null) return;
		viewModel.markThreadUnread(item, success -> {
			if (!success && isAdded() && getView() != null) {
				Snackbar.make(getView(), R.string.connector_mark_unread_failed,
						Snackbar.LENGTH_LONG).show();
			}
		});
	}

	@Override
	public boolean canMarkConnectorThreadRead(ConnectorInboxThreadItem item) {
		return viewModel != null && viewModel.canMarkRead(item);
	}

	@Override
	public void onMarkConnectorThreadRead(ConnectorInboxThreadItem item) {
		if (viewModel != null) viewModel.markThreadRead(item);
	}

	@Override
	public boolean canLeaveConnectorThread(ConnectorInboxThreadItem item) {
		return viewModel != null && viewModel.canLeaveRoom(item);
	}

	@Override
	public void onLeaveConnectorThread(ConnectorInboxThreadItem item) {
		if (viewModel == null) return;
		ContactListViewModel.LeaveRoomRequest leave = viewModel.prepareLeaveRoom(item);
		if (leave == null) return;
		new AlertDialog.Builder(requireContext())
				.setMessage(getString(R.string.connector_leave_room_confirm_named,
						leave.getRoomName()))
				.setNegativeButton(R.string.cancel, null)
				.setPositiveButton(R.string.connector_leave_room_action,
						(dialog, which) -> leave.getConfirm().run())
				.show();
	}

	@Override
	public boolean canToggleConnectorThreadFavourite(ConnectorInboxThreadItem item) {
		return viewModel != null && viewModel.canToggleFavourite(item);
	}

	@Override
	public void onToggleConnectorThreadFavourite(ConnectorInboxThreadItem item) {
		if (viewModel != null) viewModel.toggleThreadFavourite(item);
	}

	@Override
	public boolean canToggleConnectorThreadMute(ConnectorInboxThreadItem item) {
		return viewModel != null && viewModel.canToggleMute(item);
	}

	@Override
	public void onToggleConnectorThreadMute(ConnectorInboxThreadItem item) {
		if (viewModel == null) return;
		viewModel.toggleThreadMute(item);
	}

	@Nullable
	static Intent createConnectorConversationIntent(Context context,
			ConnectorInboxThreadItem item) {
		if (item.isInvited()) {
			return null;
		}
		Intent i = new Intent(context, ConnectorConversationActivity.class);
		i.putExtra(ConnectorConversationActivity.SOURCE_ID,
				item.getConnectorSource().getId());
		i.putExtra(ConnectorConversationActivity.THREAD_ID,
				item.getConnectorThreadId());
		i.putExtra(ConnectorConversationActivity.THREAD_TITLE, item.getTitle());
		return i;
	}

	@Override
	public void onCreateOptionsMenu(Menu menu, MenuInflater inflater) {
		inflater.inflate(R.menu.telegram_inbox_actions, menu);
		super.onCreateOptionsMenu(menu, inflater);
	}

	@Override
	public void onPrepareOptionsMenu(Menu menu) {
		super.onPrepareOptionsMenu(menu);
		MenuItem refresh = menu.findItem(R.id.action_refresh_connector_threads);
		if (refresh != null) {
			refresh.setVisible(shouldShowManualRefreshAction(
					viewModel.isAnyConnectorEnabled(),
					connectorAvailabilityState));
		}
		MenuItem filterItem = menu.findItem(R.id.action_filter_inbox);
		if (filterItem != null) {
			filterItem.setVisible(shouldShowFilterAction(
					viewModel.isAnyConnectorEnabled()));
			MenuItem checkedItem = menu.findItem(checkedIdForFilter(getEffectiveFilter()));
			if (checkedItem != null) checkedItem.setChecked(true);
		}
	}

	@Override
	public boolean onOptionsItemSelected(MenuItem item) {
		if (isManualRefreshAction(item.getItemId())) {
			viewModel.loadConnectorThreads();
			return true;
		}
		InboxSourceFilter selectedFilter = filterForAction(item.getItemId());
		if (selectedFilter != null) {
			item.setChecked(true);
			viewModel.setSourceFilter(selectedFilter);
			return true;
		}
		return super.onOptionsItemSelected(item);
	}

	@Override
	public void onMenuItemClick(FloatingActionButton fab, @Nullable TextView v,
			int itemId) {
		if (itemId == R.id.action_add_contact_nearby) {
			Intent intent =
					new Intent(getContext(), AddNearbyContactActivity.class);
			startActivity(intent);
		} else if (itemId == R.id.action_add_contact_remotely) {
			startActivity(new Intent(getContext(), AddContactActivity.class));
		}
	}

	@Override
	public void onStart() {
		super.onStart();
		if (viewModel != null) {
			viewModel.clearAllContactNotifications();
			viewModel.clearAllContactAddedNotifications();
			viewModel.loadContacts();
			viewModel.loadConnectorThreads();
			viewModel.checkForPendingContacts();
			if (list != null) {
				list.startPeriodicUpdate(CONNECTOR_REFRESH_INTERVAL_MS,
						viewModel::loadConnectorThreads);
			}
		}
	}

	@Override
	public void onStop() {
		super.onStop();
		if (list != null) {
			list.stopPeriodicUpdate();
		}
		dismissSnackBar();
		// Close the speed dial to prevent a crash (#1672)
		if (speedDial != null) {
			speedDial.closeMenu();
		}
	}

	@UiThread
	private void showSnackBar() {
		if (snackbar != null) return;
		View v = requireView();
		int stringRes = R.string.pending_contact_requests_snackbar;
		snackbar = new BriarSnackbarBuilder()
				.setAction(R.string.show, view -> showPendingContactList())
				.make(v, stringRes, LENGTH_INDEFINITE);
		snackbar.show();
	}

	@UiThread
	private void dismissSnackBar() {
		if (snackbar == null) return;
		snackbar.dismiss();
		snackbar = null;
	}

	private void showPendingContactList() {
		Intent i = new Intent(getContext(), PendingContactListActivity.class);
		startActivity(i);
	}

	private void submitInboxItems() {
		InboxSourceFilter effective = getEffectiveFilter();
		updateEmptyState(effective);
		adapter.submitList(InboxThreadMerger.merge(briarItems, connectorItems,
				effective), list::showData);
	}

	private void updateEmptyState() {
		updateEmptyState(getEffectiveFilter());
	}

	private void updateEmptyState(InboxSourceFilter filter) {
		list.setEmptyText(filter.emptyText(connectorAvailabilityState));
		int actionRes = filter.emptyAction(connectorAvailabilityState);
		if (actionRes == 0) list.setEmptyAction("");
		else list.setEmptyAction(actionRes);
	}

	private InboxSourceFilter getEffectiveFilter() {
		return effectiveFilter(viewModel.isAnyConnectorEnabled(), currentFilter);
	}

	static InboxSourceFilter effectiveFilter(boolean connectorEnabled,
			InboxSourceFilter filter) {
		return connectorEnabled ? filter : InboxSourceFilter.All.INSTANCE;
	}

	static boolean shouldShowFilterAction(boolean connectorEnabled) {
		return connectorEnabled;
	}

	@Nullable
	static InboxSourceFilter filterForAction(int actionId) {
		if (actionId == R.id.action_filter_all) {
			return InboxSourceFilter.All.INSTANCE;
		} else if (actionId == R.id.action_filter_matrix) {
			return InboxSourceFilter.Matrix.INSTANCE;
		} else if (actionId == R.id.action_filter_briar) {
			return InboxSourceFilter.Briar.INSTANCE;
		}
		return null;
	}

	static int checkedIdForFilter(InboxSourceFilter filter) {
		if (filter == InboxSourceFilter.Matrix.INSTANCE) {
			return R.id.action_filter_matrix;
		} else if (filter == InboxSourceFilter.Briar.INSTANCE) {
			return R.id.action_filter_briar;
		}
		return R.id.action_filter_all;
	}

	static boolean isManualRefreshAction(int itemId) {
		return itemId == R.id.action_refresh_connector_threads;
	}

	static boolean shouldShowManualRefreshAction(boolean connectorEnabled,
			ConnectorInboxAvailabilityState state) {
		return connectorEnabled &&
				state != ConnectorInboxAvailabilityState.LOADING;
	}

	/**
	 * Multiple connectors (Telegram, Matrix) can each report their own
	 * availability state. Pick the single most relevant one to drive the
	 * shared empty-state text and refresh action, in order of urgency: an
	 * in-progress load, then a failure, then an auth problem, then "empty"
	 * if any enabled connector reports it, else no special state. This is a
	 * priority scan, not a consensus check: a single EMPTY connector wins
	 * even if another is NONE.
	 */
	static ConnectorInboxAvailabilityState aggregateAvailabilityState(
			Map<ConnectorSource, ConnectorInboxAvailabilityState> states) {
		for (ConnectorInboxAvailabilityState candidate : Arrays.asList(
				ConnectorInboxAvailabilityState.LOADING,
				ConnectorInboxAvailabilityState.SESSION_EXPIRED,
				ConnectorInboxAvailabilityState.LOAD_FAILED,
				ConnectorInboxAvailabilityState.ACCOUNT_UNAVAILABLE,
				ConnectorInboxAvailabilityState.EMPTY)) {
			if (states.containsValue(candidate)) return candidate;
		}
		return ConnectorInboxAvailabilityState.NONE;
	}

	static int emptyTextForState(ConnectorInboxAvailabilityState state) {
		switch (state) {
			case LOADING:
				return R.string.connector_inbox_loading;
			case SESSION_EXPIRED:
				return R.string.connector_inbox_session_expired;
			case ACCOUNT_UNAVAILABLE:
				return R.string.connector_inbox_account_unavailable;
			case EMPTY:
				return R.string.connector_inbox_empty;
			case LOAD_FAILED:
				return R.string.connector_inbox_load_failed;
			default:
				return R.string.no_contacts;
		}
	}

	static int emptyActionTextForState(ConnectorInboxAvailabilityState state) {
		switch (state) {
			case NONE:
				return R.string.no_contacts_action;
			case SESSION_EXPIRED:
				return R.string.connector_reconnect;
			default:
				return 0;
		}
	}
}
