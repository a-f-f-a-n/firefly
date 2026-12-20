# Firefly Security & Privacy

## Cryptographic Design (`libsodium`)

Firefly implements end-to-end authenticated encryption inside the portable C++20 core (`core/src/crypto.cpp`) using `libsodium`:

1. **Offline Identity Generation**:
   - Ed25519 keypair (`crypto_sign_keypair`) for message authentication and signing.
   - X25519 keypair (`crypto_box_keypair`) for Diffie-Hellman key agreement.
   - `DeviceId` = lowercase hex encoding of the first 16 bytes of `BLAKE2b-256("firefly-v1-id" || sign_pk || box_pk)`.
   - Secret key arrays inside `IdentityKeyPair` are wiped with `sodium_memzero` on destruction.
   - On Android (Phase 2+), persisted private key material will be wrapped by Android Keystore.

2. **Hybrid Ephemeral-Static Key Agreement & AEAD**:
   - For each message, the sender generates a fresh ephemeral X25519 keypair `(eph_pk, eph_sk)` and a random 24-byte nonce.
   - Computes two scalar multiplications (both checked for return code `0`, rejecting low-order points):
     - `ss1 = X25519(eph_sk, recipient.box_pk)`
     - `ss2 = X25519(sender.box_sk, recipient.box_pk)`
   - Derives a 32-byte symmetric key:
     - `key = BLAKE2b-256("firefly-v1-msgkey" || ss1 || ss2 || eph_pk || sender.box_pk || recipient.box_pk)`
   - Encrypts serialized `InnerPayload` using `crypto_aead_xchacha20poly1305_ietf_encrypt` with the immutable header as Associated Data (`BuildImmutableAad`).
   - Signs `"firefly-v1-sig" || aad || eph_pk || nonce || uint32_le(len(ciphertext)) || ciphertext` using Ed25519 (`crypto_sign_detached`).
   - Ephemeral secret keys, shared secrets, and derived symmetric keys are wiped with `sodium_memzero` immediately after use.

3. **Immutable AAD**:
   - Includes domain tag `"firefly-v1-aead"`, length-prefixed `message_id`, `sender_id`, `recipient_id`, plus little-endian `protocol_version`, `created_at_ms`, `expires_at_ms`, `max_hops`, and `payload_type`.
   - Deliberately **excludes** `hop_count` and `spray_copies` so intermediate relays can increment hop counts without invalidating authentication.
   - Any tampering with `message_id`, `sender_id`, `recipient_id`, timestamps, `max_hops`, `payload_type`, ephemeral key, nonce, ciphertext, or signature fails verification before decryption.

4. **Verification Order**:
   - Recipients verify the Ed25519 detached signature **before** performing scalar multiplication or AEAD decryption, preventing unauthenticated inputs from exercising DH or decryption logic.

## Contact Verification & Safety Numbers

`CryptoEngine::ComputeSafetyNumber(a, b)` sorts both `(sign_pk || box_pk)` byte strings lexicographically, hashes them with domain separator `"firefly-v1-safety"` via BLAKE2b-256, and formats 12 groups of 5 decimal digits for out-of-band / QR code identity verification.

`PeerBeacon` validation checks `protocol_version == 1`, exact 32-byte key lengths, and verifies `DeriveDeviceId(sign_pk, box_pk) == device_id`.

## Replay, Expiry & Abuse Protections

- **Deduplication**: `seen_messages` tracks seen `message_id`s up to their expiration, bounded by `max_seen_messages`.
- **Expiration & Clock Skew**: Messages with `expires_at_ms <= now_ms` or `created_at_ms > now_ms + max_clock_skew_ms` (default 5 minutes) are dropped.
- **Sequence Numbers**: Each outgoing message carries a monotonically increasing per-node `sequence_number` inside the encrypted `InnerPayload` (restored across restarts from persistent storage).
- **Rate Limiting**: Per-peer token-bucket rate limiter (`PeerRateLimiter`) drops packet floods before protobuf parsing.
- **Storage Quotas & Eviction**: Bounded `relay_queue` (default 50 MB) prevents unbounded disk/memory exhaustion using deterministic eviction policies.
- **Contact Blocking**: Blocked senders are dropped from direct delivery and excluded from relay intake.
- **Authenticated Receipts**: Delivery and read receipts are end-to-end encrypted and accepted only if `envelope.sender_id` matches the original outgoing record's `recipient_id`.

## Known Metadata Privacy Limitations (FR-06)

While intermediate relay nodes **cannot** read plaintext message contents or forge messages, the following routing metadata remains visible on the wire to participating relays in Phase 1:

- `message_id` (random UUIDv4)
- `sender_id` and `recipient_id` (pseudonymous DeviceIds, not real names/emails/phone numbers)
- `created_at_ms` and `expires_at_ms`
- `hop_count` and `max_hops`
- `payload_type` (distinguishes text vs receipt)
- Approximate ciphertext size

Traffic correlation, sender/recipient graph inference, and message-size fingerprinting are therefore possible by a passive global or colluding relay adversary. Sealed-sender routing, packet padding, and cover traffic are out of scope for Phase 1.
