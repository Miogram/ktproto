# 0061. voice waveform

## what

- `encodeWaveform(samples)` and `decodeWaveform(bytes)` in `ktproto-client`: the `waveform`
  bytes of `documentAttributeAudio` hold 5 bit samples (0..31), sample i at bit i * 5, least
  significant bit first, in `ceil(n * 5 / 8)` bytes (100 samples, 63 bytes). out of range samples
  are clamped; decoding returns every whole 5 bit group, so the padding of the last byte can add
  a trailing zero sample

## why

the app records and plays voice messages; sending needs the packed waveform and showing one
needs the samples. the packing is the same for every client, so it belongs next to
`expandStrippedThumbnail`

## based on

- https://core.telegram.org/constructor/documentAttributeAudio: "waveform: consists in a series
  of bitpacked 5-bit values". the page does not spell out the bit order; it links an example
  implementation, which writes each value at bit offset i * 5 into little endian words. that
  order is what the helpers use and what `WaveformTest` pins
- https://core.telegram.org/api/files#sending-files for `inputMediaUploadedDocument` with the
  attribute

## verification

- `./gradlew :ktproto-client:test`: 81 tests, 0 failed; `WaveformTest` (3 tests): 1..8 packs to
  `41 0c 52 cc 41` (computed by hand as `1 | 2 << 5 | ... | 8 << 35` little endian), 31, 0, 31
  to `1f 7c` across a byte boundary, 100 random samples round trip in 63 bytes, clamping and
  empty input
- `scripts/check-all.sh --no-integration`: exit 0, `tree shaking: ok`, 236 tests, 0 failed

## left

- nothing known
