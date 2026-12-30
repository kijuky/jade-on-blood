// タイマーの取り込み。
#include <stdint.h>

__attribute__((import_module("jade_agent_1"), import_name("wake_after"))) void host_wake_after(uint32_t ms);

void jade_agent_wake_after(uint32_t ms) { host_wake_after(ms); }
