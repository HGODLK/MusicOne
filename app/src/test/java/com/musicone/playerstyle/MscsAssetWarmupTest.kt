package com.musicone.playerstyle

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class MscsAssetWarmupTest {
    @Test fun listsBundledImagesWithTheirLargestSize() {
        val layout = parseMscsLayout(JSONObject("""{"background":{"type":"image","asset":"bg.png"},"elements":[
            {"id":"a","type":"image","asset":"disc.png","x":0.5,"y":0.5,"widthDp":100,"heightDp":80},
            {"id":"b","type":"image","asset":"disc.png","x":0.5,"y":0.5,"width":0.5,"height":0.5},
            {"id":"c","type":"image","asset":"@cover","x":0.5,"y":0.5,"widthDp":100},
            {"id":"d","type":"playPause","x":0.5,"y":0.5,"widthDp":40,"style":{"icon":"play.png"}}]}"""), emptyMap(), emptySet())
        val images = mscsWarmImages(layout.elements, layout.backgrounds, 1000f, 2000f, 3f).associateBy { it.ref }
        assertEquals(setOf("bg.png", "disc.png", "play.png"), images.keys)
        assertEquals(MscsWarmImage("bg.png", 1000, 2000), images["bg.png"])
        assertEquals(MscsWarmImage("disc.png", 500, 1000), images["disc.png"])
        assertEquals(MscsWarmImage("play.png", 120, 120), images["play.png"])
    }
}
