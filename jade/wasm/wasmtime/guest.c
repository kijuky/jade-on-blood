// モジュールのインスタンスを作り、片づけるまで。
//
// どの呼び出しも、失敗したら`jade_wasmtime_problem`に理由が残る。その後は、`jade_wasmtime_close`だけを呼べる。
#include <pthread.h>

#include "shim.h"

static wasm_engine_t *engine;
static pthread_once_t once = PTHREAD_ONCE_INIT;

static void start_engine(void) {
  wasm_config_t *config = wasm_config_new();
  wasmtime_config_consume_fuel_set(config, true);
  // シグナルの扱いは、プロセス全体で1つしかない。Bloodの実行時とぶつからないように、使わせない。
  wasmtime_config_signals_based_traps_set(config, false);
  wasmtime_config_memory_reservation_set(config, 0);
  wasmtime_config_memory_guard_size_set(config, 0);
  // プロトコルの「300段まで、1段の引数とローカル変数が100個まで」を、いちばん大きい128ビットの値でも動かせる大きさ。
  // 残りは、ホストの関数が使う。
  wasmtime_config_max_wasm_stack_set(config, 1024 * 1024);
  wasmtime_config_async_stack_size_set(config, 2 * 1024 * 1024);
  // 自分のスレッドを作らせない。
  wasmtime_config_parallel_compilation_set(config, false);
  // プロトコルの「使ってよいWASMの機能」（WebAssembly 2.0の範囲）に合わせる。上限を付けられないメモリを使うものは、ここで
  // 拒否する。`gc_support`は`externref`に要るので、残す。ホストは参照を渡さないので、中身はいつも`null`になる。
  wasmtime_config_wasm_multi_value_set(config, true);
  wasmtime_config_wasm_bulk_memory_set(config, true);
  wasmtime_config_wasm_reference_types_set(config, true);
  wasmtime_config_wasm_simd_set(config, true);
  wasmtime_config_wasm_relaxed_simd_set(config, false);
  wasmtime_config_wasm_tail_call_set(config, false);
  wasmtime_config_wasm_exceptions_set(config, false);
  wasmtime_config_wasm_gc_set(config, false);
  wasmtime_config_wasm_function_references_set(config, false);
  wasmtime_config_wasm_multi_memory_set(config, false);
  wasmtime_config_wasm_memory64_set(config, false);
  wasmtime_config_wasm_threads_set(config, false);
  wasmtime_config_shared_memory_set(config, false);
  engine = wasm_engine_new_with_config(config);
}

int shim_broken(guest *g, const char *what) {
  strncpy(g->problem, what, sizeof g->problem - 1);
  return BROKEN;
}

int shim_broken_by(guest *g, wasmtime_error_t *error, wasm_trap_t *trap) {
  wasm_byte_vec_t text;
  if (error)
    wasmtime_error_message(error, &text);
  else
    wasm_trap_message(trap, &text);
  size_t length = text.size < sizeof g->problem - 1 ? text.size : sizeof g->problem - 1;
  memcpy(g->problem, text.data, length);
  g->problem[length] = 0;
  wasm_byte_vec_delete(&text);
  if (error) wasmtime_error_delete(error);
  if (trap) wasm_trap_delete(trap);
  return BROKEN;
}

bool shim_set(bytes *to, const uint8_t *at, size_t length) {
  free(to->at);
  to->at = malloc(length ? length : 1);
  to->length = to->at ? length : 0;
  if (to->at && length) memcpy(to->at, at, length);
  return to->at != NULL;
}

guest *jade_wasmtime_open(const uint8_t *own, size_t length) {
  pthread_once(&once, start_engine);
  guest *g = calloc(1, sizeof *g);
  if (!g) abort();
  g->asked = -1;
  g->store = wasmtime_store_new(engine, g, NULL);
  g->linker = wasmtime_linker_new(engine);
  if (!shim_set(&g->own, own, length)) abort();
  return g;
}

// モジュールをロードし、インスタンスを作り始める。続きは`jade_wasmtime_poll`で進める。
int jade_wasmtime_load(guest *g, const uint8_t *code, size_t length, uint32_t memory, uint32_t table, uint32_t tables,
                       uint64_t instructions) {
  g->instructions = instructions < INT64_MAX ? instructions : INT64_MAX;
  wasmtime_store_limiter(g->store, memory, table, 1, tables, 1);
  wasmtime_error_t *error = shim_link(g->linker);
  if (!error) error = wasmtime_module_new(engine, code, length, &g->module);
  if (error) return shim_broken_by(g, error, NULL);
  if (shim_refuel(g)) return BROKEN;
  g->future = wasmtime_linker_instantiate_async(g->linker, shim_context(g), g->module, &g->instance, &g->trap, &g->error);
  return DONE;
}

size_t jade_wasmtime_problem(guest *g, uint8_t *to, size_t length) {
  size_t used = strlen(g->problem);
  if (used > length) used = length;
  memcpy(to, g->problem, used);
  return used;
}

void jade_wasmtime_close(guest *g) {
  if (g->future) wasmtime_call_future_delete(g->future);
  if (g->trap) wasm_trap_delete(g->trap);
  if (g->error) wasmtime_error_delete(g->error);
  if (g->module) wasmtime_module_delete(g->module);
  wasmtime_linker_delete(g->linker);
  wasmtime_store_delete(g->store);
  free(g->own.at);
  free(g->data.at);
  free(g->question.at);
  free(g);
}
