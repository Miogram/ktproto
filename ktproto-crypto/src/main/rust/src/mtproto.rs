//! mtproto 2.0 encryption of one message in one call: `msg_key` from sha-256 of a slice of the key and the plaintext,
//! `aes_key` and `aes_iv` from two more sha-256, aes-256-ige, see https://core.telegram.org/mtproto/description.
//! the same scheme carries secret chat messages and push payloads, whose plaintext starts with the length

use crate::ige::{BLOCK, Ige, wipe};
use aes::Aes256;
use aes::cipher::KeyInit;
use sha2::{Digest, Sha256};

/// what comes before the encrypted data: `auth_key_id` (or the key fingerprint) and `msg_key`
pub const HEAD: usize = 8 + 16;
const MIN_PADDING: i64 = 12;
const MAX_PADDING: i64 = 1024;
const CHUNK: usize = 4096;

fn x(from_server: bool) -> usize {
    if from_server { 8 } else { 0 }
}

/// `SHA256(substr(auth_key, 88+x, 32) + plaintext)` started, the plaintext still to come
fn message_key_hasher(auth_key: &[u8; 256], from_server: bool) -> Sha256 {
    let x = x(from_server);
    let mut hasher = Sha256::new();
    hasher.update(&auth_key[88 + x..120 + x]);
    hasher
}

/// `aes_key` and `aes_iv` from the auth key and `msg_key`
pub fn aes_key_iv(auth_key: &[u8; 256], msg_key: &[u8; 16], from_server: bool) -> ([u8; 32], [u8; 32]) {
    let x = x(from_server);
    let mut a: [u8; 32] = Sha256::new().chain_update(msg_key).chain_update(&auth_key[x..x + 36]).finalize().into();
    let mut b: [u8; 32] = Sha256::new().chain_update(&auth_key[40 + x..76 + x]).chain_update(msg_key).finalize().into();
    let mut key = [0u8; 32];
    let mut iv = [0u8; 32];
    key[..8].copy_from_slice(&a[..8]);
    key[8..24].copy_from_slice(&b[8..24]);
    key[24..].copy_from_slice(&a[24..]);
    iv[..8].copy_from_slice(&b[..8]);
    iv[8..24].copy_from_slice(&a[8..24]);
    iv[24..].copy_from_slice(&b[24..]);
    wipe(&mut a);
    wipe(&mut b);
    (key, iv)
}

/// the quick ack token: the first 32 bits of the sha-256 that `msg_key` is taken from, little-endian, top bit set
fn token(large: &[u8; 32]) -> i32 {
    i32::from_le_bytes([large[0], large[1], large[2], large[3]]) | i32::MIN
}

/// [data] is `auth_key_id`, 16 bytes for `msg_key` and the padded plaintext: writes `msg_key` and encrypts the
/// plaintext in place; gives the quick ack token. the caller checks that the plaintext is whole blocks
pub fn seal(auth_key: &[u8; 256], from_server: bool, data: &mut [u8]) -> i32 {
    let (head, plain) = data.split_at_mut(HEAD);
    debug_assert!(!plain.is_empty() && plain.len().is_multiple_of(BLOCK));
    let mut large: [u8; 32] = message_key_hasher(auth_key, from_server).chain_update(&*plain).finalize().into();
    let mut msg_key = [0u8; 16];
    msg_key.copy_from_slice(&large[8..24]);
    let (mut key, mut iv) = aes_key_iv(auth_key, &msg_key, from_server);
    Ige::new(Aes256::new((&key).into()), &iv).encrypt_in_place(plain);
    head[8..].copy_from_slice(&msg_key);
    let token = token(&large);
    wipe(&mut key);
    wipe(&mut iv);
    wipe(&mut large);
    token
}

/// whether [length] fits a plaintext of [plain_length] bytes that has [prefix] bytes, the length and 12 to 1024 bytes
/// of padding; [whole_words] wants a multiple of 4
fn length_fits(length: i32, plain_length: usize, prefix: usize, whole_words: bool) -> bool {
    let padding = plain_length as i64 - prefix as i64 - 4 - length as i64;
    length >= 0 && (!whole_words || length % 4 == 0) && (MIN_PADDING..=MAX_PADDING).contains(&padding)
}

/// the length field at [prefix] of the plaintext, decrypted from the first blocks of [head] (`auth_key_id`, `msg_key`
/// and at least the blocks up to the length) before anything is checked: only to size the body that [open] fills;
/// -1 when it does not fit [encrypted_length] bytes
pub fn peek_length(
    auth_key: &[u8; 256],
    from_server: bool,
    head: &[u8],
    encrypted_length: usize,
    prefix: usize,
    whole_words: bool,
) -> i32 {
    let blocks = (prefix + 4).div_ceil(BLOCK) * BLOCK;
    let msg_key: &[u8; 16] = head[8..HEAD].try_into().unwrap();
    let (mut key, mut iv) = aes_key_iv(auth_key, msg_key, from_server);
    let mut plain = [0u8; 2 * BLOCK];
    Ige::new(Aes256::new((&key).into()), &iv).decrypt(&head[HEAD..HEAD + blocks], &mut plain[..blocks]);
    let length = i32::from_le_bytes(plain[prefix..prefix + 4].try_into().unwrap());
    wipe(&mut key);
    wipe(&mut iv);
    wipe(&mut plain);
    if length_fits(length, encrypted_length, prefix, whole_words) { length } else { -1 }
}

