//! the jni entry points of `cn.ellerotta.ktproto.crypto.NativeCrypto`: each takes whole java byte arrays (held with
//! `GetPrimitiveArrayCritical`, no copy on art) and works on them in place or writes into arrays the caller owns, one
//! call per message, file part or stream piece. every entry runs inside `with_env`, which catches a
//! panic (the release profile unwinds) and throws it as a `RuntimeException`, like an error it returns: input from the
//! network never takes the process down

mod ctr;
mod ige;
mod mtproto;

use jni::elements::ReleaseMode;
use jni::errors::{Error, ThrowRuntimeExAndDefault};
use jni::objects::{JByteArray, JByteBuffer, JClass};
use jni::sys::jboolean;
use jni::{Env, EnvUnowned};
use std::ops::Range;

type Result<T, E = Error> = std::result::Result<T, E>;

fn truth(value: jboolean) -> bool {
    value != Default::default()
}

/// a short array (key, iv) copied onto the stack
fn fixed<const N: usize>(env: &Env, array: &JByteArray) -> Result<[u8; N]> {
    if array.len(env)? != N {
        return Err(Error::IndexOutOfBounds);
    }
    let mut buf = [0i8; N];
    array.get_region(env, 0, &mut buf)?;
    Ok(buf.map(|b| b as u8))
}

fn unsigned(elements: &[i8]) -> &[u8] {
    unsafe { std::slice::from_raw_parts(elements.as_ptr().cast(), elements.len()) }
}

fn unsigned_mut(elements: &mut [i8]) -> &mut [u8] {
    unsafe { std::slice::from_raw_parts_mut(elements.as_mut_ptr().cast(), elements.len()) }
}

/// `[offset, offset + length)` when it lies within [size]
fn range(size: usize, offset: i32, length: i32) -> Result<Range<usize>> {
    if offset < 0 || length < 0 || offset as usize + length as usize > size {
        return Err(Error::IndexOutOfBounds);
    }
    Ok(offset as usize..offset as usize + length as usize)
}

/// [run] over the elements of [array], held critical (no jni call inside) and written back
fn in_place<T>(env: &Env, array: &JByteArray, run: impl FnOnce(&mut [u8]) -> T) -> Result<T> {
    let mut elements = unsafe { array.get_elements_critical(env, ReleaseMode::CopyBack)? };
    Ok(run(unsigned_mut(&mut elements)))
}

fn wiped<const N: usize>(mut bytes: [u8; N]) {
    ige::wipe(&mut bytes);
}

