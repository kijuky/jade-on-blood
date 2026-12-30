// OpenSSL 3で、メモリーの上だけでTLS 1.3のクライアントを動かす。通信はしない。
#pragma once
#include <openssl/bio.h>
#include <openssl/err.h>
#include <openssl/pem.h>
#include <openssl/ssl.h>
#include <openssl/x509v3.h>
#include <stdint.h>
#include <string.h>

enum { MORE = 0, DONE = 1, CLOSED = 2, BROKEN = -1 };
// `jade_tls_fault`の種類。
enum { FAULT_NONE = 0, FAULT_CERT = 1, FAULT_ALERT = 2, FAULT_OTHER = 3 };

typedef struct {
  SSL_CTX *ctx;
} identity;

typedef struct {
  SSL *ssl;
  BIO *in, *out;
  int alert; // 相手から届いた、致命的な警告。なければ-1。
} conn;
