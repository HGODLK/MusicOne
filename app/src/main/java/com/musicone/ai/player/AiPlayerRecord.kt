package com.musicone

import android.content.Context
import com.musicone.playerstyle.MscsPackage
import com.musicone.playerstyle.draft.*
import com.musicone.playerstyle.preview.*
import org.json.JSONObject
import java.io.File

internal suspend fun recordMioDraft(context: Context, workspace: PlayerWorkspace, pack: MscsPackage,
    currentForm: String, args: JSONObject): JSONObject {
    val checked = requireNotNull(checkDraft(pack).pack) { "请先修复播放器草稿" }
    val forms = draftForms(checked.manifest)
    val form = args.optional("form") ?: currentForm.takeIf { it in forms } ?: forms.first()
    require(form in forms) { "没有该形态的布局，可选 $forms" }
    val plan = PreviewPlan(args)
    val temp = File.createTempFile("mio-recording-", ".mp4",context.cacheDir)
    try {
        PlayerSnapshotter(context).record(checked,PlayerShot(form,dark=args.optBoolean("dark",true)),temp,plan)
        return JSONObject().put("status","recorded").put("videoId",workspace.saveMioVideo(temp))
            .put("form",form).put("imageSeen",false).put("note","隔离预览，使用 video_overview 或 video_frames 回看")
    } finally { temp.delete() }
}
