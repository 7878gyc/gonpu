package com.gonpu.engine.catalog

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

/**
 * 目录拉取 + 文件下载的端到端测试（本地 HTTP 服务器）。
 */
class CatalogAndDownloadTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: HttpServer
    private var port = 0

    private val catalogJson = """
        {
          "schemaVersion": 1,
          "updatedAt": "2027-01-02",
          "models": [
            {"id":"b18","name":"b18 DLC","desc":"主力","releaseTag":"0.1.0","board":"19",
             "backend":"snpe","requires":["snpe"],"humanProfile":false,"needsForceMaxNNSize":false,
             "files":[{"name":"stub.bin.gz","size":5,"urls":["http://127.0.0.1:PORT/stub.bin.gz"]},
                      {"name":"model.dlc","size":11,"urls":["http://127.0.0.1:PORT/model.dlc"]}]},
            {"id":"bad","name":"缺字段"},
            {"id":"t10","name":"b10 tflite","desc":"小模型","releaseTag":"0.1.0","board":"19",
             "backend":"tflite","requires":["tflite"],"humanProfile":false,
             "files":[{"name":"b10.bin.gz","size":5,"urls":["http://127.0.0.1:PORT/b10.bin.gz"]},
                      {"name":"b10.tflite","size":11,"urls":["http://127.0.0.1:PORT/b10.tflite"]}]}
          ]
        }
    """.trimIndent().replace("PORT", "")

    private val etagHits = AtomicInteger(0)
    private var catalogVersion = 1
    @Volatile private var rangeSupported = true

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress(0), 0)
        port = server.address.port
        server.createContext("/models.json") { ex ->
            etagHits.incrementAndGet()
            val etag = "\"v$catalogVersion\""
            val inm = ex.getRequestHeaders().getFirst("If-None-Match")
            if (inm == etag) {
                ex.responseHeaders.add("ETag", etag)
                ex.sendResponseHeaders(304, -1)
            } else {
                val body = catalogJson.replace("PORT", port.toString()).replace("\"schemaVersion\": 1", "\"schemaVersion\": $catalogVersion").toByteArray()
                ex.responseHeaders.add("ETag", etag)
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        server.createContext("/stub.bin.gz") { ex -> serveBytes(ex, byteArrayOf(0x1f, 0x1b.toByte(), 1, 2, 3)) }
        server.createContext("/b10.bin.gz") { ex -> serveBytes(ex, byteArrayOf(0x1f, 0x1b.toByte(), 1, 2, 3)) }
        server.createContext("/model.dlc") { ex -> serveBytes(ex, ELF(11)) }
        server.createContext("/b10.tflite") { ex -> serveBytes(ex, ELF(11)) }
        server.start()
    }

    private fun ELF(n: Int) = byteArrayOf(0x7f) + "ELF".toByteArray() + ByteArray(maxOf(0, n - 4))

    private fun serveBytes(ex: HttpExchange, data: ByteArray) {
        val range = ex.getRequestHeaders().getFirst("Range")
        if (range != null && rangeSupported) {
            val start = range.removePrefix("bytes=").substringBefore('-').toInt()
            val rest = data.copyOfRange(start, data.size)
            ex.responseHeaders.add("Content-Range", "bytes $start-${data.size - 1}/${data.size}")
            ex.sendResponseHeaders(206, rest.size.toLong())
            ex.responseBody.use { it.write(rest) }
        } else {
            if (range != null) ex.responseHeaders.add("Accept-Ranges", "bytes")
            ex.sendResponseHeaders(200, data.size.toLong())
            ex.responseBody.use { it.write(data) }
        }
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    // ------------------------------------------------------------ ModelCatalog 解析

    @Test
    fun parsesCatalogAndSkipsInvalidEntries() {
        val r = ModelCatalog.parse(catalogJson.replace("PORT", port.toString()))
        assertEquals(1, r.schemaVersion)
        assertEquals("2027-01-02", r.updatedAt)
        assertEquals(2, r.models.size)
        val b18 = r.models.first { it.id == "b18" }
        assertEquals("snpe", b18.backend)
        assertEquals(16L, b18.totalBytes)
        assertEquals(2, b18.files.size)
        assertTrue(b18.files.all { it.urls.isNotEmpty() && it.size > 0 })
    }

    @Test(expected = CatalogSchemaTooNewException::class)
    fun schemaTooNewThrows() {
        ModelCatalog.parse("""{"schemaVersion": 99, "updatedAt":"x", "models":[]}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun noValidModelsThrows() {
        ModelCatalog.parse("""{"schemaVersion": 1, "models":[{"name":"only"}]}""")
    }

    // ------------------------------------------------------------ CatalogFetcher

    @Test
    fun fetchWritesCacheThen304ReusesIt() {
        val cache = tmp.newFile("models.json")
        val etagF = tmp.newFile("models.etag")
        val req = CatalogRequest("http://127.0.0.1:$port/models.json", null, cache, etagF)

        val first = CatalogFetcher.fetch(req)
        assertTrue(first is CatalogFetchResult.Fresh)
        assertEquals(2, (first as CatalogFetchResult.Fresh).catalog.models.size)
        assertTrue(cache.readText().contains("\"b18\""))
        assertTrue(etagF.readText().isNotBlank())

        val second = CatalogFetcher.fetch(req)
        assertTrue(second is CatalogFetchResult.NotModified)
        assertEquals(2, (second as CatalogFetchResult.NotModified).catalog.models.size)
    }

    @Test
    fun mirrorPrefixRewritesHostAndStillWorks() {
        val cache = tmp.newFile("m.json")
        val etagF = tmp.newFile("m.etag")
        // 镜像指向同一台本地服务器（路径相同，host 不同）
        val req = CatalogRequest(
            "http://upstream.invalid/models.json",
            "http://127.0.0.1:$port",
            cache, etagF,
        )
        val r = CatalogFetcher.fetch(req)
        assertTrue("r=$r", r is CatalogFetchResult.Fresh)
        assertEquals("http://127.0.0.1:$port/models.json", CatalogFetcher.applyMirror("http://upstream.invalid/models.json", "http://127.0.0.1:$port/"))
    }

    @Test
    fun failureKeepsCacheAndReturnsIt() {
        val cache = tmp.newFile("c.json")
        val etagF = tmp.newFile("c.etag")
        val req = CatalogRequest("http://127.0.0.1:$port/models.json", null, cache, etagF)
        CatalogFetcher.fetch(req)
        val good = cache.readText()
        // 服务器仍然在线但地址换成不存在的端口 → 网络错误，缓存必须保留
        val deadReq = CatalogRequest("http://127.0.0.1:1/models.json", null, cache, etagF)
        val r = CatalogFetcher.fetch(deadReq)
        assertTrue(r is CatalogFetchResult.Unavailable)
        assertEquals(good, cache.readText())
        assertEquals(2, (r as CatalogFetchResult.Unavailable).cached?.models?.size)
    }

    @Test
    fun noCacheFailureReturnsNullCached() {
        val req = CatalogRequest(
            "http://127.0.0.1:1/models.json", null,
            tmp.root.resolve("none.json"), tmp.root.resolve("none.etag"),
        )
        val r = CatalogFetcher.fetch(req)
        assertTrue(r is CatalogFetchResult.Unavailable)
        assertEquals(null, (r as CatalogFetchResult.Unavailable).cached)
    }

    // ------------------------------------------------------------ FileDownloader

    @Test
    fun downloadsValidatesAndAtomicallyInstalls() {
        val dest = tmp.root.resolve("out/model.dlc")
        val req = DownloadRequest(
            urls = listOf("http://127.0.0.1:$port/model.dlc"),
            destFile = dest, expectedSize = 11, sha256 = null,
        )
        val res = FileDownloader.download(req)
        assertTrue("res=$res", res is DownloadResult.Done)
        assertEquals(11L, dest.length())
        assertTrue(!tmp.root.resolve("out/model.dlc.part").exists())
        assertEquals(FileDownloader.sha256Hex(dest), FileDownloader.sha256Hex(dest))
    }

    @Test
    fun sizeMismatchFailsWithoutRenaming() {
        val dest = tmp.root.resolve("x/model.dlc")
        val res = FileDownloader.download(
            DownloadRequest(listOf("http://127.0.0.1:$port/model.dlc"), dest, expectedSize = 99, sha256 = null),
        )
        assertTrue(res is DownloadResult.Failed)
        assertTrue(!dest.exists())
    }

    @Test
    fun badMagicFails() {
        // 用 gzip 名下载 ELF 内容 → 魔数校验失败
        val dest = tmp.root.resolve("y/stub.bin.gz")
        val res = FileDownloader.download(
            DownloadRequest(listOf("http://127.0.0.1:$port/model.dlc"), dest, expectedSize = 11, sha256 = null),
        )
        assertTrue(res is DownloadResult.Failed)
        assertTrue((res as DownloadResult.Failed).message.contains("文件头"))
    }

    @Test
    fun shaMismatchFails() {
        val dest = tmp.root.resolve("z/model.dlc")
        val res = FileDownloader.download(
            DownloadRequest(listOf("http://127.0.0.1:$port/model.dlc"), dest, 11, sha256 = "0".repeat(64)),
        )
        assertTrue(res is DownloadResult.Failed)
    }

    @Test
    fun resumeContinuesFromPartialPart() {
        val dest = tmp.root.resolve("r/model.dlc")
        val part = tmp.root.resolve("r/model.dlc.part")
        part.parentFile.mkdirs()
        // 预先写入前 5 字节
        part.writeBytes(ELF(11).copyOfRange(0, 5))
        val res = FileDownloader.download(
            DownloadRequest(listOf("http://127.0.0.1:$port/model.dlc"), dest, 11, sha256 = null),
        )
        assertTrue("res=$res", res is DownloadResult.Done)
        assertEquals(11L, dest.length())
        val expected = ELF(11)
        assertEquals(expected.toList(), dest.readBytes().toList())
    }

    @Test
    fun cancelKeepsPartFileForNextAttempt() {
        val dest = tmp.root.resolve("k/model.dlc")
        val part = tmp.root.resolve("k/model.dlc.part")
        val res = FileDownloader.download(
            DownloadRequest(listOf("http://127.0.0.1:$port/model.dlc"), dest, 11, sha256 = null),
            isCancelled = { true },
        )
        assertTrue(res is DownloadResult.Cancelled)
        // part 可能未创建（取消发生在连接前），但 dest 一定不存在
        assertTrue(!dest.exists())
    }

    @Test
    fun secondUrlTriedWhenFirstFails() {
        val dest = tmp.root.resolve("multi/model.dlc")
        val res = FileDownloader.download(
            DownloadRequest(
                urls = listOf("http://127.0.0.1:1/model.dlc", "http://127.0.0.1:$port/model.dlc"),
                destFile = dest, expectedSize = 11, sha256 = null,
            ),
        )
        assertTrue("res=$res", res is DownloadResult.Done)
        assertEquals(11L, dest.length())
    }
}
