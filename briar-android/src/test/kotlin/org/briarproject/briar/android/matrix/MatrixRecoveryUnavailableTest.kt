package org.briarproject.briar.android.matrix

import android.app.Application
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import org.briarproject.briar.R
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixAuthSession.Snapshot
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.api.matrix.MatrixDeviceTrustState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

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
}
