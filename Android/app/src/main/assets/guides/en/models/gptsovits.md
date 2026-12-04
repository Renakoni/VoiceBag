Ported from the open-source [GPT-SoVITS](https://github.com/RVC-Boss/GPT-SoVITS) project, a few-shot and zero-shot voice cloning framework that has evolved from V2 Pro through V4 and V5 Turbo with the widest library of community-trained character weights. VoiceBox runs it fully on device for Chinese, Japanese, and English, including cross-lingual cloning and direct import of desktop-trained `.ckpt` and `.pth` checkpoints.

## Voices and usage

- **Official base voices**: Offers V2 ProPlus, V4, and V5 Turbo. V2 ProPlus is the smallest and fastest everyday choice; V4 and V5 Turbo deliver finer detail and require **V 4/5 vocoders**.
- **Community voices**: After installing shared resources, tap the storefront icon in the top-right corner of **Voices** to browse and install community characters.
- **Zero-shot cloning**: Tap **Clone voice**, attach 3 to 10 seconds of clear reference audio with its matching transcript, and save. V2 Pro and V2 ProPlus also support **Extra references** on the Create tab to stabilize timbre.
- **Local checkpoint import**: Supports V2 Pro, V2 ProPlus, V4, V5 Turbo, V4 LoRA, and V5 Turbo LoRA. Standard V2 and V5 Dev are not supported.

> Every GPT-SoVITS voice requires both reference audio and its matching transcript, with Reference language matching the clip.

## Quick start

1. On **Models**, install the **GPT-SoVITS** components, then download an official base voice or install a community character on **Voices**.
2. Tap **Clone voice**, choose a base voice, record ~5 seconds of speech, enter its transcript, and save.
3. On **Create**, pick that voice, enter text, and tap **Generate speech**.

## Performance and device fit

Works on Android 11+ ARM64 devices with CPU, WebGPU, and Snapdragon NPU acceleration. Full-sentence synthesis only.

Reference benchmark on a Xiaomi 14 with Snapdragon 8 Gen 3, where an RTF below 1.0 means faster than real time:

| Variant | Path | Short RTF | Long RTF |
|---|---|---:|---:|
| V2 ProPlus | GPU | 0.614 | 0.556 |
| V2 ProPlus | GPU + NPU | 0.627 | 0.511 |
| V4 | GPU | 1.992 | 1.822 |
| V4 | GPU + NPU | 1.267 | 0.927 |
| V5 Turbo | GPU | 2.038 | 1.816 |
| V5 Turbo | GPU + NPU | 1.313 | 0.954 |

Prefer V2 ProPlus without a Snapdragon NPU; with NPU enabled, V4 and V5 Turbo also reach near real-time speed on longer text.
