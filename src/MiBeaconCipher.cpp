#include "MiBeaconCipher.h"

#include <mbedtls/ccm.h>

#include "MiBeacon.h"

namespace mibeacon {

bool openSealedObjects(const SealedObjects& sealed, uint8_t* plaintext) {
  constexpr unsigned kBindkeyBits = kBindkeyLength * 8;
  mbedtls_ccm_context context;
  mbedtls_ccm_init(&context);
  const bool opened =
      mbedtls_ccm_setkey(&context, MBEDTLS_CIPHER_ID_AES, sealed.bindkey,
                         kBindkeyBits) == 0 &&
      mbedtls_ccm_auth_decrypt(
          &context, sealed.length, sealed.nonce, kNonceLength, &kAssociatedData,
          1, sealed.ciphertext, plaintext, sealed.tag, kTagLength) == 0;
  mbedtls_ccm_free(&context);
  return opened;
}

}  // namespace mibeacon
