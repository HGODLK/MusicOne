package com.musicone

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** 下载内容由测试现造，不访问外网；最后一项在本机起临时 HTTP 服务走真实下载。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ClassicFontTest {
    private val root = Files.createTempDirectory("classic-font").toFile()
    private val bodies = mapOf("a/one.otf" to ByteArray(300_000) { (it % 251).toByte() }, "b/two.ttf" to ByteArray(70_000) { (it % 13).toByte() })
    private val files = bodies.map { (path, body) -> ClassicFontFile(path, body.size.toLong(), sha(body)) }

    @Before fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        ExperiencePreferences.update(ExperienceOptions())
        CustomFontStore.updateFallback(CustomFontFallback.DEFAULT)
        CustomFontStore.updateDownloadOptions(CustomFontDownloadChannel.DIRECT, "")
        ClassicFontStore.attach(root, files)
    }

    @After fun tearDown() {
        ClassicFontSession.cancel()
        ClassicFontSession.dismiss()
        ClassicFontStore.delete()
        ClassicFontStore.attach(root)
        ExperiencePreferences.update(ExperienceOptions())
        Dispatchers.resetMain()
        root.deleteRecursively()
    }

    @Test fun packEntriesAreCompleteAndUnique() {
        assertEquals(9, ClassicFontPack.files.size)
        assertEquals(9, ClassicFontPack.files.map { it.name }.toSet().size)
        assertEquals(75_656_648L, ClassicFontPack.totalBytes)
        assertTrue(ClassicFontPack.files.all { Regex("[0-9a-f]{64}").matches(it.sha256) })
    }

    @Test fun switchesOnlyAfterEveryFileIsVerified() = runBlocking {
        ClassicFontSession.choose(ClassicFontUse.APP)
        assertTrue(ClassicFontSession.visible)
        assertEquals(AppFontMode.DEFAULT, ExperiencePreferences.options.fontMode)
        ClassicFontSession.start { url, target, _ ->
            assertEquals(AppFontMode.DEFAULT, ExperiencePreferences.options.fontMode)
            target.writeBytes(bodyOf(url))
        }
        ClassicFontSession.join()
        assertEquals(ClassicFontState.FULL, ClassicFontStore.state)
        assertEquals(AppFontMode.CLASSIC, ExperiencePreferences.options.fontMode)
        assertFalse(ClassicFontSession.visible)
        assertNull(ClassicFontSession.task)

        val families = ClassicFontStore.families as DownloadedClassicFamilies
        val lyric = musicOneDisplayAnnotatedString("音樂 Hello", hint = MusicOneScript.TC, mode = AppFontMode.CLASSIC)
        assertTrue(lyric.spanStyles.any { it.item.fontFamily == families.han && it.item.localeList?.first()?.toLanguageTag() == "zh-Hant" })
        assertTrue(lyric.spanStyles.any { it.item.fontFamily == families.latin })

        // 已下载时直接切换；删除时正在使用的地方都回到默认。
        ClassicFontSession.choose(ClassicFontUse.CUSTOM_FALLBACK)
        assertEquals(CustomFontFallback.CLASSIC, CustomFontStore.config.fallback)
        ClassicFontStore.delete()
        assertEquals(AppFontMode.DEFAULT, ExperiencePreferences.options.fontMode)
        assertEquals(CustomFontFallback.DEFAULT, CustomFontStore.config.fallback)
        assertEquals(ClassicFontState.NONE, ClassicFontStore.state)
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun corruptedDownloadIsRejectedAndRetryOnlyFetchesWhatIsMissing() = runBlocking {
        ClassicFontSession.choose(ClassicFontUse.APP)
        ClassicFontSession.start { url, target, _ ->
            target.writeBytes(bodyOf(url).also { if (url.endsWith("two.ttf")) it[10] = 99 })
        }
        ClassicFontSession.join()
        assertTrue(ClassicFontSession.form!!.error!!.contains("校验不通过"))
        assertEquals(ClassicFontState.NONE, ClassicFontStore.state)
        assertEquals(AppFontMode.DEFAULT, ExperiencePreferences.options.fontMode)
        assertEquals(listOf("one.otf"), root.list()!!.toList())

        val fetched = mutableListOf<String>()
        ClassicFontSession.start { url, target, _ -> fetched += url.substringAfterLast('/'); target.writeBytes(bodyOf(url)) }
        ClassicFontSession.join()
        assertEquals(listOf("two.ttf"), fetched)
        assertEquals(AppFontMode.CLASSIC, ExperiencePreferences.options.fontMode)
    }

    @Test fun cancelKeepsTheCurrentFontAndLeavesNoPartialFile() = runBlocking {
        ExperiencePreferences.update(ExperienceOptions(fontMode = AppFontMode.SYSTEM))
        ClassicFontSession.choose(ClassicFontUse.APP)
        val started = CompletableDeferred<Unit>()
        ClassicFontSession.start { _, target, _ -> target.writeBytes(ByteArray(10)); started.complete(Unit); awaitCancellation() }
        started.await()
        ClassicFontSession.cancel()
        ClassicFontSession.join()
        assertNull(ClassicFontSession.task)
        assertEquals(AppFontMode.SYSTEM, ExperiencePreferences.options.fontMode)
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun choosingAnotherFontDuringDownloadIsRespected() = runBlocking {
        ClassicFontSession.choose(ClassicFontUse.APP)
        ClassicFontSession.start { url, target, _ ->
            ExperiencePreferences.update(ExperienceOptions(fontMode = AppFontMode.SYSTEM))
            target.writeBytes(bodyOf(url))
        }
        ClassicFontSession.join()
        assertEquals(ClassicFontState.FULL, ClassicFontStore.state)
        assertEquals(AppFontMode.SYSTEM, ExperiencePreferences.options.fontMode)
    }

    @Test fun keptSerifIsRescuedFromTheOldUnpackDirectoryAndReplacedByTheFullPack() = runBlocking {
        val unpacked = Files.createTempDirectory("unpacked").toFile()
        for (name in listOf("source_han_serif_sc_regular.font", "noto_naskh_arabic_regular.font", "sarasa_ui_sc_regular.font", "source_serif_4_regular.font.part"))
            File(unpacked, name).writeBytes(ByteArray(20))
        ExperiencePreferences.update(ExperienceOptions(fontMode = AppFontMode.CLASSIC))
        ClassicFontStore.refresh()
        assertEquals(ClassicFontState.NONE, ClassicFontStore.state)
        assertEquals("缺字体时保留用户的选择", AppFontMode.CLASSIC, ExperiencePreferences.options.fontMode)

        val kept = File(root, KeptClassicFonts.DIRECTORY)
        KeptClassicFonts.rescue(unpacked, kept)
        unpacked.deleteRecursively()
        ClassicFontStore.refresh()
        assertEquals(ClassicFontState.KEPT, ClassicFontStore.state)
        assertEquals(setOf("source_han_serif_sc_regular.font", "noto_naskh_arabic_regular.font"), kept.list()!!.toSet())
        val families = ClassicFontStore.families!!
        val shown = musicOneDisplayAnnotatedString("音乐 Hello", hint = MusicOneScript.SC, mode = AppFontMode.CLASSIC).spanStyles.map { it.item }
        assertTrue(shown.any { it.fontFamily == families.family(MusicOneScript.SC) && it.localeList == null })
        assertTrue("没有的文字回落更纱", shown.any { it.fontFamily == MusicOneUiFontFamilies.sc })
        assertNull(families.family(MusicOneScript.JA))

        ClassicFontSession.choose(ClassicFontUse.APP)
        assertFalse(ClassicFontSession.visible)
        ClassicFontSession.openDownload(ClassicFontUse.APP)
        ClassicFontSession.start { url, target, _ -> target.writeBytes(bodyOf(url)) }
        ClassicFontSession.join()
        assertEquals(ClassicFontState.FULL, ClassicFontStore.state)
        assertFalse(kept.exists())
    }

    @Test fun insufficientSpaceStopsBeforeDownloading() {
        val installer = ClassicFontInstaller(root, files, freeBytes = { 1024L }) { _, _, _ -> fail("不该开始下载") }
        val error = assertThrows(IllegalStateException::class.java) { runBlocking { installer.install { _, _ -> } } }
        assertTrue(error.message!!.contains("存储空间不足"))
    }

    @Test fun downloadsOverHttpWithTotalProgress() = runBlocking {
        ServerSocket(0, 8, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                while (!server.isClosed) runCatching {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        val path = reader.readLine().split(' ')[1].removePrefix("/")
                        while (reader.readLine().isNotEmpty()) Unit
                        val body = bodies.getValue(path)
                        socket.getOutputStream().run {
                            write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(body); flush()
                        }
                    }
                }
            }
            val progress = mutableListOf<Long>()
            val installer = ClassicFontInstaller(root, files) { file, target, onBytes ->
                downloadHttpToFile("http://127.0.0.1:${server.localPort}/${file.path}", target, 1_000_000L) { done, _ -> onBytes(done) }
            }
            installer.install { done, total -> assertEquals(370_000L, total); progress += done }
            assertTrue(installer.complete())
            assertEquals(370_000L, progress.last())
            assertEquals(progress.sorted(), progress)
        }
    }

    private fun bodyOf(url: String) = bodies.getValue(url.removePrefix(ClassicFontPack.ROOT)).copyOf()

    private fun sha(body: ByteArray) = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
}
