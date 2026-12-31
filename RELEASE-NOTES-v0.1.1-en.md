# PocketOrca v0.1.1

Your pocket-sized smart assistant — the phone agent that remembers you and does things right for you. This release focuses on **memory correctness** and **answer quality**.

## New
- **Per-item memory delete**: wrongly remembered facts can now be deleted one by one (with in-row confirmation), instead of only wiping the whole layer
- **Due notes**: say "note: buy milk tomorrow" — ask on the due day and it lists them, answered directly by code with zero model calls
- **Unit conversion in calc**: kg↔斤, °C↔°F, km↔miles answered directly
- **Memory inventory**: ask "what do you know about me" to list all active facts — what it remembers is now an open book
- **English in, English out**: language mirroring is decided at the code level; the wrapper rides only on the request body, never enters history — zero pollution for Chinese sessions

## Fixed
- **Memory writes correctly, recalls accurately**: predicate-less sentences like "my car is a black Tiguan" now split into keys (me · car = black Tiguan), and corrections supersede the old entry; single-character keyword questions like "what's my car?" no longer miss injection
- **Honest receipts**: "remembered" replies now match what was actually written — no more saying one thing and storing another
- **Artifacts no longer pollute memory**: saving an article no longer writes "artifact = title" into the fact layer
- **More reliable fact-checking**: person/attribution questions get cross-source verification; disagreements are labeled "sources disagree / single source only", and low-confidence material gets "couldn't find it" rather than a guess
- **Cleaner citation badges**: [n] badges no longer leak `**` asterisks; bold/italic render properly
- **Answers no longer squashed into three sentences**: replies now follow the question type — one or two sentences for definitions, bullet points for advice/comparisons/introductions, short for small talk

## Other
- System prompt upgraded to v5; context injection budget relaxed (long answers / long memories no longer get trimmed)

## Install
- Same release signature as v0.1.0 (SHA-256 `dc0aab43…77e0`) — upgrade in place.
- If you installed a debug test build (different signature), uninstall first; uninstalling clears data, so export your memory from the settings page beforehand.
- minSdk 29 (Android 10+), about 5 MB.

## Known limits (honest)
- Web search queries are sent to the search engine (can be turned off in settings); the fetch chain never leaves the device and goes through no third-party reading service.
- Knowledge fabrication by small models (≤4B) cannot be fully eliminated — mitigated with verification routing + cross-checking + auditing, but not cured.
- Voice (ASR/TTS) and the built-in local engine belong to v0.2.
