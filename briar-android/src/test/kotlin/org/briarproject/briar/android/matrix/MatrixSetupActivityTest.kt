package org.briarproject.briar.android.matrix

import android.app.Application
import android.content.ClipDescription
import android.content.ClipboardManager
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.TextView
import org.briarproject.briar.R
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixAuthSession.Snapshot
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

	@Test fun copiesFullSensitiveMatrixIdAndRemovesActionOnSignOut() {
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		val layout = LayoutInflater.from(app).inflate(R.layout.activity_matrix_setup, null)
		val account = layout.findViewById<TextView>(R.id.matrixAccount)
		val copyId = layout.findViewById<Button>(R.id.matrixCopyId)
		assertEquals(View.GONE, copyId.visibility)
		val id = "@alice.test:example.org:8448"
		val ready = Snapshot(MatrixAuthState.READY, RecoverableErrorDetail.NONE, userId = id)
		renderAccount(account, copyId, ready)
		assertEquals(View.VISIBLE, copyId.visibility)
		copyId.performClick()
		val clipboard = app.getSystemService(ClipboardManager::class.java)!!
		val clip = requireNotNull(clipboard.primaryClip)
		assertEquals(1, clip.itemCount)
		assertEquals(id, clip.getItemAt(0).text.toString())
		assertTrue(clip.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))

		renderAccount(account, copyId, ready.copy(authState = MatrixAuthState.HOMESERVER_ENTRY))
		assertEquals(View.GONE, copyId.visibility)
		assertFalse(copyId.performClick())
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
