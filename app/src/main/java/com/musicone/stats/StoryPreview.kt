package com.musicone.stats

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.musicone.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.time.LocalDate
import java.time.ZoneId

/** 测试版独立入口。直接交给正式绘制器，不走已读、生日和记录存储流程。 */
private data class Demo(val recap: PreparedRecap? = null, val birthday: BirthdayStory? = null)
private var preview by mutableStateOf<Demo?>(null)

@Composable
internal fun StoryPreviewEntry() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    ListeningTheme {
        SettingsGroup("动画预览 · 示例数据") {
            Row(Modifier.fillMaxWidth()) {
                listOf("首次启动","月度","年度","生日").forEachIndexed { index,label ->
                    TextButton(modifier=Modifier.weight(1f),enabled=!loading,onClick={
                        loading=true
                        scope.launch {
                            try {
                                preview = withContext(Dispatchers.IO) { demo(context.assets,index) }
                            } catch (e: java.io.IOException) {
                                android.widget.Toast.makeText(context,"预览素材读取失败",android.widget.Toast.LENGTH_SHORT).show()
                            } finally { loading=false }
                        }
                    }) { Text(label) }
                }
            }
        }
    }
}

@Composable
internal fun StoryPreviewOverlay() {
    val demo = preview ?: return
    StoryScreen(demo.recap,demo.birthday) { preview=null }
}

private fun demo(assets: AssetManager, mode: Int): Demo {
    if (mode==0) return Demo()
    val library = assets.open("story/library.json").bufferedReader().use { JSONArray(it.readText()) }
    fun bitmap(key: String) = assets.open("story/$key.jpg").use { requireNotNull(BitmapFactory.decodeStream(it)) }
    if (mode==3) {
        val i = listOf(0,1,3,5,6,7,9,10).random()
        val row = library.getJSONArray(i)
        val song = MusicTrack("demo-$i",MusicSource.LOCAL,row.getString(0),row.getString(1),row.getString(2),0,0,0,"","")
        return Demo(birthday=BirthdayStory(LocalDate.now(),song,bitmap("cover$i")))
    }
    val year = mode==2
    val start = if (year) LocalDate.of(2025,1,1) else LocalDate.of(2026,11,1)
    val end = if (year) start.plusYears(1).minusDays(1) else start.plusMonths(1).minusDays(1)
    val period = if (year) "2025" else "2026-11"
    val order = if (year) listOf(0,1,4,3,5,6,2,7,8,9,10,11,12,13,14,15) else listOf(1,4,0,7,3,9,12,10,5,6,8,2,14,13,15,11)
    val plays = if (year) listOf(128,106,84,75,62,54,49,47,46,40) else listOf(36,28,21,17,12,11,10,9,8,7)
    fun song(i: Int, date: LocalDate=start, hour: Int=12, minute: Int=0): RecapTrack {
        val row = library.getJSONArray(i)
        return RecapTrack(row.getString(0),row.getString(1),row.getString(2),images=listOf("cover$i"),
            at=date.atTime(hour,minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
    }
    val peak = if (year) 20250816 else 20261122
    val tracks = order.mapIndexed { k,i -> song(i).copy(plays=plays.getOrElse(k){ 5 },days=if (year) 72 else 17,
        firstHeard=if (year) 20250105 else 20261102,maxDay=peak,maxDayPlays=if (year) 9 else 6) }
    fun artist(i: Int,n: Int) = RecapArtist(song(i).artists,n,images=listOf("artist$i"),topTrack=song(i))
    val artists = order.take(10).mapIndexed { k,i -> artist(i,(if (year) 402 else 52)/(k+1)) }
    val albums = tracks.take(10).map { RecapAlbum(it.album,it.artists,it.plays*2,images=it.images) }
    val minutes = listOf(51,72,0,54,43,61,78,21,0,0,38,57,46,64,76,55,0,86,28,45,43,123,38,0,47,0,52,42,0,66)
    val daily = List(if (year) 365 else 30) { i ->
        val value = if (year) { if ((i*137)%365<286) 100 else 0 } else minutes[i]
        RecapDay(listeningDay(start.plusDays(i.toLong())),value*60000L,value/4,value>0,
            if (value==0) null else tracks[if (i==21) 0 else i%16])
    }
    val monthly = listOf(1980,1750,2160,2380,2090,2430,2910,3420,2320,2670,2180,2350).mapIndexed { i,m ->
        RecapMonth("2025-"+(i+1).toString().padStart(2,'0'),m*60000L,600,23,tracks[if (i==7) 0 else i],null)
    }
    val total = (if (year) 28640L else 1286L)*60000
    val data = ListeningRecapData("preview-$period",if (year) ListeningRecapKind.YEAR else ListeningRecapKind.MONTH,
        period,"示例",2,listeningDay(start),listeningDay(end),total,if (year) 8306 else 368,if (year) 1842 else 152,
        if (year) 416 else 68,10,daily.count { it.listened },if (year) 7 else 6,if (year) 173 else 19,
        tracks.take(10),artists,albums,song(10),song(1,end),song(6,start,3,12),
        RecapPeakDay(peak,(if (year) 300L else 123L)*60000,36,tracks.first()),daily,monthly,
        listOf(7,8,13).mapIndexed { k,i -> artist(i,24-k).copy(firstTrack=song(i),firstHeard=listOf(20250203,20250608,20250912)[k]) },
        listOf(RecapSlot("上午",6,11,0,0,song(10,start,7,46),null),RecapSlot("晚上",18,23,0,0,song(0,start,22),null)),
        listOf("网易云音乐","QQ 音乐","本地音乐").mapIndexed { i,label ->
            val ratio=listOf(48,32,20)[i]
            RecapSourceShare("demo$i",label,total*ratio/100,listOf(3987,2658,1661)[i],ratio/100.0)
        },emptyList(),0,0,0,0,RecapComparison("","full",true,total,0,0,total*(if (year) 12 else 8)/100,0,0),
        tracks.flatMap { it.images },tracks)
    return Demo(PreparedRecap(data,data.imageKeys.associateWith { key ->
        RecapImage.Available(bitmap(key).also { it.prepareToDraw() }.asImageBitmap(),key)
    }))
}