/// decrypts the [encrypted_length] bytes after `auth_key_id` and `msg_key` of [payload]: the plaintext's first [prefix]
/// bytes go into [header], followed by the quick ack token, and the body after the length into [body], which is as
/// long as [peek_length] gave (empty when it gave -1). every block is decrypted and hashed whatever the length says;
/// false when `msg_key` does not match the plaintext or the length does not fit, with [header] and [body] zeroed
#[allow(clippy::too_many_arguments)]
pub fn open(
    auth_key: &[u8; 256],
    from_server: bool,
    payload: &[u8],
    encrypted_length: usize,
    prefix: usize,
    whole_words: bool,
    header: &mut [u8],
    body: &mut [u8],
) -> bool {
    debug_assert!(encrypted_length.is_multiple_of(BLOCK) && payload.len() >= HEAD + encrypted_length && header.len() == prefix + 4);
    let msg_key: &[u8; 16] = payload[8..HEAD].try_into().unwrap();
    let (mut key, mut iv) = aes_key_iv(auth_key, msg_key, from_server);
    let mut ige = Ige::new(Aes256::new((&key).into()), &iv);
    wipe(&mut key);
    wipe(&mut iv);
    let mut hasher = message_key_hasher(auth_key, from_server);
    let mut length_bytes = [0u8; 4];
    let body_start = prefix + 4;
    let body_end = body_start + body.len();
    let mut chunk = [0u8; CHUNK];
    let mut at = 0;
    for encrypted in payload[HEAD..HEAD + encrypted_length].chunks(CHUNK) {
        let plain = &mut chunk[..encrypted.len()];
        ige.decrypt(encrypted, plain);
        hasher.update(&*plain);
        let end = at + plain.len();
        copy_overlap(plain, at, header, 0, prefix);
        copy_overlap(plain, at, &mut length_bytes, prefix, body_start);
        copy_overlap(plain, at, body, body_start, body_end);
        at = end;
    }
    wipe(&mut chunk);
    let mut large: [u8; 32] = hasher.finalize().into();
    let mut diff = 0u8;
    for i in 0..16 {
        diff |= large[8 + i] ^ msg_key[i];
    }
    let length = i32::from_le_bytes(length_bytes);
    let ok = diff == 0 && length_fits(length, encrypted_length, prefix, whole_words) && length as usize == body.len();
    if ok {
        header[prefix..].copy_from_slice(&token(&large).to_le_bytes());
    } else {
        wipe(header);
        wipe(body);
    }
    wipe(&mut large);
    ok
}

