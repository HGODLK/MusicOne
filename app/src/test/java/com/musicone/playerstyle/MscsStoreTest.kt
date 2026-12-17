package com.musicone.playerstyle

import android.content.Context
import android.content.ContextWrapper
import com.musicone.CustomFontRemoteAsset
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.Executors

class MscsStoreTest {
    private val root = File(System.getProperty("java.io.tmpdir"), "mscs-store-test-${UUID.randomUUID()}").apply { mkdirs() }
    private val store = MscsStore(root)

    @After
    fun cleanup() {
        root.deleteRecursively()
    }

    @Test
    fun saveListLoadOverwriteCopyAndDeleteRoundTrip() {
        val payload = "方案资源".toByteArray()
        val savedId = store.save(pack("alpha", "方案甲", mapOf("assets/note.txt" to payload)))
        assertEquals("alpha", savedId)
        val firstRevision = MscsStore.revision.value

        val listed = store.list()
        assertEquals(1, listed.size)
        val listedManifest = listed.single()
        assertEquals("alpha", listedManifest.getString("id"))
        assertEquals("方案甲", listedManifest.getString("name"))
        assertFalse("元信息列表只返回 manifest，不应夹带资源字段", listedManifest.has("assets"))

        val loaded = store.load("alpha")
        assertEquals("alpha", loaded.manifest.getString("id"))
        assertArrayEquals(payload, loaded.assets.getValue("assets/note.txt"))
        assertEquals(loaded.manifest.getString("name"), store.load("alpha").manifest.getString("name"))

        // 同 id 再次保存按覆盖处理，列表仍只有一项且内容更新
        store.save(pack("alpha", "方案甲·改", mapOf("assets/note.txt" to "新资源".toByteArray())))
        assertTrue(MscsStore.revision.value > firstRevision)
        val overwritten = store.list().single()
        assertEquals("方案甲·改", overwritten.getString("name"))
        assertEquals("新资源", String(store.load("alpha").assets.getValue("assets/note.txt")))
        assertEquals(1, store.list().size)

        // 另存副本会生成新 id 并把名称更新为副本名，原方案保持不变
        val copySource = pack("alpha", "方案甲·改", mapOf("assets/note.txt" to "副本资源".toByteArray()))
        val copyRevision = MscsStore.revision.value
        val copyId = store.save(copySource, asCopy = true)
        assertNotEquals("alpha", copyId)
        assertTrue(isSafeMscsId(copyId))
        assertTrue(MscsStore.revision.value > copyRevision)
        assertEquals(setOf("alpha", copyId), store.list().map { it.getString("id") }.toSet())
        val copied = store.load(copyId)
        assertEquals(copyId, copied.manifest.getString("id"))
        assertEquals("方案甲·改 副本", copied.manifest.getString("name"))
        assertEquals("副本资源", String(copied.assets.getValue("assets/note.txt")))
        assertEquals("方案甲·改", store.load("alpha").manifest.getString("name"))

        // 删除后列表和加载都不再包含该方案，重复删除不报错
        val deleteRevision = MscsStore.revision.value
        store.delete(copyId)
        assertTrue(MscsStore.revision.value > deleteRevision)
        assertEquals(listOf("alpha"), store.list().map { it.getString("id") })
        assertThrows(IllegalStateException::class.java) { store.load(copyId) }
        store.delete(copyId)

        // 重新构造实例仍能读到同一目录下的持久化方案
        val reopened = MscsStore(root)
        assertEquals(listOf("alpha"), reopened.list().map { it.getString("id") })
    }

    @Test
    fun corruptArchiveAndManifestAreQuarantinedWithoutBreakingList() {
        store.save(pack("broken", "坏包"))
        val archive = File(root, "broken.mscs")
        assertTrue(archive.isFile)
        archive.writeBytes(byteArrayOf(0x50, 0x4B, 0x01, 0x02, 0x00))

        val loadRevision = MscsStore.revision.value
        assertThrows(IllegalStateException::class.java) { store.load("broken") }
        assertFalse(archive.exists())
        assertTrue(MscsStore.revision.value > loadRevision)
        assertTrue(store.list().isEmpty())
        assertTrue(File(root, "quarantine").listFiles().orEmpty().isNotEmpty())

        // 归档被截断为垃圾数据时，列表只做轻量头尾检查即可隔离
        store.save(pack("listbroken", "列表坏包"))
        File(root, "listbroken.mscs").writeBytes(byteArrayOf(1, 2, 3, 4))
        assertTrue(store.list().isEmpty())
        assertFalse(File(root, "listbroken.mscs").exists())
        assertFalse(File(root, "listbroken.json").exists())

        // 清单元信息损坏时列表直接隔离，不把坏条目交给界面
        store.save(pack("badmeta", "坏元信息"))
        val meta = File(root, "badmeta.json")
        assertTrue(meta.isFile)
        meta.writeText("{broken json")
        assertTrue(store.list().isEmpty())
        assertFalse(meta.exists())
        assertFalse(File(root, "badmeta.mscs").exists())

        // 没有元信息的孤立归档同样被隔离清理
        File(root, "orphan.mscs").writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(store.list().isEmpty())
        assertFalse(File(root, "orphan.mscs").exists())
        assertThrows(IllegalStateException::class.java) { store.load("orphan") }

        // 归档仍完好但清单元信息缺失时，按需加载会修复清单元信息，随后列表恢复可见
        store.save(pack("repair", "可修复"))
        assertTrue(File(root, "repair.json").delete())
        assertEquals("repair", store.load("repair").manifest.getString("id"))
        assertEquals(listOf("repair"), store.list().map { it.getString("id") })
    }

