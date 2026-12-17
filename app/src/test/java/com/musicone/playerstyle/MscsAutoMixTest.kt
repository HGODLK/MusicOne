package com.musicone.playerstyle

import com.musicone.AutoMixKind
import com.musicone.AutoMixPlan
import com.musicone.AutoMixTransition
import com.musicone.MusicSource
import com.musicone.MusicTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MscsAutoMixTest {
    @Test fun mixCurveIsZeroAtEndpointsAndPeaksAtMidpoint() {
        assertEquals(0f, mscsAutoMixMix(0f), 0.0001f)
        assertEquals(1f, mscsAutoMixMix(0.5f), 0.0001f)
        assertEquals(0f, mscsAutoMixMix(1f), 0.0001f)
        assertEquals(0f, mscsAutoMixMix(-0.5f), 0.0001f)
        assertEquals(0f, mscsAutoMixMix(1.5f), 0.0001f)
    }

    @Test fun flagsExposeActiveAndSpecificKindOnlyWhenTransitionRunning() {
        assertTrue(mscsAutoMixFlags(null).isEmpty())
        val trackA = MusicTrack("a", MusicSource.LOCAL, "A", "Artist", "", 180_000, 0, 0, "", "")
        val trackB = MusicTrack("b", MusicSource.LOCAL, "B", "Artist", "", 180_000, 0, 0, "", "")
        val transition = object : AutoMixTransition {
            override val plan = AutoMixPlan(trackA, trackB, AutoMixKind.ECHO_OUT, 0L, 1_000L, 2_000L, 2_500L)
            override fun clockMs() = 1_000L
            override fun toPositionMs() = 500L
            override fun fromPositionMs() = 179_000L
            override fun visualProgress(clockMs: Long) = 0.5f
        }
        assertEquals(setOf("automix", "automix.echoOut"), mscsAutoMixFlags(transition))
    }

    @Test fun schemaAndParserAcceptAutoMixStatesSignalsAndOptionalSwitches() {
        val json = """
            {
              "format": "musicone-player",
              "schemaVersion": 1,
              "id": "automix.sample",
              "name": "自然过渡示例",
              "layouts": {
                "phonePortrait": {
                  "automixColor": true,
                  "background": { "type": "solid", "color": "@cover.dark" },
                  "elements": [
                    {
                      "id": "cover",
                      "type": "artwork",
                      "x": 0.5, "y": 0.4, "width": 0.7, "aspectRatio": 1,
                      "style": { "transition": "slide", "swipe": true, "automix": true },
                      "animate": [
                        {
                          "when": "playing",
                          "property": "rotate",
                          "from": 0, "to": 360,
                          "duration": 18000,
                          "loop": true,
                          "automixContinue": true
                        }
                      ],
                      "bind": {
                        "scale": { "from": "@automix.mix", "range": [1.0, 1.04] }
                      },
                      "states": {
                        "automix": { "opacity": 0.96 },
                        "automix.beatMatch": { "scale": 1.02 }
                      }
                    },
                    {
                      "id": "badge",
                      "type": "text",
                      "text": "过渡中",
                      "x": 0.5, "y": 0.12,
                      "visibleWhen": "@automix",
                      "bind": {
                        "opacity": { "from": "@automix.progress", "range": [0.2, 1.0] }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val pack = MscsArchive.read(json.byteInputStream())
        assertTrue(mscsUsesAutoMixColor(pack))
        val layoutJson = requireNotNull(mscsLayout(pack, "phonePortrait"))
        val signals = mscsBoundSignals(layoutJson)
        assertTrue("@automix.mix" in signals)
        assertTrue("@automix.progress" in signals)
        val mentioned = mscsMentionedStates(pack)
        assertTrue("automix" in mentioned)
        assertTrue("automix.beatMatch" in mentioned)
        val parsed = parseMscsLayout(layoutJson, emptyMap(), setOf("automix"))
        assertTrue(parsed.automixColor)
        val cover = parsed.elements.first { it.id == "cover" }
        val coverExtras = requireNotNull(cover.extras)
        assertTrue(requireNotNull(coverExtras.cover).automix)
        assertTrue(coverExtras.motions.single().automixContinue)
        assertEquals(0.96f, cover.opacity, 0.001f)
        val badge = requireNotNull(parsed.elements.firstOrNull { it.id == "badge" })
        assertTrue(mscsVisible(badge.visibleWhen, emptyMap(), setOf("automix")))
        assertFalse(mscsVisible(badge.visibleWhen, emptyMap(), emptySet()))

        val idle = parseMscsLayout(layoutJson, emptyMap(), emptySet())
        assertEquals(1f, idle.elements.first { it.id == "cover" }.opacity, 0.001f)
    }
}
