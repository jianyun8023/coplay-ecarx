# Buffered music (CarPlay main buffered audio)

Apple calls it "Enhanced buffering" ([WWDC23, Optimize CarPlay for vehicle systems](https://developer.apple.com/videos/play/wwdc2023/10150/)): for apps that support it, the iPhone sends music ahead of time and the car keeps the timing, so short wireless gaps are not heard. CoPlay implements the receiving side. It is off by default: **Settings → System & about → Engineering lab → Video and audio → Buffered music (experimental)**, which reconnects CarPlay.

## What changes

- **Which apps:** Apple Music uses it; the SETUP names the client (`clientID=com.apple.Music`). Spotify kept the normal stream in my tests. Apps that do not use it are unaffected.
- **How much ahead:** the iPhone sent about 1 minute 43 seconds of music within 8 seconds, then topped it up as playback went on. In an earlier DiPlay Wi-Fi Direct reconnection test, the queue fell from 25 to 14 seconds without an audible interruption.
- **Playback:** the frames go to CoPlay's normal media renderer about one second ahead of playback, so audio focus, ducking under navigation and Siri, and the audio channel settings apply as for any music. Frames in that preload are retained until the estimated audible position passes them, so pausing and destroying the renderer does not discard the next second of music.
- **Limits and cancellation:** the advertised 8 MiB limit is enforced locally, including the outstanding renderer preload, with an additional two-minute frame-count limit. A full buffer applies TCP backpressure. Only the control session's peer address can claim the TCP stream. Pause, flush and close serialize with sink delivery, including a reentrant pause during renderer start; closing also cancels an accepted or waiting TCP sender. Invalid short framing closes this stream. A malformed control body, unsupported rate or unsupported packetization cannot start playback.

## How it works

Names come from the strings of Xcode's CarPlay Simulator and its CarPlaySDK; the behaviour was observed between DiPlay and an iPhone.

- **Offer:** `/info` carries `mainBufferedInfo` (an empty dictionary is accepted) and an `audioFormats` entry `{type 103, audioType media, audioOutputFormats AAC-LC}`. The iPhone proposes the session feature `mainBuffered` in its SETUP, and CoPlay enables it. Enabling the feature without `mainBufferedInfo`, or the reverse, makes the iPhone drop the session.
- **Ownership:** only one control session can own the shared buffered music renderer. A valid replacement cancels the previous TCP preload and completes its output cleanup before the new stream starts. Retired sessions cannot reclaim it with late SETUP/control/teardown requests; a fresh control session is required. Concurrent SETUP during retirement is declined. Session identities are weakly retained, and closed sessions cannot negotiate a new buffered stream.
- **Stream SETUP (type 103):** `ct 4` (AAC), `audioFormat`, `spf 1024`, `isMedia`, `clientID`, `streamConnectionID` and `shk` (the stream key). CoPlay answers `{type 103, dataPort, audioBufferSize}` and listens on TCP.
- **Data:** each frame is a 2-byte length (including itself), a 12-byte RTP header (sequence +1, timestamp +1024) and the payload sealed with ChaCha20-Poly1305 under `shk` (the header's timestamp and SSRC as associated data), followed by an 8-byte nonce. The payload is a raw AAC-LC access unit.
- **Control:**

  | Request | Body | Meaning |
  |---|---|---|
  | `SETRATE` | `{rtpTime, rate 1}` | start at that sample; the car answers with the anchor |
  | `GETANCHOR` | `{rate}` | the iPhone polls the anchor until it gets one |
  | `SETRATEANCHORTIME` | `{rate 0}` | pause |
  | `FLUSHBUFFERED` | `{flushUntilSeq, flushUntilTS}` | drop what was sent before (track change, seek) |

- **Anchor:** `{rtpTime, networkTimeSecs, networkTimeFrac, rate}`: sample `rtpTime` plays at that time on the session's timing clock. `networkTimeSecs` counts from the 1970 epoch (NTP seconds minus 2208988800) and `networkTimeFrac` is a 64-bit fraction. With NTP's 1900 seconds the iPhone sent only about 0.6 s and waited.
- **/feedback** reports the buffered stream's position like the other audio streams.

## Lossless

Apple Music's lossless setting does not reach the car this way. With only PCM 48 kHz 16-bit, PCM 48 kHz 24-bit or ALAC 48 kHz 24-bit offered for type 103, the iPhone opened no music stream at all and played on its own speaker; offered together with AAC, it chose AAC. So over CarPlay the music arrives as AAC-LC (about 260 kbit/s measured). Whether another iOS version, or an offer we did not find, would allow a lossless buffered stream is not known.

## Validation

Unit tests cover the offer and disabled-output SETUP gate, authenticated frames, framing, buffer limits, anchor timestamps, pause/resume, cancellation and stream replacement. Vehicle acceptance must cover Apple Music pause/resume, seek/track change, navigation ducking and call/Siri interruption on the tested build; see the [acceptance matrix](RUST_CORE_REMAINING.zh-CN.md).

## Limits

- Experimental and off by default; only AAC-LC is accepted.
- Buffering needs a link that can keep up with the music's bitrate. In an earlier DiPlay test with Wi-Fi Direct at 5745 MHz and a home network at 5200 MHz, the buffered stream arrived at 49–281 kbit/s. The queue never filled and playback stuttered. Spotify's normal stream also lost packets and stuttered. Switching Wi-Fi Direct to 2.4 GHz fixed both streams in that test. The log line `Buffered audio: queued N s, received … kbit/s` reports queue depth and throughput.
- The anchor latency is a fixed estimate (about 400 ms), which only shifts the iPhone's progress bar slightly.
- Spatial audio (APAC formats in the simulator's list) is not offered.
