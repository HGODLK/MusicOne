// 自然过渡引擎：混音避让检查点。引擎在各阶段之间与长循环里调用 yieldPoint()，
// 宿主在钩子里判断界面是否即将切句等，需要时阻塞当前线程片刻；没有钩子时只做一次判空。
#pragma once

#include <cstdint>

namespace automix {

struct MixYield {
    /** stage 为阶段名（长循环里的检查点为空）；钩子内可阻塞。 */
    void (*fn)(void *ctx, const char *stage) = nullptr;
    void *ctx = nullptr;
    /** 两次调用钩子的最短间隔（纳秒），避免长循环里频繁回调宿主。 */
    int64_t intervalNs = 8'000'000;
    int64_t lastNs = 0;
};

/** 当前线程的钩子（混音在单线程上执行）。 */
extern thread_local MixYield *tlsMixYield;

void yieldSlow(const char *stage);

inline void yieldPoint(const char *stage = nullptr) {
    if (tlsMixYield) yieldSlow(stage);
}

/** 作用域内为当前线程挂上钩子，退出时恢复。 */
struct MixYieldScope {
    MixYield *prev;
    explicit MixYieldScope(MixYield *y) : prev(tlsMixYield) { tlsMixYield = y; }
    ~MixYieldScope() { tlsMixYield = prev; }
    MixYieldScope(const MixYieldScope &) = delete;
    MixYieldScope &operator=(const MixYieldScope &) = delete;
};

}  // namespace automix
