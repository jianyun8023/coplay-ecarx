#ifndef COPLAY_SPEEX_ECHO_H
#define COPLAY_SPEEX_ECHO_H
#include <stddef.h>
#include <stdint.h>

typedef struct CoPlaySpeex CoPlaySpeex;
CoPlaySpeex *coplay_speex_create(int frame, int filter, int rate, int suppress, int suppress_active);
int coplay_speex_process(CoPlaySpeex *c, uint8_t *frame, size_t length,
                        const int16_t *reference, size_t reference_samples);
void coplay_speex_destroy(CoPlaySpeex *c);
#endif
