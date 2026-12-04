VoxCPM 1.5 keeps Advanced settings minimal with just two diffusion controls. The defaults of `2.00` for CFG and `10` sampling steps already balance speed and clarity well.

## Synthesis

### Guidance strength (CFG)
Default `2.00`, range 1.00 to 3.00 in 0.10 steps.

Controls how strictly the diffusion model follows your text and reference voice.

- **Higher**: Between 2.20 and 2.80, articulation is sharper and speaker timbre stays closer to the reference; pushing too high can sound harsh, edgy, or over-processed.
- **Lower**: Between 1.20 and 1.80, delivery feels softer and more relaxed; too low can weaken speaker similarity or blur consonants.

### Sampling steps
Default `10`, integer from 4 to 30.

Sets the number of LocDiT diffusion denoising steps per audio patch—a direct trade-off between speed and smoothness.

- **Higher**: Raising to 14 to 20 steps yields cleaner transitions and less residual noise, with generation time scaling roughly with step count. Above 20 steps, quality gains taper off quickly.
- **Lower**: Lowering to 4 to 8 steps is noticeably faster for quick drafts or slower phones; at 4 to 6 steps, audio can sound slightly rough or dry on close listening.
