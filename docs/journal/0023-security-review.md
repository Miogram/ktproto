# 0023. security self review

## what

went through the key exchange, encrypted messages, session, client storage and logging
against the security guidelines. one finding fixed: with a logger set, the session logged
`toString()` of every request, which includes the api hash, login codes and the authorization
transfer token. the log now shows request names, wrappers unwrapped; whole requests are an
opt-in (`SessionConfig.logRequestBodies`)

## why

milestone M12; the proof-of-concept app shows the protocol log on screen

## based on

- https://core.telegram.org/mtproto/security_guidelines
- https://core.telegram.org/mtproto/description

## verification

`./gradlew :ktproto-session:test :ktproto-client:test`: session 34 tests, client 9, 0 failures
(new `RequestNameTest`)

## left

the full list of reviewed checks and the accepted gaps is in `NOTES.md`
