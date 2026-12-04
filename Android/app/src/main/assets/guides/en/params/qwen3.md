Qwen3-TTS splits synthesis into two stages: the **Main model** controls rhythm, phrasing, and intonation, while the **Acoustic code predictor** generates fine acoustic detail and timbre texture, each with independent sampling controls.

## Main model

Generates the primary speech sequence, directly affecting pacing, phrasing, and pronunciation accuracy.

### Enable sampling
Default `On`.

- **On**: Samples randomly using Temperature, Top-K, and Top-P below for richer inflection.
- **Off**: Uses deterministic greedy decoding for repeatable, text-faithful output with flatter intonation; **Repetition penalty** still applies.

### Temperature
Default `0.90`, range 0.01 to 2.00.

Controls sampling randomness for the main model.

- **Higher**: More varied pitch and pacing; setting it too high increases the risk of skipped words, misreads, or odd pauses.
- **Lower**: Steadier, more conservative delivery; setting it too low can flatten intonation.

### Top-K
Default `50`, integer from 0 to 100, where `0` disables this limit.

Limits each step to the K most likely tokens.

- **Higher**: Broader token choices and more expressive variation, with a higher chance of stray sounds.
- **Lower**: Tighter candidate pool for more consistent pronunciation.

### Top-P
Default `1.00`, range 0.00 to 1.00.

Truncates low-probability tail tokens by cumulative probability. At `1.00`, truncation is off; lowering it filters out unlikely pronunciations.

### Repetition penalty
Default `1.05`, range 0.01 to 2.00.

Discourages repeating phrases or stretched trailing sounds. Applies even when **Enable sampling** is off.

- **Higher**: Raise if words repeat or endings drag; setting it too high can drop words or sound tight.
- **Lower**: At `1.00`, no penalty is applied; values below `1.00` encourage repetition.

## Acoustic code predictor

Predicts finer acoustic codebook layers on top of the main sequence, affecting voice clarity and texture.

### Enable sampling
Default `On`.

- **On**: Preserves subtle acoustic variation for natural texture.
- **Off**: Uses deterministic acoustic prediction for steadier output with less micro-variation.

### Temperature / Top-K / Top-P
Defaults and ranges match the Main model: Temperature defaults to `0.90` from 0.01 to 2.00, Top-K defaults to `50` from 0 to 100 with `0` off, and Top-P defaults to `1.00` from 0.00 to 1.00.

Same mechanism as the Main model, applied only to acoustic texture:

- **Higher**: Increases acoustic randomness; setting it too high can introduce noise, grain, or distortion.
- **Lower**: Produces smoother, steadier audio; lowering Temperature or disabling sampling here helps if the output sounds grainy or unstable.

## Generation length

### Maximum new tokens
Default `2048`, integer from 1 to 4096.

Caps how many speech tokens a single run can generate, at roughly 12 tokens per second of audio. The prompt and generated audio share a **4096-token** context window, so longer reference clips leave less room for generated audio.

- **Higher**: Raise if long passages are cut off early.
- **Lower**: Tightens the maximum length cap to prevent runaway trailing audio on edge-case inputs.
