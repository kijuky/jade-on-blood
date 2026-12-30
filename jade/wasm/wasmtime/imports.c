// モジュールに渡す関数。
#include "shim.h"

static const char ABI[] = "jade_agent_1";

// `Import`と同じ順。
static const struct import {
  const char *name;
  int params;
  int result; // 結果の型。無ければ-1。
} IMPORTS[] = {
    {"send", 2, WASM_I32}, {"move", 2, WASM_I32}, {"now", 0, WASM_I64},  {"quit", 0, -1},
    {"state", 2, -1},      {"log", 2, -1},        {"wake_after", 1, -1}, {"self", 2, WASM_I32},
};
enum { IMPORT_COUNT = sizeof IMPORTS / sizeof *IMPORTS, SELF = IMPORT_COUNT - 1 };

static bool answered(void *env) { return ((guest *)env)->asked < 0; }

static const char *own(guest *g, uint8_t *memory, uint64_t size, uint64_t at, uint64_t room, wasmtime_val_t *result) {
  result->of.i32 = (int32_t)g->own.length;
  if (g->own.length > room) return NULL;
  if (at > size || g->own.length > size - at) return "out of bounds";
  memcpy(memory + at, g->own.at, g->own.length);
  return NULL;
}

// 尋ねられたことをコピーし、答えを待たせる。`self`だけは、ここで答える。止めるときは、理由を返す。
static const char *ask(guest *g, int which, wasmtime_caller_t *caller, const wasmtime_val_t *args, wasmtime_val_t *results) {
  g->question.length = 0;
  if (IMPORTS[which].params == 1) {
    uint32_t value = (uint32_t)args[0].of.i32;
    uint8_t digits[4] = {(uint8_t)value, (uint8_t)(value >> 8), (uint8_t)(value >> 16), (uint8_t)(value >> 24)};
    if (!shim_set(&g->question, digits, sizeof digits)) return "out of memory";
  }
  if (IMPORTS[which].params == 2) {
    wasmtime_extern_t memory;
    if (!wasmtime_caller_export_get(caller, "memory", 6, &memory) || memory.kind != WASMTIME_EXTERN_MEMORY) return "no memory";
    wasmtime_context_t *context = wasmtime_caller_context(caller);
    uint8_t *data = wasmtime_memory_data(context, &memory.of.memory);
    uint64_t size = wasmtime_memory_data_size(context, &memory.of.memory);
    uint64_t at = (uint32_t)args[0].of.i32, length = (uint32_t)args[1].of.i32;
    if (which == SELF) return own(g, data, size, at, length, results);
    // 長さが0なら、位置に意味はない。
    if (length > 0 && (at > size || length > size - at)) return "out of bounds";
    if (length > 0 && !shim_set(&g->question, data + at, length)) return "out of memory";
  }
  g->asked = which;
  return NULL;
}

static void imported(void *env, wasmtime_caller_t *caller, const wasmtime_val_t *args, size_t nargs, wasmtime_val_t *results,
                     size_t nresults, wasm_trap_t **trap, wasmtime_async_continuation_t *continuation) {
  (void)nargs;
  guest *g = wasmtime_context_get_data(wasmtime_caller_context(caller));
  int which = (int)(intptr_t)env;
  *continuation = (wasmtime_async_continuation_t){answered, g, NULL};
  g->answer = nresults ? results : NULL;
  if (nresults) *results = (wasmtime_val_t){.kind = IMPORTS[which].result == WASM_I64 ? WASMTIME_I64 : WASMTIME_I32};
  const char *problem = ask(g, which, caller, args, results);
  if (problem) *trap = wasmtime_trap_new(problem, strlen(problem));
}

static wasm_functype_t *type_of(const struct import *i) {
  wasm_valtype_vec_t params, results;
  wasm_valtype_vec_new_uninitialized(&params, (size_t)i->params);
  for (int n = 0; n < i->params; n++) params.data[n] = wasm_valtype_new_i32();
  wasm_valtype_vec_new_uninitialized(&results, i->result < 0 ? 0 : 1);
  if (i->result >= 0) results.data[0] = wasm_valtype_new((wasm_valkind_t)i->result);
  return wasm_functype_new(&params, &results);
}

wasmtime_error_t *shim_link(wasmtime_linker_t *linker) {
  wasmtime_error_t *error = NULL;
  for (int i = 0; !error && i < IMPORT_COUNT; i++) {
    wasm_functype_t *type = type_of(&IMPORTS[i]);
    error = wasmtime_linker_define_async_func(linker, ABI, sizeof ABI - 1, IMPORTS[i].name, strlen(IMPORTS[i].name), type, imported,
                                              (void *)(intptr_t)i, NULL);
    wasm_functype_delete(type);
  }
  return error;
}

// ホストの関数`name`をインポートしているか。リンクできたので、モジュール名は確かめてある。
int jade_wasmtime_imports(guest *g, const char *name, size_t length) {
  wasm_importtype_vec_t all;
  wasmtime_module_imports(g->module, &all);
  int found = 0;
  for (size_t i = 0; i < all.size; i++) {
    const wasm_name_t *it = wasm_importtype_name(all.data[i]);
    if (it->size == length && memcmp(it->data, name, length) == 0) found = 1;
  }
  wasm_importtype_vec_delete(&all);
  return found;
}

int jade_wasmtime_asked(guest *g) { return g->asked; }

size_t jade_wasmtime_question_length(guest *g) { return g->question.length; }

void jade_wasmtime_question(guest *g, uint8_t *to, size_t length) {
  if (length == g->question.length && length > 0) memcpy(to, g->question.at, length);
}

void jade_wasmtime_answer(guest *g, int64_t value) {
  if (g->answer && g->answer->kind == WASMTIME_I64) g->answer->of.i64 = value;
  if (g->answer && g->answer->kind == WASMTIME_I32) g->answer->of.i32 = (int32_t)value;
  g->asked = -1;
}
