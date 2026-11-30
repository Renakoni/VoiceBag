#pragma once

#include <algorithm>
#include <fstream>
#include <limits>
#include <sched.h>
#include <string>

inline void prefer_performance_cores(const cpu_set_t& allowed, int threads) {
    int capacity[CPU_SETSIZE]{};
    int lowest = std::numeric_limits<int>::max();
    for (int cpu = 0; cpu < CPU_SETSIZE; ++cpu) {
        if (!CPU_ISSET(cpu, &allowed)) continue;
        std::ifstream value("/sys/devices/system/cpu/cpu" + std::to_string(cpu) + "/cpu_capacity");
        if (!(value >> capacity[cpu]) || capacity[cpu] <= 0) return;
        lowest = std::min(lowest, capacity[cpu]);
    }
    cpu_set_t preferred;
    CPU_ZERO(&preferred);
    for (int cpu = 0; cpu < CPU_SETSIZE; ++cpu) {
        if (capacity[cpu] > lowest) CPU_SET(cpu, &preferred);
    }
    if (CPU_COUNT(&preferred) >= threads) sched_setaffinity(0, sizeof(preferred), &preferred);
}
