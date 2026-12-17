// 旧版自建播放页二进制空壳：仅供已编译旧音源包加载、校验和构造时链接，宿主不再查询或调用。
// 新音源不得使用；正式契约见音源清单 players 字段。
package com.musicone.source.sdk

/** 可选扩展，不给旧包的声明构造器和枚举添加参数。 */
interface SourcePlayerTabletForms {
    val supportsTabletPortrait: Boolean
    val supportsTabletLandscape: Boolean
}

/** 手机旋转不更换页面实例，正反横屏按宿主视觉坐标区分。 */
interface SourcePlayerEnvironment {
    val rotationDegrees: Int
    val tabletLandscape: Boolean
    val playerId: String
}
