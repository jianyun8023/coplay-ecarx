//! Protocol platform bridges. Policy and state remain in `carplay_core::protocols`.

mod airplay;
mod auth_setup;
pub(crate) mod bplist;
mod control_cipher;
mod crypto;
mod data_stream;
mod iap2_body;
mod iap2_csm;
mod iap2_file_transfer;
mod iap2_link;
mod iap2_wire;
mod iap_stream_queue;
mod mqtt;
mod pair_setup;
mod pair_verify;
mod rtsp;
mod secure_random;
mod timing;
