package org.briarproject.briar.android.connector

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckedTextView
import android.widget.TextView
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorConversationActivity.MemberListView
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Role
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.MembershipState
import org.matrix.rustcomponents.sdk.RoomMember
import org.matrix.rustcomponents.sdk.RoomMemberRole
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = LifecycleApplication::class)
class MatrixMemberRoleTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()
	private val room = "!roles:ex"

	@After
	fun tearDown() {
		client.close()
		FakeMatrixSdkState.reset()
	}

	@Test
	fun mapsSuggestedRolesAndKeepsMembersWithUnknownOnes() {
		val page = load(
			member("creator", RoomMemberRole.CREATOR),
			member("admin", RoomMemberRole.ADMINISTRATOR),
			member("mod", RoomMemberRole.MODERATOR),
			member("user", RoomMemberRole.USER),
			member("new", RoomMemberRole.UNRECOGNIZED),
			member("none", null),
		)

		assertEquals(
			listOf(Role.ADMIN, Role.ADMIN, Role.MODERATOR, Role.MEMBER, Role.MEMBER, Role.MEMBER),
			page.members.map { it.role },
		)
	}

	@Test
	fun labelsRolesThroughFilteringAndDuplicateNames() {
		val page = load(
			member("a", RoomMemberRole.ADMINISTRATOR, "Alex"),
			member("b", RoomMemberRole.USER, "Alex"),
			member("m", RoomMemberRole.MODERATOR, "Mo", MembershipState.Invite),
		)
		val activity = activity()
		val content = MemberListView(activity)

		activity.bindMemberFilter(content, page)
		assertEquals(
			listOf(
				"Room admin: Alex (@a:ex) · Duplicate name [Room admin]",
				"Member: Alex (@b:ex) · Duplicate name",
				"Room moderator: Mo (Invited) [Room moderator]",
			),
			content.spoken(),
		)

		content.filter.setText("mo")
		assertEquals(
			listOf("Room moderator: Mo (@m:ex) (Invited) [Room moderator]"),
			content.spoken(),
		)
	}

	@Test
	fun displayNameCannotImitateARole() {
		val page = load(
			member("eve", RoomMemberRole.USER, "Alice (Admin)"),
			member("fake", RoomMemberRole.USER, "Room admin: Zed"),
			member("real", RoomMemberRole.ADMINISTRATOR, "Zed"),
		)
		val activity = activity()
		val content = MemberListView(activity)

		activity.bindMemberFilter(content, page)

		assertEquals(
			listOf(
				"Member: Alice (Admin)",
				"Member: Room admin: Zed",
				"Room admin: Zed [Room admin]",
			),
			content.spoken(),
		)
	}

	@Test
	fun selectsRowsThatShowARole() {
		val page = load(
			member("a", RoomMemberRole.ADMINISTRATOR, "Amy"),
			member("m", RoomMemberRole.MODERATOR, "Mo"),
		)
		val activity = activity()
		val content = MemberListView(activity)
		activity.bindMemberFilter(content, page)

		content.memberRows.findViewWithTag<View>("@m:ex").performClick()

		assertEquals("@m:ex", content.selectedMember?.userId)
		assertEquals(
			listOf(false, true),
			listOf("@a:ex", "@m:ex").map {
				content.memberRows.findViewWithTag<CheckedTextView>(it).isChecked
			},
		)
	}

	@Test
	fun tappingTheRoleSelectsThatMember() {
		val page = load(
			member("a", RoomMemberRole.ADMINISTRATOR, "Amy"),
			member("m", RoomMemberRole.MODERATOR, "Mo"),
		)
		val activity = activity()
		val content = MemberListView(activity)
		activity.bindMemberFilter(content, page)
		// Touch clicks are posted, which only runs for a view attached to a window.
		Robolectric.buildActivity(Activity::class.java).setup().get().setContentView(content)
		val rows = content.memberRows
		rows.measure(
			View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
		)
		rows.layout(0, 0, rows.measuredWidth, rows.measuredHeight)
		val item = rows.getChildAt(1) as ViewGroup
		val caption = item.getChildAt(1)

		val y = caption.top + caption.height / 2f
		listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
			val event = MotionEvent.obtain(0, 0, action, 1f, y, 0)
			item.dispatchTouchEvent(event)
			event.recycle()
		}
		shadowOf(Looper.getMainLooper()).idle()

		assertEquals("@m:ex", content.selectedMember?.userId)
		assertTrue((item.getChildAt(0) as CheckedTextView).isChecked)
		assertSame(item, item.background.callback)
	}

	private fun activity(): ConnectorConversationActivity {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		Localizer.initialize(app.getSharedPreferences("test", 0))
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		val intent = ConnectorConversationActivity.intent(app, ConnectorSources.MATRIX_ID, room)
		val controller =
			Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		controller.get().setTheme(R.style.BriarTheme)
		controller.create()
		return controller.get()
	}

	/** What a screen reader announces for each item, then any role shown inside that item. */
	private fun MemberListView.spoken() = (0 until memberRows.childCount).map {
		when (val item = memberRows.getChildAt(it)) {
			is CheckedTextView -> item.contentDescription.toString()
			else -> {
				val (row, role) = (item as ViewGroup).let { group ->
					group.getChildAt(0) to group.getChildAt(1) as TextView
				}
				"${row.contentDescription} [${role.text}]"
			}
		}
	}

	private fun load(vararg members: RoomMember): MemberPage {
		client.login("https://matrix.example.org", "alice", "password")
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec(room, isDirect = false))
		FakeMatrixSdkState.roomMembersByRoom = mapOf(room to members.toList())
		return client.prepareRoomMembers(room)!!.loadMembers(10)!!
	}

	private fun member(
		name: String,
		role: RoomMemberRole?,
		displayName: String? = null,
		membership: MembershipState = MembershipState.Join,
	) = RoomMember("@$name:ex", displayName, membership, role)
}