    @Test
    fun rejectsUnsafeIdsAndAssetPathsBeforeTouchingDisk() {
        assertThrows(IllegalArgumentException::class.java) {
            store.save(MscsPackage(validManifest("../escape", "越界"), emptyMap()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.save(MscsPackage(validManifest("ok", "坏资源"), mapOf("../evil.txt" to byteArrayOf(1))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.save(MscsPackage(validManifest("ok", "坏资源"), mapOf("/absolute.txt" to byteArrayOf(1))))
        }
        assertThrows(IllegalArgumentException::class.java) { store.load("../escape") }
        assertThrows(IllegalArgumentException::class.java) { store.delete("a/b") }
        assertThrows(IllegalStateException::class.java) { store.load("missing") }
        assertTrue(store.list().isEmpty())

        assertFalse(isSafeMscsId(""))
        assertFalse(isSafeMscsId("../escape"))
        assertFalse(isSafeMscsId("a/b"))
        assertFalse(isSafeMscsId("含中文"))
        assertTrue(isSafeMscsId("pack_01-x.y"))
        assertFalse(isSafeMscsAssetPath("../evil"))
        assertFalse(isSafeMscsAssetPath("/abs/path"))
        assertFalse(isSafeMscsAssetPath("assets\\evil"))
        assertTrue(isSafeMscsAssetPath("assets/fonts/a.ttf"))
    }

    @Test
    fun contextConstructorStoresUnderPrivateFilesDirectory() {
        val files = File(root, "files").apply { mkdirs() }
        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
        }
        val contextStore = MscsStore(context)
        assertEquals("ctx", contextStore.save(pack("ctx", "上下文方案")))
        assertTrue(File(files, "mscs/ctx.mscs").isFile)
        assertTrue(File(files, "mscs/ctx.json").isFile)
        assertEquals(listOf("ctx"), contextStore.list().map { it.getString("id") })
    }

    /** 本机慢速服务：首段数据到达后取消，下载协程必须很快结束，且不留下临时文件。 */
    @Test
    fun cancellingDownloadStopsTransferAndCleansTemporaryFile() {
        val cache = File(root, "cache").apply { mkdirs() }
        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
            override fun getCacheDir(): File = cache
        }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        server.createContext("/style.mscs") { exchange ->
            exchange.sendResponseHeaders(200, 10_000_000L)
            runCatching { repeat(600) { exchange.responseBody.write(ByteArray(16 * 1024)); exchange.responseBody.flush(); Thread.sleep(20) } }
            exchange.close()
        }
        server.start()
        try {
            runBlocking {
                val started = CompletableDeferred<Unit>()
                val job = launch(Dispatchers.Default) {
                    MscsStore(context).download("http://127.0.0.1:${server.address.port}/style.mscs") { _, _ -> started.complete(Unit) }
                }
                started.await()
                withTimeout(3_000L) { job.cancelAndJoin() }
                assertTrue(job.isCancelled)
            }
            assertTrue(cache.listFiles().orEmpty().isEmpty())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun releaseChoicesHideUnrelatedArchivesAndOversizedFiles() {
        val style = CustomFontRemoteAsset("a.mscs", "https://x/a", 10L)
        val source = CustomFontRemoteAsset("source.zip", "https://x/z", 10L)
        val huge = CustomFontRemoteAsset("b.mscs", "https://x/b", MSCS_MAX_ARCHIVE_BYTES + 1L)
        assertEquals(listOf(style), selectableMscsAssets(listOf(style, source, huge)))
        assertEquals(listOf(source), selectableMscsAssets(listOf(source)))
        assertTrue(selectableMscsAssets(listOf(huge)).isEmpty())
    }

    @Test
    fun githubReleaseAssetsPreferMscsArchiveThenZip() {
        val json = """
            [
              {"draft": true, "assets": [{"name": "draft.mscs", "browser_download_url": "https://github.com/a/b/releases/download/v1/draft.mscs", "size": 1}]},
              {"assets": [
                {"name": "README.txt", "browser_download_url": "https://github.com/a/b/releases/download/v1/README.txt", "size": 10},
                {"name": "style.zip", "browser_download_url": "https://github.com/a/b/releases/download/v1/style.zip", "size": 20},
                {"name": "style.mscs", "browser_download_url": "https://github.com/a/b/releases/download/v1/style.mscs", "size": 30}
              ]}
            ]
        """.trimIndent()
        val assets = parseMscsReleaseAssets(json)
        assertEquals(listOf("style.mscs", "style.zip"), assets.map { it.name })
        assertEquals("https://github.com/a/b/releases/download/v1/style.mscs", assets.first().downloadUrl)
        assertEquals(30L, assets.first().sizeBytes)
        assertTrue(parseMscsReleaseAssets("不是 JSON 也不该崩溃").isEmpty())
        assertTrue(parseMscsReleaseAssets("{\"assets\":[{\"name\":\"notes.txt\",\"browser_download_url\":\"https://x/y\"}]}").isEmpty())
    }

    private fun pack(id: String, name: String, assets: Map<String, ByteArray> = emptyMap()): MscsPackage =
        MscsPackage(validManifest(id, name), assets)

    private fun validManifest(id: String, name: String): JSONObject = JSONObject()
        .put("format", MSCS_FORMAT)
        .put("schemaVersion", MSCS_SCHEMA_VERSION)
        .put("id", id)
        .put("name", name)
        .put(
            "layouts",
            JSONObject().put(
                "phonePortrait",
                JSONObject()
                    .put("background", JSONObject().put("type", "solid").put("color", "#101010"))
                    .put(
                        "elements",
                        JSONArray().put(JSONObject().put("id", "cover").put("type", "artwork")),
                    ),
            ),
        )
}