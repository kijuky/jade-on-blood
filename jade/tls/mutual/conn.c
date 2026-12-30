// 1本の接続の、暗号化の途中のもの。
#include "shim.h"

static void note_alert(const SSL *ssl, int where, int value) {
  conn *c = SSL_get_app_data(ssl);
  if (c && (where & SSL_CB_READ_ALERT) == SSL_CB_READ_ALERT && (value >> 8) == SSL3_AL_FATAL) c->alert = value & 0xff;
}

void jade_tls_conn_free(conn *c) {
  SSL_free(c->ssl); // 2つのBIOも一緒に消える
  OPENSSL_free(c);
}

// `now`は、証明書の期限を確かめる時刻。
static conn *begin(identity *id, int64_t now) {
  conn *c = OPENSSL_zalloc(sizeof *c);
  if (!c) return NULL;
  c->alert = -1;
  c->ssl = SSL_new(id->ctx);
  c->in = BIO_new(BIO_s_mem());
  c->out = BIO_new(BIO_s_mem());
  if (!c->ssl || !c->in || !c->out) {
    BIO_free(c->in);
    BIO_free(c->out);
    jade_tls_conn_free(c);
    return NULL;
  }
  BIO_set_mem_eof_return(c->in, -1); // 空は、終わりではなく、続きを待つこと
  BIO_set_mem_eof_return(c->out, -1);
  SSL_set_bio(c->ssl, c->in, c->out);
  SSL_set_app_data(c->ssl, c);
  SSL_set_info_callback(c->ssl, note_alert);
  X509_VERIFY_PARAM *param = SSL_get0_param(c->ssl);
  X509_VERIFY_PARAM_set_time(param, (time_t)now);
  // 信用すると渡されたものは、途中の発行元でも、そこで終わりにしてよい。
  X509_VERIFY_PARAM_set_flags(param, X509_V_FLAG_PARTIAL_CHAIN);
  X509_STORE *store = X509_STORE_new();
  if (store && SSL_set0_verify_cert_store(c->ssl, store) == 1) return c;
  X509_STORE_free(store);
  jade_tls_conn_free(c);
  return NULL;
}

// 受けた側。`ask`なら、相手にも証明書を求め、見せなければ拒否する。
conn *jade_tls_visit(identity *id, uint32_t ask, int64_t now) {
  ERR_clear_error();
  conn *c = id ? begin(id, now) : NULL;
  if (!c) return NULL;
  SSL_set_accept_state(c->ssl);
  SSL_set_verify(c->ssl, ask ? SSL_VERIFY_PEER | SSL_VERIFY_FAIL_IF_NO_PEER_CERT : SSL_VERIFY_NONE, NULL);
  return c;
}

// つなぐ側。`address`なら、`name`はIPのアドレスの、4バイトか16バイト。
conn *jade_tls_conn(identity *id, const uint8_t *name, size_t length, uint32_t address, int64_t now) {
  char text[256];
  ERR_clear_error();
  if (!id || length == 0 || length >= sizeof text || (!address && memchr(name, 0, length))) return NULL;
  memcpy(text, name, length);
  text[length] = 0;
  conn *c = begin(id, now);
  if (!c) return NULL;
  SSL_set_connect_state(c->ssl);
  X509_VERIFY_PARAM *param = SSL_get0_param(c->ssl);
  // 名前はSANだけを見る。古い書き方の名前（CN）は使わない。
  X509_VERIFY_PARAM_set_hostflags(param, X509_CHECK_FLAG_NEVER_CHECK_SUBJECT | X509_CHECK_FLAG_NO_PARTIAL_WILDCARDS);
  int ok = address ? X509_VERIFY_PARAM_set1_ip(param, name, length) == 1
                   : X509_VERIFY_PARAM_set1_host(param, text, 0) == 1 && SSL_set_tlsext_host_name(c->ssl, text) == 1;
  if (ok) return c;
  jade_tls_conn_free(c);
  return NULL;
}

// 信用する証明書を足す。
int jade_tls_trust(conn *c, const uint8_t *der, size_t length) {
  X509_STORE *store = NULL;
  ERR_clear_error();
  SSL_get0_verify_cert_store(c->ssl, &store);
  X509 *cert = d2i_X509(NULL, &der, (long)length);
  int ok = store && cert && X509_STORE_add_cert(store, cert) == 1;
  X509_free(cert);
  return ok ? DONE : BROKEN;
}

static int outcome(conn *c, int result) {
  if (result > 0) return DONE;
  switch (SSL_get_error(c->ssl, result)) {
    case SSL_ERROR_WANT_READ:
      return MORE;
    case SSL_ERROR_ZERO_RETURN:
      return CLOSED;
    default:
      return BROKEN;
  }
}

