# 0131. frame buffers grow with the bytes that arrive

## what

- `TcpConnection.readExactly` reads through `readGrowing`: the buffer starts at the smaller of the
  count and 64 kib and doubles (never past the count) whenever it is full and bytes remain, so a
  frame costs memory for what arrived, not for what its header announced. frames up to 64 kib, almost
  all of them, are read into one exact array as before
- `MAX_PACKET_SIZE` stays 16 mib: rpc results can be large (`upload.getFile` parts of 1 mib, long
  vectors, gzip around them), and lowering the limit risks refusing a real answer; the limit was not
  the problem, the allocation in advance was
- `gunzip` presizes its output to four times the input but at most 1 mib (and at most `maxSize`);
  the output stream grows from there up to `maxSize` as before

## why

security audit of 5 november 2026 (Miogram `docs/SECURITY.md`, low, library): every frame header let
the peer make the client allocate the announced length (`ByteArray(count)` in
`TcpConnection.readExactly`), up to 16 mib, before a single byte of the frame came; a few such
headers on several connections could exhaust a phone's heap. `gunzip` presized four times its input,
64 mib for a 16 mib frame, even when the data unpacks to a few bytes

## based on

- https://core.telegram.org/mtproto/mtproto-transports
- https://core.telegram.org/mtproto/service_messages#packed-object

## verification

```
./gradlew :ktproto-core:test :ktproto-transport:test :ktproto-session:test
BUILD SUCCESSFUL in 43s
ktproto-core tests 28 failed 0, ktproto-transport 13/0, ktproto-session 68/0
```

`ReadGrowingTest.aShortFrameDoesNotAllocateTheAnnouncedLength`: 100 bytes of a frame announced as
`MAX_PACKET_SIZE`, then the end of the stream; the read fails with `EOFException` having allocated
less than 256 kib on the thread (`ThreadMXBean.currentThreadAllocatedBytes`).
`everyLengthArrivesWhole`: 0 bytes to 1 mib + 1, around the 64 kib start and its doublings, from a
stream giving 4093 bytes a read. `GzipTest.aLargeInputDoesNotPresizeFourTimesItsLength`: a gzip member
of 5 bytes followed by 8 mib that gzip ignores unpacks with less than 4 mib allocated, where the
presize alone was 32 mib. the session and fake server tests run every frame through the new read

## left

- nothing
