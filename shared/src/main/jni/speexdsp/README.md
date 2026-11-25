# SpeexDSP (vendored subset)

The acoustic echo canceller (`mdf.c`), preprocessor (`preprocess.c`) and their FFT/filterbank
support from [SpeexDSP 1.2.1](https://github.com/xiph/speexdsp/tree/SpeexDSP-1.2.1), unmodified.
`include/speex/speexdsp_config_types.h` replaces the configure-generated header.

Built in floating point with KISS FFT (`-DFLOATING_POINT -DUSE_KISS_FFT`) by
[`native/core/build.rs`](../../../../../native/core/build.rs) for `carplay-core`.
`carplay-android` links it through the core rlib into `libcarplay_media.so`; no separate Speex library is shipped.
See [COPYING](COPYING), the [file-specific notices](../../../../../docs/licenses/dependencies/SpeexDSP-source-NOTICES.txt)
and the [KISS FFT license](../../../../../docs/licenses/dependencies/KISS-FFT-LICENSE.txt) for attribution and terms.