// 相手から届いた分を渡す。
int jade_tls_feed(conn *c, const uint8_t *data, size_t length) {
  size_t taken = 0;
  if (length == 0) return DONE;
  return BIO_write_ex(c->in, data, length, &taken) == 1 && taken == length ? DONE : BROKEN;
}

int jade_tls_step(conn *c) {
  ERR_clear_error();
  return outcome(c, SSL_do_handshake(c->ssl));
}

int jade_tls_read(conn *c, uint8_t *out, size_t room, size_t *length) {
  ERR_clear_error();
  return outcome(c, SSL_read_ex(c->ssl, out, room, length));
}

int jade_tls_write(conn *c, const uint8_t *data, size_t length) {
  size_t written = 0;
  ERR_clear_error();
  if (length == 0) return DONE;
  return SSL_write_ex(c->ssl, data, length, &written) == 1 && written == length ? DONE : BROKEN;
}

int jade_tls_shutdown(conn *c) {
  ERR_clear_error();
  return SSL_shutdown(c->ssl) >= 0 ? DONE : BROKEN;
}

int jade_tls_rekey(conn *c, uint32_t both) {
  ERR_clear_error();
  if (SSL_key_update(c->ssl, both ? SSL_KEY_UPDATE_REQUESTED : SSL_KEY_UPDATE_NOT_REQUESTED) != 1) return BROKEN;
  return outcome(c, SSL_do_handshake(c->ssl));
}

// 相手へ送る分。
size_t jade_tls_pending(conn *c) { return BIO_ctrl_pending(c->out); }

int jade_tls_take(conn *c, uint8_t *out, size_t length) {
  size_t taken = 0;
  return BIO_read_ex(c->out, out, length, &taken) == 1 && taken == length ? DONE : BROKEN;
}

// 失敗の理由。種類と、その番号（証明書なら`X509_V_ERR_*`、警告ならその番号）。
uint32_t jade_tls_fault(conn *c, uint32_t *code) {
  long verified = SSL_get_verify_result(c->ssl);
  if (c->alert >= 0) {
    *code = (uint32_t)c->alert;
    return FAULT_ALERT;
  }
  *code = (uint32_t)verified;
  return verified == X509_V_OK ? FAULT_OTHER : FAULT_CERT;
}

// 確かめた道筋の`index`番目の証明書。なければ0、入らなければ要る長さだけを返す。
size_t jade_tls_chain(conn *c, uint32_t index, uint8_t *out, size_t room) {
  STACK_OF(X509) *chain = SSL_get0_verified_chain(c->ssl);
  if (!chain || (int)index >= sk_X509_num(chain)) return 0;
  X509 *cert = sk_X509_value(chain, (int)index);
  int length = i2d_X509(cert, NULL);
  if (length <= 0) return 0;
  if ((size_t)length <= room) i2d_X509(cert, &out);
  return (size_t)length;
}

static uint16_t scheme_of(conn *c) {
  int key = 0, digest = 0;
  X509 *peer = SSL_get0_peer_certificate(c->ssl);
  if (!peer || !SSL_get_peer_signature_type_nid(c->ssl, &key)) return 0;
  if (key == NID_ED25519) return 0x0807;
  if (!SSL_get_peer_signature_nid(c->ssl, &digest)) return 0;
  uint16_t size = digest == NID_sha256 ? 0 : digest == NID_sha384 ? 1 : 2;
  if (key != EVP_PKEY_RSA_PSS) return (uint16_t)(0x0403 + (size << 8));
  // 鍵そのものがPSS専用かどうかで、番号が変わる。
  int only = EVP_PKEY_get_base_id(X509_get0_pubkey(peer)) == EVP_PKEY_RSA_PSS;
  return (uint16_t)((only ? 0x0809 : 0x0804) + size);
}

static uint16_t group_of(conn *c) {
  switch (SSL_get_negotiated_group(c->ssl)) {
    case NID_X25519:
      return 0x001d;
    case NID_X9_62_prime256v1:
      return 0x0017;
    case NID_secp384r1:
      return 0x0018;
    default:
      return 0;
  }
}

// 決まった暗号、鍵の交換、署名の、TLSでの番号。
void jade_tls_agreed(conn *c, uint16_t *suite, uint16_t *group, uint16_t *scheme) {
  const SSL_CIPHER *cipher = SSL_get_current_cipher(c->ssl);
  *suite = cipher ? SSL_CIPHER_get_protocol_id(cipher) : 0;
  *group = group_of(c);
  *scheme = scheme_of(c);
}
