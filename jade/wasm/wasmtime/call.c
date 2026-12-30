// 公開された関数を呼び、終わるか、尋ねられるまで進める。
#include <inttypes.h>
#include <stdio.h>

#include "shim.h"

// これだけの命令ごとに、いったん戻る。長くても数十ミリ秒にあたる。
static const uint64_t YIELD_EVERY = 10 * 1000 * 1000;

int shim_refuel(guest *g) {
  // 1つ多く渡しておくと、使い切ったときが、上限を超えたときになる。
  wasmtime_error_t *error = wasmtime_context_set_fuel(shim_context(g), g->instructions + 1);
  if (!error) error = wasmtime_context_fuel_async_yield_interval(shim_context(g), YIELD_EVERY);
  return error ? shim_broken_by(g, error, NULL) : DONE;
}

static int exhausted(guest *g) {
  snprintf(g->problem, sizeof g->problem, "ran more than %" PRIu64 " instructions", g->instructions);
  return BROKEN;
}

// 終わった呼び出しが、上限を超えていないか。最後の繰り返しより後の分は、Wasmtimeが途中で確かめない。
static bool within(guest *g) {
  uint64_t left = 0;
  wasmtime_error_t *error = wasmtime_context_get_fuel(shim_context(g), &left);
  if (error) wasmtime_error_delete(error);
  return left > 0;
}

static bool out_of_fuel(const wasm_trap_t *trap) {
  wasmtime_trap_code_t code;
  return trap && wasmtime_trap_code(trap, &code) && code == WASMTIME_TRAP_CODE_OUT_OF_FUEL;
}

static bool find(guest *g, const char *name, size_t length, wasmtime_extern_t *found) {
  return wasmtime_instance_export_get(shim_context(g), &g->instance, name, length, found);
}

static bool all_i32(const wasm_valtype_vec_t *types, size_t count) {
  bool fits = types->size == count;
  for (size_t i = 0; fits && i < count; i++) fits = wasm_valtype_kind(types->data[i]) == WASM_I32;
  return fits;
}

// `name`が、`i32`を`params`個取り、`results`個返す関数として公開されているか。
int jade_wasmtime_exports(guest *g, const char *name, size_t length, uint32_t params, uint32_t results) {
  wasmtime_extern_t found;
  if (!find(g, name, length, &found) || found.kind != WASMTIME_EXTERN_FUNC) return 0;
  wasm_functype_t *type = wasmtime_func_type(shim_context(g), &found.of.func);
  bool fits = all_i32(wasm_functype_params(type), params) && all_i32(wasm_functype_results(type), results);
  wasm_functype_delete(type);
  return fits;
}

static bool find_memory(guest *g, wasmtime_extern_t *found) { return find(g, "memory", 6, found) && found->kind == WASMTIME_EXTERN_MEMORY; }

int jade_wasmtime_has_memory(guest *g) {
  wasmtime_extern_t found;
  return find_memory(g, &found);
}

static void begin(guest *g, wasmtime_func_t f, uint32_t first, uint32_t second, size_t nargs, size_t nresults) {
  g->running = f;
  g->args[0] = (wasmtime_val_t){.kind = WASMTIME_I32, .of.i32 = (int32_t)first};
  g->args[1] = (wasmtime_val_t){.kind = WASMTIME_I32, .of.i32 = (int32_t)second};
  g->future = wasmtime_func_call_async(shim_context(g), &g->running, g->args, nargs, &g->result, nresults, &g->trap, &g->error);
}

// `name`を呼び始める。型は`jade_wasmtime_exports`で確かめてあること。`passing`なら、`data`を置いた位置と長さを渡す。
int jade_wasmtime_call(guest *g, const char *name, size_t name_length, uint32_t passing, const uint8_t *data, size_t length) {
  wasmtime_extern_t found, alloc;
  if (g->future) return shim_broken(g, "another call is running");
  if (shim_refuel(g)) return BROKEN;
  if (!find(g, name, name_length, &found) || !find(g, "alloc", 5, &alloc)) return shim_broken(g, "no such export");
  if (length == 0) {
    begin(g, found.of.func, 0, 0, passing ? 2 : 0, 0);
    return DONE;
  }
  if (length > INT32_MAX || !shim_set(&g->data, data, length)) return shim_broken(g, "too long");
  g->next = found.of.func;
  g->allocating = true;
  begin(g, alloc.of.func, (uint32_t)length, 0, 1, 1);
  return DONE;
}

static int pass(guest *g) {
  wasmtime_extern_t memory;
  uint32_t at = (uint32_t)g->result.of.i32;
  g->allocating = false;
  if (at == 0) return shim_broken(g, "alloc failed");
  if (!find_memory(g, &memory)) return shim_broken(g, "no memory");
  uint64_t size = wasmtime_memory_data_size(shim_context(g), &memory.of.memory);
  if (at > size || g->data.length > size - at) return shim_broken(g, "alloc gave a place out of bounds");
  memcpy(wasmtime_memory_data(shim_context(g), &memory.of.memory) + at, g->data.at, g->data.length);
  if (shim_refuel(g)) return BROKEN;
  begin(g, g->next, at, (uint32_t)g->data.length, 2, 0);
  return BUSY;
}

int jade_wasmtime_poll(guest *g) {
  if (!g->future) return shim_broken(g, "nothing to run");
  if (!wasmtime_call_future_poll(g->future)) return g->asked < 0 ? BUSY : ASKED;
  wasmtime_call_future_delete(g->future);
  g->future = NULL;
  if (out_of_fuel(g->trap)) return exhausted(g);
  if (g->error || g->trap) {
    wasmtime_error_t *error = g->error;
    wasm_trap_t *trap = g->trap;
    g->error = NULL;
    g->trap = NULL;
    return shim_broken_by(g, error, trap);
  }
  if (!within(g)) return exhausted(g);
  return g->allocating ? pass(g) : DONE;
}
