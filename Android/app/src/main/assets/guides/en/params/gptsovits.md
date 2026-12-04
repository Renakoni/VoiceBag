GPT-SoVITS defaults work well for most voices. Adjust these controls when pacing feels off or when you hear skipped words, stutters, or repeated syllables.

<!-- when:sampling_steps -->
## Acoustic synthesis

### Sampling steps
Default `4`, integer from 4 to 8.

Controls the number of diffusion steps in the V4 acoustic stage.

- **Higher**: Slightly cleaner high-frequency detail, at a roughly linear cost in generation time.
- **Lower**: Fastest synthesis; 4 steps is the recommended baseline.
<!-- /when -->

## Output language

Default `Auto`, choices `Auto`, `Chinese`, `Japanese`, `English`.

Selects which text frontend handles segmentation and pronunciation. Keep **Auto** for normal text; pick a specific language if mixed-script sentences are detected incorrectly.

## Synthesis

### Speed
Default `1.00×`, range 0.60× to 1.65×.

Controls overall speaking pace.

- **Higher**: Faster, tighter delivery; pushing too high can blur syllables or skip short words.
- **Lower**: Slower and clearer articulation; too low can sound dragged out.

### Temperature
Default `1.00`, range 0.00 to 1.00.

Controls randomness during semantic token sampling.

- **Higher**: More expressive intonation and natural variation, with a slightly higher chance of occasional misreads.
- **Lower**: More predictable and conservative delivery; near `0` is nearly deterministic and steady, though flatter in tone.

### Top-K
Default `15`, integer from 1 to 100.

Limits each sampling step to the K most likely candidates.

- **Higher**: Wider candidate pool and livelier phrasing, with more risk of odd pauses or artifacts.
- **Lower**: Tighter, steadier pronunciation; values from 1 to 3 can sound stiff.

### Top-P
Default `1.00`, range 0.00 to 1.00.

Trims low-probability tail candidates by cumulative probability, working alongside Top-K.

- **Higher**: Near `1.00`, selection is left mostly to Top-K and Temperature.
- **Lower**: Lowering to 0.70 to 0.90 cuts off unlikely tail tokens and helps tame occasional pitch glitches.

### Repetition penalty
Default `1.35`, range 1.00 to 2.00.

Discourages the model from repeating the same phrase or getting stuck in a loop.

- **Higher**: Try 1.45 to 1.60 if speech stutters or repeats syllables; pushing too high can cause skipped words or strained prosody.
- **Lower**: Near `1.00` applies almost no penalty—only needed if genuine repeated words in your text get dropped.
