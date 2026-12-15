package com.anadcurukovic.berylux.api.web

import jakarta.servlet.FilterChain
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A body sent without a length, as chunked uploads are, is counted while it's read. */
class BodySizeLimitTest {
    private fun withoutLength(bytes: Int, method: String = "POST", path: String = "/auth/register") =
        object : MockHttpServletRequest(method, path) {
            override fun getContentLengthLong() = -1L
        }.apply { setContent(ByteArray(bytes) { 'x'.code.toByte() }) }

    private fun readAll(
        bytes: Int,
        method: String = "POST",
        path: String = "/auth/register",
        read: (jakarta.servlet.ServletRequest) -> Int,
    ): Int {
        var total = 0
        val chain = FilterChain { request, _ -> total = read(request) }
        BodySizeLimit().doFilter(withoutLength(bytes, method, path), MockHttpServletResponse(), chain)
        return total
    }

    @Test
    fun `a body without a length is read up to the limit`() {
        assertEquals(8 * 1024, readAll(8 * 1024) { it.inputStream.readAllBytes().size })
        assertEquals(8 * 1024, readAll(8 * 1024) { it.reader.readText().length })
    }

    @Test
    fun `a body without a length stops one byte past the limit`() {
        assertFailsWith<BodyTooLargeException> { readAll(8 * 1024 + 1) { it.inputStream.readAllBytes().size } }
        assertFailsWith<BodyTooLargeException> { readAll(8 * 1024 + 1) { it.reader.readText().length } }
    }

    @Test
    fun `only a push to exactly sync gets 64 KiB`() {
        assertEquals(64 * 1024L, BodySizeLimit.limitFor(MockHttpServletRequest("POST", "/sync")))
        for ((method, path) in listOf("GET" to "/sync", "POST" to "/sync/", "POST" to "/SYNC", "POST" to "/sync;x")) {
            assertEquals(8 * 1024L, BodySizeLimit.limitFor(MockHttpServletRequest(method, path)), "$method $path")
        }
    }

    @Test
    fun `a push without a length is read up to 64 KiB and no further`() {
        assertEquals(64 * 1024, readAll(64 * 1024, path = "/sync") { it.inputStream.readAllBytes().size })
        assertFailsWith<BodyTooLargeException> {
            readAll(64 * 1024 + 1, path = "/sync") { it.inputStream.readAllBytes().size }
        }
        // Any other path keeps 8 KiB, with or without a length.
        assertFailsWith<BodyTooLargeException> {
            readAll(8 * 1024 + 1, path = "/sync/") { it.inputStream.readAllBytes().size }
        }
        val withLength = MockHttpServletRequest("POST", "/SYNC").apply { setContent(ByteArray(8 * 1024 + 1)) }
        val response = MockHttpServletResponse()
        BodySizeLimit().doFilter(withLength, response) { _, _ -> error("the body went through") }
        assertEquals(413, response.status)
    }
}
