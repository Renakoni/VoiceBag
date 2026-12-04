Fun-CosyVoice3-0.5B exposes sampling stability, random seed, and a freeform synthesis instruction, plus speed in Full audio mode. Defaults are steady for everyday use; tweak when you want a different pacing, tone, or steadier delivery.

## Synthesis

<!-- when:speed -->
### Speed
Default `1.00×`, range 0.50× to 2.00× in 0.10 steps.

Controls speaking pace. Speed adjustment is unavailable in **Stream** mode and hides automatically when Stream is active.

- **Higher**: Faster, brisker speech; above `1.5×`, syllables can start sounding compressed.
- **Lower**: Slower, more deliberate pacing; very low values can stretch vowels unnaturally.
<!-- /when -->

### Top-K
Default `25`, integer from 5 to 100.

Limits each step to the K most likely speech tokens.

- **Higher**: Freer rhythm and intonation, with a slightly higher chance of misreads.
- **Lower**: Lowering to 10 to 15 gives steadier delivery for longer passages; too low can sound mechanical.

### Top-P
Default `0.80`, range 0.50 to 1.00.

Truncates low-probability tail candidates by cumulative probability alongside Top-K.

- **Higher**: Raising to 0.85 to 0.95 allows more expressive inflection.
- **Lower**: Lowering to 0.60 to 0.75 filters unlikely tokens to curb odd pauses or artifacts.

## Random seed

Default `1986`, integer from 0 to 2,147,483,647.

Fixes sampling randomness. Keeping the same text, voice, instruction, and seed reproduces the same take. Tap **Shuffle** to try a fresh variation.

## Synthesis instruction

Default blank, up to 1,024 characters.

Describe how you want the line read in plain language—for example, "read slowly in a cheerful tone".

- Leave blank for neutral delivery matching the reference voice.
- Keep instructions short and focused on mood, pace, or tone rather than stacking conflicting cues.
