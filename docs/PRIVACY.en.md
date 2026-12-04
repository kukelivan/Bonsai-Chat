# Data on the phone

[Русский](PRIVACY.md) · [Bonsai Chat](../README.en.md)

- Conversations, reasoning text, resized photo attachments and the search index are stored in a private SQLite database on the phone. Settings and logs are also local. Android app backup is disabled. Uninstalling the app erases its private chat history.
- The downloader contacts Hugging Face when you browse a repository or download a GGUF. Android saves model downloads in the shared **Downloads/Bonsai-HF** folder. Once the files are on the phone, inference works offline.
- The optional API accepts requests over unencrypted HTTP. In network mode other clients on the selected Wi-Fi/Ethernet subnet can use the model without credentials. A client's messages are supplied with its request. They are separate from conversations in the Android UI. [API settings](API.en.md)
- **Логи** shows app and engine diagnostics. Read an excerpt before sharing it in an issue and remove private text, local file paths and network addresses.
