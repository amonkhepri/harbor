package org.briarproject.briar.android.matrix

import android.app.Application
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import org.briarproject.briar.R
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixAuthSession.Snapshot
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixSetupActivityTest {
	@Test fun rateLimitMessageExplainsWait() {
		val app = RuntimeEnvironment.getApplication()
		assertEquals(
			"Homeserver rate limit reached. Please wait before retrying.",
			app.getString(rateLimitMessage()),
		)
	}

	@Test fun homeserverLineTracksReadySnapshotAndClearsStaleText() {
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		val layout = LayoutInflater.from(app).inflate(R.layout.activity_matrix_setup, null)
		val line = layout.findViewById<TextView>(R.id.matrixConnectedHomeserver)
		assertEquals(View.GONE, line.visibility)
		val ready = Snapshot(MatrixAuthState.READY, RecoverableErrorDetail.NONE, "https://example.org")
		renderConnectedHomeserver(line, ready)
		assertEquals(View.VISIBLE, line.visibility)
		assertEquals("Homeserver: https://example.org", line.text.toString())
		for (snapshot in listOf(
			ready.copy(authState = MatrixAuthState.CLOSED),
			ready.copy(homeserverUrl = null),
			null,
		)) {
			renderConnectedHomeserver(line, snapshot)
			assertEquals(View.GONE, line.visibility)
			assertEquals("", line.text.toString())
			renderConnectedHomeserver(line, ready)
		}
	}
}
