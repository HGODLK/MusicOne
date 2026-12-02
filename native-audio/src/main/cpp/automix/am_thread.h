// 自然过渡引擎：混音线程的后台模式。混音期间把当前线程降到最低优先级并限定在小核上，
// 让界面线程与渲染线程独占大核；临近切入点时可提前恢复，保证按时混完。
#pragma once

#include <sched.h>

#include <string>

namespace automix {

class BackgroundThreadScope {
public:
    /** enable=false 时什么也不做。 */
    explicit BackgroundThreadScope(bool enable);
    ~BackgroundThreadScope();
    BackgroundThreadScope(const BackgroundThreadScope &) = delete;
    BackgroundThreadScope &operator=(const BackgroundThreadScope &) = delete;

    /** 提前恢复原优先级与原核心集合（可重复调用）。 */
    void restore();
    bool active() const { return niceSet_ || affinitySet_; }
    /** 生效情况，写进混音日志。 */
    const std::string &note() const { return note_; }

private:
    int oldNice_ = 0;
    bool niceSet_ = false;
    cpu_set_t oldSet_{};
    bool affinitySet_ = false;
    std::string note_;
};

}  // namespace automix
