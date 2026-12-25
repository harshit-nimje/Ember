//! Same discovery beacon as Lan.kt: EMBER4|id|tcpPort|kind|colour|name
use socket2::{Domain, Protocol, Socket, Type};
use std::collections::HashMap;
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4, TcpListener, TcpStream, UdpSocket};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const PORT: u16 = 53318;
const GROUP: Ipv4Addr = Ipv4Addr::new(224, 0, 0, 168);

pub struct Peer { pub label: String, pub pc: bool, pub colour: u32, pub at: SocketAddr, pub seen: Instant }

/// Keyed by the sender's id, so two devices with one name stay two.
pub type Peers = Arc<Mutex<HashMap<String, Peer>>>;

pub fn parse<'a>(msg: &'a str, me: &str) -> Option<(&'a str, u16, &'a str, u32, &'a str)> {
    let m: Vec<&str> = msg.splitn(6, '|').collect();
    (m.len() == 6 && m[0] == "EMBER4" && m[1] != me).then(|| Some((m[1], m[2].parse().ok()?, m[3], m[4].parse().unwrap_or(0xFF8A4C), m[5]))).flatten()
}

pub fn start(name: String, colour: u32, incoming: fn(TcpStream)) -> std::io::Result<Peers> {
    let s = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))?;
    s.set_reuse_address(true)?;
    s.set_broadcast(true)?;
    s.bind(&SocketAddr::from(([0, 0, 0, 0], PORT)).into())?;
    let id = format!("rs-{}-{}", std::process::id(), SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_nanos());
    let tcp = TcpListener::bind("0.0.0.0:0")?;
    let port = tcp.local_addr()?.port();
    std::thread::spawn(move || {
        // A stranger opening connections must not be able to pile up threads.
        let slots = Arc::new(());
        for c in tcp.incoming().flatten() {
            if Arc::strong_count(&slots) > 8 { continue }
            let slot = slots.clone();
            std::thread::spawn(move || { incoming(c); drop(slot) });
        }
    });

    let peers: Peers = Default::default();
    let udp: UdpSocket = s.try_clone()?.into();
    let (seen, me) = (peers.clone(), id.clone());
    std::thread::spawn(move || {
        let mut buf = [0u8; 1024];
        loop {
            let Ok((n, from)) = udp.recv_from(&mut buf) else {
                std::thread::sleep(Duration::from_millis(200));
                continue;
            };
            let text = String::from_utf8_lossy(&buf[..n]);
            if let Some((id, tcp_port, kind, colour, name)) = parse(&text, &me) {
                let mut map = seen.lock().unwrap();
                // Anyone on the network can send these, so the list is capped. Stale ones must not fill it.
                map.retain(|_, v| v.seen.elapsed() < Duration::from_secs(7));
                if map.len() < 32 || map.contains_key(id) {
                    let label = format!("{} ({})", name.chars().take(24).collect::<String>(), if kind == "pc" { "computer" } else { "phone" });
                    map.insert(id.into(), Peer { label, pc: kind == "pc", colour: colour & 0xFFFFFF, at: SocketAddr::new(from.ip(), tcp_port), seen: Instant::now() });
                }
            }
        }
    });

    let beacon = format!("EMBER4|{id}|{port}|pc|{colour}|{name}");
    std::thread::spawn(move || loop {
        for i in if_addrs::get_if_addrs().unwrap_or_default() {
            let if_addrs::IfAddr::V4(a) = i.addr else { continue };
            if a.ip.is_loopback() { continue }
            let _ = s.join_multicast_v4(&GROUP, &a.ip); // fails harmlessly once joined
            let _ = s.set_multicast_if_v4(&a.ip);
            for to in [Some(GROUP), a.broadcast].into_iter().flatten() {
                let _ = s.send_to(beacon.as_bytes(), &SocketAddrV4::new(to, PORT).into());
            }
        }
        std::thread::sleep(Duration::from_secs(2));
    });
    Ok(peers)
}

#[cfg(test)]
mod tests {
    use super::parse;
    #[test]
    fn beacon() {
        assert_eq!(parse("EMBER4|a|1|phone|5|A|B", "me"), Some(("a", 1, "phone", 5, "A|B")));
        assert_eq!(parse("EMBER4|me|1|pc|5|x", "me"), None);
        assert_eq!(parse("junk", "me"), None);
    }
}
