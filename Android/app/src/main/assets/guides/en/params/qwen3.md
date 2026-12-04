Qwen3-TTS splits generation into two stages: the **Main model** shapes rhythm, pronunciation, and intonation, while the **Acoustic code predictor** fills in fine timbre and audio texture. Defaults work well out of the box; adjust the relevant section when speech drifts, repeats, or sounds flat.

## Main model

Generates the primary speech sequence, directly affecting pacing, phrasing, and reading accuracy.

### Enable sampling
Default `On`.

- **On**: Samples randomly using Temperature, Top-K, and Top-P below for natural inflection.
- **Off**: The main model uses greedy decoding and hides those three sliders. **Repetition penalty** still applies. The acoustic code predictor can still vary the audio if its own sampling switch is on.

### Temperature
Default `0.90`, range 0.01 to 2.00.

- **Higher**: Livelier pitch and pacing; above `1.2`, misreads or odd pauses become more likely.
- **Lower**: Steadier and more conservative; 0.5 to 0.7 suits clear narration and audiobooks.

### Top-K
Default `50`, integer from 0 to 100, where `0` disables Top-K filtering.

Limits each step to the K most likely tokens.

- **Higher**: More expressive variety, with a small risk of stray sounds.
- **Lower**: Lowering to 20 to 30 tightens the candidate pool for cleaner, more reliable pronunciation.

### Top-P
Default `1.00`, range 0.00 to 1.00.

Cuts off low-probability tail tokens by cumulative probability. Default `1.00` disables truncation; lowering to 0.80 to 0.95 filters unlikely pronunciations.

### Repetition penalty
Default `1.05`, range 0.01 to 2.00.

Prevents looping phrases or stretched-out trailing sounds. Applies even when **Enable sampling** is off.

- **Higher**: Try 1.10 to 1.25 if words repeat or endings drag; too high can drop words or sound tight.
- **Lower**: Near `1.00` disables the penalty; values below `1.00` actively encourage repetition and are rarely useful.

## Acoustic code predictor

Predicts the finer acoustic codebook layers on top of the main model, affecting voice clarity and texture.

### Enable sampling
Default `On`.

- **On**: Preserves subtle acoustic variation.
- **Off**: Uses deterministic acoustic prediction and collapses the three sliders below for steadier, slightly smoother output.

### Temperature / Top-K / Top-P
Defaults and ranges match the Main model: Temperature defaults to `0.90` from 0.01 to 2.00, Top-K defaults to `50` from 0 to 100 with `0` off, and Top-P defaults to `1.00` from 0.00 to 1.00.

Same mechanics as the Main model, applied to acoustic texture:

- Lowering Temperature to 0.6 to 0.8 or turning off sampling here often helps if audio sounds slightly grainy or unstable.
- Pushing values too high can introduce noise or rough artifacts.

## Generation length

### Maximum new tokens
Default `2048`, integer from 1 to 4096.

Caps how many speech tokens a single run can generate, at roughly 12 tokens per second of audio. The prompt and generated audio share a **4096-token** context window, so longer reference clips leave less room for generated audio.

- **Higher**: Raise if long passages get cut off early.
- **Lower**: Adds a hard stop to prevent runaway trailing audio on edge-case inputs.
