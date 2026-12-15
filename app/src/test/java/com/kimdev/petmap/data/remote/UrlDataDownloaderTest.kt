package com.kimdev.petmap.data.remote

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.InetSocketAddress

/**
 * [UrlDataDownloader] 의 HTTP 경로 (JDK 내장 서버로 로컬에서 응답).
 * 기기 테스트(PlaceDataUpdaterImplTest)는 file:// 만 쓰므로 상태 코드 분기는 여기서만 검증된다.
 *  - 200 → 본문, 404 → 없음(null / FileNotFoundException), 그 밖의 코드 → IOException
 *  - 크기 상한을 넘으면 IOException, 취소(인터럽트)되면 곧바로 멈춘다
 */
class UrlDataDownloaderTest {

    private lateinit var server: HttpServer
    private lateinit var base: String
    private lateinit var dir: File
    private val downloader = UrlDataDownloader()

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        respond("/manifest.json", 200, MANIFEST.toByteArray())
        respond("/data.gz", 200, PAYLOAD)
        respond("/missing", 404, "not found".toByteArray())
        respond("/broken", 500, "oops".toByteArray())
        respond("/moved", 304, ByteArray(0))
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
        dir = File.createTempFile("downloader", "").apply { delete(); mkdirs() }
    }

    @After
    fun tearDown() {
        server.stop(0)
        dir.deleteRecursively()
        Thread.interrupted() // 인터럽트 테스트가 남긴 플래그 정리
    }

    @Test
    fun fetchText_returnsBody() {
        assertEquals(MANIFEST, downloader.fetchText("$base/manifest.json", 1024))
    }

    @Test
    fun fetchText_notFound_isNull() {
        assertNull(downloader.fetchText("$base/missing", 1024))
    }

    @Test
    fun fetchText_serverError_throws() {
        val e = assertThrows(IOException::class.java) { downloader.fetchText("$base/broken", 1024) }
        assertTrue(e.message, e.message!!.contains("HTTP 500"))
    }

    @Test
    fun fetchText_nonOkWithoutBody_throws() {
        // 200 이 아닌 응답은 본문이 비어 있어도 "최신"(null)으로 읽히면 안 된다
        assertThrows(IOException::class.java) { downloader.fetchText("$base/moved", 1024) }
    }

    @Test
    fun fetchText_overLimit_throws() {
        assertThrows(IOException::class.java) { downloader.fetchText("$base/manifest.json", MANIFEST.length - 1) }
    }

    @Test
    fun fetchText_exactLimit_isAllowed() {
        assertEquals(MANIFEST, downloader.fetchText("$base/manifest.json", MANIFEST.toByteArray().size))
    }

    @Test
    fun download_writesFile() {
        val dest = File(dir, "data.gz")
        downloader.download("$base/data.gz", dest, PAYLOAD.size.toLong())
        assertArrayEquals(PAYLOAD, dest.readBytes())
    }

    @Test
    fun download_notFound_throwsFileNotFound() {
        val dest = File(dir, "data.gz")
        assertThrows(FileNotFoundException::class.java) { downloader.download("$base/missing", dest, 1024) }
        assertFalse(dest.exists())
    }

    @Test
    fun download_serverError_throws() {
        val e = assertThrows(IOException::class.java) { downloader.download("$base/broken", File(dir, "x"), 1024) }
        assertTrue(e.message, e.message!!.contains("HTTP 500"))
    }

    @Test
    fun download_overLimit_throws() {
        assertThrows(IOException::class.java) {
            downloader.download("$base/data.gz", File(dir, "data.gz"), PAYLOAD.size - 1L)
        }
    }

    @Test
    fun download_interrupted_stops() {
        Thread.currentThread().interrupt()
        assertThrows(InterruptedException::class.java) {
            downloader.download("$base/data.gz", File(dir, "data.gz"), PAYLOAD.size.toLong())
        }
    }

    @Test
    fun fileUrl_missingTarget_isNull() {
        assertNull(downloader.fetchText("file://${File(dir, "nope.json").path}", 1024))
    }

    private fun respond(path: String, code: Int, body: ByteArray) {
        server.createContext(path) { exchange ->
            // 304 처럼 본문이 없는 코드는 길이 -1 로 보내야 한다
            exchange.sendResponseHeaders(code, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) exchange.responseBody.use { it.write(body) }
            exchange.close()
        }
    }

    private companion object {
        const val MANIFEST = """{"dataDate":"2099-01-01","file":"데이터.gz"}"""
        // 버퍼(64KB) 여러 번에 걸쳐 읽히는 크기
        val PAYLOAD = ByteArray(200_000) { (it % 251).toByte() }
    }
}
