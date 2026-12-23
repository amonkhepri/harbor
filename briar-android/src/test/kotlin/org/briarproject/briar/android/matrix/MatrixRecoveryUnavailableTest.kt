package org.briarproject.briar.android.matrix

import android.app.Application
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixAuthSession.Snapshot
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.api.matrix.MatrixDeviceTrustState
import org.briarproject.briar.api.matrix.MatrixVerificationEmoji
import org.briarproject.briar.api.matrix.MatrixVerificationState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import org.robolectric.util.ReflectionHelpers.callInstanceMethod
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixRecoveryUnavailableTest {
	@Test fun explanationAppearsForBothTrustStatesOnlyWhenReady() {
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		val layout = LayoutInflater.from(app).inflate(R.layout.activity_matrix_setup, null)
		val notice = layout.findViewById<TextView>(R.id.matrixRecoveryUnavailable)
		assertEquals(View.GONE, notice.visibility)
		val snapshot = Snapshot(MatrixAuthState.READY, RecoverableErrorDetail.NONE, "https://example.org")
		for (trust in listOf(MatrixDeviceTrustState.UNVERIFIED, MatrixDeviceTrustState.VERIFIED)) {
			renderRecoveryUnavailable(
				notice,
				MatrixSetupState(snapshot = snapshot, deviceTrustState = trust),
			)
			assertEquals(View.VISIBLE, notice.visibility)
			assertEquals(app.getString(R.string.matrix_recovery_unavailable), notice.text.toString())
		}
		renderRecoveryUnavailable(
			notice,
			MatrixSetupState(snapshot = snapshot.copy(authState = MatrixAuthState.CLOSED)),
		)
		assertEquals(View.GONE, notice.visibility)
	}

	@Test fun verificationEmojiAreNumberedLinesInAPoliteLiveRegion() {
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
		val data = activity.findViewById<TextView>(R.id.matrixVerificationData)
		assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, data.accessibilityLiveRegion)

		val snapshot = Snapshot(MatrixAuthState.READY, RecoverableErrorDetail.NONE)
		fun render(verification: MatrixVerificationState) = callInstanceMethod<Unit>(
			activity,
			"render",
			from(
				MatrixSetupState::class.java,
				MatrixSetupState(snapshot = snapshot, verificationState = verification),
			),
		)
		fun visibility(id: Int) = activity.findViewById<View>(id).visibility
		var textWrites = 0
		data.addTextChangedListener(object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
			override fun afterTextChanged(s: Editable?) {
				textWrites++
			}
		})
		fun renderTwiceAndCheckOneWrite(verification: MatrixVerificationState) {
			val before = textWrites
			render(verification)
			render(verification)
			assertEquals(before + 1, textWrites)
		}

		val emojis = listOf(
			MatrixVerificationEmoji("\uD83D\uDC36", "Dog"),
			MatrixVerificationEmoji("\uD83D\uDC31", "Cat"),
		)
		renderTwiceAndCheckOneWrite(MatrixVerificationState.Requesting)
		// AwaitingPeer shows the same waiting message, so it must not be written again.
		render(MatrixVerificationState.AwaitingPeer)
		assertEquals(1, textWrites)
		renderTwiceAndCheckOneWrite(MatrixVerificationState.Comparing(emojis))
		assertEquals("1. \uD83D\uDC36 Dog\n2. \uD83D\uDC31 Cat", data.text.toString())
		assertEquals(View.VISIBLE, data.visibility)
		assertEquals(View.VISIBLE, visibility(R.id.matrixVerificationActions))
		assertEquals(View.VISIBLE, visibility(R.id.matrixCancelVerification))
		assertEquals(View.GONE, visibility(R.id.matrixVerifyDevice))

		for ((verification, message, retry) in listOf(
			Triple(MatrixVerificationState.Verified, R.string.matrix_verification_success, false),
			Triple(MatrixVerificationState.Cancelled, R.string.matrix_verification_cancelled, true),
			Triple(MatrixVerificationState.Failed, R.string.matrix_verification_failed, true),
			Triple(MatrixVerificationState.TimedOut, R.string.matrix_verification_timed_out, true),
		)) {
			renderTwiceAndCheckOneWrite(verification)
			assertEquals(app.getString(message), data.text.toString())
			assertEquals(View.VISIBLE, data.visibility)
			assertEquals(View.GONE, visibility(R.id.matrixVerificationActions))
			assertEquals(View.GONE, visibility(R.id.matrixCancelVerification))
			assertEquals(
				if (retry) View.VISIBLE else View.GONE,
				visibility(R.id.matrixVerifyDevice),
			)
		}
	}
}
