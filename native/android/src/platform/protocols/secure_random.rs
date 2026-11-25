// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

//! OS entropy for the protocol core's injected secure-random capability.

use ring::rand::{SecureRandom, SystemRandom};

pub(super) fn fill(buf: &mut [u8]) -> bool {
    SystemRandom::new().fill(buf).is_ok()
}
