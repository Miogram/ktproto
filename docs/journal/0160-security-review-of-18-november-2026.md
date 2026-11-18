# 0160. security review of 18 november 2026

## what

- `docs/11-18-sec-review.md`: the findings of a review of the whole library at 0.4.7, read and not
  run: no high, 3 medium (an uncapped `pingProxy` answer, sustained sending driven by a secret chat's
  other party, schema text copied unescaped into generated source) and 27 low, each with its place,
  who triggers it, a fix and a box the fixing commit ticks; the status of the review of 10 november
  2026 (seven of its items only partly fixed); what was checked and found clean; two wrapper
  checksums to compare by hand
- the map in AGENTS points to the file
- no code changed

## why

a second review of the library came in after 0.4.7 and is kept next to the first, named by its
date, so its items can be ticked as they are fixed

## based on

- https://core.telegram.org/mtproto/security_guidelines
- https://core.telegram.org/api/end-to-end
- `docs/10-11-sec-audit.md`

## verification

- docs only, nothing built

## left

- every box in `docs/11-18-sec-review.md`, M1 first (a few lines, the same cap as the key exchange)
- the two gradle 9.9.1 checksums against the published values
