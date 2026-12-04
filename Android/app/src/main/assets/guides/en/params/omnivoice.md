OmniVoice generates an entire segment in parallel through iterative unmasking, so its controls center on duration, sampling steps, guidance strength, and decoding-order randomness.

> Voice attributes such as gender, age, pitch, whisper, accents, and dialects live in **Voice design** inside the voice card on the Create tab rather than in Advanced settings.

## Synthesis

### Target duration (seconds)
Default blank for automatic estimation; accepts any positive decimal number.

Sets an explicit target length in seconds, bounded by the model's per-segment capacity. Longer text or reference audio lowers the maximum allowed duration.

- **Blank**: Estimates duration automatically from the text and **Speed**.
- **Filled in**: Targets your specified length and automatically hides the **Speed** slider. **Trim long silences** and inter-segment padding can still shift the final audio length slightly.

<!-- when:speed -->
### Speed
Default `1.00×`, range 0.50× to 1.50× in 0.05 steps.

Scales the automatically estimated target duration.

- **Higher**: Shorter estimated duration and faster speech.
- **Lower**: Longer estimated duration and slower speech.
<!-- /when -->

### Sampling steps
Default `32`, integer from 4 to 64.

Number of iterative unmasking steps, directly controlling both latency and refinement.

- **Higher**: Raising to 40 to 64 steps gives cleaner detail and fewer rough patches, with generation time scaling proportionally.
- **Lower**: Lowering to 16 to 24 steps is noticeably faster when running GPU-only; below `12` steps, audio quality drops visibly.

### Guidance strength (CFG)
Default `2.00`, range 0.00 to 4.00 in 0.10 steps.

Controls how strongly generation adheres to your text, reference voice, and **Voice design** attributes.

- **Higher**: Between 2.50 and 3.50, articulation is crisper and voice-design traits such as accents, dialects, or whisper come through more strongly; too high can sound harsh or over-processed.
- **Lower**: Between 1.00 and 1.80, delivery feels more relaxed and natural; near `0` largely drops conditioning and can drift off-target.

### Position temperature
Default `5.00`, range 0.00 to 10.00 in 0.10 steps.

Controls how much randomness is used when choosing which masked time positions to fill first during iterative decoding.

- **Higher**: More varied decoding order and delivery; very high values can make pacing less consistent.
- **Lower**: Strictly prioritizes the highest-confidence positions first for steadier timing; `0` decodes strictly by confidence order.

### Trim long silences
Default `On`.

Automatically removes excessive pauses and leading or trailing silence after synthesis.

- **On**: Produces tighter, cleaner clips without awkward dead air.
- **Off**: Keeps the model's raw timing and pauses—useful when matching an exact **Target duration** or preserving deliberate pauses.
