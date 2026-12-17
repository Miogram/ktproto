//! aes in infinite garble extension mode, as mtproto uses it: the iv is the previous ciphertext block followed by the
//! previous plaintext block, see https://core.telegram.org/mtproto/description#defining-aes-key-and-initialization-vector

use aes::cipher::consts::U16;
use aes::cipher::{BlockCipherDecrypt, BlockCipherEncrypt, BlockSizeUser, KeyInit};
use aes::{Aes128, Aes192, Aes256};

pub const BLOCK: usize = 16;

/// the chaining state of one ige stream over the block cipher [C]
pub struct Ige<C> {
    cipher: C,
    prev_cipher: [u8; BLOCK],
    prev_plain: [u8; BLOCK],
}

impl<C> Ige<C> {
    pub fn new(cipher: C, iv: &[u8; 32]) -> Self {
        let mut prev_cipher = [0u8; BLOCK];
        let mut prev_plain = [0u8; BLOCK];
        prev_cipher.copy_from_slice(&iv[..BLOCK]);
        prev_plain.copy_from_slice(&iv[BLOCK..]);
        Ige { cipher, prev_cipher, prev_plain }
    }
}

impl<C: BlockCipherEncrypt + BlockSizeUser<BlockSize = U16>> Ige<C> {
    /// encrypts whole blocks of [data] in place
    pub fn encrypt_in_place(&mut self, data: &mut [u8]) {
        let mut block = [0u8; BLOCK];
        for chunk in data.as_chunks_mut::<BLOCK>().0 {
            let plain = *chunk;
            for i in 0..BLOCK {
                block[i] = plain[i] ^ self.prev_cipher[i];
            }
            self.cipher.encrypt_block((&mut block).into());
            for i in 0..BLOCK {
                chunk[i] = block[i] ^ self.prev_plain[i];
            }
            self.prev_plain = plain;
            self.prev_cipher = *chunk;
        }
        wipe(&mut block);
    }
}

impl<C: BlockCipherDecrypt + BlockSizeUser<BlockSize = U16>> Ige<C> {
    /// decrypts whole blocks of [input] into [output], of the same length
    pub fn decrypt(&mut self, input: &[u8], output: &mut [u8]) {
        let mut block = [0u8; BLOCK];
        for (src, dst) in input.as_chunks::<BLOCK>().0.iter().zip(output.as_chunks_mut::<BLOCK>().0) {
            for i in 0..BLOCK {
                block[i] = src[i] ^ self.prev_plain[i];
            }
            self.cipher.decrypt_block((&mut block).into());
            for i in 0..BLOCK {
                dst[i] = block[i] ^ self.prev_cipher[i];
            }
            self.prev_cipher = *src;
            self.prev_plain = *dst;
        }
        wipe(&mut block);
    }

    /// decrypts whole blocks of [data] in place
    pub fn decrypt_in_place(&mut self, data: &mut [u8]) {
        let mut block = [0u8; BLOCK];
        for chunk in data.as_chunks_mut::<BLOCK>().0 {
            let encrypted = *chunk;
            for i in 0..BLOCK {
                block[i] = encrypted[i] ^ self.prev_plain[i];
            }
            self.cipher.decrypt_block((&mut block).into());
            for i in 0..BLOCK {
                chunk[i] = block[i] ^ self.prev_cipher[i];
            }
            self.prev_cipher = encrypted;
            self.prev_plain = *chunk;
        }
        wipe(&mut block);
    }
}

impl<C> Drop for Ige<C> {
    fn drop(&mut self) {
        wipe(&mut self.prev_cipher);
        wipe(&mut self.prev_plain);
    }
}

/// aes-ige of [data] in place with a 16, 24 or 32 byte [key]; false for another key length or partial blocks
pub fn ige_in_place(encrypt: bool, key: &[u8], iv: &[u8; 32], data: &mut [u8]) -> bool {
    if !data.len().is_multiple_of(BLOCK) {
        return false;
    }
    fn run<C: BlockCipherEncrypt + BlockCipherDecrypt + BlockSizeUser<BlockSize = U16>>(encrypt: bool, cipher: C, iv: &[u8; 32], data: &mut [u8]) {
        let mut ige = Ige::new(cipher, iv);
        if encrypt { ige.encrypt_in_place(data) } else { ige.decrypt_in_place(data) }
    }
    match key.len() {
        16 => run(encrypt, Aes128::new_from_slice(key).unwrap(), iv, data),
        24 => run(encrypt, Aes192::new_from_slice(key).unwrap(), iv, data),
        32 => run(encrypt, Aes256::new_from_slice(key).unwrap(), iv, data),
        _ => return false,
    }
    true
}

/// zeroes [bytes] in a way the optimizer keeps
pub fn wipe(bytes: &mut [u8]) {
    for byte in bytes.iter_mut() {
        unsafe { std::ptr::write_volatile(byte, 0) };
    }
    std::sync::atomic::compiler_fence(std::sync::atomic::Ordering::SeqCst);
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    pub fn hex(s: &str) -> Vec<u8> {
        (0..s.len()).step_by(2).map(|i| u8::from_str_radix(&s[i..i + 2], 16).unwrap()).collect()
    }

    // the two aes-128-ige vectors of openssl's igetest.c
    #[test]
    fn openssl_vectors() {
        let cases = [
            (
                "000102030405060708090a0b0c0d0e0f",
                "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f",
                "0000000000000000000000000000000000000000000000000000000000000000",
                "1a8519a6557be652e9da8e43da4ef4453cf456b4ca488aa383c79c98b34797cb",
            ),
            (
                "5468697320697320616e20696d706c65",
                "6d656e746174696f6e206f6620494745206d6f646520666f72204f70656e5353",
                "99706487a1cde613bc6de0b6f24b1c7aa448c8b9c3403e3467a8cad89340f53b",
                "4c2e204c6574277320686f70652042656e20676f74206974207269676874210a",
            ),
        ];
        for (key, iv, plain, encrypted) in cases {
            let iv: [u8; 32] = hex(iv).try_into().unwrap();
            let mut data = hex(plain);
            assert!(ige_in_place(true, &hex(key), &iv, &mut data));
            assert_eq!(data, hex(encrypted));
            assert!(ige_in_place(false, &hex(key), &iv, &mut data));
            assert_eq!(data, hex(plain));
        }
    }

    #[test]
    fn out_of_place_decryption_matches_in_place() {
        let key: [u8; 32] = std::array::from_fn(|i| i as u8 * 7 + 1);
        let iv: [u8; 32] = std::array::from_fn(|i| 255 - i as u8);
        let plain: Vec<u8> = (0..4096u32).map(|i| (i * 31 % 251) as u8).collect();
        let mut encrypted = plain.clone();
        assert!(ige_in_place(true, &key, &iv, &mut encrypted));
        let mut out = vec![0u8; plain.len()];
        let mut ige = Ige::new(Aes256::new_from_slice(&key).unwrap(), &iv);
        // in two calls, the chain carries over
        ige.decrypt(&encrypted[..1024], &mut out[..1024]);
        ige.decrypt(&encrypted[1024..], &mut out[1024..]);
        assert_eq!(out, plain);
    }

    #[test]
    fn rejects_partial_blocks_and_bad_keys() {
        assert!(!ige_in_place(true, &[0u8; 32], &[0u8; 32], &mut [0u8; 15]));
        assert!(!ige_in_place(true, &[0u8; 31], &[0u8; 32], &mut [0u8; 16]));
    }
}
