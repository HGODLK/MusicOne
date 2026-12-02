#include "am_thread.h"

#include <sys/resource.h>
#include <unistd.h>

#include <cerrno>
#include <cstdio>
#include <vector>

namespace automix {

namespace {

/** 最低档优先级（对应 THREAD_PRIORITY_LOWEST）。 */
constexpr int LOWEST_NICE = 19;

/** 读某个核心的最高频率（kHz），读不到返回 -1。 */
long maxFreqKhz(int cpu) {
    char path[96];
    std::snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu);
    FILE *f = std::fopen(path, "r");
    if (!f) return -1;
    long v = -1;
    if (std::fscanf(f, "%ld", &v) != 1) v = -1;
    std::fclose(f);
    return v;
}

/** 小核集合：允许运行的核心里最高频率最低的那一档；各核一样或读不到频率时返回空集。 */
cpu_set_t littleCores(const cpu_set_t &allowed, std::string &desc) {
    cpu_set_t out;
    CPU_ZERO(&out);
    long n = sysconf(_SC_NPROCESSORS_CONF);
    if (n <= 0 || n > CPU_SETSIZE) return out;
    std::vector<long> freq((size_t)n, -1);
    long lo = -1, hi = -1;
    for (int c = 0; c < n; ++c) {
        if (!CPU_ISSET(c, &allowed)) continue;
        freq[c] = maxFreqKhz(c);
        if (freq[c] <= 0) return out;
        if (lo < 0 || freq[c] < lo) lo = freq[c];
        if (freq[c] > hi) hi = freq[c];
    }
    if (lo <= 0 || lo == hi) return out;
    for (int c = 0; c < n; ++c) {
        if (freq[c] != lo) continue;
        CPU_SET(c, &out);
        desc += (desc.empty() ? "" : ",") + std::to_string(c);
    }
    return out;
}

}  // namespace

BackgroundThreadScope::BackgroundThreadScope(bool enable) {
    if (!enable) { note_ = "混音线程：未启用后台模式"; return; }
    // Linux 上 who=0 指当前线程
    errno = 0;
    int nice = getpriority(PRIO_PROCESS, 0);
    if (errno == 0 && setpriority(PRIO_PROCESS, 0, LOWEST_NICE) == 0) {
        oldNice_ = nice;
        niceSet_ = true;
    }
    std::string cores;
    if (sched_getaffinity(0, sizeof oldSet_, &oldSet_) == 0) {
        cpu_set_t little = littleCores(oldSet_, cores);
        if (CPU_COUNT(&little) > 0 && sched_setaffinity(0, sizeof little, &little) == 0) affinitySet_ = true;
    }
    note_ = std::string("混音线程：") + (niceSet_ ? "优先级 " + std::to_string(nice) + "→" + std::to_string(LOWEST_NICE) : "优先级未改") +
            "，" + (affinitySet_ ? "限定小核 " + cores : "未限定核心");
}

void BackgroundThreadScope::restore() {
    if (affinitySet_) {
        // 恢复成全部核心，由系统按应用当前所在的 cpuset 收窄（期间应用可能已切到前台或后台）；失败再退回原集合
        cpu_set_t all;
        CPU_ZERO(&all);
        long n = sysconf(_SC_NPROCESSORS_CONF);
        for (long c = 0; c < n && c < CPU_SETSIZE; ++c) CPU_SET(c, &all);
        if (sched_setaffinity(0, sizeof all, &all) != 0) sched_setaffinity(0, sizeof oldSet_, &oldSet_);
        affinitySet_ = false;
    }
    if (niceSet_) { setpriority(PRIO_PROCESS, 0, oldNice_); niceSet_ = false; }
}

BackgroundThreadScope::~BackgroundThreadScope() { restore(); }

}  // namespace automix
