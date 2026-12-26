package org.briarproject.briar.android.matrix

import android.app.Application
import android.content.Intent
import android.view.View
import android.widget.Button
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import org.robolectric.util.ReflectionHelpers.callInstanceMethod
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixShareOwnLinkTest {
	@Test fun encodesUserIdsAndRejectsMalformedOrUnsafeValues() {
		val prefix = "https://matrix.to/#/"
		for ((userId, encoded) in listOf(
			"@alice:example.org" to "%40alice%3Aexample.org",
			" @alice+1/2=3.test:example.org:8448 " to "%40alice%2B1%2F2%3D3.test%3Aexample.org%3A8448",
			"@alice:[2001:db8::1]:8448" to "%40alice%3A%5B2001%3Adb8%3A%3A1%5D%3A8448",
		)) {
			val link = ownMatrixLink(userId)
			assertEquals(prefix + encoded, link)
			assertEquals(userId.trim(), matrixToIdentifier(link!!))
		}
		for (invalid in listOf(null, "", "alice:example.org", "@ali ce:example.org", "@a\u202e:b")) {
			assertNull(ownMatrixLink(invalid))
		}
	}

	@Test fun sharesEncodedLinkHandlesMissingChooserHidesOnSignOutAndLogsNothing() {
		ShadowLog.clear()
		val userId = "@alice+1/2=3.test:example.org:8448"
		val expectedLink = "https://matrix.to/#/%40alice%2B1%2F2%3D3.test%3Aexample.org%3A8448"
		val activity = setupActivity()
		val shareLink = activity.findViewById<Button>(R.id.matrixShareLink)
		assertEquals(View.GONE, shareLink.visibility)
		assertEquals(activity.getString(R.string.matrix_share_link), shareLink.text.toString())

		val ready = Snapshot(MatrixAuthState.READY, RecoverableErrorDetail.NONE, userId = userId)
		render(activity, ready)
		assertEquals(View.VISIBLE, shareLink.visibility)
		assertTrue(shareLink.performClick())

		val chooser = shadowOf(activity).nextStartedActivity
		assertEquals(Intent.ACTION_CHOOSER, chooser.action)
		val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
		assertEquals(Intent.ACTION_SEND, send.action)
		assertEquals("text/plain", send.type)
		assertEquals(setOf(Intent.EXTRA_TEXT), send.extras!!.keySet())
		assertEquals(expectedLink, send.getStringExtra(Intent.EXTRA_TEXT))

		shadowOf(RuntimeEnvironment.getApplication()).checkActivities(true)
		assertTrue(shareLink.performClick())
		assertNull(shadowOf(activity).nextStartedActivity)
		assertEquals(
			activity.getString(R.string.error_start_activity),
			ShadowToast.getTextOfLatestToast(),
		)

		val hiddenStates = MatrixAuthState.values().filter { it != MatrixAuthState.READY }
			.map { ready.copy(authState = it) } +
			listOf(ready.copy(userId = null), ready.copy(userId = "bad"), null)
		for (snapshot in hiddenStates) {
			render(activity, snapshot)
			assertEquals(View.GONE, shareLink.visibility)
			assertFalse(shareLink.performClick())
			assertNull(shadowOf(activity).nextStartedActivity)
			render(activity, ready)
		}

		val logs = ShadowLog.getLogs().joinToString("\n") { "${it.tag} ${it.msg} ${it.throwable}" }
		for (marker in listOf(userId, expectedLink, "matrix.to", "alice+1/2=3")) {
			assertFalse(logs.contains(marker, ignoreCase = true))
		}
	}

	private fun setupActivity(): MatrixSetupActivity {
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(MatrixSetupActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val session = Proxy.newProxyInstance(
			MatrixAuthSession::class.java.classLoader,
			arrayOf(MatrixAuthSession::class.java),
		) { _, _, _ -> null } as MatrixAuthSession
		activity.bindSetupUi(MatrixSetupViewModel(session, { it.run() }, enabled = true))
		return activity
	}

	private fun render(activity: MatrixSetupActivity, snapshot: Snapshot?) = callInstanceMethod<Unit>(
		activity,
		"render",
		from(MatrixSetupState::class.java, MatrixSetupState(snapshot = snapshot)),
	)
}
