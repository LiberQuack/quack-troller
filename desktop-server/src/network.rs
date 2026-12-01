use std::net::{IpAddr, Ipv4Addr, UdpSocket};
use tracing::{info, warn};

#[derive(Debug, Clone)]
pub struct NetworkAdapter {
    pub name: String,
    pub ip: Ipv4Addr,
    pub is_default_route: bool,
    pub score: i32,
}

pub struct SelectedNetwork {
    pub primary: NetworkAdapter,
    pub all_candidates: Vec<NetworkAdapter>,
}

/// Ask kernel routing table for the outbound interface IP towards the internet/gateway
fn detect_kernel_default_route_ip() -> Option<Ipv4Addr> {
    // We bind a UDP socket and connect to a public IP (e.g. 8.8.8.8:80).
    // No packets are actually sent over the network, but the OS kernel
    // performs routing table lookup and assigns the appropriate local outbound IP.
    let socket = UdpSocket::bind("0.0.0.0:0").ok()?;
    socket.connect("8.8.8.8:80").ok()?;
    match socket.local_addr().ok()?.ip() {
        IpAddr::V4(ipv4) if !ipv4.is_loopback() => Some(ipv4),
        _ => None,
    }
}

/// Computes an adapter priority score to rank the best LAN connection for mobile clients
fn score_adapter(name: &str, ip: &Ipv4Addr, default_route_ip: Option<Ipv4Addr>) -> i32 {
    let lower_name = name.to_lowercase();
    let octets = ip.octets();

    // Ignore loopback
    if ip.is_loopback() || lower_name == "lo" {
        return -1000;
    }

    // Ignore link-local APIPA (169.254.x.x)
    if octets[0] == 169 && octets[1] == 254 {
        return -500;
    }

    // Deprioritize virtual bridges, docker, and containers
    if lower_name.starts_with("docker")
        || lower_name.starts_with("br-")
        || lower_name.starts_with("veth")
        || lower_name.starts_with("virbr")
        || lower_name.starts_with("vmnet")
        || lower_name.starts_with("vbox")
    {
        return -100;
    }

    let mut score = 0;

    // Highest priority: matches kernel's default route
    if let Some(def_ip) = default_route_ip {
        if *ip == def_ip {
            score += 1000;
        }
    }

    // High priority: Wi-Fi interfaces (typical for connecting mobile gamepads)
    if lower_name.starts_with("wl") || lower_name.contains("wifi") || lower_name.contains("wlan") {
        score += 500;
    }
    // High priority: Physical Ethernet interfaces
    else if lower_name.starts_with("eth") || lower_name.starts_with("en") || lower_name.contains("lan") {
        score += 400;
    }

    // Prefer standard private LAN IP ranges (RFC 1918)
    if octets[0] == 192 && octets[1] == 168 {
        score += 200; // Typical home Wi-Fi/LAN
    } else if octets[0] == 10 {
        score += 150; // Enterprise / home LAN
    } else if octets[0] == 172 && (16..=31).contains(&octets[1]) {
        score += 50;  // 172.16-31 (often used by docker, so lower bonus)
    }

    score
}

