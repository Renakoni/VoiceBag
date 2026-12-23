[IndexTTS-2.5](https://huggingface.co/IndexTeam/IndexTTS-2.5) by Bilibili’s IndexTeam clones a character’s voice from a single recording. You can adjust delivery and speaking speed separately. It supports Chinese, English, Japanese, Spanish and Arabic.

> **Large download and long generation times.** The download is about 3.7 GB. Compiled models use additional space. With the cache ready, a four-second line on a Xiaomi 14 took about 26 seconds on GPU and 11 seconds with NPU enabled. Try one line at 25 steps first.

## Voices and usage

- There are no preset voices. To **clone a voice**, record or import 3 to 10 seconds of clear speech from one person. No transcript is needed. Only the first 15 seconds are used.
- **Emotion reference** follows the main voice by default. To borrow another speaker’s delivery while keeping your character’s voice, choose another saved voice under **Emotion reference** on **Create**. You can also mix eight emotions in **Advanced settings**.

## Quick start

1. On **Models**, expand **IndexTTS-2.5** and tap **Download all** to install the inference bridge and voice cloning encoders together.
2. On **Voices**, download the **IndexTTS-2.5** weights. Open the downloaded entry, tap **Clone voice**, add a recording and save.
3. On **Create**, select the voice, enter the text, choose **Full audio** or **Stream**, and tap **Generate speech**.

> When you see **Compiling NPU model**, let it finish. The first four-second line took about 89 seconds on the Xiaomi 14, including compilation. The app caches the result for reuse. A new segment length may require another compilation.

## Performance and device fit

Runs on Android 11+ ARM64 devices with CPU, OpenCL GPU or compatible Snapdragon NPU acceleration. Output is 22.05 kHz mono audio.

Measured on a Xiaomi 14 (Snapdragon 8 Gen 3) at 25 steps. The short line lasts about 4 seconds and the passage about 20 seconds. Each value averages the last four of five runs. RTF is the inference time in seconds per second of audio. Lower is faster.

| Acceleration | Short RTF | Long RTF |
|---|---:|---:|
| GPU | 6.709 | 5.764 |
| GPU + NPU | 2.708 | 2.738 |
