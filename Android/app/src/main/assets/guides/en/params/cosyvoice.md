These controls govern Fun-CosyVoice3-0.5B sampling, random seed, and natural-language synthesis instructions.

## Synthesis

<!-- when:speed -->
### Speed
Default `1.00×`, range 0.50× to 2.00× in 0.10 steps.

Controls speaking pace. Speed adjustment is not supported in **Stream** mode.

- **Higher**: Faster, tighter speech; setting it too high can compress syllables.
- **Lower**: Slower pacing; setting it too low can stretch vowels.
<!-- /when -->

### Top-K
Default `25`, integer from 5 to 100.

Limits each step to the K most likely speech tokens.

- **Higher**: Freer rhythm and intonation, with a slightly higher chance of misreads.
- **Lower**: More consistent delivery; setting it too low can sound mechanical.

### Top-P
Default `0.80`, range 0.50 to 1.00.

Truncates low-probability tail candidates by cumulative probability alongside Top-K.

- **Higher**: Preserves more candidate variation and livelier inflection.
- **Lower**: Filters unlikely tail tokens for steadier delivery and fewer odd pauses or artifacts.

## Random seed

Default `1986`, integer from 0 to 2,147,483,647.

Fixes the random starting point for sampling. Keeping the same text, voice, instruction, and seed reproduces consistent delivery; change the seed to try a different cadence or tone.

## Synthesis instruction

Default blank, up to 1,024 characters.

Uses natural language to specify tone, mood, or pacing, such as "read slowly in a cheerful tone".

- Leave blank for neutral delivery matching the reference voice.
- Keep instructions concise and avoid combining conflicting cues.
