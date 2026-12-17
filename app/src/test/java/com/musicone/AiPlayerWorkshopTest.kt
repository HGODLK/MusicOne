package com.musicone

import com.musicone.playerstyle.draft.draftExportFileName
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPlayerWorkshopTest {
    @Test fun markdownImageIdNormalizationAcceptsWorkspaceIdsAndRejectsExternalUrls() {
        assertEquals("shot-1", aiNormalizeMarkdownImageId("shot-1"))
        assertEquals("u-abc123", aiNormalizeMarkdownImageId("image:u-abc123"))
        assertEquals("shot-2", aiNormalizeMarkdownImageId("workspace:shot-2"))
        assertEquals("shot-3", aiNormalizeMarkdownImageId("musicone://image/shot-3"))
        assertNull(aiNormalizeMarkdownImageId("https://example.com/a.png"))
        assertNull(aiNormalizeMarkdownImageId("http://example.com/a.png"))
        assertNull(aiNormalizeMarkdownImageId("../secret.png"))
        assertNull(aiNormalizeMarkdownImageId("sub/dir.png"))
        assertNull(aiNormalizeMarkdownImageId("   "))
    }

    @Test fun markdownImageExtractionPreservesOrderAndDeduplicates() {
        val text = """
            先看竖屏效果：
            ![竖屏](shot-1)
            再看横屏：
            ![横屏](image:shot-2)
            外部链接忽略：![外链](https://example.com/x.jpg)
            重复编号忽略：![再来一次](workspace:shot-1)
        """.trimIndent()
        assertEquals(listOf("shot-1", "shot-2"), aiExtractMarkdownImageIds(text).toList())
    }

    @Test fun draftCardAndAssistantImagesSurviveDeferredCardsAndMessageSerialization() {
        val checkpoint = JSONObject().put("activeTurnId", "turn-draft")
        val cards = AiDeferredCards(checkpoint)
        val draftCard = AiPlayerDraftCardUi(
            draftId = "draft-1",
            title = "黑胶夜间",
            forms = listOf("phonePortrait", "tabletLandscape"),
            checkOk = true,
            errorCount = 0,
            images = listOf("shot_1"),
            note = "已按封面取色调整按钮对比度",
        )
        cards.stageDraft(draftCard)
        cards.stageImages(listOf("shot_1", "shot_2", "shot_1"))
        val finished = requireNotNull(cards.finish())
        assertEquals(draftCard, finished.draftCard)
        assertEquals(listOf("shot_1", "shot_2"), finished.images)

        val restored = JSONObject(finished.toAiJson().toString()).toAiMessage()
        assertEquals(draftCard, restored.draftCard)
        assertEquals(listOf("shot_1", "shot_2"), restored.images)
    }

    @Test fun imageOnlyUserMessageAndDraftOnlyAssistantMessageRemainVisible() {
        val imageOnlyUser = AiChatMessageUi("u-img", "user", "", images = listOf("up_1"))
        val draftOnlyAssistant = AiChatMessageUi(
            "a-draft",
            "assistant",
            "",
            draftCard = AiPlayerDraftCardUi("draft-1", "极简播放页"),
        )
        val visible = aiVisibleMessages(listOf(imageOnlyUser, draftOnlyAssistant))
        assertEquals(2, visible.size)
        assertEquals(listOf("up_1"), visible[0].images)
        assertEquals("draft-1", visible[1].draftCard?.draftId)
    }

    @Test fun playerPlanReceiptUsesStructuredGroupsAndSummary() {
        val data = JSONObject()
            .put("operationId", "player-install-12345678")
            .put("kind", "player_install")
            .put("playerSummary", "已导入「极简黑胶」到播放器管理，并设为手机播放页。")
            .put("playerChanges", JSONArray()
                .put(JSONObject().put("title", "极简黑胶").put("label", "导入到播放器管理").put("beforeText", "尚未导入").put("afterText", "极简黑胶"))
                .put(JSONObject().put("title", "手机播放页").put("label", "当前启用").put("beforeText", "经典").put("afterText", "极简黑胶")))
        val receiptMessage = aiNativeReceipt(data, confirmed = true)
        assertEquals("native-player-install-12345678", receiptMessage.id)
        assertTrue(receiptMessage.isNativeReceipt)
        val receipt = receiptMessage.receipt
        assertNotNull(receipt)
        assertEquals("已导入「极简黑胶」到播放器管理，并设为手机播放页。", receipt!!.summary)
        assertEquals(2, receipt.groups.size)
        assertEquals("手机播放页", receipt.groups[1].title)
        assertEquals("经典", receipt.groups[1].fields.single().before)
        assertEquals("极简黑胶", receipt.groups[1].fields.single().after)
    }

    @Test fun draftExportFileNameSanitizesInvalidCharactersAndAppendsExtension() {
        assertEquals("我的_播放页.mscs", draftExportFileName("我的/播放页"))
        assertEquals("custom.mscs", draftExportFileName("custom.mscs"))
        assertEquals("mio-player.mscs", draftExportFileName("   "))
        assertTrue(isAiPlayerPlanId("player-install-abcd"))
        assertFalse(isAiPlayerPlanId("plan-1234"))
    }

    @Test fun previewImageLayoutKeepsPhoneScreenshotAspectAndClampsExtremes() {
        val phoneAspect = 1290f / 2796f
        assertEquals(phoneAspect, aiClampedImageAspect(phoneAspect), 0.0001f)
        val (singleW, singleH) = aiPreviewBoxSizeDp(phoneAspect, maxWidthDp = 280f, maxHeightDp = 420f)
        assertEquals(phoneAspect, singleW / singleH, 0.005f)
        val tileH = aiGridTileHeightDp(phoneAspect, columnWidthDp = 140f, maxHeightDp = 380f)
        assertEquals(phoneAspect, 140f / tileH, 0.005f)

        assertEquals(AI_IMAGE_MIN_ASPECT, aiClampedImageAspect(0.12f), 0.0001f)
        assertEquals(AI_IMAGE_MAX_ASPECT, aiClampedImageAspect(5.0f), 0.0001f)

        val fitted = aiLightboxFittedRect(
            hostWidth = 1080f, hostHeight = 2400f,
            padLeft = 40f, padTop = 100f, padRight = 40f, padBottom = 100f,
            aspect = phoneAspect,
        )
        assertEquals(phoneAspect, fitted.width / fitted.height, 0.005f)
        assertEquals(540f, fitted.center.x, 1f)
        assertEquals(1200f, fitted.center.y, 1f)
    }
}
