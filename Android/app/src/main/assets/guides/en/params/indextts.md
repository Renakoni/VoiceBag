For faster speech, lower **Duration factor**. For a shorter wait, try one line with `25` steps and `1` beam.

## Synthesis

### Sampling steps
Default `25`, range 25 to 40. More steps give the model more time to refine the sound. Try a few extra steps to compare breaths and word endings before generating a full passage.

### Duration factor
Default `1.00`, range 0.50 to 2.00. Lower values speed up speech. Higher values slow it down. At `0.80`, a five-second line takes about four seconds to read.

### Guidance strength (CFG)
Default `0.70`, range 0.00 to 2.00. Raise it slightly for a closer match to the reference voice. Lower it if the delivery sounds stiff.

## Emotion

Speech follows the main recording by default. To keep the character’s voice and borrow another speaker’s delivery, choose a saved voice under **Emotion reference** on the Create page.

### Custom emotion mix
Off by default. Turn it on to replace the emotion reference with a blend of happy, angry, sad, afraid, disgusted, melancholic, surprised and calm.

Each slider starts at `0.00` and goes up to `1.00`. All zeros keep the main recording’s delivery. For quiet sadness, try **Melancholic** with a touch of **Sad**.

### Emotion weight
Default `0.65`, range 0.00 to 1.00. Appears when you choose an emotion reference or enable a custom mix. Raise it to emphasize the chosen emotion. Lower it to keep more of the main recording’s expression.

### Randomize emotion samples
Off by default. A custom mix normally uses samples closest to the main voice. Turn this on to pick samples at random, then change the seed to try another delivery.

## Segmentation and pauses

### Pause between segments
Default `200` ms, range 0 to 2000 ms. Start a new line where you want a break. At `0`, natural pauses at punctuation still remain.

### Set segment length manually
Segmentation is automatic by default. Enable this option to set **Text token limit per segment**. It starts at `120` and ranges from 20 to 600. Lower it if the voice skips words in long sentences. Raise it if sentences break too often. A token can be a word or part of a word.

### Speech token limit per segment
Default `1500`, range 50 to 1815. Caps how much speech each segment can contain. If a line cuts off, raise this limit or shorten the text segments.

## Speech generation

### Repetition penalty
Default `10.00`, range 0.10 to 20.00. Raise it if the speaker keeps repeating words. Lower it if intentional repetitions disappear. Use `1.00` for no penalty.

### Beam count and length penalty
The model compares `1` to `3` possible readings and returns one recording. The default is `1`. More beams take longer and use more memory.

**Length penalty** appears with two or more beams. Default `0.00`, range -2.00 to 2.00. Positive values favor longer readings and negative values favor shorter ones.

### Enable sampling
Off by default. Turn sampling on and change the seed to try different readings of the same line. This reveals three controls.

- **Temperature** defaults to `0.80`, range 0.10 to 2.00. Raise it for more variation or lower it if pronunciation becomes less reliable.
- **Top-K** defaults to `30`, range 0 to 100. Each step draws from the K most likely choices. Set to `0` to remove the limit.
- **Top-P** defaults to `0.80`, range 0.00 to 1.00. Lower values filter out more unlikely choices. Set to `1.00` to disable this filter.

## Random seed

Default `42`, range 0 to 2,147,483,647. Keep the seed fixed when comparing settings. Tap **Shuffle** to try a different reading.
