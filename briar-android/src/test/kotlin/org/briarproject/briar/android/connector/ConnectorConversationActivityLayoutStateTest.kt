package org.briarproject.briar.android.connector

import android.app.Application
import android.os.Parcel
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import org.briarproject.briar.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ConnectorConversationActivityLayoutStateTest {

	private class FakeParcelable : Parcelable {
		override fun describeContents(): Int = 0
		override fun writeToParcel(dest: Parcel, flags: Int) {}
	}

	@Test
	fun prefersUnconsumedRestoredStateOverCurrentLayoutManagerState() {
		val pendingRestoreState = FakeParcelable()
		val currentLayoutManagerState = FakeParcelable()

		val result = layoutManagerStateToSave(pendingRestoreState, currentLayoutManagerState)

		assertSame(pendingRestoreState, result)
	}

	@Test
	fun fallsBackToCurrentLayoutManagerStateOncePendingStateIsConsumed() {
		val currentLayoutManagerState = FakeParcelable()

		val result = layoutManagerStateToSave(null, currentLayoutManagerState)

		assertSame(currentLayoutManagerState, result)
	}

	@Test
	fun hidesJumpToLatestWhenListIsEmpty() {
		assertFalse(shouldShowJumpToLatest(lastVisibleItemPosition = -1, itemCount = 0))
		assertFalse(shouldShowJumpToLatest(lastVisibleItemPosition = 0, itemCount = 0))
		assertFalse(shouldShowJumpToLatest(lastVisibleItemPosition = -1, itemCount = -1))
	}

	@Test
	fun hidesJumpToLatestBeforeInitialLayout() {
		assertFalse(shouldShowJumpToLatest(lastVisibleItemPosition = -1, itemCount = 10))
	}

	@Test
	fun hidesJumpToLatestWhenAtBottomOfConversation() {
		assertFalse(shouldShowJumpToLatest(lastVisibleItemPosition = 0, itemCount = 1))
		assertFalse(shouldShowJumpToLatest(lastVisibleItemPosition = 9, itemCount = 10))
		assertFalse(shouldShowJumpToLatest(lastVisibleItemPosition = 49, itemCount = 50))
		assertFalse(shouldShowJumpToLatest(lastVisibleItemPosition = 50, itemCount = 50))
	}

	@Test
	fun showsJumpToLatestWhenLastItemIsNotVisible() {
		assertTrue(shouldShowJumpToLatest(lastVisibleItemPosition = 0, itemCount = 2))
		assertTrue(shouldShowJumpToLatest(lastVisibleItemPosition = 8, itemCount = 10))
		assertTrue(shouldShowJumpToLatest(lastVisibleItemPosition = 25, itemCount = 50))
	}

	@Test
	fun findMatchCountIsAPoliteLiveRegion() {
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		val layout = LayoutInflater.from(app)
			.inflate(R.layout.activity_connector_conversation, null)

		val count = layout.findViewById<TextView>(R.id.connectorConversationFindCount)

		assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, count.accessibilityLiveRegion)
	}
}
