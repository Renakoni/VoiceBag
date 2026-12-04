These controls govern GPT-SoVITS text-frontend language selection and speech sampling, affecting speaking speed, stability, and intonation variety.

<!-- when:sampling_steps -->
## Acoustic synthesis

### Sampling steps
Default `4`, integer from 4 to 8.

Sets the number of diffusion iterations in the V4 acoustic stage.

- **Higher**: Produces finer high-frequency detail and smoother timbre transitions, with acoustic inference time scaling linearly.
- **Lower**: Synthesizes faster with less acoustic refinement.
<!-- /when -->

## Output language

Default `Auto`, choices `Auto`, `Chinese`, `Japanese`, `English`.

Selects which text frontend handles segmentation and pronunciation. **Auto** detects the language from the input text; choose a specific language if mixed-script text is detected incorrectly.

## Synthesis

### Speed
Default `1.00×`, range 0.60× to 1.65×.

Controls overall speaking pace.

- **Higher**: Faster, tighter delivery; setting it too high can blur syllables or drop short words.
- **Lower**: Slower articulation with stretched syllables; setting it too low can sound dragged out.

### Temperature
Default `1.00`, range 0.00 to 1.00.

Controls randomness during semantic token sampling.

- **Higher**: More varied intonation and phrasing, with a higher chance of drift or misreads.
- **Lower**: More predictable, conservative delivery; near `0` approaches deterministic output that is steady but flatter in tone.

### Top-K
Default `15`, integer from 1 to 100.

Limits each sampling step to the K most likely candidates.

- **Higher**: Wider candidate pool and livelier phrasing, with more risk of odd pauses or artifacts.
- **Lower**: Tighter candidate pool for steadier pronunciation; very low values can sound mechanical.

### Top-P
Default `1.00`, range 0.00 to 1.00.

Trims low-probability tail candidates by cumulative probability alongside Top-K.

- **Higher**: At `1.00`, cumulative-probability truncation is inactive and sampling is governed mainly by Top-K and Temperature.
- **Lower**: Filters out low-probability tail tokens, helping curb occasional pitch drift or artifacts.

### Repetition penalty
Default `1.35`, range 1.00 to 2.00.

Discourages the model from repeating phrases or getting stuck in a loop.

- **Higher**: Raise if synthesis stutters or repeats words; setting it too high can drop words or make prosody sound tense.
- **Lower**: At `1.00`, no repetition penalty is applied; lower if genuine repeated words in the text are skipped.
