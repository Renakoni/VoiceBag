Qwen3-TTS-0.6B is a compact, fast multilingual model supporting 10 languages and streaming playback. It can speak directly without a reference clip, clone voices zero-shot or cross-lingually, and import `.safetensors` checkpoints on device.

## What to download

The complete official setup takes roughly 1.3 GB:

| Where and what | Size | Purpose |
|---|---:|---|
| Models · Inference bridge | ~20.7 MB | Required |
| Models · Audio codec | ~647 MB | Required by both official and imported Qwen3 voices |
| Voices · Qwen3-TTS-0.6B Q4 | ~629 MB | Required for the official model; optional if you only import your own checkpoints |

## Voice modes and reference input

- **Direct reading without reference**: After downloading **Qwen3-TTS-0.6B Q4**, select it directly or leave both reference audio and transcript blank when cloning. Direct mode has the lowest first-chunk latency at around 0.3 seconds.
- **Zero-shot cloning**: Both reference audio and transcript are optional, though entering a transcript requires attaching matching audio. Supplying audio and transcript in the same language uses full in-context cloning for closer timbre and cadence; supplying audio alone, or synthesizing in a different language than the reference, uses speaker embedding without forcing the reference language onto the output.
- **Local checkpoint import**: Tap **Import voice** -> **Qwen3** and select matching `config.json` and `.safetensors` files to convert them locally to Q4. Imported Base models accept optional references; imported CustomVoice checkpoints use their trained speaker directly and take no reference audio.

Supports Auto-detect plus Chinese, English, Japanese, Korean, German, French, Russian, Portuguese, Spanish, and Italian. Pick the output language from the voice card on the Create tab.

## Quick start

1. On **Models**, install **Inference bridge** and **Audio codec**.
2. Open **Voices** and download **Qwen3-TTS-0.6B Q4**.
3. Tap it directly to speak right away, or tap **Clone voice**, pick Qwen3, attach a ~5-second recording with its transcript, and save.
4. On **Create**, pick the output language or keep Auto-detect, choose **Full audio** or **Stream**, enter text, and generate.

## Performance and device fit

Works on Android 11+ ARM64 devices. GPU acceleration uses Vulkan 1.2 with 16-bit storage buffers, typically requiring Android 12+, and falls back to CPU when unavailable. Supported Snapdragon devices can offload codec decoding to Hexagon HTP. Outputs 24 kHz audio with streaming support.

Reference speeds on a Xiaomi 14 with Snapdragon 8 Gen 3 in cloning mode:

- GPU via Vulkan: short RTF ~1.11, long RTF ~0.78, first PCM in ~1.5 seconds.
- GPU + NPU via Vulkan and HTP: short RTF ~0.99, long RTF ~0.71.

A strong all-around pick when storage is tight and you want multilingual streaming synthesis.
