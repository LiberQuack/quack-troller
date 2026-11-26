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
