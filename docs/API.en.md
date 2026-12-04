# Local Chat Completions API

[Русский](API.md) · [Bonsai Chat](../README.en.md)

Load the model in the app. Open **API**, enable **Только этот телефон** to bind to loopback, or leave it off to use a private IPv4 address on Wi-Fi/Ethernet. Tap **Запустить**, reopen **API**, then tap **Копировать URL**. Clients on the same subnet can use the copied URL in network mode.

| Route | Result |
| --- | --- |
| `GET /v1/models` | Lists the loaded model under the name `bonsai`. |
| `POST /v1/chat/completions` | Returns a text completion as JSON, or server-sent events (SSE) with `"stream": true`. |

Use the exact base URL displayed in the app, including the port and `/v1`. There is no API key. A client that insists on one can use `local`. The app uses unencrypted HTTP, so only enable network mode on a trusted subnet. After the phone changes networks or address, restart the listener and copy its new URL.

```bash
base_url='http://127.0.0.1:8080/v1'  # Terminal on the phone
curl -sS "$base_url/models"
curl -N "$base_url/chat/completions" \
  -H 'Content-Type: application/json' \
  -d '{"model":"bonsai","messages":[{"role":"user","content":"Name two native trees of Japan."}],"max_tokens":512,"stream":true}'
```

The client supplies the conversation in `messages`. Each message accepts a string or an array of text parts. Images are available in the Android chat. API tool definitions belong to the client, which also executes any returned tool call. Requests use `xhigh` and the model's active context window. App chat history and Android tools stay local to the UI.

| HTTP status | What to check |
| --- | --- |
| `403` | Use the literal IP address and port shown by the app. Browser requests from a different origin are restricted. |
| `413` | The JSON request body exceeds 2 MiB. Shorten it. |
| `429` | An API generation is already running. Wait for it to finish. |
| `503` | The engine is unavailable. Load the model and wait for its ready status. |

On Android 15+, **Работа в фоне** in context settings can keep the API session active under a foreground-service notification. Grant notification permission to see it in the shade. Android may still reclaim the process under memory pressure.
