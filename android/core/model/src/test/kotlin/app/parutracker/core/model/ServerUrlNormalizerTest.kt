package app.parutracker.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerUrlNormalizerTest {
    @Test
    fun `adds https and removes default port and trailing slash`() {
        assertEquals(
            ServerUrlResult.Valid("https://tracker.example.com", insecure = false),
            ServerUrlNormalizer.normalize(" TRACKER.example.com:443/ "),
        )
    }

    @Test
    fun `preserves a deployment path`() {
        assertEquals(
            ServerUrlResult.Valid(
                "https://example.com/paru",
                insecure = false,
            ),
            ServerUrlNormalizer.normalize("https://example.com/paru/"),
        )
    }

    @Test
    fun `rejects http unless explicitly allowed`() {
        assertEquals(
            ServerUrlResult.Invalid(ServerUrlError.INSECURE_NOT_ALLOWED),
            ServerUrlNormalizer.normalize("http://tracker.local"),
        )
        assertEquals(
            ServerUrlResult.Valid("http://tracker.local", insecure = true),
            ServerUrlNormalizer.normalize("http://tracker.local", allowInsecureHttp = true),
        )
    }

    @Test
    fun `rejects credentials query and unsupported schemes`() {
        assertEquals(
            ServerUrlResult.Invalid(ServerUrlError.CREDENTIALS_NOT_ALLOWED),
            ServerUrlNormalizer.normalize("https://user:secret@example.com"),
        )
        assertEquals(
            ServerUrlResult.Invalid(ServerUrlError.QUERY_NOT_ALLOWED),
            ServerUrlNormalizer.normalize("https://example.com?token=secret"),
        )
        assertEquals(
            ServerUrlResult.Invalid(ServerUrlError.UNSUPPORTED_SCHEME),
            ServerUrlNormalizer.normalize("ftp://example.com"),
        )
    }

    @Test
    fun `invalid host does not throw`() {
        assertTrue(ServerUrlNormalizer.normalize("https://") is ServerUrlResult.Invalid)
        assertTrue(
            ServerUrlNormalizer.normalize("https://example.com:65536") is ServerUrlResult.Invalid,
        )
    }
}
