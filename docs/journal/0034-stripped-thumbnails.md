# 0034. stripped thumbnails

## what

- `expandStrippedThumbnail(bytes)` in `ktproto-client`: a `photoStrippedSize` keeps a version
  byte (1), the height, the width and the jpeg scan data; the header every such thumbnail shares
  (jfif, quantization tables at quality 20, the standard huffman tables, 4:2:0 sampling) is put
  back, the size patched into the frame header at bytes 164 and 166, and `ffd9` appended

## why

agents guide of the app, p1 item 7: photos should show at once, blurry, while the real size
downloads; every client needs this, so it belongs in the library

## based on

- https://core.telegram.org/api/files#stripped-thumbnails, which points to tdesktop's
  `ExpandInlineBytes` for the header bytes

## verification

- `./gradlew :ktproto-client:test`: 35 tests; `ThumbnailsTest` writes a two-color jpeg with
  imageio at quality 0.2, strips it like the server, expands it and decodes it with imageio: 40x24,
  red left, blue right. that the header matches imageio's own output at quality 20 confirms the
  tables