pub fn select_network_adapter(
    force_ip: Option<&str>,
    force_interface: Option<&str>,
) -> SelectedNetwork {
    let default_route_ip = detect_kernel_default_route_ip();
    let mut candidates: Vec<NetworkAdapter> = Vec::new();

    if let Ok(interfaces) = local_ip_address::list_afinet_netifas() {
        for (name, ip) in interfaces {
            if let IpAddr::V4(ipv4) = ip {
                if ipv4.is_loopback() {
                    continue;
                }
                let is_default = default_route_ip == Some(ipv4);
                let score = score_adapter(&name, &ipv4, default_route_ip);
                candidates.push(NetworkAdapter {
                    name,
                    ip: ipv4,
                    is_default_route: is_default,
                    score,
                });
            }
        }
    }

    // Sort descending by score
    candidates.sort_by(|a, b| b.score.cmp(&a.score));

    // Handle manual interface override
    if let Some(forced_iface) = force_interface {
        if let Some(found) = candidates.iter().find(|c| c.name.eq_ignore_ascii_case(forced_iface)) {
            info!("Using manually forced network interface: {} ({})", found.name, found.ip);
            return SelectedNetwork {
                primary: found.clone(),
                all_candidates: candidates,
            };
        }
        warn!("Forced interface '{}' not found in active adapters", forced_iface);
    }

    // Handle manual IP override
    if let Some(forced_ip_str) = force_ip {
        if let Ok(parsed_ip) = forced_ip_str.parse::<Ipv4Addr>() {
            if let Some(found) = candidates.iter().find(|c| c.ip == parsed_ip) {
                info!("Using manually forced IP address: {} ({})", found.ip, found.name);
                return SelectedNetwork {
                    primary: found.clone(),
                    all_candidates: candidates,
                };
            }
            // If forced IP wasn't in interface list, still allow it
            let custom = NetworkAdapter {
                name: "custom".into(),
                ip: parsed_ip,
                is_default_route: false,
                score: 9999,
            };
            return SelectedNetwork {
                primary: custom,
                all_candidates: candidates,
            };
        }
    }

    // Smart auto-selection
    let primary = candidates
        .iter()
        .find(|c| c.score > 0)
        .cloned()
        .or_else(|| candidates.first().cloned())
        .unwrap_or_else(|| NetworkAdapter {
            name: "localhost".into(),
            ip: Ipv4Addr::new(127, 0, 0, 1),
            is_default_route: false,
            score: 0,
        });

    info!(
        "Smart adapter selection picked: '{}' ({}) [default_route: {}, score: {}]",
        primary.name, primary.ip, primary.is_default_route, primary.score
    );

    SelectedNetwork {
        primary,
        all_candidates: candidates,
    }
}

/// The PC's own link on an adapter: what decides how fast phones on the same network reach it
#[derive(Clone, Default, PartialEq, Debug)]
pub struct LinkInfo {
    pub wireless: bool,
    pub ssid: String,
    pub freq_mhz: u32,
    pub channel: u32,
    pub width_mhz: u32,
    pub signal_dbm: Option<i32>,
    pub rx_mbps: Option<f32>,
    pub tx_mbps: Option<f32>,
    /// "Wi-Fi 6" etc., from the bitrate's modulation (HE/VHT/HT)
    pub standard: String,
    pub power_save: bool,
    /// Wired links: negotiated speed
    pub wired_mbps: Option<u32>,
}

pub fn band_of(freq_mhz: u32) -> &'static str {
    match freq_mhz {
        0..3000 => "2.4 GHz",
        3000..5925 => "5 GHz",
        _ => "6 GHz",
    }
}

pub fn channel_of(freq_mhz: u32) -> u32 {
    match freq_mhz {
        2484 => 14,
        0..3000 => freq_mhz.saturating_sub(2407) / 5,
        3000..5925 => freq_mhz.saturating_sub(5000) / 5,
        _ => freq_mhz.saturating_sub(5950) / 5,
    }
}

impl LinkInfo {
    pub fn band(&self) -> &'static str {
        band_of(self.freq_mhz)
    }

    /// 5 GHz channels 52-144 need radar detection: the router may jump channel, dropping everyone briefly
    pub fn dfs(&self) -> bool {
        self.freq_mhz >= 5250 && self.freq_mhz <= 5730
    }
}

fn run(cmd: &str, args: &[&str]) -> String {
    std::process::Command::new(cmd)
        .args(args)
        .output()
        .map(|o| String::from_utf8_lossy(&o.stdout).into_owned())
        .unwrap_or_default()
}

fn value_after<'a>(text: &'a str, key: &str) -> Option<&'a str> {
    text.lines().map(str::trim).find_map(|l| l.strip_prefix(key)).map(str::trim)
}

fn first_number(text: &str) -> Option<f32> {
    text.split(|c: char| !(c.is_ascii_digit() || c == '.' || c == '-')).find(|t| !t.is_empty())?.parse().ok()
}

