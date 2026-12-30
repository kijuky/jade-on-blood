// 見せる証明書と鍵。
#include "shim.h"

#define SIGNATURES \
  "ecdsa_secp256r1_sha256:ecdsa_secp384r1_sha384:ed25519:" \
  "rsa_pss_rsae_sha256:rsa_pss_rsae_sha384:rsa_pss_rsae_sha512:" \
  "rsa_pss_pss_sha256:rsa_pss_pss_sha384:rsa_pss_pss_sha512:" \
  "rsa_pkcs1_sha256:rsa_pkcs1_sha384:rsa_pkcs1_sha512"

static int no_password(char *buf, int size, int writing, void *data) {
  (void)buf, (void)size, (void)writing, (void)data;
  return 0;
}

// 1枚目を自分のもの、残りを途中の発行元とする。
static int use_chain(SSL_CTX *ctx, const uint8_t *pem, size_t length) {
  BIO *in = BIO_new_mem_buf(pem, (int)length);
  X509 *leaf = in ? PEM_read_bio_X509(in, NULL, no_password, NULL) : NULL;
  int ok = leaf && SSL_CTX_use_certificate(ctx, leaf) == 1;
  X509_free(leaf);
  X509 *next;
  while (ok && (next = PEM_read_bio_X509(in, NULL, no_password, NULL))) {
    ok = SSL_CTX_add_extra_chain_cert(ctx, next) == 1; // 所有権が移る
    if (!ok) X509_free(next);
  }
  BIO_free(in);
  return ok;
}

static int use_key(SSL_CTX *ctx, const uint8_t *pem, size_t length) {
  BIO *in = BIO_new_mem_buf(pem, (int)length);
  EVP_PKEY *key = in ? PEM_read_bio_PrivateKey(in, NULL, no_password, NULL) : NULL;
  int ok = key && SSL_CTX_use_PrivateKey(ctx, key) == 1 && SSL_CTX_check_private_key(ctx) == 1;
  EVP_PKEY_free(key);
  BIO_free(in);
  return ok;
}

void jade_tls_identity_free(identity *id) {
  if (!id) return;
  SSL_CTX_free(id->ctx);
  OPENSSL_free(id);
}

// 読めないか、鍵が証明書と合わなければNULL。
identity *jade_tls_identity(const uint8_t *chain, size_t chain_length, const uint8_t *key, size_t key_length) {
  ERR_clear_error();
  // 設定のファイルで、動きが変わらないように。
  if (OPENSSL_init_ssl(OPENSSL_INIT_NO_LOAD_CONFIG, NULL) != 1) return NULL;
  if (chain_length > INT32_MAX || key_length > INT32_MAX) return NULL;
  identity *id = OPENSSL_zalloc(sizeof *id);
  if (!id) return NULL;
  id->ctx = SSL_CTX_new(TLS_method());
  int ok = id->ctx && SSL_CTX_set_min_proto_version(id->ctx, TLS1_3_VERSION) == 1;
  // `tls`が名前を持つものだけを使う。最後の3つは、証明書の署名のため。
  ok = ok && SSL_CTX_set1_groups_list(id->ctx, "X25519:P-256:P-384") == 1 &&
       SSL_CTX_set_ciphersuites(id->ctx, "TLS_AES_128_GCM_SHA256:TLS_AES_256_GCM_SHA384:TLS_CHACHA20_POLY1305_SHA256") == 1 &&
       SSL_CTX_set1_sigalgs_list(id->ctx, SIGNATURES) == 1;
  if (ok) {
    SSL_CTX_set_security_level(id->ctx, 2);
    SSL_CTX_set_session_cache_mode(id->ctx, SSL_SESS_CACHE_OFF);
    SSL_CTX_set_verify(id->ctx, SSL_VERIFY_PEER, NULL);
    SSL_CTX_set_num_tickets(id->ctx, 0);
    ok = use_chain(id->ctx, chain, chain_length) && use_key(id->ctx, key, key_length);
  }
  ERR_clear_error();
  if (ok) return id;
  jade_tls_identity_free(id);
  return NULL;
}
