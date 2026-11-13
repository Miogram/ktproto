# 0158 - a fake handler can be wrapped

## what

- `FakeRpcHandler.handler(constructorId)`: the handler registered for a method, null without one. a test's own handler
  registered with `on` replaces it; with this it can call the one it replaces and change only what it is about

## why

miogram's users could not log in (app journal 0742): telegram answered `auth.sentCodeTypeSetUpEmailRequired`, which the app
showed as an ordinary code step. its fake (`FakeLogin`) now gives the answers telegram gives a third-party app (the login email
first, a code by email, an sms word, a paid code, a new number) on top of the cluster's numbers, migrations, hashes, codes and
authorizations. the cluster's authorization of a key is private, so the app's `auth.signIn` and `auth.signUp` answers call the
cluster's `auth.signIn` for it

## verification

compiled and exercised through the app's tests (app journal 0742), run through the shared gradle lock in ktproto-poc:
the results are in app journal 0742's verification
