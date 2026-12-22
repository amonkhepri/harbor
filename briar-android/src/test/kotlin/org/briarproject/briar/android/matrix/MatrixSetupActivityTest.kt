package org.briarproject.briar.android.matrix

import android.app.Application
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.briarproject.briar.R
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixAuthSession.Snapshot
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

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

	@Test fun signInHomeserverShowsDiscoveredHostBesideCredentialsAndClearsOnBackNavigation() {
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		val layout = LayoutInflater.from(app).inflate(R.layout.activity_matrix_setup, null)
		val homeserverInput = layout.findViewById<EditText>(R.id.matrixHomeserver)
		val signInHomeserver = layout.findViewById<TextView>(R.id.matrixSignInHomeserver)
		val username = layout.findViewById<EditText>(R.id.matrixUsername)
		assertEquals(View.GONE, signInHomeserver.visibility)
		val container = signInHomeserver.parent as ViewGroup
		assertEquals(container.indexOfChild(username) - 1, container.indexOfChild(signInHomeserver))

		val typedDomain = "chat.example.org"
		val discoveredEndpoint = "https://matrix.hosted.example:8448/"
		homeserverInput.setText(typedDomain)

		val session = object : MatrixAuthSession {
			var current = Snapshot(MatrixAuthState.CLOSED, RecoverableErrorDetail.NONE)
			override fun getSnapshot() = current
			override fun start() {
				current = Snapshot(MatrixAuthState.HOMESERVER_ENTRY, RecoverableErrorDetail.NONE)
			}
			override fun submitHomeserver(homeserverUrl: String) {
				assertEquals(typedDomain, homeserverUrl)
				current = Snapshot(
					MatrixAuthState.CREDENTIAL_ENTRY,
					RecoverableErrorDetail.NONE,
					discoveredEndpoint,
				)
			}
			override fun submitCredentials(username: String, password: String) = Unit
			override fun logout() = Unit
			override fun close() = Unit
		}
		val direct = Executor { it.run() }
		val model = MatrixSetupViewModel(session, direct, enabled = true, mainExecutor = direct)

		model.start()
		shadowOf(Looper.getMainLooper()).idle()
		renderSignInHomeserver(signInHomeserver, model.state.value?.snapshot)
		assertEquals(View.GONE, signInHomeserver.visibility)
		assertEquals("", signInHomeserver.text.toString())

		model.submitHomeserver(homeserverInput.text.toString())
		shadowOf(Looper.getMainLooper()).idle()
		val credentialSnapshot = requireNotNull(model.state.value?.snapshot)
		renderSignInHomeserver(signInHomeserver, credentialSnapshot)
		assertEquals(View.VISIBLE, signInHomeserver.visibility)
		assertEquals("Signing in to matrix.hosted.example:8448", signInHomeserver.text.toString())
		assertFalse(signInHomeserver.text.toString().contains(typedDomain))

		for (detail in listOf(
			RecoverableErrorDetail.INVALID_CREDENTIALS,
			RecoverableErrorDetail.RATE_LIMITED,
			RecoverableErrorDetail.SESSION_EXPIRED,
		)) {
			renderSignInHomeserver(
				signInHomeserver,
				credentialSnapshot.copy(
					authState = MatrixAuthState.RECOVERABLE_ERROR,
					errorDetail = detail,
				),
			)
			assertEquals(View.VISIBLE, signInHomeserver.visibility)
			assertEquals("Signing in to matrix.hosted.example:8448", signInHomeserver.text.toString())
		}

		for (backSnapshot in listOf(
			Snapshot(MatrixAuthState.HOMESERVER_ENTRY, RecoverableErrorDetail.NONE),
			Snapshot(MatrixAuthState.HOMESERVER_ENTRY, RecoverableErrorDetail.NONE, discoveredEndpoint),
			Snapshot(
				MatrixAuthState.RECOVERABLE_ERROR,
				RecoverableErrorDetail.HOMESERVER_DISCOVERY_FAILED,
			),
			credentialSnapshot.copy(authState = MatrixAuthState.READY),
			credentialSnapshot.copy(authState = MatrixAuthState.CLOSED),
			null,
		)) {
			renderSignInHomeserver(signInHomeserver, backSnapshot)
			assertEquals(View.GONE, signInHomeserver.visibility)
			assertEquals("", signInHomeserver.text.toString())
			renderSignInHomeserver(signInHomeserver, credentialSnapshot)
		}
	}

	@Test fun signInHomeserverHostNormalizesValidEndpointsAndRejectsUnsafeValues() {
		assertEquals(
			"matrix.hosted.example",
			extractHomeserverHost("https://matrix.hosted.example:443/"),
		)
		assertEquals(
			"matrix.hosted.example",
			extractHomeserverHost("http://matrix.hosted.example:80/"),
		)
		assertEquals(
			"matrix.hosted.example:8448",
			extractHomeserverHost("https://matrix.hosted.example:8448/"),
		)
		assertEquals(
			"matrix.hosted.example:443",
			extractHomeserverHost("http://matrix.hosted.example:443"),
		)
		assertEquals("127.0.0.1:8008", extractHomeserverHost("http://127.0.0.1:8008"))
		assertEquals("[::1]:8448", extractHomeserverHost("https://[::1]:8448/"))
		assertEquals(
			"matrix.hosted.example",
			extractHomeserverHost("https://user:secret@Matrix.Hosted.Example/path?k=v#frag"),
		)
		assertEquals("matrix.hosted.example", extractHomeserverHost("matrix.hosted.example"))
		assertEquals("matrix.hosted.example:8448", extractHomeserverHost("matrix.hosted.example:8448"))

		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		val layout = LayoutInflater.from(app).inflate(R.layout.activity_matrix_setup, null)
		val signInHomeserver = layout.findViewById<TextView>(R.id.matrixSignInHomeserver)
		for (unsafe in listOf(
			null,
			" ",
			"ftp://matrix.hosted.example",
			"javascript:alert(1)",
			"mailto:alice@example.org",
			"https://",
			"https://matrix.hosted.example:70000",
			"https://evil\u202e.example.org",
			"https://evil\u200b.example.org",
		)) {
			assertNull(extractHomeserverHost(unsafe))
			renderSignInHomeserver(
				signInHomeserver,
				Snapshot(MatrixAuthState.CREDENTIAL_ENTRY, RecoverableErrorDetail.NONE, unsafe),
			)
			assertEquals(View.GONE, signInHomeserver.visibility)
			assertEquals("", signInHomeserver.text.toString())
		}
	}
}
