<template>
  <figure class="ktproto-hero-code" aria-label="a login and a first message with ktproto">
    <figcaption>Login.kt</figcaption>
    <pre><code><span class="k">val</span> client = <span class="t">TelegramClient</span>(
    <span class="f">androidClientConfig</span>(context, apiId, apiHash),
)
client.<span class="f">connect</span>()

<span class="k">val</span> sent = client.<span class="f">invoke</span>(
    <span class="t">SendCode</span>(phone, apiId, apiHash, <span class="t">CodeSettings</span>()),
) <span class="k">as</span> <span class="t">SentCode</span>
client.<span class="f">invoke</span>(
    <span class="t">SignIn</span>(phone, sent.phoneCodeHash, phoneCode = code),
)

client.<span class="f">invoke</span>(<span class="t">SendMessage</span>(
    peer = <span class="t">InputPeerSelf</span>,
    message = <span class="s">"hello"</span>,
    randomId = <span class="t">Random</span>.<span class="f">nextLong</span>(),
))</code></pre>
  </figure>
</template>
