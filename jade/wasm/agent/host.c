// ホストの関数の取り込みと、`alloc`。Bloodの側からは、どちらも書けない。
#include <stddef.h>
#include <stdint.h>

#define IMPORT(name) __attribute__((import_module("jade_agent_1"), import_name(name)))

IMPORT("send") int32_t host_send(const uint8_t *text, uint32_t length);
IMPORT("self") uint32_t host_self(uint8_t *to, uint32_t room);
IMPORT("now") int64_t host_now(void);
IMPORT("move") int32_t host_move(const uint8_t *dock, uint32_t length);
IMPORT("quit") void host_quit(void);
IMPORT("state") void host_state(const uint8_t *data, uint32_t length);
IMPORT("log") void host_log(const uint8_t *text, uint32_t length);

int32_t jade_agent_send(const uint8_t *text, size_t length) { return host_send(text, length); }
uint32_t jade_agent_self(uint8_t *to, size_t room) { return host_self(to, room); }
int64_t jade_agent_now(void) { return host_now(); }
int32_t jade_agent_move(const uint8_t *dock, size_t length) { return host_move(dock, length); }
void jade_agent_quit(void) { host_quit(); }
void jade_agent_state(const uint8_t *data, size_t length) { host_state(data, length); }
void jade_agent_log(const uint8_t *text, size_t length) { host_log(text, length); }

void jade_agent_trap(void) { __builtin_trap(); }

// エージェントの状態の、`std.hot`の番号。
static uint64_t kept;
void jade_agent_keep(uint64_t handle) { kept = handle; }
uint64_t jade_agent_kept(void) { return kept; }

// Bloodの実行時が公開する、書き込み用の場所。
void *blood_alloc(size_t length, size_t align);
void blood_free(void *at, size_t length);

// 渡されるものは1度に1つなので、前の場所は、次を頼まれたときに返せる。
static uint8_t *room;
static uint32_t room_length;

__attribute__((export_name("alloc"))) uint8_t *jade_agent_alloc(uint32_t length) {
  if (room) blood_free(room, room_length);
  room = blood_alloc(length, 16);
  room_length = length;
  return room;
}
