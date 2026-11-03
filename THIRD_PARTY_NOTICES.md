# Third-party sources

## Built-in models and Pal artwork

- KWS: int8 chunk-16 weights from
  `pkufool/icefall-kws-zipformer-zh-en-3M-2025-12-20`, Apache-2.0 in the
  publisher's ModelScope card; author clarification:
  https://github.com/k2-fsa/sherpa-onnx/issues/3802.
  Model card: https://www.modelscope.cn/models/pkufool/icefall-kws-zipformer-zh-en-3M-2025-12-20.
- Whisper base ggml: MIT, https://huggingface.co/ggerganov/whisper.cpp;
  `licenses/WHISPER-MODELS-MIT.txt`.
- Silero VAD 6.2.0 ggml: MIT, https://huggingface.co/ggml-org/whisper-vad;
  `licenses/SILERO-MIT.txt`.
- CAM++ speaker extractor: Apache-2.0,
  https://www.modelscope.cn/models/iic/speech_campplus_sv_zh-cn_16k-common,
  ONNX conversion https://huggingface.co/csukuangfj/speaker-embedding-models.
- `avatar/pal.svg` and the four `avatar/*.png` textures come from the runtime-selected
  `desktop_avatar/client/js/pal-raster-art.js` and `assets/model/pal-raster/`,
  supplied for the owner's mobile build. `avatar/manifest.json` pins the runtime
  selection, artwork, animation source and texture digests. Android composites
  the original clipped textures and geometry with native state motion. The
  software MIT license does not relicense artwork.

Pinned origins, sizes and SHA-256 digests are in `scripts/voice_models.json`.
The built-in bundle contains no voiceprint, enrollment, audio or credential.

Pal Android's original code is MIT (LICENSE). The SDK also carries META-INF/LICENSE-PAL.txt and the APK carries licenses/PAL-MIT.txt.

- libADB Android 3.1.1 (MuntashirAkon): general-purpose ADB protocol dependency, used under its Apache-2.0 option. Its transitive dependencies include spake2-android 2.2.1 and Bouncy Castle 1.81. The app's bootstrap, identity ownership, discovery policy, and desktop implementation are project-owned. See licenses/LIBADB-APACHE-2.0.txt and upstream-lock.json.
- libADB also retains Cameron Gutman’s 2013 BSD-3-Clause transport portions; licenses/LIBADB-BSD-3-Clause.txt.
- spake2-android 2.2.1: LGPL-3.0; licenses/SPAKE2-LGPL-3.0.txt and licenses/EDGE-TTS-GPL-3.0.txt (GPL terms). Unmodified source: https://github.com/MuntashirAkon/spake2-java/tree/2.2.1. The published build inputs can rebuild/relink the APK with a modified AAR.
- Bouncy Castle 1.81: Bouncy Castle license (MIT-style), licenses/BOUNCYCASTLE.txt.
- Conscrypt Android 2.7.0: TLS provider, Apache-2.0.
- Whisper.cpp (ggml-org): MIT, pinned by the android/vendor/whisper.cpp gitlink; licenses/WHISPER-MIT.txt.
- Sherpa-ONNX (k2-fsa): Apache-2.0; AAR 2.0.1 with its digest pinned in scripts/fetch_dependencies.py; licenses/SHERPA-ONNX.txt.
- Speech.kt and EdgeToken.java: the Edge TTS protocol adapter and GEC implementation retain LGPL-3.0-only. Their source and build inputs are supplied here; licenses/EDGE-TTS.txt.

The current source no longer contains the Mika/Droidline implementation from the initial prototype. Historical commits retain their original notices. Public Android platform interfaces are runtime dependencies, not vendored implementation code.
