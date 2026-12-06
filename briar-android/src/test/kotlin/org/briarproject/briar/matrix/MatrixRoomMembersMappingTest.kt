package org.briarproject.briar.matrix

import org.briarproject.bramble.test.SettableClock
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership.INVITED
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership.JOINED
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.NONE
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.SESSION_EXPIRED
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.ErrorKind
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.MembershipState
import org.matrix.rustcomponents.sdk.RoomMember
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.coroutines.resume

class MatrixRoomMembersMappingTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()
	private val room = "!room:example.org"

	@After
	fun tearDown() {
		client.close()
		FakeMatrixSdkState.reset()
	}

	private fun loginWithMembers(members: List<RoomMember>) {
		assertEquals(NONE, client.login("https://matrix.example.org", "alice", "password"))
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec(room, isDirect = false))
		FakeMatrixSdkState.roomMembersByRoom = mapOf(room to members)
	}

	@Test
	fun `maps joined and invited members, filters inactive, and falls back to Matrix ID`() {
		loginWithMembers(
			listOf(
				RoomMember("@alice:example.org", "Alice", MembershipState.Join),
				RoomMember("@bob:example.org", null, MembershipState.Join),
				RoomMember("@blank:example.org", " \u200B\n ", MembershipState.Join),
				RoomMember("@carol:example.org", "Carol", MembershipState.Invite),
				RoomMember("@left:example.org", "Left", MembershipState.Leave),
				RoomMember("@banned:example.org", "Banned", MembershipState.Ban),
				RoomMember("@knock:example.org", "Knock", MembershipState.Knock),
			),
		)
		val page = client.prepareRoomMembers(room)!!.loadMembers(10)!!
		assertFalse(page.hasMore)
		assertEquals(
			listOf(
				Member("@alice:example.org", "Alice", JOINED),
				Member("@bob:example.org", null, JOINED),
				Member("@blank:example.org", null, JOINED),
				Member("@carol:example.org", "Carol", INVITED),
			),
			page.members,
		)
		assertEquals("@bob:example.org", page.members[1].label)
		assertEquals("@blank:example.org", page.members[2].label)
	}

	@Test
	fun `fetches one bounded page across filtered chunks and reports hasMore`() {
		loginWithMembers(
			listOf(
				RoomMember("@left1:example.org", "Left 1", MembershipState.Leave),
				RoomMember("@left2:example.org", "Left 2", MembershipState.Leave),
				RoomMember("@a:example.org", "Alice", MembershipState.Join),
				RoomMember("@b:example.org", "Bob", MembershipState.Invite),
				RoomMember("@c:example.org", "Carol", MembershipState.Join),
			),
		)
		val page = client.prepareRoomMembers(room)!!.loadMembers(2)!!
		assertTrue(page.hasMore)
		assertEquals(listOf("@a:example.org", "@b:example.org"), page.members.map { it.userId })
		assertTrue(FakeMatrixSdkState.roomMembersChunkSizes.all { it <= 3 })
		assertEquals(1, FakeMatrixSdkState.roomMembersIteratorCloseCount)
	}

	@Test
	fun `scan budget exhaustion signals incomplete empty page only when entries remain`() {
		val inactive = List(12) { RoomMember("@left$it:example.org", null, MembershipState.Leave) }
		loginWithMembers(inactive + RoomMember("@late:example.org", "Late", MembershipState.Join))
		assertEquals(MemberPage(emptyList(), true), client.prepareRoomMembers(room)!!.loadMembers(2))

		FakeMatrixSdkState.roomMembersByRoom = mapOf(room to inactive)
		assertEquals(MemberPage(emptyList(), false), client.prepareRoomMembers(room)!!.loadMembers(2))
	}

	private fun runInFlightFetch(onEntered: (loader: Thread, release: CountDownLatch) -> Unit) {
		loginWithMembers(listOf(RoomMember("@alice:example.org", "Alice", MembershipState.Join)))
		val entered = CountDownLatch(1)
		val release = CountDownLatch(1)
		lateinit var delivery: Thread
		FakeMatrixSdkState.onRoomMembersContinuation = { continuation, iterator ->
			delivery = thread {
				release.await(5, TimeUnit.SECONDS)
				continuation.resume(iterator)
			}
			entered.countDown()
		}
		val prepared = client.prepareRoomMembers(room)!!
		var result: MemberPage? = MemberPage(emptyList())
		val loader = thread { result = prepared.loadMembers(10) }
		assertTrue(entered.await(5, TimeUnit.SECONDS))
		onEntered(loader, release)
		loader.join(5_000)
		delivery.join(5_000)
		assertNull(result)
		assertEquals(1, FakeMatrixSdkState.roomMembersIteratorCloseCount)
		assertEquals(1, FakeMatrixSdkState.roomCloseCount)
	}

	@Test
	fun `logout fences prepared handle before and during in-flight fetch`() {
		loginWithMembers(listOf(RoomMember("@alice:example.org", "Alice", MembershipState.Join)))
		val beforeLogout = client.prepareRoomMembers(room)!!
		client.logout()
		assertFalse(beforeLogout.isCurrent())
		assertNull(beforeLogout.loadMembers(10))
		assertEquals(0, FakeMatrixSdkState.roomMembersCallCount)
		runInFlightFetch { _, release ->
			client.logout()
			release.countDown()
		}
	}

	@Test
	fun `interruption abandons a late iterator`() {
		runInFlightFetch { loader, release ->
			loader.interrupt()
			loader.join(5_000)
			release.countDown()
		}
	}

	@Test
	fun `connector gates unauthorized sessions and default-off disables capability`() {
		val disabled: ReadOnlyConnector = DisabledMatrixConnector()
		assertFalse(disabled is ConnectorRoomMembers)
		loginWithMembers(listOf(RoomMember("@alice:example.org", "Alice", MembershipState.Join)))
		var snapshot = MatrixAuthSession.Snapshot(MatrixAuthState.READY, NONE)
		val auth = object : MatrixAuthSession {
			override fun getSnapshot() = snapshot
			override fun start() = Unit
			override fun submitHomeserver(homeserverUrl: String) = Unit
			override fun submitCredentials(username: String, password: String) = Unit
			override fun logout() = Unit
			override fun close() = Unit
		}
		val connector = MatrixRoomConnector(client, auth, client, client, SettableClock(AtomicLong(0L)))
		val prepared = connector.prepareRoomMembers(room)
		snapshot = MatrixAuthSession.Snapshot(MatrixAuthState.RECOVERABLE_ERROR, SESSION_EXPIRED)
		assertFalse(prepared!!.isCurrent())
		assertNull(prepared.loadMembers(10))
		assertNull(connector.prepareRoomMembers(room))

		var expiredSignals = 0
		client.setOnSessionExpiredListener { expiredSignals++ }
		FakeMatrixSdkState.roomMembersFailureToThrow =
			ClientException.MatrixApi(ErrorKind.Forbidden, "M_UNKNOWN_TOKEN", "expired", "expired")
		assertNull(client.prepareRoomMembers(room)!!.loadMembers(10))
		assertEquals(1, expiredSignals)
	}
}
