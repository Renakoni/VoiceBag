These two controls govern the diffusion acoustic stage in VoxCPM 1.5, adjusting conditioning adherence and denoising iterations.

## Synthesis

### Guidance strength (CFG)
Default `2.00`, range 1.00 to 3.00 in 0.10 steps.

Controls how strictly the diffusion process follows the input text and reference voice.

- **Higher**: Sharper articulation and closer adherence to the reference timbre; setting it too high can sound harsh, edgy, or metallic.
- **Lower**: Softer, more relaxed delivery; setting it too low weakens speaker similarity and can blur consonants or drop words.

### Sampling steps
Default `10`, integer from 4 to 30.

Sets the number of LocDiT diffusion denoising steps per audio patch, directly trading generation speed against acoustic smoothness.

- **Higher**: Less residual noise and smoother transitions, with inference time scaling roughly linearly and quality gains tapering at high step counts.
- **Lower**: Faster generation; very low step counts can sound rough or dry.
