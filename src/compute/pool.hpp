// StemDeck Android: a process-wide thread pool, so the heavy maths inside
// one segment can use every core.
//
// The engine separates several segments at once (one worker thread each,
// as many as memory allows). Each worker's large matrix products are cut
// into small column chunks that any idle core picks up, the calling worker
// included. Chunks are handed out one at a time, so fast and slow cores
// (big.LITTLE) each take as many as they can.
#pragma once

#include <cstddef>
#include <functional>

namespace sdpool
{
// Total threads doing maths, the callers included. 0 = all cores (all fast
// cores while big-cores-only is on).
void set_threads(int n);
int threads();

// Big-cores-only: the pool's threads run only on the fast cores of a
// big.LITTLE CPU (the four Cortex-A715 of a Dimensity 8300, not the four
// A510). Fast = max clock at least 85 % of the fastest core's. Off = every
// core, no pinning. Takes effect at the next set_threads(). Returns the
// number of fast cores, 0 when the clocks could not be read (then nothing
// is pinned).
int set_big_cores_only(bool on);

// Pins the calling thread to the fast cores while big-cores-only is on;
// does nothing otherwise. For threads that do maths outside the pool.
void pin_caller();

// Runs fn(i) for i in [0, n), spread over the pool. Returns when all done.
// Safe to call from several threads at once, and from inside a task (then
// it runs inline).
void parallel_for(int n, const std::function<void(int)> &fn);
} // namespace sdpool
