#include "am_store.h"

#include <algorithm>
#include <cstring>
#include <numeric>

#include "am_mix.h"

namespace automix {

namespace {
constexpr long CONTEXT_FRAMES = 4096;
}

PcmStore::PcmStore(int inRate, bool keepTail, double seconds) : inRate_(inRate), keepTail_(keepTail) {
    long g = std::gcd((long)inRate, (long)WORK_SR);
    p_ = inRate / g;
    q_ = WORK_SR / g;
    context_ = inRate == WORK_SR ? 0 : p_ * ((CONTEXT_FRAMES + p_ - 1) / p_);
    chunk_ = p_ * std::max(1L, ((long)inRate * 5) / p_);
    keepOut_ = (long)(seconds * WORK_SR) + (long)WORK_SR * 2L;
    // 单次出块最多 (chunk + context) 个输入帧换算的输出，留两块余量
    long blockOut = (chunk_ + context_) * q_ / p_ + 2;
    cap_ = keepOut_ + 2 * blockOut;
}

void PcmStore::push(const float *interleaved, long frames) {
    if (frames <= 0) return;
    size_t need = (size_t)(pendingFrames_ + frames) * 2;
    if (pending_.size() < need) pending_.resize(std::max(need, pending_.size() * 2));
    std::memcpy(pending_.data() + pendingFrames_ * 2, interleaved, (size_t)frames * 2 * sizeof(float));
    pendingFrames_ += frames;
    while (pendingStart_ + pendingFrames_ >= nextIn_ + chunk_ + context_) emit(nextIn_ + chunk_, false);
}

void PcmStore::emit(long endIn, bool last) {
    if (headComplete()) { pendingFrames_ = 0; return; }
    long leftCtx = nextIn_ - pendingStart_;
    long rightIn = last ? pendingStart_ + pendingFrames_ : endIn + context_;
    long n = rightIn - pendingStart_;
    Stereo seg;
    seg.resize((size_t)n);
    for (long i = 0; i < n; ++i) { seg.L[i] = pending_[2 * i]; seg.R[i] = pending_[2 * i + 1]; }
    Stereo res = inRate_ == WORK_SR ? std::move(seg) : resamplePoly(seg, (int)q_, (int)p_);
    long skip = leftCtx * q_ / p_;
    long keep = last ? ((long)res.n() - skip) : ((endIn - nextIn_) * q_ / p_);
    keep = std::min(keep, (long)res.n() - skip);
    if (keep > 0) append(res, skip, keep);
    if (keepTail_) dropBefore(outEnd() - keepOut_);
    // 留下新的左侧上下文
    long newStart = std::max(0L, endIn - context_);
    long drop = std::max(0L, std::min(newStart - pendingStart_, pendingFrames_));
    if (drop > 0) {
        std::memmove(pending_.data(), pending_.data() + drop * 2, (size_t)(pendingFrames_ - drop) * 2 * sizeof(float));
        pendingFrames_ -= drop;
        pendingStart_ += drop;
    }
    nextIn_ = endIn;
}

void PcmStore::append(const Stereo &res, long from, long n) {
    if ((long)L_.size() < cap_) { L_.resize((size_t)cap_); R_.resize((size_t)cap_); }
    if (count_ + n > cap_) {
        if (keepTail_) {
            // 只丢追加后本来就会被 dropBefore 丢掉的最早数据（cap_ ≥ keepOut_）
            long over = count_ + n - cap_;
            long d = std::min(over, count_);
            dropBefore(outStart_ + d);
            if (n > cap_) { from += n - cap_; outStart_ += n - cap_ - count_; n = cap_; }
        } else {
            // 只解开头时超出预估：排回顺序后扩容兜底
            linearize();
            cap_ = count_ + n;
            L_.resize((size_t)cap_);
            R_.resize((size_t)cap_);
        }
    }
    long w = (ring_ + count_) % cap_;
    long first = std::min(n, cap_ - w);
    std::copy(res.L.begin() + from, res.L.begin() + from + first, L_.begin() + w);
    std::copy(res.R.begin() + from, res.R.begin() + from + first, R_.begin() + w);
    if (n > first) {
        std::copy(res.L.begin() + from + first, res.L.begin() + from + n, L_.begin());
        std::copy(res.R.begin() + from + first, res.R.begin() + from + n, R_.begin());
    }
    count_ += n;
}

void PcmStore::dropBefore(long frame) {
    long n = std::max(0L, std::min(frame - outStart_, frames()));
    if (n == 0) return;
    ring_ = (ring_ + n) % cap_;
    count_ -= n;
    outStart_ += n;
    if (count_ == 0) ring_ = 0;
}

void PcmStore::linearize() {
    if (ring_ == 0) return;
    std::rotate(L_.begin(), L_.begin() + ring_, L_.end());
    std::rotate(R_.begin(), R_.begin() + ring_, R_.end());
    ring_ = 0;
}

void PcmStore::finish() {
    if (pendingStart_ + pendingFrames_ > nextIn_) emit(pendingStart_ + pendingFrames_, true);
    std::vector<float>().swap(pending_);
    pendingFrames_ = 0;
}

long PcmStore::totalOut(long nativeFrames) const {
    return (long)std::ceil((double)nativeFrames * (double)q_ / (double)p_);
}

Stereo PcmStore::slice(long start, long n) const {
    Stereo s;
    start = std::max(0L, std::min(start, frames()));
    n = std::max(0L, std::min(n, frames() - start));
    s.resize((size_t)n);
    if (n == 0) return s;
    long b = (ring_ + start) % cap_;
    long first = std::min(n, cap_ - b);
    std::copy(L_.begin() + b, L_.begin() + b + first, s.L.begin());
    std::copy(R_.begin() + b, R_.begin() + b + first, s.R.begin());
    if (n > first) {
        std::copy(L_.begin(), L_.begin() + (n - first), s.L.begin() + first);
        std::copy(R_.begin(), R_.begin() + (n - first), s.R.begin() + first);
    }
    return s;
}

Stereo PcmStore::take() {
    // 原地排回顺序后截到有效长度：不再分配，容量只比数据多两块余量
    linearize();
    L_.resize((size_t)count_);
    R_.resize((size_t)count_);
    Stereo s;
    s.L = std::move(L_);
    s.R = std::move(R_);
    L_.clear();
    R_.clear();
    count_ = 0;
    ring_ = 0;
    return s;
}

}  // namespace automix
