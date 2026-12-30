// WasmtimeのC APIのうち、`jade.wasm`が要る分だけを、数とバイト列のやり取りにしたもの。
//
// モジュールがホストの関数を呼ぶと、専用のスタックの上で止まり、`jade_wasmtime_poll`が戻る。答えを渡して
// もう一度呼ぶと続く。こちらからBloodを呼び返すことはない。長い計算の途中でも、ときどき戻る。
#pragma once
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <wasmtime.h>

enum turn { BROKEN = -1, DONE = 0, BUSY = 1, ASKED = 2 };

typedef struct {
  uint8_t *at;
  size_t length;
} bytes;

typedef struct {
  wasmtime_store_t *store;
  wasmtime_linker_t *linker;
  wasmtime_module_t *module;
  wasmtime_instance_t instance;
  bytes own; // `self`が返すもの。
  uint64_t instructions; // 1回の呼び出しで動かす命令の数の上限。

  // 進めている呼び出し。`future`は、終わるまで、呼んだ関数も引数もここから読む。
  wasmtime_call_future_t *future;
  wasmtime_func_t running;
  wasm_trap_t *trap;
  wasmtime_error_t *error;
  wasmtime_val_t args[2];
  wasmtime_val_t result;

  // `alloc`が場所を返したら、`data`を書いて`next`を呼ぶ。
  bool allocating;
  wasmtime_func_t next;
  bytes data;

  // 答えを待っているインポートの番号。無ければ-1。
  int asked;
  bytes question;
  wasmtime_val_t *answer;

  char problem[256];
} guest;

// 失敗した理由を残して、`BROKEN`を返す。
int shim_broken(guest *g, const char *what);
int shim_broken_by(guest *g, wasmtime_error_t *error, wasm_trap_t *trap);

// `at`からのコピーを取る。置き場所がなければ`false`。
bool shim_set(bytes *to, const uint8_t *at, size_t length);

// モジュールに渡す関数を、`linker`に載せる。
wasmtime_error_t *shim_link(wasmtime_linker_t *linker);

// 命令を0から数え直す。計算の途中でも、ときどき戻るようにする。
int shim_refuel(guest *g);

static inline wasmtime_context_t *shim_context(guest *g) { return wasmtime_store_context(g->store); }
