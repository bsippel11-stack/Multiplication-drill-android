// One side of an adb-style SPAKE2 exchange. Built twice: against BoringSSL (what Android's
// Wireless debugging uses) and against this app's spake2-c (-DUSE_SPAKE2C).
// Usage: peer <password-hex> alice|bob   prints its message, reads the peer's, prints the key.
#include <cstdint>
#ifdef USE_SPAKE2C
extern "C" {
#include <spake2/spake2.h>
}
typedef struct spake2_ctx_st SPAKE2_CTX;
#else
#include <openssl/curve25519.h>
#endif
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>
static std::vector<uint8_t> unhex(const std::string& s) {
  std::vector<uint8_t> v; for (size_t i = 0; i + 1 < s.size(); i += 2) v.push_back(std::stoi(s.substr(i, 2), nullptr, 16)); return v; }
static void hex(const uint8_t* p, size_t n) { for (size_t i = 0; i < n; i++) printf("%02x", p[i]); printf("\n"); fflush(stdout); }
int main(int argc, char** argv) {
  const char client[] = "adb pair client"; const char server[] = "adb pair server";  // sizeof includes the NUL, like adb
  std::vector<uint8_t> pw = unhex(argv[1]);
  bool alice = argc > 2 && argv[2][0] == 'a';
  SPAKE2_CTX* ctx = alice ? SPAKE2_CTX_new(spake2_role_alice, (const uint8_t*)client, sizeof(client), (const uint8_t*)server, sizeof(server)) : SPAKE2_CTX_new(spake2_role_bob, (const uint8_t*)server, sizeof(server), (const uint8_t*)client, sizeof(client));
  uint8_t msg[SPAKE2_MAX_MSG_SIZE]; size_t msg_len;
  if (!SPAKE2_generate_msg(ctx, msg, &msg_len, sizeof(msg), pw.data(), pw.size())) return 2;
  hex(msg, msg_len);
  char line[512]; if (!fgets(line, sizeof line, stdin)) return 3;
  std::vector<uint8_t> theirs = unhex(std::string(line));
  uint8_t key[SPAKE2_MAX_KEY_SIZE]; size_t key_len;
  if (!SPAKE2_process_msg(ctx, key, &key_len, sizeof(key), theirs.data(), theirs.size())) { printf("FAIL\n"); return 4; }
  hex(key, key_len);
  SPAKE2_CTX_free(ctx);
}
