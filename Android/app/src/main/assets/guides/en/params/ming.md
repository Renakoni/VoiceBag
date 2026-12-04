<!-- when:official_preset -->
An official voice is active, so Random seed and Output language are available here. To use delivery controls or reading instructions, clear the official voice under **Official voices** on the voice card to switch back to a custom or cloned voice.
<!-- /when -->
<!-- when:custom_voice -->
These controls configure Ming-TTS random variation, delivery attributes, reading instructions, and output language.
<!-- /when -->

## Random seed

Default `1234`, integer from 0 to 2,147,483,647.

Sets the random starting point for sampling. Keeping the same text, voice, settings, and seed reproduces consistent phrasing and cadence.

- If phrasing or tone is not what you want, try changing the seed and generating again.
- Keeping the same seed lets you reproduce a previous take.

<!-- when:custom_voice -->
## Delivery

> **Exclusivity rule**: **Speed**, **Pitch**, and **Voice volume** can be combined. **Emotion**, **Dialect**, and **Reading instruction** are mutually exclusive and clear all other delivery settings when chosen. Tap an active choice again to clear it back to unspecified.

### Speed
Default unspecified, choices `Slow`, `Normal`, `Fast`.

Sets coarse speaking pace across slower, normal, and brisk delivery.

### Pitch
Default unspecified, choices `Low`, `Medium`, `High`.

Shifts overall vocal pitch toward deeper, balanced, or brighter tone.

### Voice volume
Default unspecified, choices `Low`, `Medium`, `High`.

Adjusts vocal projection and speaking intensity from soft to projected delivery.

### Emotion
Default unspecified, choices `Neutral`, `Happy`, `Sad`, `Angry`, `Fearful`, `Disgusted`, `Surprised`.

Applies the chosen emotion to a cloned voice. Clears speed, pitch, volume, dialect, and reading instruction.

### Dialect
Default unspecified, choices `Cantonese`, `Sichuanese`.

Reads Chinese text in the chosen dialect. Clears other delivery settings and bypasses Output language.

## Reading instruction

Default blank, up to 1,024 characters.

Describes the desired style, mood, or pacing in natural language, such as "read softly, like telling a bedtime story". Entering an instruction clears any selected Delivery options.

### Keep the selected voice
Default `Off`, editable when a reading instruction is entered.

- **On**: Preserves the cloned voice's timbre while following the reading instruction.
- **Off**: Ignores the reference clip and generates a voice directly from the instruction.
<!-- /when -->

<!-- when:output_language -->
## Output language

Default `Follow text`, choices `Follow text`, `Chinese`, `Japanese`, `English`.

Detects the language from the text by default; pick a specific language if mixed-language text is misdetected.
<!-- /when -->
