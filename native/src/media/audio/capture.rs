//! Microphone frame assembly, echo cancellation and sample accounting. Android owns recorder/effects.
pub mod stats;
#[cfg(test)]
mod tests;

use super::echo;
use std::ffi::c_void;

extern "C" {
    fn coplay_speex_create(
        frame: i32,
        filter: i32,
        rate: i32,
        suppress: i32,
        active: i32,
    ) -> *mut c_void;
    fn coplay_speex_process(
        owner: *mut c_void,
        frame: *mut u8,
        length: usize,
        reference: *const i16,
        samples: usize,
    ) -> i32;
    fn coplay_speex_destroy(owner: *mut c_void);
}

struct Speex(*mut c_void);
impl Speex {
    fn new(samples: usize, rate: i32) -> Option<Self> {
        let handle = unsafe {
            coplay_speex_create(
                samples as i32,
                (rate / 4).max(samples as i32),
                rate,
                -40,
                -15,
            )
        };
        (!handle.is_null()).then_some(Self(handle))
    }
    fn process(&mut self, frame: &mut [u8], reference: &[i16]) -> bool {
        unsafe {
            coplay_speex_process(
                self.0,
                frame.as_mut_ptr(),
                frame.len(),
                reference.as_ptr(),
                reference.len(),
            ) != 0
        }
    }
}
impl Drop for Speex {
    fn drop(&mut self) {
        unsafe { coplay_speex_destroy(self.0) };
    }
}

pub struct Capture {
    frame: Vec<u8>,
    filled: usize,
    rate: i32,
    channels: i32,
    clock: echo::CaptureClock,
    speex: Option<Speex>,
    reference: Vec<i16>,
    echo: Option<echo::SharedReference>,
}

impl Capture {
    /// The host validates a positive even frame size, positive rate and channel count at creation.
    pub fn new(frame_bytes: usize, rate: i32, channels: i32) -> Self {
        Self {
            frame: vec![0; frame_bytes],
            filled: 0,
            rate,
            channels,
            clock: echo::CaptureClock::default(),
            speex: None,
            reference: vec![0; frame_bytes / 2],
            echo: None,
        }
    }

    pub fn has_echo_reference(&self) -> bool {
        self.echo.is_some()
    }

    pub fn rebind_echo(&mut self, reference: Option<echo::SharedReference>) {
        self.echo = reference;
    }

    pub fn enable_echo(&mut self) -> bool {
        if self.channels != 1 {
            return false;
        }
        let compatible = self
            .echo
            .as_ref()
            .is_some_and(|echo| echo.lock().unwrap().rate == self.rate as i64);
        if compatible {
            self.speex = Speex::new(self.reference.len(), self.rate);
        }
        self.speex.is_some()
    }

    pub fn disable_echo(&mut self) {
        self.speex = None;
    }

    pub fn echo_enabled(&self) -> bool {
        self.speex.is_some()
    }

    pub fn record_read(
        &mut self,
        samples: i32,
        now: i64,
        stamped: bool,
        timestamp: i64,
        frame_position: i64,
    ) {
        echo::capture_read(
            &mut self.clock,
            self.rate,
            samples,
            now,
            stamped,
            timestamp,
            frame_position,
        );
    }

    /// Borrow the assembled PCM frame after `frame_ready`; clear it only after processing/sending.
    pub fn frame(&self) -> &[u8] {
        &self.frame
    }

    pub fn frame_ready(&self) -> bool {
        self.filled == self.frame.len()
    }

    pub fn clear_frame(&mut self) {
        self.filled = 0;
    }

    pub fn process_frame_echo(&mut self, samples: i32) -> bool {
        let end = echo::capture_end(&self.clock, self.rate, samples);
        self.process_echo(end)
    }

    pub fn fill(&mut self, input: &[u8]) -> usize {
        let copied = input.len().min(self.frame.len() - self.filled);
        self.frame[self.filled..self.filled + copied].copy_from_slice(&input[..copied]);
        self.filled += copied;
        copied
    }

    fn process_echo(&mut self, end_ns: i64) -> bool {
        self.reference.fill(0);
        if let Some(reference) = &self.echo {
            let mut reference = reference.lock().unwrap();
            if reference.rate != self.rate as i64 {
                return false;
            }
            reference.read(&mut self.reference, end_ns.wrapping_add(30_000_000));
        }
        self.speex
            .as_mut()
            .is_none_or(|speex| speex.process(&mut self.frame, &self.reference))
    }
}
