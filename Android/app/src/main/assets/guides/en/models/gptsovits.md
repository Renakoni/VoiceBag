GPT-SoVITS has the largest community voice ecosystem in VoiceBox. It supports Chinese, Japanese, and English, handles cross-lingual cloning, and converts desktop-trained `.ckpt` and `.pth` checkpoints directly on your phone.

## What to download

Install the parts you need on the Models tab:

| Part | Size | Purpose |
|---|---:|---|
| Inference bridge | ~23 MB | Required local runtime |
| V 2/4/5 shared resources | ~1.01 GB | Required for all GPT-SoVITS variants and Community Voices |
| V 4/5 vocoders | ~116 MB | Required for V4 and V5 Turbo; skip if you only use V2 Pro or V2 ProPlus |

Next, open **Voices** and download at least one official base voice—V2 ProPlus, V4, or V5 Turbo—or browse Community Voices or import your own `.ckpt` and `.pth` files.

## Voice modes and reference input

- **Official base voices**: Download V2 ProPlus, V4, or V5 Turbo under **Official** on the Voices tab for zero-shot cloning.
- **Community voices**: Once shared resources are installed, tap the storefront icon in the top-right corner of **Voices** to browse and install community characters.
- **Zero-shot cloning**: Tap **Clone voice**, pick a base model, and attach reference audio plus its exact transcript. Recordings can be 0.5 to 30 seconds; 3 to 10 seconds of clean, single-speaker speech works best.
- **Local checkpoint import**: Tap **Import voice** to convert PyTorch `.ckpt` and `.pth` weights on device. Supports V2 Pro, V2 ProPlus, V4, V5 Turbo, V4 LoRA, and V5 Turbo LoRA; LoRA imports automatically download their matching base checkpoint and merge locally. Standard V2 and V5 Dev are not supported.

> Every GPT-SoVITS voice requires both reference audio and its matching transcript, with Reference language set to the language spoken in the clip. Compatible V2 Pro and V2 ProPlus voices also unlock **Extra references** on the Create tab to stabilize timbre with additional recordings.

## Picking a variant

- **V2 ProPlus**: About 200 MB, fastest to synthesize, and does not need the V 4/5 vocoders. Best default for most phones.
- **V4**: 48 kHz diffusion acoustic model with finer detail and an adjustable **Sampling steps** control in Advanced settings. Requires V 4/5 vocoders.
- **V5 Turbo**: Newer 4-step diffusion model. Requires V 4/5 vocoders; steps are fixed at 4 so no Sampling steps slider is shown.

## Quick start

1. On **Models**, install **Inference bridge** and **V 2/4/5 shared resources**. Add **V 4/5 vocoders** if you plan to use V4 or V5 Turbo.
2. Open **Voices** and download **GPT-SoVITS V2 ProPlus**.
3. Tap **Clone voice**, choose V2 ProPlus as the base voice, record ~5 seconds of clear speech, enter the exact transcript, and save.
4. Open **Create**, select your voice, enter text, and tap **Generate speech**.

## Performance and device fit

Works on Android 11+ ARM64 devices with CPU, WebGPU, and Snapdragon NPU acceleration. Full-sentence synthesis only, without streaming playback.

Reference speeds on a Xiaomi 14 with Snapdragon 8 Gen 3, where an RTF below 1.0 means faster than real time:

| Variant | GPU short / long RTF | GPU + NPU short / long RTF |
|---|---|---|
| V2 ProPlus | 0.61 / 0.56 | 0.63 / 0.51 |
| V4 at 4 steps | 1.99 / 1.82 | 1.27 / 0.93 |
| V5 Turbo | 2.04 / 1.82 | 1.31 / 0.95 |

Without a Snapdragon NPU, V2 ProPlus is the practical everyday choice. With NPU enabled, V4 and V5 Turbo also reach near or faster-than-real-time speed on longer passages.
