package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.recyclerview.widget.RecyclerView
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorConversationActivityScrollTest {
	@Test
	fun draggingDismissesKeyboardButProgrammaticScrollingDoesNot() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val compose = ConnectorComposeText(activity)
		ConnectorConversationActivity::class.java.getDeclaredField("composeText").apply {
			isAccessible = true
			set(activity, compose)
		}
		val recyclerView = RecyclerView(activity)
		activity.registerTimelineScrollListener(recyclerView)
		val input = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
		val shadowInput = shadowOf(input)
		input.showSoftInput(compose, 0)
		assertTrue(shadowInput.isSoftInputVisible)

		recyclerView.scrollToPosition(0)
		dispatchState(recyclerView, RecyclerView.SCROLL_STATE_SETTLING)
		dispatchState(recyclerView, RecyclerView.SCROLL_STATE_IDLE)
		assertTrue(shadowInput.isSoftInputVisible)

		dispatchState(recyclerView, RecyclerView.SCROLL_STATE_DRAGGING)
		assertFalse(shadowInput.isSoftInputVisible)
	}

	private fun dispatchState(recyclerView: RecyclerView, state: Int) {
		RecyclerView::class.java.getDeclaredMethod(
			"dispatchOnScrollStateChanged",
			Int::class.javaPrimitiveType,
		)
			.apply { isAccessible = true }
			.invoke(recyclerView, state)
	}
}
