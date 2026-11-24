/* SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial */
#ifndef COPLAY_SPEEX_ECHO_H
#define COPLAY_SPEEX_ECHO_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct CoPlaySpeex CoPlaySpeex;

/* One mono capture stream per handle. Frame and tail lengths are in samples. */
CoPlaySpeex *coplay_speex_create(int frame_samples, int tail_samples, int sample_rate,
                                 int suppress_db, int suppress_active_db);

/* Replaces the first microphone frame using the matching native-endian reference.
 * Returns 1 on success. A missing pointer or incomplete frame returns 0 and
 * leaves the microphone bytes and stream history intact. */
int coplay_speex_process(CoPlaySpeex *stream, uint8_t *pcm_le, size_t pcm_bytes,
                         const int16_t *reference, size_t reference_samples);

/* Call after the last process call for this stream. NULL is accepted. */
void coplay_speex_destroy(CoPlaySpeex *stream);

#ifdef __cplusplus
}
#endif

#endif