/// copies the bytes of [plain] (at plaintext offset [at]) that fall in `[from, to)` of the plaintext into [target],
/// which holds that range
fn copy_overlap(plain: &[u8], at: usize, target: &mut [u8], from: usize, to: usize) {
    let start = from.max(at);
    let end = to.min(at + plain.len());
    if start < end {
        target[start - from..end - from].copy_from_slice(&plain[start - at..end - at]);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ige::tests::hex;

    fn sample_key() -> [u8; 256] {
        hex(concat!(
            "8E1081A1B5CA1B399A9A9D7E08BB9A9182AB634F8C03F2A49F944E2F944A9C71EDBA61A32A70D3DADEB33752AE515B16",
            "B2D8E75039C40EBE18136775C3727372A8DF486606D671FD63842DF0A44ACC31E68B7B1EC6A731A1DC5C748F0CB46AC0",
            "0FDE363F0520B51D9B59EAE519EA511A8E8591FC7010DF0B07CDBAB04013DD85172CB54555DC5C982EA0A5DCF4411E79",
            "8D338B823161FD8C93100B7A426186B4C16F9113521081C8D2075872F4A0CF238034843DC01F2C26828721A2E2FFD93A",
            "9B0142B8DF6355C43D9AEF5B448F1CC0D84E0E72A7FF494D4CC3B1650050DDEC5DC321ADA68E420F45098280CEAB58A1",
            "CBFAA60FFF3218E56B4741143AC5A6F0",
        ))
        .try_into()
        .unwrap()
    }

    // values computed from the formulas on https://core.telegram.org/mtproto/description with the auth key of the
    // published sample, the same as ktproto's kotlin key derivation gave
    #[test]
    fn key_derivation_vectors() {
        let auth_key = sample_key();
        let plaintext: Vec<u8> = (0..64u8).collect();
        for (from_server, msg_key, key, iv) in [
            (
                false,
                "8d7f9fcb359a4f4f34fb4a217ac3cdf8",
                "a92c9b49e8175e8ee9554ead46e25ebca0c63e08af91dc92591521c17c3d0ce2",
                "f4516a7802fc665481b79045faab8dc82bb4190bcf8829dba9bdd87d6a375ed7",
            ),
            (
                true,
                "eb039836eab27a7582a4f1e1cd588741",
                "051c8370b9459f782e75c15d6066b2802145985993e62a70440c5ff6b072dce1",
                "d23cc66a7077f0bfb2b9361c3c89d2de7875e2350a358568539b9db84919eb6d",
            ),
        ] {
            let large: [u8; 32] = message_key_hasher(&auth_key, from_server).chain_update(&plaintext).finalize().into();
            assert_eq!(large[8..24].to_vec(), hex(msg_key));
            let (k, i) = aes_key_iv(&auth_key, &large[8..24].try_into().unwrap(), from_server);
            assert_eq!(k.to_vec(), hex(key));
            assert_eq!(i.to_vec(), hex(iv));
        }
    }

    fn sealed(auth_key: &[u8; 256], body: &[u8], prefix: usize, padding: usize, from_server: bool) -> Vec<u8> {
        let mut data = vec![0u8; HEAD + prefix + 4 + body.len() + padding];
        data[..8].copy_from_slice(&42i64.to_le_bytes());
        for (i, byte) in data[HEAD..HEAD + prefix].iter_mut().enumerate() {
            *byte = i as u8 + 1;
        }
        data[HEAD + prefix..HEAD + prefix + 4].copy_from_slice(&(body.len() as i32).to_le_bytes());
        data[HEAD + prefix + 4..HEAD + prefix + 4 + body.len()].copy_from_slice(body);
        seal(auth_key, from_server, &mut data);
        data
    }

    fn opened(auth_key: &[u8; 256], data: &[u8], prefix: usize, from_server: bool) -> Option<(Vec<u8>, Vec<u8>)> {
        let encrypted = data.len() - HEAD;
        let length = peek_length(auth_key, from_server, data, encrypted, prefix, true);
        let mut header = vec![0u8; prefix + 4];
        let mut body = vec![0u8; length.max(0) as usize];
        open(auth_key, from_server, data, encrypted, prefix, true, &mut header, &mut body).then_some((header, body))
    }

    #[test]
    fn sealed_messages_open_at_every_size() {
        let auth_key = sample_key();
        for size in [0usize, 4, 1024, 16 * 1024, 512 * 1024, 512 * 1024 + 4] {
            let body: Vec<u8> = (0..size as u32).map(|i| (i * 7) as u8).collect();
            for (prefix, from_server) in [(28, true), (28, false), (0, true), (0, false)] {
                let padding = 12 + (16 - (prefix + 4 + size + 12) % 16) % 16;
                let data = sealed(&auth_key, &body, prefix, padding, from_server);
                let (header, opened) = opened(&auth_key, &data, prefix, from_server).expect("opens");
                assert_eq!(opened, body);
                assert_eq!(header[..prefix].to_vec(), (1..=prefix as u8).collect::<Vec<_>>());
                assert!(opened.len() == size);
                // the other direction's keys do not open it
                assert!(self::opened(&auth_key, &data, prefix, !from_server).is_none());
            }
        }
    }

    #[test]
    fn any_flipped_bit_is_rejected() {
        let auth_key = sample_key();
        let body = vec![9u8; 1000];
        let data = sealed(&auth_key, &body, 28, 24, true);
        for at in [8, 23, HEAD, HEAD + 40, data.len() - 1] {
            let mut tampered = data.clone();
            tampered[at] ^= 1;
            assert!(opened(&auth_key, &tampered, 28, true).is_none(), "byte {at}");
        }
    }

    #[test]
    fn lengths_outside_the_padding_are_rejected() {
        let auth_key = sample_key();
        // 1040 bytes of padding, more than allowed
        let data = sealed(&auth_key, &[1u8; 16], 28, 1040, true);
        assert_eq!(peek_length(&auth_key, true, &data, data.len() - HEAD, 28, true), -1);
        assert!(opened(&auth_key, &data, 28, true).is_none());
        // a length that is not a multiple of 4 passes only without whole_words
        let data = sealed(&auth_key, &[1u8; 17], 0, 27, false);
        assert_eq!(peek_length(&auth_key, false, &data, data.len() - HEAD, 0, true), -1);
        assert_eq!(peek_length(&auth_key, false, &data, data.len() - HEAD, 0, false), 17);
    }

    #[test]
    fn the_token_is_the_large_key_prefix() {
        let auth_key = sample_key();
        let mut data = vec![0u8; HEAD + 64];
        data[HEAD..].copy_from_slice(&(0..64u8).collect::<Vec<_>>());
        let plain = data[HEAD..].to_vec();
        let token = seal(&auth_key, false, &mut data);
        let large: [u8; 32] = message_key_hasher(&auth_key, false).chain_update(&plain).finalize().into();
        assert_eq!(token, i32::from_le_bytes(large[..4].try_into().unwrap()) | i32::MIN);
        assert_eq!(data[8..HEAD].to_vec(), hex("8d7f9fcb359a4f4f34fb4a217ac3cdf8"));
    }
}
