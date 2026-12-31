package org.briarproject.briar.android.connector

import android.widget.CheckedTextView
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
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		Localizer.initialize(app.getSharedPreferences("test", 0))
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		val intent = ConnectorConversationActivity.intent(app, ConnectorSources.MATRIX_ID, room)
		val controller =
			Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		val activity = controller.get()
		activity.setTheme(R.style.BriarTheme)
		controller.create()
		val content = MemberListView(activity)

		activity.bindMemberFilter(content, page)
		assertEquals(
			listOf(
				"Alex (@a:ex) (Admin) · Duplicate name",
				"Alex (@b:ex) · Duplicate name",
				"Mo (Moderator) (Invited)",
			),
			content.spokenRows(),
		)

		content.filter.setText("mo")
		assertEquals(listOf("Mo (@m:ex) (Moderator) (Invited)"), content.spokenRows())
	}

	/** The text a screen reader announces for each row. */
	private fun MemberListView.spokenRows() = (0 until memberRows.childCount).map {
		val row = memberRows.getChildAt(it) as CheckedTextView
		(row.contentDescription ?: row.text).toString()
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
