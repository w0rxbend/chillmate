#pragma once

#include <cstddef>
#include <cstdint>

namespace mibeacon {

constexpr size_t kNonceLength = 12;
constexpr size_t kTagLength = 4;
constexpr uint8_t kAssociatedData = 0x11;  // fixed by the MiBeacon protocol

// The encrypted objects of one MiBeacon v4/v5 frame.
struct SealedObjects {
  const uint8_t* bindkey;  // kBindkeyLength bytes
  const uint8_t* nonce;    // kNonceLength bytes
  const uint8_t* ciphertext;
  size_t length;
  const uint8_t* tag;  // kTagLength bytes
};

// AES-128-CCM. Writes `length` bytes to `plaintext`; false when the tag does
// not verify. The firmware links the mbedTLS implementation, the host tests
// link an OpenSSL one.
bool openSealedObjects(const SealedObjects& sealed, uint8_t* plaintext);

}  // namespace mibeacon
