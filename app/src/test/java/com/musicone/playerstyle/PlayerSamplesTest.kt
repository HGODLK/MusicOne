package com.musicone.playerstyle

import com.musicone.CustomFontDownloadChannel
import com.musicone.resolveCustomFontDownloadUrl
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerSamplesTest {
    /** 名单写在应用里：少了文件、改了名字或 id 时，下载会失败或认不出已导入。 */
    @Test fun listMatchesRepositoryPackages() {
        val packs = File("../测试播放器/播放器").listFiles().orEmpty().filter { it.extension == "mscs" }.associate { file ->
            val manifest = file.inputStream().use(MscsArchive::read).manifest
            assertEquals(file.nameWithoutExtension, manifest.getString("name"))
            file.nameWithoutExtension to manifest.getString("id")
        }
        assertEquals(packs, PLAYER_SAMPLES.associate { it.name to it.id })
        assertEquals(PLAYER_SAMPLES.size, PLAYER_SAMPLES.map { it.id }.distinct().size)
    }

    @Test fun addressIsEncodedAndGoesThroughProxy() {
        assertEquals("https://gh-proxy.com/https://raw.githubusercontent.com/HGODLK/MusicOne/main/" +
            "%E6%B5%8B%E8%AF%95%E6%92%AD%E6%94%BE%E5%99%A8/%E6%92%AD%E6%94%BE%E5%99%A8/GPT%206.3%20Astra%EF%BC%88%E7%96%91%E4%BC%BCAM%EF%BC%89.mscs",
            resolveCustomFontDownloadUrl(PLAYER_SAMPLES[2].url, CustomFontDownloadChannel.GHPROXY, "https://gh-proxy.com/"))
    }
}
