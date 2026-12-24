package com.musicone

import org.junit.Assert.*
import org.junit.Test

class ArtistAvatarDetailTest {
    @Test fun lateDetailFillsSharedAvatarWithoutReplacingTransition() {
        val avatar = ArtistAvatarPresentation(null)
        val transition = avatar.imageAlpha
        avatar.supplyDetailUrl("https://example.org/artist.jpg")
        avatar.supplyDetailUrl(null)
        avatar.supplyDetailUrl(" ")
        assertEquals("https://example.org/artist.jpg", avatar.url)
        assertSame(transition, avatar.imageAlpha)
    }
}
