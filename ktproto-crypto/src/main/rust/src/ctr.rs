//! aes-256-ctr with a 128-bit big-endian counter (javax `AES/CTR/NoPadding`), whose state lives in memory the caller
//! owns (a direct byte buffer), so one stream is one cipher for as long as the caller keeps it

use aes::Aes256;
use aes::cipher::{KeyIvInit, StreamCipher};

pub type Ctr = ctr::Ctr128BE<Aes256>;

/// bytes a caller gives for one state: enough to place it aligned anywhere in them
pub const STATE_SIZE: usize = size_of::<Ctr>() + align_of::<Ctr>();

/// the aligned place of a state in [memory] of [STATE_SIZE] bytes or more
fn place(memory: *mut u8) -> *mut Ctr {
    let offset = memory.align_offset(align_of::<Ctr>());
    unsafe { memory.add(offset).cast() }
}

/// a new stream from [key] and the counter [iv] in [memory]; it holds no pointers and needs no drop
///
/// # Safety
/// [memory] is valid for [STATE_SIZE] bytes and stays where it is while the state is used
pub unsafe fn init(memory: *mut u8, key: &[u8; 32], iv: &[u8; 16]) {
    unsafe { place(memory).write(Ctr::new(key.into(), iv.into())) }
}

/// encrypts or decrypts [data] in place with the stream in [memory] and moves it on
///
/// # Safety
/// [memory] holds a state written by [init]
pub unsafe fn apply(memory: *mut u8, data: &mut [u8]) {
    unsafe { (*place(memory)).apply_keystream(data) }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ige::tests::hex;

    // nist sp 800-38a f.5.5, ctr-aes256.encrypt, first two blocks
    #[test]
    fn nist_vector_streamed_in_odd_pieces() {
        let key: [u8; 32] = hex("603deb1015ca71be2b73aef0857d77811f352c073b6108d72d9810a30914dff4").try_into().unwrap();
        let iv: [u8; 16] = hex("f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff").try_into().unwrap();
        let expected = hex("601ec313775789a5b7a7f504bbf3d228f443e3ca4d62b59aca84e990cacaf5c5");
        // a deliberately misaligned place
        let mut memory = vec![0u8; STATE_SIZE + 1];
        let base = unsafe { memory.as_mut_ptr().add(1) };
        unsafe { init(base, &key, &iv) };
        let mut data = hex("6bc1bee22e409f96e93d7e117393172aae2d8a571e03ac9c9eb76fac45af8e51");
        let (a, rest) = data.split_at_mut(5);
        let (b, c) = rest.split_at_mut(16);
        for piece in [a, b, c] {
            unsafe { apply(base, piece) };
        }
        assert_eq!(data, expected);
    }
}
