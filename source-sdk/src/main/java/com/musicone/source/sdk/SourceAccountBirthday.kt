package com.musicone.source.sdk

/**
 * 当前登录账号的生日，供宿主展示或计算生日相关提醒。
 * year 允许为 null：平台隐藏年份或只公开月日时只填 month 与 day。
 * month 取 1..12，day 必须是当月真实存在的日期（含闰年校验）；无法给出有效月日时提供方应整体返回 null。
 */
data class SourceBirthday(
    val year: Int?,
    val month: Int,
    val day: Int,
)

/**
 * 可选能力：由 SourceEntry 本身实现，宿主运行时通过 `entry as? SourceAccountBirthdayProvider` 判断。
 * 只新增此数据类与接口，不给 SourceEntry、SourceAuthentication 等现有类型增加成员，保证旧音源包二进制兼容。
 * 语义：
 * - 只读能力：只读取当前已登录账号的生日，不修改任何账号资料；
 * - 使用音源自己的网络请求与缓存，不要求宿主代发请求或猜测平台字段；
 * - 账号未登录、平台未设置或隐藏生日、请求失败或日期非法时返回 null；
 * - 协程取消时照常抛出 CancellationException，不要吞掉。
 */
interface SourceAccountBirthdayProvider {
    suspend fun birthday(): SourceBirthday?
}