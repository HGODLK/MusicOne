package com.musicone

import com.musicone.AiWelcomeCategory.*
import java.util.Calendar
import kotlin.random.Random

/** 欢迎页一次展示的灵感气泡数量。 */
internal const val AI_WELCOME_BUBBLE_COUNT = 4

/** 灵感气泡大类；同屏气泡互不同类，权重只决定大类被抽中的频率，与句子数量无关。 */
internal enum class AiWelcomeCategory(val weight: Int) {
    TIME(6), SCENE(3), MOOD(3), GENRE(3), ARTIST(3), LISTENING(2), PLAYLIST(2), PLAYBACK(1), KNOWLEDGE(1), PLAYER_UI(2)
}

/** 按设备本地小时划分的时段。 */
internal enum class AiWelcomeSlot(val hours: IntRange) {
    DAWN(5..8), MORNING(9..11), NOON(12..13), AFTERNOON(14..16), DUSK(17..19), EVENING(20..23), LATE_NIGHT(0..4)
}

/** 按月份划分的季节（以北半球为准）。 */
internal enum class AiWelcomeSeason(val months: Set<Int>) {
    SPRING(setOf(Calendar.MARCH, Calendar.APRIL, Calendar.MAY)),
    SUMMER(setOf(Calendar.JUNE, Calendar.JULY, Calendar.AUGUST)),
    AUTUMN(setOf(Calendar.SEPTEMBER, Calendar.OCTOBER, Calendar.NOVEMBER)),
    WINTER(setOf(Calendar.DECEMBER, Calendar.JANUARY, Calendar.FEBRUARY))
}

/**
 * 单条灵感句。slots／seasons 为空表示不限；weekendOnly 只在周六日出现；
 * needsWeb 只在联网开启时出现；artist 仅相似艺人类登记，用于校验同一艺人不重复。
 */
internal data class AiWelcomeSuggestion(
    val text: String,
    val category: AiWelcomeCategory,
    val slots: Set<AiWelcomeSlot> = emptySet(),
    val seasons: Set<AiWelcomeSeason> = emptySet(),
    val weekendOnly: Boolean = false,
    val needsWeb: Boolean = false,
    val artist: String? = null,
    val need: MioWelcomeNeed? = null
)

/** 欢迎页大标题；slots 为空表示任何时段都可出现。 */
internal data class AiWelcomeHeading(val title: String, val subtitle: String, val slots: Set<AiWelcomeSlot> = emptySet(), val weekendOnly: Boolean = false)

/** 抽取时刻：时段、季节与是否周末。 */
internal data class AiWelcomeMoment(val slot: AiWelcomeSlot, val season: AiWelcomeSeason, val weekend: Boolean)

internal fun aiWelcomeMoment(now: Calendar): AiWelcomeMoment {
    val hour = now.get(Calendar.HOUR_OF_DAY)
    val month = now.get(Calendar.MONTH)
    val day = now.get(Calendar.DAY_OF_WEEK)
    return AiWelcomeMoment(
        AiWelcomeSlot.entries.first { hour in it.hours },
        AiWelcomeSeason.entries.first { month in it.months },
        day == Calendar.SATURDAY || day == Calendar.SUNDAY
    )
}

internal fun AiWelcomeSuggestion.fits(moment: AiWelcomeMoment, webEnabled: Boolean): Boolean =
    (slots.isEmpty() || moment.slot in slots) && (seasons.isEmpty() || moment.season in seasons) &&
        (!weekendOnly || moment.weekend) && (webEnabled || !needsWeb)

internal enum class MioWelcomeNeed { TRACK, STATS, PHONE, TABLET }

internal data class MioWelcomeContext(val track: Boolean, val stats: Boolean, val phone: Boolean) {
    fun allows(need: MioWelcomeNeed?) = when (need) {
        null -> true
        MioWelcomeNeed.TRACK -> track
        MioWelcomeNeed.STATS -> stats
        MioWelcomeNeed.PHONE -> phone
        MioWelcomeNeed.TABLET -> !phone
    }
}

/** 每屏各抽一条场景、探索、个人音乐和创作或知识，避免四条都在请求推荐。 */
internal val mioWelcomeGroups = listOf(
    setOf(TIME, SCENE, MOOD), setOf(GENRE, ARTIST, LISTENING),
    setOf(PLAYLIST, PLAYBACK), setOf(KNOWLEDGE, PLAYER_UI)
)

