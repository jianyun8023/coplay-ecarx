/* SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial */
#include "speex_echo.h"

#include <speex/speex_echo.h>
#include <speex/speex_preprocess.h>
#include <stdlib.h>
#include <string.h>

struct CoPlaySpeex {
    SpeexEchoState *echo;
    SpeexPreprocessState *preprocessor;
    size_t frame_samples;
    spx_int16_t scratch[]; /* Microphone input followed by filtered output. */
};

void coplay_speex_destroy(CoPlaySpeex *stream)
{
    if (stream == NULL)
        return;
    if (stream->preprocessor != NULL)
        speex_preprocess_state_destroy(stream->preprocessor);
    if (stream->echo != NULL)
        speex_echo_state_destroy(stream->echo);
    free(stream);
}

CoPlaySpeex *coplay_speex_create(int frame_samples, int tail_samples, int sample_rate,
                                 int suppress_db, int suppress_active_db)
{
    if (frame_samples <= 0 || tail_samples < frame_samples || sample_rate <= 0)
        return NULL;

    const size_t count = (size_t)frame_samples;
    const size_t bytes_per_pair = 2 * sizeof(spx_int16_t);
    if (count > (SIZE_MAX - sizeof(CoPlaySpeex)) / bytes_per_pair)
        return NULL;

    CoPlaySpeex *stream = calloc(1, sizeof(*stream) + count * bytes_per_pair);
    if (stream == NULL)
        return NULL;
    stream->frame_samples = count;

    stream->echo = speex_echo_state_init(frame_samples, tail_samples);
    if (stream->echo == NULL ||
        speex_echo_ctl(stream->echo, SPEEX_ECHO_SET_SAMPLING_RATE, &sample_rate) != 0)
        goto failed;

    stream->preprocessor = speex_preprocess_state_init(frame_samples, sample_rate);
    if (stream->preprocessor == NULL ||
        speex_preprocess_ctl(stream->preprocessor, SPEEX_PREPROCESS_SET_ECHO_STATE,
                             stream->echo) != 0)
        goto failed;

    struct {
        int request;
        spx_int32_t value;
    } settings[] = {
        {SPEEX_PREPROCESS_SET_DENOISE, 1},
        {SPEEX_PREPROCESS_SET_AGC, 0},
        {SPEEX_PREPROCESS_SET_VAD, 0},
        {SPEEX_PREPROCESS_SET_DEREVERB, 0},
        {SPEEX_PREPROCESS_SET_ECHO_SUPPRESS, suppress_db},
        {SPEEX_PREPROCESS_SET_ECHO_SUPPRESS_ACTIVE, suppress_active_db},
    };
    for (size_t i = 0; i < sizeof(settings) / sizeof(settings[0]); ++i) {
        if (speex_preprocess_ctl(stream->preprocessor, settings[i].request,
                                 &settings[i].value) != 0)
            goto failed;
    }
    return stream;

failed:
    coplay_speex_destroy(stream);
    return NULL;
}

int coplay_speex_process(CoPlaySpeex *stream, uint8_t *pcm_le, size_t pcm_bytes,
                         const int16_t *reference, size_t reference_samples)
{
    if (stream == NULL || pcm_le == NULL || reference == NULL)
        return 0;
    const size_t count = stream->frame_samples;
    if (pcm_bytes / sizeof(int16_t) < count || reference_samples < count)
        return 0;

    spx_int16_t *microphone = stream->scratch;
    spx_int16_t *filtered = microphone + count;
    for (size_t i = 0; i < count; ++i) {
        uint16_t bits = (uint16_t)(pcm_le[2 * i] | (pcm_le[2 * i + 1] << 8));
        memcpy(&microphone[i], &bits, sizeof(bits));
    }

    speex_echo_cancellation(stream->echo, microphone, reference, filtered);
    speex_preprocess_run(stream->preprocessor, filtered);

    for (size_t i = 0; i < count; ++i) {
        uint16_t bits = (uint16_t)filtered[i];
        pcm_le[2 * i] = (uint8_t)bits;
        pcm_le[2 * i + 1] = (uint8_t)(bits >> 8);
    }
    return 1;
}
