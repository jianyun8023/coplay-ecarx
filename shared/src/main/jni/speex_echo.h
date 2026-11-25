/* SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial */
#ifndef COPLAY_SPEEX_ECHO_H
#define COPLAY_SPEEX_ECHO_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct CoPlaySpeex CoPlaySpeex;

CoPlaySpeex *coplay_speex_create(int frame_samples, int tail_samples, int sample_rate,
                                 int suppress_db, int suppress_active_db);

int coplay_speex_process(CoPlaySpeex *stream, uint8_t *pcm_le, size_t pcm_bytes,
                         const int16_t *reference, size_t reference_samples);

void coplay_speex_destroy(CoPlaySpeex *stream);

#ifdef __cplusplus
}
#endif

#endif
