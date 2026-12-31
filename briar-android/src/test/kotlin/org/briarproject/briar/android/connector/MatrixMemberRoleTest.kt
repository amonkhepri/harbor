package org.briarproject.briar.android.connector

import android.view.View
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
				"caption: Room admin",
				"member: Alex (@a:ex) · Duplicate name",
				"member: Alex (@b:ex) · Duplicate name",
				"caption: Room moderator",
				"member: Mo (Invited)",
			),
			content.spoken(),
		)

		content.filter.setText("mo")
		assertEquals(
			listOf("caption: Room moderator", "member: Mo (@m:ex) (Invited)"),
			content.spoken(),
		)
	}

	@Test
	fun displayNameCannotImitateARole() {
		val page = load(
			member("eve", RoomMemberRole.USER, "Alice (Admin)"),
			member("fake", RoomMemberRole.USER, "Room admin"),
			member("real", RoomMemberRole.ADMINISTRATOR, "Zed"),
		)
		val activity = activity()
		val content = MemberListView(activity)

		activity.bindMemberFilter(content, page)

		assertEquals(
			listOf(
				"member: Alice (Admin)",
				"member: Room admin",
				"caption: Room admin",
				"member: Zed",
			),
			content.spoken(),
		)
	}

	@Test
	fun selectionSkipsRoleCaptions() {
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

	/** What a screen reader announces, in order; only member rows can be selected. */
	private fun MemberListView.spoken() = (0 until memberRows.childCount).map {
		val view = memberRows.getChildAt(it) as TextView
		val kind = if (view is CheckedTextView) "member" else "caption"
		"$kind: ${view.contentDescription ?: view.text}"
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
