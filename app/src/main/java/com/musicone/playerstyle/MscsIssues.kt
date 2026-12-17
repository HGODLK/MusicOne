package com.musicone.playerstyle

/** 一次检查收集到的全部问题；[fixes] 是超出范围后被收到边界的数值，不算错误。 */
internal class MscsIssueLog {
    val errors = LinkedHashSet<String>()
    val fixes = LinkedHashSet<String>()

    fun failed(error: Exception) {
        if (error is IllegalArgumentException) errors += error.message ?: "内容不合规范"
        // 前面已经有内容写错时，后面的规则可能因此读不到东西，这类连带异常不单独报告。
        else if (errors.isEmpty()) throw error
    }
}

internal val mscsIssueLog = ThreadLocal<MscsIssueLog?>()

/**
 * 校验规则里互不依赖的一小段。平时出错照常抛出；在 [collectMscsIssues] 里改为记下错误，接着查后面的。
 * 出错时返回 [fallback]。
 */
internal inline fun <T> mscsGuard(fallback: T, block: () -> T): T {
    val log = mscsIssueLog.get() ?: return block()
    return try { block() } catch (error: Exception) { log.failed(error); fallback }
}

internal inline fun mscsGuard(block: () -> Unit) = mscsGuard(Unit, block)

internal fun mscsClamped(label: String, key: String, raw: Number, used: Double) {
    if (raw.toDouble() != used) mscsIssueLog.get()?.fixes?.add("$label.$key：${mscsNumberText(raw.toDouble())} → ${mscsNumberText(used)}")
}

internal fun mscsNumberText(value: Double): String =
    if (value == Math.rint(value) && Math.abs(value) < 1e12) value.toLong().toString() else value.toString()

/** 用导入时的同一套规则检查，一次查完全部问题。[block] 会就地规范化清单，传副本进来。 */
internal fun collectMscsIssues(block: () -> Unit): MscsIssueLog {
    val log = MscsIssueLog()
    mscsIssueLog.set(log)
    try { mscsGuard(block) } finally { mscsIssueLog.remove() }
    return log
}