fn standard_of(bitrate: &str) -> &'static str {
    if bitrate.contains("EHT") {
        return "Wi-Fi 7";
    }
    if bitrate.contains("HE-") {
        return "Wi-Fi 6";
    }
    if bitrate.contains("VHT") {
        return "Wi-Fi 5";
    }
    if bitrate.contains("MCS") {
        return "Wi-Fi 4";
    }
    "Legacy (802.11a/b/g)"
}

/// (channel, MHz, width MHz) from the "channel 11 (2462 MHz), width: 20 MHz" line of `iw dev X info`
pub fn parse_channel(info: &str) -> Option<(u32, u32, u32)> {
    let line = value_after(info, "channel")?;
    let channel = first_number(line)? as u32;
    let freq = line.split('(').nth(1).and_then(first_number)? as u32;
    let width = line.split("width:").nth(1).and_then(first_number).unwrap_or(0.0) as u32;
    Some((channel, freq, width))
}

/// A phone joined to the hotspot, from `iw dev X station dump`
#[derive(Clone, Debug, PartialEq)]
pub struct Station {
    pub mac: String,
    pub signal_dbm: Option<i32>,
    pub tx_mbps: Option<f32>,
    pub rx_mbps: Option<f32>,
    pub standard: String,
}

pub fn parse_stations(dump: &str) -> Vec<Station> {
    dump.split("Station ")
        .skip(1)
        .map(|block| {
            let rx = value_after(block, "rx bitrate:").unwrap_or("");
            let tx = value_after(block, "tx bitrate:").unwrap_or("");
            Station {
                mac: block.split_whitespace().next().unwrap_or("").to_string(),
                signal_dbm: value_after(block, "signal:").and_then(first_number).map(|v| v as i32),
                tx_mbps: first_number(tx),
                rx_mbps: first_number(rx),
                standard: standard_of(&format!("{rx} {tx}")).to_string(),
            }
        })
        .collect()
}

/// The running hotspot's radio and the phones on it
#[derive(Clone, Debug, Default)]
pub struct HotspotLink {
    pub channel: u32,
    pub freq_mhz: u32,
    pub width_mhz: u32,
    pub stations: Vec<Station>,
    /// Phone names by MAC, from the hotspot's DHCP leases
    pub names: std::collections::HashMap<String, String>,
}

// quack-hotspot keeps its dnsmasq leases here (world-readable): "<expiry> <mac> <ip> <hostname> <id>"
const HOTSPOT_LEASES: &str = "/run/quack-hotspot/leases";

pub fn hotspot_link(iface: &str) -> Option<HotspotLink> {
    let (channel, freq_mhz, width_mhz) = parse_channel(&run("iw", &["dev", iface, "info"]))?;
    let leases = std::fs::read_to_string(HOTSPOT_LEASES).unwrap_or_default();
    let names = leases
        .lines()
        .map(|l| l.split_whitespace().collect::<Vec<_>>())
        .filter(|w| w.len() >= 4 && w[3] != "*")
        .map(|w| (w[1].to_string(), w[3].to_string()))
        .collect();
    let stations = parse_stations(&run("iw", &["dev", iface, "station", "dump"]));
    Some(HotspotLink { channel, freq_mhz, width_mhz, stations, names })
}

/// Parses `iw dev X link`, `iw dev X info` and `iw dev X get power_save`
pub fn parse_wireless(link: &str, info: &str, power_save: &str) -> Option<LinkInfo> {
    let ssid = value_after(link, "SSID:")?.to_string();
    let rx = value_after(link, "rx bitrate:").unwrap_or("");
    let tx = value_after(link, "tx bitrate:").unwrap_or("");
    let (channel, _, width_mhz) = parse_channel(info).unwrap_or_default();
    Some(LinkInfo {
        wireless: true,
        ssid,
        freq_mhz: value_after(link, "freq:").and_then(first_number).unwrap_or(0.0) as u32,
        channel,
        width_mhz,
        signal_dbm: value_after(link, "signal:").and_then(first_number).map(|v| v as i32),
        rx_mbps: first_number(rx),
        tx_mbps: first_number(tx),
        standard: standard_of(&format!("{rx} {tx}")).to_string(),
        power_save: power_save.contains(": on"),
        wired_mbps: None,
    })
}

