<!-- when:official_preset -->
An official voice is currently selected, so Advanced settings only show Random seed and Output language. To adjust delivery controls or reading instructions, clear the official voice under **Official voices** on the voice card to switch back to a custom or cloned voice.
<!-- /when -->
<!-- when:custom_voice -->
Ming-TTS controls cover random variation and expressive delivery.
<!-- /when -->

## Random seed

Default `1234`, integer from 0 to 2,147,483,647.

Sets the random starting point for sampling. The same text, voice, settings, and seed reproduce the same phrasing and cadence.

- Tap **Shuffle** to pick a fresh seed when you want a different inflection without changing your text.
- Save a seed number whenever you get a take you want to reproduce.

<!-- when:custom_voice -->
## Delivery

> **Exclusivity rule**: **Speed**, **Pitch**, and **Voice volume** can be combined freely. **Emotion**, **Dialect**, and **Reading instruction** are mutually exclusive and clear all other delivery settings when chosen. Tap an active choice again to clear it back to unspecified.

### Speed
Default unspecified, choices `Slow`, `Normal`, `Fast`.

Adjusts coarse speaking pace—pick **Slow** for narration or **Fast** for brisk dialogue.

### Pitch
Default unspecified, choices `Low`, `Medium`, `High`.

Shifts overall vocal pitch—**Low** sounds deeper and steadier, **High** sounds brighter and lighter.

### Voice volume
Default unspecified, choices `Low`, `Medium`, `High`.

Adjusts vocal projection and speaking intensity, from soft delivery to louder projection.

### Emotion
Default unspecified, choices `Neutral`, `Happy`, `Sad`, `Angry`, `Fearful`, `Disgusted`, `Surprised`.

Infuses a cloned voice with the chosen emotion. Clears speed, pitch, volume, dialect, and reading instruction.

### Dialect
Default unspecified, choices `Cantonese`, `Sichuanese`.

Reads Chinese text in the chosen dialect. Selecting a dialect clears other delivery settings and skips Output language.

## Reading instruction

Default blank, up to 1,024 characters.

Describe the style, mood, or pacing in plain language, such as "read softly, like telling a bedtime story". Entering an instruction clears any selected Delivery options.

### Keep the selected voice
Default `Off`, editable only when a reading instruction is entered.

- **On**: Keeps your cloned voice's timbre while following the reading instruction.
- **Off**: Ignores the reference clip and lets Ming design a voice directly from your instruction.
<!-- /when -->

<!-- when:output_language -->
## Output language

Default `Follow text`, choices `Follow text`, `Chinese`, `Japanese`, `English`.

Keep **Follow text** for normal use; pick a specific language if mixed-language text is misdetected.
<!-- /when -->
