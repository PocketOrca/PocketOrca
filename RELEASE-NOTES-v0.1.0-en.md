# PocketOrca v0.1.0

Your pocket AI assistant — an agent that remembers you and gets things done right.

## Highlights
- **Three-layer memory**: facts (auto-extracted, candidate-gated) / verbatim conversation recall across sessions / skills (trigger-word loading). Restart the app — it still remembers you.
- **Agent loop + 9 tools**: now / calc / note / remember / recall_chat / web_search / web_research / open_url / save_artifact, with execution-discipline guardrails (circuit breakers, budgets, claim auditing)
- **Deterministic short-circuits**: time, math, note-taking, and web-intent are handled by code before the model runs — no gambling on a small model's cooperation
- **Web research**: four-layer failover (Bing → Baidu mobile → Sogou → DDG → custom endpoint), answers carry [n] citation badges
- **Bilingual UI**: English / 中文, follows system or switches manually
- **No account, no server**: settings stay on your device; data is exportable and wipeable

## Connect a model
Either of the following (any OpenAI-compatible endpoint):
1. **PocketOrca-LLM** (same network / on-device): install PocketOrca-LLM, then tap "Installed · Open" on the welcome screen
2. **Any cloud API**: enter base_url + key (version-segment aware, e.g. Zhipu /v4)

## Install notes
- This build is properly signed (certificate SHA-256 `dc0aab43…77e0`). If you previously installed a test build (debug signature), uninstall first — export your sessions and memory from the settings page beforehand.
- minSdk 29 (Android 10+), about 5 MB.

## Known limits (stated honestly)
- Web search sends your query to search engines (can be disabled in settings); the page-fetching pipeline runs on-device and never routes through third-party reader services.
- Knowledge fabrication by small models (≤4B) cannot be fully eliminated — verification routing and claim auditing mitigate but don't cure it.
- Voice (ASR/TTS) and a built-in local inference engine are planned for v0.2.
