package org.briarproject.briar.android.matrix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MatrixUriIdentifierTest {
	@Test fun decodesTargetsOnceAndIgnoresRoutingHints() {
		assertEquals("#café:example.org", matrixUriIdentifier("matrix:r/caf%C3%A9%3Aexample.org"))
		assertEquals("@a+b/c:example.org:8448", matrixUriIdentifier("MATRIX:u/a+b%2Fc:example.org:8448"))
		assertEquals(
			"!abc:example.org",
			matrixUriIdentifier("matrix:roomid/abc:example.org?via=one.test&via=two.test"),
		)
		assertEquals("#a%2Fb:example.org", matrixUriIdentifier("matrix:r/a%252Fb:example.org"))
	}

	@Test fun preservesLeadingHashInAliasLocalpart() {
		assertEquals("##abc:example.org", matrixUriIdentifier("matrix:r/%23abc:example.org"))
		assertEquals("##linux:example.org", matrixUriIdentifier("matrix:r/%23linux%3Aexample.org"))
	}

	@Test fun rejectsEventsUnknownTypesAndUnsafeTargets() {
		for (uri in listOf(
			"matrix:e/abc:example.org",
			"matrix:unknown/abc:example.org",
			"matrix://r/abc:example.org",
			"matrix:r/abc:example.org/e/msg",
			"matrix:roomid/abc:example.org%2Fe%2Fmsg",
			"matrix:u/abc:example.org#fragment",
			"matrix:u/%40abc:example.org",
			"matrix:r/abc",
			"matrix:u/:example.org",
			"matrix:u/a%0Ab:example.org",
			"matrix:r/a\u0000b:example.org",
			"matrix:roomid/a%E2%80%AEb:example.org",
			"matrix:u/a%FF:example.org",
			"matrix:r/abc:example.org%2",
		)) {
			assertNull(uri, matrixUriIdentifier(uri))
		}
	}

	@Test fun matrixToEventLinkStillResolvesToItsRoom() {
		val link = "https://matrix.to/#/%21abc%3Aexample.org/%24msg?via=one.test"
		assertNull(matrixUriIdentifier(link))
		assertEquals("!abc:example.org", matrixToIdentifier(link))
	}
}
