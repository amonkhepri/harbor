package org.briarproject.briar.matrix

import android.app.Application
import org.briarproject.briar.api.connector.ConnectorRoomSuccessor.Successor
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.NONE
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.Membership
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixRoomSuccessorReadTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()
	private val old = "!old:example.org"
	private val next = "!next:example.org"

	@After
	fun reset() {
		client.close()
		FakeMatrixSdkState.reset()
	}

	@Test
	fun readsSuccessorAndItsMembershipUntilTheSessionCloses() {
		assertEquals(NONE, client.login("https://matrix.example.org", "alice", "password"))
		val room = FakeRoomSpec(old, joinedMembersCount = 2uL)
		FakeMatrixSdkState.roomsToReturn = listOf(room)
		val prepared = client.prepareRoomSuccessor(old)!!
		assertNull(prepared.successor())

		FakeMatrixSdkState.successorRooms[old] = next
		assertEquals(Successor(next, joined = false), prepared.successor())
		FakeMatrixSdkState.roomsToReturn =
			listOf(room, FakeRoomSpec(next, membership = Membership.INVITED))
		assertEquals(Successor(next, joined = false), prepared.successor())
		FakeMatrixSdkState.roomsToReturn = listOf(room, FakeRoomSpec(next))
		assertEquals(Successor(next, joined = true), prepared.successor())

		client.close()
		assertEquals(false, prepared.isCurrent())
		assertNull(prepared.successor())
	}
}