internal fun aiWelcomeSuggestions(
    now: Calendar,
    webEnabled: Boolean,
    random: Random = Random.Default,
    pool: List<AiWelcomeSuggestion> = aiWelcomeSuggestionPool,
    context: MioWelcomeContext = MioWelcomeContext(false, false, true),
    recent: Set<String> = emptySet()
): List<AiWelcomeSuggestion> {
    val moment = aiWelcomeMoment(now)
    val eligible = pool.filter { context.allows(it.need) && it.fits(moment, webEnabled) }.groupBy { it.category }
    return mioWelcomeGroups.mapNotNull { group ->
        val available = group.filter { it in eligible }
        if (available.isEmpty()) return@mapNotNull null
        val fresh = available.filter { category -> eligible.getValue(category).any { it.text !in recent } }
            .ifEmpty { available }
        var roll = random.nextInt(fresh.sumOf { it.weight })
        val category = fresh.first { roll -= it.weight; roll < 0 }
        val choices = eligible.getValue(category)
        choices.filter { it.text !in recent }.ifEmpty { choices }.random(random)
    }.shuffled(random)
}

/** 条件变化只替换失效的气泡，其他位置不变。 */
internal fun mioRefreshSuggestions(
    current: List<AiWelcomeSuggestion>, now: Calendar, webEnabled: Boolean,
    context: MioWelcomeContext, recent: Set<String>, random: Random = Random.Default,
    pool: List<AiWelcomeSuggestion> = aiWelcomeSuggestionPool
): List<AiWelcomeSuggestion> {
    val moment = aiWelcomeMoment(now)
    val used = current.mapTo(mutableSetOf()) { it.text }
    return current.map { item ->
        if (context.allows(item.need) && item.fits(moment, webEnabled)) return@map item
        val candidates = pool.filter { it.category == item.category && it.text !in used &&
            context.allows(it.need) && it.fits(moment, webEnabled) }
        candidates.filter { it.text !in recent }.ifEmpty { candidates }.random(random).also { used += it.text }
    }
}

internal fun aiWelcomeHeading(now: Calendar, random: Random = Random.Default,
    headings: List<AiWelcomeHeading> = aiWelcomeHeadings): AiWelcomeHeading {
    val moment = aiWelcomeMoment(now)
    return headings.filter { (!it.weekendOnly || moment.weekend) &&
        (it.slots.isEmpty() || moment.slot in it.slots) }.random(random)
}

/** 句子池构建器：+ 添加句子，during／inSeason／onWeekend／withWeb 为块内句子加限定。 */
internal class AiWelcomePoolBuilder(private val category: AiWelcomeCategory) {
    val items = ArrayList<AiWelcomeSuggestion>()
    private var slots: Set<AiWelcomeSlot> = emptySet()
    private var seasons: Set<AiWelcomeSeason> = emptySet()
    private var weekendOnly = false
    private var needsWeb = false
    private var need: MioWelcomeNeed? = null

    fun requiring(value: MioWelcomeNeed, block: AiWelcomePoolBuilder.() -> Unit) {
        val previous = need
        need = value
        block()
        need = previous
    }

    operator fun String.unaryPlus() = add(this, null)

    /** 相似艺人句：显式登记艺人名。 */
    fun artist(name: String, text: String) = add(text, name)

    fun during(vararg value: AiWelcomeSlot, block: AiWelcomePoolBuilder.() -> Unit) {
        val previous = slots; slots = value.toSet(); block(); slots = previous
    }

    fun inSeason(value: AiWelcomeSeason, block: AiWelcomePoolBuilder.() -> Unit) {
        val previous = seasons; seasons = setOf(value); block(); seasons = previous
    }

    fun onWeekend(block: AiWelcomePoolBuilder.() -> Unit) {
        val previous = weekendOnly; weekendOnly = true; block(); weekendOnly = previous
    }

    fun withWeb(block: AiWelcomePoolBuilder.() -> Unit) {
        val previous = needsWeb; needsWeb = true; block(); needsWeb = previous
    }

    private fun add(text: String, artist: String?) {
        items += AiWelcomeSuggestion(text, category, slots, seasons, weekendOnly, needsWeb, artist, need)
    }
}

/** 非 inline：每个大类的句子编译进各自的方法，避免单个初始化方法超出 JVM 64KB 上限。 */
internal fun aiWelcomePool(category: AiWelcomeCategory, block: AiWelcomePoolBuilder.() -> Unit): List<AiWelcomeSuggestion> =
    AiWelcomePoolBuilder(category).apply(block).items
