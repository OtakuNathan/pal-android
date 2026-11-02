These WAVs contain generated test speech, not a person's enrollment recordings.

`radio-background-fixture.wav` is a deterministic PCM16 regression assembled
from the other two fixtures: 8 s silence, `radio-fixture.wav`, 8 s silence, the
same radio sentence, 2 s silence, `voice-fixture.wav`, 2 s silence. Before PCM16
encoding, NumPy `default_rng(72)` Gaussian noise (standard deviation 0.001,
float32) was added to the whole waveform. The production spotter should detect
two wake/OVER pairs and no framing words in the negative Chinese fixture.
