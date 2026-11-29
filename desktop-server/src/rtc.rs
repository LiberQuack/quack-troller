use serde_json::Value;
use std::io::ErrorKind;
use std::net::{IpAddr, UdpSocket};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread::JoinHandle;
use std::time::{Duration, Instant};
use str0m::change::SdpOffer;
use str0m::net::{Protocol, Receive};
use str0m::{Candidate, Event, IceConnectionState, Input, Output, Rtc, RtcConfig};
use tracing::{info, warn};

// Data channel frames: a report is [seq lo, seq hi] + 16-byte report; a ping is 0xFF + f64 echoed back
const REPORT_FRAME: usize = 18;
const PING_FRAME: usize = 9;
const PING_TAG: u8 = 0xFF;

pub fn install_crypto() {
    str0m::crypto::from_feature_flags().install_process_default();
}

/// One browser's WebRTC link. The browser opens an unordered, no-retransmit data channel:
/// a lost packet is replaced by the next full-state snapshot instead of stalling the stream
/// like TCP. Dropping the peer stops its thread before returning, so no report lands later.
pub struct RtcPeer {
    stop: Arc<AtomicBool>,
    thread: Option<JoinHandle<()>>,
}

impl Drop for RtcPeer {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::SeqCst);
        if let Some(t) = self.thread.take() {
            let _ = t.join();
        }
    }
}

/// Answers the browser's offer. `local_ip` is the address the browser reached us on, the
/// only host candidate it can use (ICE-lite: the browser probes, we answer).
pub fn answer(
    offer: Value,
    local_ip: IpAddr,
    on_report: impl Fn(&[u8]) + Send + 'static,
) -> Result<(Value, RtcPeer), String> {
    let offer: SdpOffer = serde_json::from_value(offer).map_err(|e| format!("bad offer: {e}"))?;
    let mut rtc = RtcConfig::new().set_ice_lite(true).build(Instant::now());
    let socket = UdpSocket::bind((local_ip, 0)).map_err(|e| format!("udp bind {local_ip}: {e}"))?;
    let addr = socket.local_addr().map_err(|e| e.to_string())?;
    let candidate = Candidate::host(addr, "udp").map_err(|e| e.to_string())?;
    rtc.add_local_candidate(candidate).ok_or("candidate rejected")?;
    let answer = rtc.sdp_api().accept_offer(offer).map_err(|e| e.to_string())?;
    let stop = Arc::new(AtomicBool::new(false));
    let thread_stop = Arc::clone(&stop);
    let thread = std::thread::spawn(move || run(rtc, socket, thread_stop, on_report));
    let answer = serde_json::to_value(&answer).map_err(|e| e.to_string())?;
    Ok((answer, RtcPeer { stop, thread: Some(thread) }))
}

/// Wrapping compare: is `seq` newer than `last`?
fn is_newer(seq: u16, last: Option<u16>) -> bool {
    let Some(last) = last else { return true };
    (seq.wrapping_sub(last) as i16) > 0
}

fn run(mut rtc: Rtc, socket: UdpSocket, stop: Arc<AtomicBool>, on_report: impl Fn(&[u8])) {
    let mut buf = vec![0u8; 2000];
    let mut last_seq: Option<u16> = None;
    while !stop.load(Ordering::SeqCst) {
        let timeout = match rtc.poll_output() {
            Ok(Output::Timeout(t)) => t,
            Ok(Output::Transmit(t)) => {
                let _ = socket.send_to(&t.contents, t.destination);
                continue;
            }
            Ok(Output::Event(Event::IceConnectionStateChange(IceConnectionState::Disconnected))) => return,
            Ok(Output::Event(Event::ChannelOpen(_, label))) => {
                info!("WebRTC data channel '{label}' open");
                continue;
            }
            Ok(Output::Event(Event::ChannelData(d))) => {
                if d.data.len() == PING_FRAME && d.data[0] == PING_TAG {
                    if let Some(mut ch) = rtc.channel(d.id) {
                        let _ = ch.write(true, &d.data);
                    }
                    continue;
                }
                if d.data.len() != REPORT_FRAME {
                    continue;
                }
                let seq = u16::from_le_bytes([d.data[0], d.data[1]]);
                // Unordered delivery: a late older snapshot must not undo a newer one
                if !is_newer(seq, last_seq) {
                    continue;
                }
                last_seq = Some(seq);
                on_report(&d.data[2..]);
                continue;
            }
            Ok(Output::Event(_)) => continue,
            Err(e) => {
                warn!("WebRTC error: {e}");
                return;
            }
        };
        // Wake at least every 100 ms to notice `stop`
        let wait = timeout.saturating_duration_since(Instant::now()).min(Duration::from_millis(100));
        if wait.is_zero() {
            let _ = rtc.handle_input(Input::Timeout(Instant::now()));
            continue;
        }
        let _ = socket.set_read_timeout(Some(wait));
        let input = match socket.recv_from(&mut buf) {
            Ok((n, source)) => {
                let Ok(contents) = buf[..n].try_into() else { continue };
                let Ok(destination) = socket.local_addr() else { return };
                Input::Receive(Instant::now(), Receive { proto: Protocol::Udp, source, destination, contents })
            }
            Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => Input::Timeout(Instant::now()),
            Err(_) => return,
        };
        if rtc.handle_input(input).is_err() {
            return;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::is_newer;

    #[test]
    fn sequence_compare_wraps() {
        assert!(is_newer(1, None));
        assert!(is_newer(5, Some(4)));
        assert!(!is_newer(4, Some(5)));
        assert!(is_newer(0, Some(u16::MAX)));
        assert!(!is_newer(7, Some(7)));
    }
}
