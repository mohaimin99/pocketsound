#pragma once

#include <array>
#include <atomic>
#include <cstddef>

namespace pocketsound {

// Wait-free single-producer / single-consumer ring buffer.
// Producer: the UDP receive thread (via JNI). Consumer: the real-time audio callback.
// Neither side ever blocks or allocates.
template <typename T, size_t N>
class SpscQueue {
    static_assert((N & (N - 1)) == 0, "capacity must be a power of two");

public:
    // Returns a slot to fill, or nullptr if the queue is full. Call commit() after filling.
    T *beginPush() {
        const size_t head = head_.load(std::memory_order_relaxed);
        if (head - tail_.load(std::memory_order_acquire) >= N) return nullptr;
        return &buf_[head & (N - 1)];
    }
    void commitPush() { head_.store(head_.load(std::memory_order_relaxed) + 1, std::memory_order_release); }

    // Returns the oldest element, or nullptr if empty. Call commitPop() when done with it.
    const T *front() {
        const size_t tail = tail_.load(std::memory_order_relaxed);
        if (tail == head_.load(std::memory_order_acquire)) return nullptr;
        return &buf_[tail & (N - 1)];
    }
    void commitPop() { tail_.store(tail_.load(std::memory_order_relaxed) + 1, std::memory_order_release); }

    // Consumer side: discard everything currently queued.
    void clear() { tail_.store(head_.load(std::memory_order_acquire), std::memory_order_release); }

private:
    std::array<T, N> buf_{};
    alignas(64) std::atomic<size_t> head_{0};
    alignas(64) std::atomic<size_t> tail_{0};
};

} // namespace pocketsound