pub fn link_info(iface: &str) -> Option<LinkInfo> {
    if std::path::Path::new(&format!("/sys/class/net/{iface}/wireless")).exists() {
        let link = run("iw", &["dev", iface, "link"]);
        let info = run("iw", &["dev", iface, "info"]);
        let power_save = run("iw", &["dev", iface, "get", "power_save"]);
        return parse_wireless(&link, &info, &power_save);
    }
    let speed = std::fs::read_to_string(format!("/sys/class/net/{iface}/speed")).ok()?;
    Some(LinkInfo { wired_mbps: speed.trim().parse().ok().filter(|s: &u32| *s > 0), ..Default::default() })
}

#[cfg(test)]
mod tests {
    use super::{channel_of, parse_channel, parse_stations, parse_wireless};

    #[test]
    fn parses_hotspot_stations_and_channel() {
        let dump = "Station 3a:a1:5b:d8:a3:44 (on qh0)\n\tinactive time:\t895 ms\n\tsignal:  \t-45 [-45, -55] dBm\n\
                    \ttx bitrate:\t121.8 MBit/s HE-MCS 11 HE-NSS 1 HE-GI 2 HE-DCM 0\n\trx bitrate:\t6.0 MBit/s\n";
        let s = parse_stations(dump);
        assert_eq!(s.len(), 1);
        assert_eq!(s[0].mac, "3a:a1:5b:d8:a3:44");
        assert_eq!(s[0].signal_dbm, Some(-45));
        assert_eq!(s[0].tx_mbps, Some(121.8));
        assert_eq!(s[0].standard, "Wi-Fi 6");
        assert_eq!(parse_channel("\tssid X\n\tchannel 11 (2462 MHz), width: 20 MHz, center1: 2462 MHz\n"), Some((11, 2462, 20)));
        assert_eq!((channel_of(2427), channel_of(5320), channel_of(2484)), (4, 64, 14));
    }

    #[test]
    fn parses_iw_output() {
        let link = "Connected to e4:7e:9a:95:44:0e (on wlan0)\n\tSSID: 2.4G Mediterraneo\n\tfreq: 2427.0\n\tsignal: -61 dBm\n\
                    \trx bitrate: 117.0 MBit/s MCS 14\n\ttx bitrate: 65.0 MBit/s MCS 7\n";
        let info = "\ttype managed\n\tchannel 4 (2427 MHz), width: 20 MHz, center1: 2427 MHz\n";
        let l = parse_wireless(link, info, "Power save: off").unwrap();
        assert_eq!(l.ssid, "2.4G Mediterraneo");
        assert_eq!((l.freq_mhz, l.channel, l.width_mhz), (2427, 4, 20));
        assert_eq!(l.signal_dbm, Some(-61));
        assert_eq!((l.rx_mbps, l.tx_mbps), (Some(117.0), Some(65.0)));
        assert_eq!(l.standard, "Wi-Fi 4");
        assert_eq!(l.band(), "2.4 GHz");
        assert!(!l.power_save && !l.dfs());
    }

    #[test]
    fn recognizes_5ghz_dfs_and_newer_standards() {
        let link = "\tSSID: 5G\n\tfreq: 5320.0\n\tsignal: -74 dBm\n\trx bitrate: 650.0 MBit/s VHT-MCS 7 80MHz VHT-NSS 2\n\
                    \ttx bitrate: 286.7 MBit/s HE-MCS 11 HE-NSS 2\n";
        let info = "\tchannel 64 (5320 MHz), width: 80 MHz, center1: 5290 MHz\n";
        let l = parse_wireless(link, info, "Power save: on").unwrap();
        assert_eq!((l.channel, l.width_mhz), (64, 80));
        assert_eq!(l.standard, "Wi-Fi 6");
        assert!(l.dfs() && l.power_save);
        assert_eq!(l.band(), "5 GHz");
        assert!(parse_wireless("Not connected.", "", "").is_none());
    }
}