/// aes-ige of `data[offset, offset + length)` in place with a 16, 24 or 32 byte key and a 32 byte iv
#[unsafe(export_name = "Java_cn_ellerotta_ktproto_crypto_NativeCrypto_ige")]
extern "system" fn ige(
    mut env: EnvUnowned,
    _: JClass,
    encrypt: jboolean,
    key: JByteArray,
    iv: JByteArray,
    data: JByteArray,
    offset: i32,
    length: i32,
) {
    env.with_env(|env| -> Result<_> {
        let key_length = key.len(env)?;
        if !matches!(key_length, 16 | 24 | 32) || length % 16 != 0 {
            return Err(Error::IndexOutOfBounds);
        }
        let mut signed = [0i8; 32];
        key.get_region(env, 0, &mut signed[..key_length])?;
        let key_bytes = signed.map(|b| b as u8);
        signed.fill(0);
        let iv = fixed::<32>(env, &iv)?;
        let range = range(data.len(env)?, offset, length)?;
        in_place(env, &data, |data| ige::ige_in_place(truth(encrypt), &key_bytes[..key_length], &iv, &mut data[range]))?;
        wiped(key_bytes);
        wiped(iv);
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// bytes of a direct buffer for one aes-ctr stream
#[unsafe(export_name = "Java_cn_ellerotta_ktproto_crypto_NativeCrypto_ctrStateSize")]
extern "system" fn ctr_state_size(mut env: EnvUnowned, _: JClass) -> i32 {
    env.with_env(|_| -> Result<_> { Ok(ctr::STATE_SIZE as i32) }).resolve::<ThrowRuntimeExAndDefault>()
}

/// the start of a direct buffer that holds a stream
fn ctr_memory(env: &Env, state: &JByteBuffer) -> Result<*mut u8> {
    if env.get_direct_buffer_capacity(state)? < ctr::STATE_SIZE {
        return Err(Error::IndexOutOfBounds);
    }
    let memory = env.get_direct_buffer_address(state)?;
    if memory.is_null() {
        return Err(Error::NullPtr("direct buffer"));
    }
    Ok(memory)
}

/// starts an aes-256-ctr stream with a 32 byte key and a 16 byte counter in the direct buffer [state]
#[unsafe(export_name = "Java_cn_ellerotta_ktproto_crypto_NativeCrypto_ctrInit")]
extern "system" fn ctr_init(mut env: EnvUnowned, _: JClass, state: JByteBuffer, key: JByteArray, iv: JByteArray) {
    env.with_env(|env| -> Result<_> {
        let memory = ctr_memory(env, &state)?;
        let key = fixed::<32>(env, &key)?;
        let iv = fixed::<16>(env, &iv)?;
        unsafe { ctr::init(memory, &key, &iv) };
        wiped(key);
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// runs `data[offset, offset + length)` through the stream in [state], in place
#[unsafe(export_name = "Java_cn_ellerotta_ktproto_crypto_NativeCrypto_ctr")]
extern "system" fn ctr_apply(mut env: EnvUnowned, _: JClass, state: JByteBuffer, data: JByteArray, offset: i32, length: i32) {
    env.with_env(|env| -> Result<_> {
        let memory = ctr_memory(env, &state)?;
        let range = range(data.len(env)?, offset, length)?;
        in_place(env, &data, |data| unsafe { ctr::apply(memory, &mut data[range]) })
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// [data]: `auth_key_id`, 16 bytes for `msg_key`, the padded plaintext (whole blocks); writes `msg_key`, encrypts in
/// place with the 256 byte [auth_key] and gives the quick ack token
#[unsafe(export_name = "Java_cn_ellerotta_ktproto_crypto_NativeCrypto_seal")]
extern "system" fn seal(mut env: EnvUnowned, _: JClass, auth_key: JByteArray, from_server: jboolean, data: JByteArray) -> i32 {
    env.with_env(|env| -> Result<_> {
        let length = data.len(env)?;
        if length <= mtproto::HEAD || !(length - mtproto::HEAD).is_multiple_of(ige::BLOCK) {
            return Err(Error::IndexOutOfBounds);
        }
        let key = fixed::<256>(env, &auth_key)?;
        let token = in_place(env, &data, |data| mtproto::seal(&key, truth(from_server), data))?;
        wiped(key);
        Ok(token)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// decrypts and checks the [encrypted_length] bytes after `auth_key_id` and `msg_key` of [payload]: the plaintext's
/// first `header.size - 4` bytes go into [header] with the quick ack token after them, and the body after the length
/// field comes back as a new array; null when `msg_key` or the length does not match
#[unsafe(export_name = "Java_cn_ellerotta_ktproto_crypto_NativeCrypto_open")]
extern "system" fn open<'local>(
    mut env: EnvUnowned<'local>,
    _: JClass,
    auth_key: JByteArray,
    from_server: jboolean,
    payload: JByteArray,
    encrypted_length: i32,
    header: JByteArray,
    whole_words: jboolean,
) -> JByteArray<'local> {
    env.with_env(|env| -> Result<_> {
        let from_server = truth(from_server);
        let whole_words = truth(whole_words);
        let prefix = header.len(env)?.checked_sub(4).ok_or(Error::IndexOutOfBounds)?;
        let encrypted = range(payload.len(env)?, mtproto::HEAD as i32, encrypted_length)?.len();
        if prefix > 28 || !encrypted.is_multiple_of(ige::BLOCK) || encrypted < (prefix + 4).div_ceil(ige::BLOCK) * ige::BLOCK {
            return Err(Error::IndexOutOfBounds);
        }
        let key = fixed::<256>(env, &auth_key)?;
        let mut head = [0i8; mtproto::HEAD + 32];
        payload.get_region(env, 0, &mut head[..mtproto::HEAD + (prefix + 4).div_ceil(ige::BLOCK) * ige::BLOCK])?;
        let head = head.map(|b| b as u8);
        let length = mtproto::peek_length(&key, from_server, &head, encrypted, prefix, whole_words);
        let body = env.new_byte_array(length.max(0) as usize)?;
        let mut plain_header = [0u8; 32];
        let opened = {
            let payload = unsafe { payload.get_elements_critical(env, ReleaseMode::NoCopyBack)? };
            let mut elements = unsafe { body.get_elements_critical(env, ReleaseMode::CopyBack)? };
            mtproto::open(
                &key,
                from_server,
                unsigned(&payload),
                encrypted,
                prefix,
                whole_words,
                &mut plain_header[..prefix + 4],
                unsigned_mut(&mut elements),
            )
        };
        wiped(key);
        if !opened {
            return Ok(JByteArray::default());
        }
        let signed: &[i8] = unsafe { std::slice::from_raw_parts(plain_header.as_ptr().cast(), prefix + 4) };
        header.set_region(env, 0, signed)?;
        wiped(plain_header);
        Ok(body)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// pbkdf2 with hmac-sha512 of [password] and [salt], filling [output]
#[unsafe(export_name = "Java_cn_ellerotta_ktproto_crypto_NativeCrypto_pbkdf2Sha512")]
extern "system" fn pbkdf2_sha512(
    mut env: EnvUnowned,
    _: JClass,
    password: JByteArray,
    salt: JByteArray,
    iterations: i32,
    output: JByteArray,
) {
    env.with_env(|env| -> Result<_> {
        if iterations < 1 {
            return Err(Error::IndexOutOfBounds);
        }
        let mut password = env.convert_byte_array(&password)?;
        let salt = env.convert_byte_array(&salt)?;
        let mut out = vec![0u8; output.len(env)?];
        pbkdf2::pbkdf2_hmac::<sha2::Sha512>(&password, &salt, iterations as u32, &mut out);
        let signed: &[i8] = unsafe { std::slice::from_raw_parts(out.as_ptr().cast(), out.len()) };
        output.set_region(env, 0, signed)?;
        ige::wipe(&mut password);
        ige::wipe(&mut out);
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}
