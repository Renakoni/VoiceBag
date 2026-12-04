OmniVoice generates segments in parallel through iterative unmasking; these controls adjust target duration, denoising steps, conditioning guidance, decoding-order randomness, and silence post-processing.

> Voice attributes such as gender, age, pitch, whisper, accents, and dialects are configured under **Voice design** inside the voice card on the Create tab rather than in Advanced settings.

## Synthesis

### Target duration (seconds)
Default blank for automatic estimation; accepts any positive decimal number.

Sets an explicit target length in seconds, bounded by the model's per-segment capacity. Longer text or reference audio reduces the maximum allowed duration.

- **Blank**: Estimates duration automatically from the text and **Speed**.
- **Filled in**: Controls pacing via the specified duration instead of **Speed**. **Trim long silences** and inter-segment padding can still shift the final audio length slightly.

<!-- when:speed -->
### Speed
Default `1.00×`, range 0.50× to 1.50× in 0.05 steps.

Scales the automatically estimated target duration.

- **Higher**: Shortens estimated duration for faster speech.
- **Lower**: Lengthens estimated duration for slower speech.
<!-- /when -->

### Sampling steps
Default `32`, integer from 4 to 64.

Sets the number of parallel iterative unmasking steps, directly controlling inference latency and refinement.

- **Higher**: Cleaner detail and fewer rough patches, with inference time scaling proportionally.
- **Lower**: Faster generation; very low step counts noticeably reduce audio quality.

### Guidance strength (CFG)
Default `2.00`, range 0.00 to 4.00 in 0.10 steps.

Controls how strongly generation adheres to the input text, reference voice, and **Voice design** attributes.

- **Higher**: Crisper articulation and stronger voice-design traits such as accents, dialects, or whisper; setting it too high can sound harsh or over-processed.
- **Lower**: More relaxed delivery; near `0`, conditioning weakens sharply and output can drift off-target.

### Position temperature
Default `5.00`, range 0.00 to 10.00 in 0.10 steps.

Controls randomness when selecting which masked time positions to decode first during iterative unmasking.

- **Higher**: More varied decoding order and delivery; setting it too high can make pacing less consistent.
- **Lower**: Prioritizes the highest-confidence positions first for steadier timing; `0` decodes strictly in confidence order.

### Trim long silences
Default `On`.

Controls whether excessive pauses and leading or trailing silence are trimmed automatically after synthesis.

- **On**: Compresses long pauses and leading or trailing silence for tighter output.
- **Off**: Preserves raw model timing and pauses, useful when matching an exact target duration or keeping original pauses.
