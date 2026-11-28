// Host stand-in for src/MiBeaconCipher.cpp, which needs mbedTLS.

#include <openssl/evp.h>

#include "MiBeacon.h"
#include "MiBeaconCipher.h"

namespace mibeacon {

bool openSealedObjects(const SealedObjects& sealed, uint8_t* plaintext) {
  EVP_CIPHER_CTX* context = EVP_CIPHER_CTX_new();
  int written = 0;
  const int length = static_cast<int>(sealed.length);
  // CCM order: tag and lengths first, plaintext is released only if the tag
  // verifies.
  const bool opened =
      context != nullptr &&
      EVP_DecryptInit_ex(context, EVP_aes_128_ccm(), nullptr, nullptr,
                         nullptr) == 1 &&
      EVP_CIPHER_CTX_ctrl(context, EVP_CTRL_AEAD_SET_IVLEN, kNonceLength,
                          nullptr) == 1 &&
      EVP_CIPHER_CTX_ctrl(context, EVP_CTRL_AEAD_SET_TAG, kTagLength,
                          const_cast<uint8_t*>(sealed.tag)) == 1 &&
      EVP_DecryptInit_ex(context, nullptr, nullptr, sealed.bindkey,
                         sealed.nonce) == 1 &&
      EVP_DecryptUpdate(context, nullptr, &written, nullptr, length) == 1 &&
      EVP_DecryptUpdate(context, nullptr, &written, &kAssociatedData, 1) == 1 &&
      EVP_DecryptUpdate(context, plaintext, &written, sealed.ciphertext,
                        length) == 1;
  EVP_CIPHER_CTX_free(context);
  return opened;
}

}  // namespace mibeacon
