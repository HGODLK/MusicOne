package com.musicone

import com.musicone.source.sdk.SourceLibrarySection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainSourceLibrarySectionsTest {
    @Test fun undeclaredRemoteSectionsAreHiddenButLocalStays() {
        assertEquals(listOf(MY_SECTION_LOCAL), mainSourceLibrarySections(emptyList()))
        assertEquals(listOf(MY_SECTION_SAVED, MY_SECTION_LOCAL),
            mainSourceLibrarySections(listOf(SourceLibrarySection.SAVED_COLLECTIONS)))
        assertEquals(listOf(MY_SECTION_CREATED, MY_SECTION_SAVED, MY_SECTION_ALBUM, MY_SECTION_LOCAL),
            mainSourceLibrarySections(SourceLibrarySection.entries))
    }

    @Test fun albumSectionShowsOnlyWhenDeclaredAndSitsBeforeLocal() {
        assertEquals(listOf(MY_SECTION_ALBUM, MY_SECTION_LOCAL),
            mainSourceLibrarySections(listOf(SourceLibrarySection.SAVED_ALBUMS)))
        assertEquals(listOf(MY_SECTION_SAVED, MY_SECTION_LOCAL),
            mainSourceLibrarySections(listOf(SourceLibrarySection.SAVED_COLLECTIONS)))
    }

    @Test fun savedSectionFallsBackToFirstAvailable() {
        // 换到不支持创建歌单的音源时，原先选中的“创建”回到第一个可用分区。
        assertEquals(MY_SECTION_LOCAL, listOf(MY_SECTION_LOCAL).resolveSection(MY_SECTION_CREATED))
        assertEquals(MY_SECTION_SAVED, listOf(MY_SECTION_SAVED, MY_SECTION_LOCAL).resolveSection(MY_SECTION_SAVED))
    }

    @Test fun albumCollectionStateChecksCollectedAlbumsSeparatelyFromPlaylists() {
        val album = MusicPlaylist("qq-album-001", MusicSource.QQ, "专辑", "", "", 10, 0, 0, "专", emptyList(),
            providerData = mapOf("templateEntityKind" to "album"))
        val playlist = MusicPlaylist("qq-100", MusicSource.QQ, "歌单", "", "", 10, 0, 0, "歌", emptyList())
        val library = MainSourceLibraryUiState(
            collectedPlaylists = listOf(playlist),
            collectedAlbums = listOf(album),
        )
        assertTrue(isCollectionSaved(library, album, null, null))
        assertTrue(isCollectionSaved(library, playlist, null, null))
        assertFalse(isCollectionSaved(library.copy(collectedAlbums = emptyList()), album, null, null))
    }
}
