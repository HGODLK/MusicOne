package com.musicone.playerstyle

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MscsSchemaTest {
    @Test fun validManifestPassesAndClampsGeometry() {
        val cover = element("cover", "artwork").apply {
            put("x", 2.6)
            put("y", -1.4)
            put("width", 2.0)
            put("height", -1.0)
            put("dx", 99999.0)
            put("dy", -99999.0)
            put("widthDp", 99999.0)
            put("heightDp", -3.0)
            put("blur", 999.0)
            put("opacity", 5.0)
        }
        val title = element("song_title", "title").apply {
            put("relativeTo", "cover")
            put("x", 0.5)
            put("y", 0.6)
        }
        val manifest = baseManifest().put(
            "layouts",
            JSONObject().put(
                "phonePortrait",
                layout(cover, title),
            ),
        )
        val pack = MscsPackage(manifest, emptyMap())
        validateMscs(pack)

        assertEquals(1, manifest.getInt("schemaVersion"))
        val parsed = requireNotNull(mscsLayout(pack, "phonePortrait"))
        val elements = parsed.getJSONArray("elements")
        val normalizedCover = elements.getJSONObject(0)
        assertEquals(2.0, normalizedCover.getDouble("x"), 0.0)
        assertEquals(-1.0, normalizedCover.getDouble("y"), 0.0)
        assertEquals(1.0, normalizedCover.getDouble("width"), 0.0)
        assertEquals(0.0, normalizedCover.getDouble("height"), 0.0)
        assertEquals(MSCS_MAX_OFFSET_DP, normalizedCover.getDouble("dx"), 0.0)
        assertEquals(-MSCS_MAX_OFFSET_DP, normalizedCover.getDouble("dy"), 0.0)
        assertEquals(MSCS_MAX_SIZE_DP, normalizedCover.getDouble("widthDp"), 0.0)
        assertEquals(0.0, normalizedCover.getDouble("heightDp"), 0.0)
        assertEquals(MSCS_MAX_BLUR_DP, normalizedCover.getDouble("blur"), 0.0)
        assertEquals(1.0, normalizedCover.getDouble("opacity"), 0.0)
        assertEquals("center", normalizedCover.getString("anchor"))
        assertEquals(0.5, elements.getJSONObject(1).getDouble("x"), 0.0)
        assertEquals(0.6, elements.getJSONObject(1).getDouble("y"), 0.0)
        assertEquals("cover", elements.getJSONObject(1).getString("relativeTo"))
    }

    @Test fun legacyManifestWithoutVersionOrFormatMigratesToV1() {
        val manifest = JSONObject()
            .put("id", "legacy_style")
            .put("name", "旧版样式")
            .put("layouts", JSONObject().put("tabletLandscape", layout(element("cover", "artwork"))))
        val pack = MscsPackage(manifest, emptyMap())
        validateMscs(pack)

        assertEquals("musicone-player", manifest.getString("format"))
        assertEquals(1, manifest.getInt("schemaVersion"))
        assertNotNull(mscsLayout(pack, "tabletLandscape"))
    }

    @Test fun explicitVersionZeroMigratesButNewerVersionRejected() {
        val migrated = baseManifest().put("schemaVersion", 0)
            .put("layouts", JSONObject().put("phonePortrait", layout(element("cover", "artwork"))))
        val pack = MscsPackage(migrated, emptyMap())
        validateMscs(pack)
        assertEquals(1, migrated.getInt("schemaVersion"))

        val future = baseManifest().put("schemaVersion", MSCS_SCHEMA_VERSION + 1)
            .put("layouts", JSONObject().put("phonePortrait", layout(element("cover", "artwork"))))
        assertThrows(IllegalArgumentException::class.java) {
            validateMscs(MscsPackage(future, emptyMap()))
        }
        val negative = baseManifest().put("schemaVersion", -1)
            .put("layouts", JSONObject().put("phonePortrait", layout(element("cover", "artwork"))))
        assertThrows(IllegalArgumentException::class.java) {
            validateMscs(MscsPackage(negative, emptyMap()))
        }
    }

    @Test fun badFormatIdAndNameRejected() {
        val badFormat = baseManifest().put("format", "other-player")
            .put("layouts", JSONObject().put("phonePortrait", layout(element("cover", "artwork"))))
        assertInvalid(badFormat)

        val badId = baseManifest().put("id", "../evil")
            .put("layouts", JSONObject().put("phonePortrait", layout(element("cover", "artwork"))))
        assertInvalid(badId)

        val blankName = baseManifest().put("name", " ")
            .put("layouts", JSONObject().put("phonePortrait", layout(element("cover", "artwork"))))
        assertInvalid(blankName)

        val badPreview = baseManifest().put("preview", 12)
            .put("layouts", JSONObject().put("phonePortrait", layout(element("cover", "artwork"))))
        assertInvalid(badPreview)
    }

    @Test fun tabletOnlyLayoutAllowedAndMissingFormReturnsNull() {
        val manifest = baseManifest().put(
            "layouts",
            JSONObject().put("tabletPortrait", layout(element("cover", "artwork")))
                .put("tabletLandscape", layout(element("cover", "artwork"))),
        )
        val pack = MscsPackage(manifest, emptyMap())
        validateMscs(pack)

        assertNull(mscsLayout(pack, "phonePortrait"))
        assertNull(mscsLayout(pack, "phoneLandscape"))
        assertNull(mscsLayout(pack, "unknownForm"))
        assertNotNull(mscsLayout(pack, "tabletPortrait"))
        assertNotNull(mscsLayout(pack, "tabletLandscape"))
    }

    @Test fun layoutsWithoutSupportedFormRejected() {
        val onlyUnknown = baseManifest().put("layouts", JSONObject().put("watch", layout(element("cover", "artwork"))))
        assertInvalid(onlyUnknown)
        val emptyLayouts = baseManifest().put("layouts", JSONObject())
        assertInvalid(emptyLayouts)
        val missingLayouts = baseManifest()
        assertInvalid(missingLayouts)
    }

    @Test fun layoutPathLoadsFromAssetsAndTraversalRejected() {
        val assetLayout = layout(element("cover", "artwork").put("x", 3.0))
        val assets = mapOf("layouts/compact.json" to assetLayout.toString().toByteArray(Charsets.UTF_8))
        val manifest = baseManifest().put(
            "layouts",
            JSONObject().put("phoneLandscape", "layouts/compact.json"),
        )
        val pack = MscsPackage(manifest, assets)
        validateMscs(pack)
        val parsed = requireNotNull(mscsLayout(pack, "phoneLandscape"))
        assertEquals(2.0, parsed.getJSONArray("elements").getJSONObject(0).getDouble("x"), 0.0)

        val invalidPaths = listOf(
            "../secret.json",
            "layouts/../secret.json",
            "/layouts/compact.json",
            "layouts\\compact.json",
            "layouts/compact.txt",
            "layouts/missing.json",
            "assets/layouts/compact.json",
        )
        for (path in invalidPaths) {
            val bad = baseManifest().put("layouts", JSONObject().put("phoneLandscape", path))
            assertInvalid(bad, assets)
        }
    }

    @Test fun invalidLayoutAssetJsonRejected() {
        val broken = mapOf("layouts/broken.json" to "{not-json".toByteArray(Charsets.UTF_8))
        val manifest = baseManifest().put("layouts", JSONObject().put("phoneLandscape", "layouts/broken.json"))
        assertInvalid(manifest, broken)

        val tooLarge = mapOf(
            "layouts/huge.json" to ByteArray(MSCS_MAX_LAYOUT_BYTES + 1) { ' '.code.toByte() },
        )
        val hugeManifest = baseManifest().put("layouts", JSONObject().put("phoneLandscape", "layouts/huge.json"))
        assertInvalid(hugeManifest, tooLarge)
    }

    @Test fun elementTypeAnchorDuplicateAndReferenceErrorsRejected() {
        assertInvalid(withLayout(layout(element("cover", "video"))))
        assertInvalid(withLayout(layout(element("cover", "artwork").put("anchor", "middle"))))
        assertInvalid(withLayout(layout(element("cover", "artwork"), element("cover", "title"))))
        assertInvalid(withLayout(layout(element("cover", "artwork").put("relativeTo", "missing"))))
        assertInvalid(withLayout(layout(element("cover", "artwork").put("relativeTo", "cover"))))
        assertInvalid(
            withLayout(
                layout(
                    element("a", "artwork").put("relativeTo", "b"),
                    element("b", "title").put("relativeTo", "a"),
                ),
            ),
        )
        assertInvalid(
            withLayout(
                layout(
                    element("a", "artwork").put("relativeTo", "b"),
                    element("b", "title").put("relativeTo", "c"),
                    element("c", "artist").put("relativeTo", "a"),
                ),
            ),
        )
    }

    @Test fun elementsMustBeNonEmptyAndWithinLimit() {
        assertInvalid(withLayout(JSONObject().put("background", solidBackground()).put("elements", JSONArray())))
        val tooMany = JSONArray()
        repeat(MSCS_MAX_ELEMENT_COUNT + 1) { index ->
            tooMany.put(element("item_$index", "artwork"))
        }
        assertInvalid(
            withLayout(JSONObject().put("background", solidBackground()).put("elements", tooMany)),
        )
    }

    @Test fun settingsAreValidatedAndClampedAndVisibleWhenResolves() {
        val settings = JSONArray()
            .put(JSONObject().put("key", "show_lyrics").put("label", "显示歌词").put("type", "switch").put("default", true))
            .put(
                JSONObject().put("key", "blur_level").put("label", "模糊强度").put("type", "slider")
                    .put("min", -99999).put("max", 99999).put("default", 99999),
            )
            .put(
                JSONObject().put("key", "theme").put("label", "主题").put("type", "choice")
                    .put("options", JSONArray().put("light").put("dark")),
            )
        val manifest = baseManifest().put("settings", settings).put(
            "layouts",
            JSONObject().put(
                "phonePortrait",
                layout(element("lyrics_view", "lyrics").put("visibleWhen", "show_lyrics")),
            ),
        )
        val pack = MscsPackage(manifest, emptyMap())
        validateMscs(pack)
        val normalized = manifest.getJSONArray("settings")
        assertEquals(-MSCS_MAX_SETTING_VALUE, normalized.getJSONObject(1).getDouble("min"), 0.0)
        assertEquals(MSCS_MAX_SETTING_VALUE, normalized.getJSONObject(1).getDouble("max"), 0.0)
        assertEquals(MSCS_MAX_SETTING_VALUE, normalized.getJSONObject(1).getDouble("default"), 0.0)
        assertEquals("light", normalized.getJSONObject(2).getString("default"))

        val unknownVisible = baseManifest().put("settings", JSONArray().put(
            JSONObject().put("key", "show_lyrics").put("label", "显示歌词").put("type", "switch"),
        )).put(
            "layouts",
            JSONObject().put(
                "phonePortrait",
                layout(element("lyrics_view", "lyrics").put("visibleWhen", "missing_key")),
            ),
        )
        assertInvalid(unknownVisible)

        val duplicateKey = baseManifest().put(
            "settings",
            JSONArray()
                .put(JSONObject().put("key", "same").put("label", "一").put("type", "switch"))
                .put(JSONObject().put("key", "same").put("label", "二").put("type", "switch")),
        ).put("layouts", JSONObject().put("phonePortrait", layout(element("cover", "artwork"))))
        assertInvalid(duplicateKey)

        val badChoice = baseManifest().put(
            "settings",
            JSONArray().put(
                JSONObject().put("key", "theme").put("label", "主题").put("type", "choice")
                    .put("options", JSONArray().put("light")).put("default", "dark"),
            ),
        ).put("layouts", JSONObject().put("phonePortrait", layout(element("cover", "artwork"))))
        assertInvalid(badChoice)

        val badSlider = baseManifest().put(
            "settings",
            JSONArray().put(
                JSONObject().put("key", "level").put("label", "强度").put("type", "slider")
                    .put("min", 10).put("max", 5).put("default", 7),
            ),
        ).put("layouts", JSONObject().put("phonePortrait", layout(element("cover", "artwork"))))
        assertInvalid(badSlider)

        val badSwitch = baseManifest().put(
            "settings",
            JSONArray().put(
                JSONObject().put("key", "flag").put("label", "开关").put("type", "switch").put("default", "yes"),
            ),
        ).put("layouts", JSONObject().put("phonePortrait", layout(element("cover", "artwork"))))
        assertInvalid(badSwitch)
    }

    @Test fun backgroundTypesAndImageLimits() {
        val imageBytes = pngBytes(120, 80)
        val assets = mapOf("bg/cover.png" to imageBytes)
        val imageManifest = baseManifest().put(
            "layouts",
            JSONObject().put(
                "phonePortrait",
                JSONObject()
                    .put(
                        "background",
                        JSONObject().put("type", "image").put("asset", "bg/cover.png"),
                    )
                    .put("elements", JSONArray().put(element("cover", "artwork"))),
            ),
        )
        validateMscs(MscsPackage(imageManifest, assets))
        val parsed = requireNotNull(mscsLayout(MscsPackage(imageManifest, assets), "phonePortrait"))
        assertEquals("image", parsed.getJSONObject("background").getString("type"))

        val gradient = JSONObject().put("type", "gradient").put("color", "#112233").put("endColor", "#445566FF")
        validateMscs(MscsPackage(withBackground(gradient), emptyMap()))
        val flow = JSONObject().put("type", "flow").put("color", "#112233")
        validateMscs(MscsPackage(withBackground(flow), emptyMap()))

        assertInvalid(withBackground(JSONObject().put("type", "solid")))
        assertInvalid(withBackground(JSONObject().put("type", "gradient").put("color", "#112233")))
        assertInvalid(withBackground(JSONObject().put("type", "solid").put("color", "#12")))
        assertInvalid(withBackground(JSONObject().put("type", "image").put("asset", "bg/missing.png")), assets)
        assertInvalid(withBackground(JSONObject().put("type", "image").put("asset", "../bg/cover.png")), assets)
        assertInvalid(
            withBackground(JSONObject().put("type", "image").put("asset", "bg/cover.png")),
            mapOf("bg/cover.png" to pngBytes(5000, 100)),
        )
        assertInvalid(
            withBackground(JSONObject().put("type", "image").put("asset", "bg/cover.png")),
            mapOf("bg/cover.png" to "not-an-image".toByteArray(Charsets.UTF_8)),
        )
        assertInvalid(
            withBackground(JSONObject().put("type", "image").put("asset", "bg/cover.png")),
            mapOf("bg/cover.png" to ByteArray(MSCS_MAX_IMAGE_BYTES + 1)),
        )
        assertInvalid(withBackground(JSONObject().put("type", "image")))
    }

    @Test fun blurAndOpacityCappedOnBackgroundAndElements() {
        val background = JSONObject().put("type", "solid").put("color", "#000000")
            .put("blurRadius", 500.0).put("opacity", -2.0)
        val manifest = withLayout(
            JSONObject()
                .put("background", background)
                .put(
                    "elements",
                    JSONArray().put(
                        element("cover", "artwork").put("blurDp", 200.0).put("blurRadius", -5.0),
                    ),
                ),
        )
        val pack = MscsPackage(manifest, emptyMap())
        validateMscs(pack)
        val parsed = requireNotNull(mscsLayout(pack, "phonePortrait"))
        val normalizedBackground = parsed.getJSONObject("background")
        assertEquals(MSCS_MAX_BLUR_DP, normalizedBackground.getDouble("blurRadius"), 0.0)
        assertEquals(0.0, normalizedBackground.getDouble("opacity"), 0.0)
        val normalizedElement = parsed.getJSONArray("elements").getJSONObject(0)
        assertEquals(MSCS_MAX_BLUR_DP, normalizedElement.getDouble("blurDp"), 0.0)
        assertEquals(0.0, normalizedElement.getDouble("blurRadius"), 0.0)
    }

    @Test fun reservedPhase2FieldsAreKeptAsDataAndIgnoredFormsNotLoaded() {
        val phase2Element = element("cover", "artwork")
            .put("action", "javascript:alert(1)")
            .put("script", "throw RuntimeException(\"不应执行\")")
            .put("gestures", JSONObject().put("doubleTap", "toggle_lyrics"))
            .put("futureNumeric", 99999)
        val manifest = baseManifest().put(
            "layouts",
            JSONObject()
                .put(
                    "phonePortrait",
                    JSONObject()
                        .put("background", solidBackground().put("effect", "particles"))
                        .put("elements", JSONArray().put(phase2Element)),
                )
                // 未知形态视为二期预留：即使内容非法也不加载、不执行。
                .put("foldablePortrait", "../outside.json")
                .put("futureLayout", JSONObject().put("background", "bad")),
        )
        val pack = MscsPackage(manifest, emptyMap())
        validateMscs(pack)
        val parsed = requireNotNull(mscsLayout(pack, "phonePortrait"))
        val element = parsed.getJSONArray("elements").getJSONObject(0)
        assertEquals("javascript:alert(1)", element.getString("action"))
        assertTrue(element.getString("script").contains("不应执行"))
        assertTrue(element.has("gestures"))
        assertEquals("particles", parsed.getJSONObject("background").getString("effect"))
        assertFalse(element.has("visibleWhen"))
    }

    @Test fun invalidNumericTypesRejected() {
        assertInvalid(withLayout(layout(element("cover", "artwork").put("x", "abc"))))
        assertInvalid(withLayout(layout(element("cover", "artwork").put("widthDp", JSONObject().put("bad", 1)))))
        assertInvalid(withLayout(layout(element("cover", "artwork").put("opacity", "\$missing_key"))))
        val manifest = withLayout(layout(element("cover", "artwork")))
        val sliderBad = baseManifest().put(
            "settings",
            JSONArray().put(
                JSONObject().put("key", "level").put("label", "强度").put("type", "slider").put("default", "5"),
            ),
        ).put("layouts", manifest.getJSONObject("layouts"))
        assertInvalid(sliderBad)
    }

    @Test fun settingBindingsAndVisibleWhenPrefixesAccepted() {
        val settings = JSONArray()
            .put(JSONObject().put("key", "showLyrics").put("label", "显示歌词").put("type", "switch").put("default", true))
            .put(
                JSONObject().put("key", "coverSize").put("label", "封面尺寸").put("type", "slider")
                    .put("min", 0).put("max", 1).put("default", 0.5),
            )
            .put(
                JSONObject().put("key", "coverColor").put("label", "封面颜色").put("type", "choice")
                    .put("options", JSONArray().put("#112233").put("#445566")).put("default", "#112233"),
            )
        val element = element("cover", "artwork")
            .put("x", "\${coverSize}")
            .put("width", "\$coverSize")
            .put("blur", "\${coverSize}")
            .put("visibleWhen", "!\$showLyrics")
        val manifest = baseManifest().put("settings", settings).put(
            "layouts",
            JSONObject().put(
                "phonePortrait",
                JSONObject()
                    .put(
                        "background",
                        JSONObject().put("type", "gradient")
                            .put("color", "\$coverColor")
                            .put("endColor", "0x445566")
                            .put("blur", "\$coverSize"),
                    )
                    .put("elements", JSONArray().put(element)),
            ),
        )
        val pack = MscsPackage(manifest, emptyMap())
        validateMscs(pack)
        val parsed = requireNotNull(mscsLayout(pack, "phonePortrait"))
        val normalizedElement = parsed.getJSONArray("elements").getJSONObject(0)
        assertEquals("\${coverSize}", normalizedElement.getString("x"))
        assertEquals("\$coverSize", normalizedElement.getString("width"))
        assertEquals("!\$showLyrics", normalizedElement.getString("visibleWhen"))
        assertEquals("\$coverColor", parsed.getJSONObject("background").getString("color"))
    }

    private fun assertInvalid(manifest: JSONObject, assets: Map<String, ByteArray> = emptyMap()) {
        assertThrows(IllegalArgumentException::class.java) {
            validateMscs(MscsPackage(manifest, assets))
        }
    }

    private fun baseManifest(): JSONObject = JSONObject()
        .put("format", "musicone-player")
        .put("schemaVersion", 1)
        .put("id", "test_style-01")
        .put("name", "测试样式")
        .put("author", "测试作者")
        .put("version", "1.0.0")
        .put("description", "用于单元测试的播放器样式")
        .put("preview", "preview.png")

    private fun solidBackground(): JSONObject = JSONObject().put("type", "solid").put("color", "#101010")

    private fun element(id: String, type: String): JSONObject = JSONObject()
        .put("id", id)
        .put("type", type)
        .put("anchor", "center")

    private fun layout(vararg elements: JSONObject): JSONObject = JSONObject()
        .put("background", solidBackground())
        .put("elements", JSONArray(elements.toList()))

    private fun withLayout(layout: JSONObject): JSONObject = baseManifest().put(
        "layouts",
        JSONObject().put("phonePortrait", layout),
    )

    private fun withBackground(background: JSONObject): JSONObject = withLayout(
        JSONObject()
            .put("background", background)
            .put("elements", JSONArray().put(element("cover", "artwork"))),
    )
}