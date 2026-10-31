# Third-party sources

Pal Android original code is licensed under MIT (LICENSE; packaged as licenses/PAL-MIT.txt in the APK and META-INF/LICENSE-PAL.txt in the SDK AAR). Separately identified third-party code and adaptations retain the licenses listed below.

Control tree and selectors: KnifeLemon/Droidline v0.1.12, MIT (licenses/DROIDLINE-MIT.txt).
Wireless ADB and shell context: Mika, Apache-2.0 (licenses/MIKA-APACHE-2.0.txt).
The scrcpy/Genymobile and Romain Vimont attribution is specific to `app/src/main/java/dev/pal/android/helper/ShellContext.kt`, adapted via Mika. Its source header is retained. The background desktop uses Android platform APIs; no scrcpy server or client is included.
Exact source revisions are recorded in upstream-lock.json. Local changes adapt these components for Pal.

Whisper.cpp (ggml-org), MIT: licenses/WHISPER-MIT.txt; exact revision is the vendor/whisper.cpp gitlink.
Sherpa-ONNX (k2-fsa), Apache-2.0: licenses/SHERPA-ONNX.txt; AAR v2.0.1, SHA-256 pinned in scripts/fetch_dependencies.py.
Edge read-aloud protocol adapter Speech.kt and EdgeToken.java is available under LGPL-3.0-only, informed by rany2/edge-tts. See licenses/EDGE-TTS.txt; modified source and relinkable build inputs are supplied in this repository.
Desktop avatar frontend comes from OtakuNathan/desktop_avatar; see avatar-lock.json and licenses/desktop-avatar for bundled browser dependency notices.

Conscrypt Android 2.7.0 is used on Android 11 for TLS keying-material export (Apache-2.0).
