#![forbid(unsafe_code)]
mod audio;

use audio::{Buffer, Queue, SAMPLES};
use qrcode::{render::unicode::Dense1x2, QrCode};
use ring::{
    digest,
    rand::{SecureRandom, SystemRandom},
};
use rustls::{pki_types::PrivatePkcs8KeyDer, ServerConfig, ServerConnection, StreamOwned};
use std::{
    io::{self, Read, Write},
    net::{IpAddr, Ipv4Addr, TcpListener, TcpStream, UdpSocket},
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc, Mutex,
    },
    time::{Duration, Instant},
};
use subtle::ConstantTimeEq;

type Result<T> = std::result::Result<T, Box<dyn std::error::Error>>;
type Link = StreamOwned<ServerConnection, TcpStream>;
const PORT: u16 = 48732;

fn default_ip() -> Result<Ipv4Addr> {
    // Route lookup only. UDP connect does not transmit a datagram.
    let probe = UdpSocket::bind("0.0.0.0:0")?;
    probe.connect("192.0.2.1:9")?;
    match probe.local_addr()?.ip() {
        IpAddr::V4(ip) => Ok(ip),
        _ => Err("Use --bind <private IPv4>".into()),
    }
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|x| format!("{x:02X}")).collect()
}

fn authenticate(tcp: TcpStream, config: Arc<ServerConfig>, token: &[u8; 16]) -> Result<Link> {
    tcp.set_nodelay(true)?;
    tcp.set_read_timeout(Some(Duration::from_secs(4)))?;
    tcp.set_write_timeout(Some(Duration::from_secs(4)))?;
    let mut link = StreamOwned::new(ServerConnection::new(config)?, tcp);
    let mut hello = [0; 20];
    link.read_exact(&mut hello)?;
    if &hello[..4] != b"ML01" || !bool::from(hello[4..].ct_eq(token)) {
        return Err("Invalid ticket".into());
    }
    Ok(link)
}

fn pair(ip: Ipv4Addr, light: bool) -> Result<Link> {
    let listener = TcpListener::bind((ip, PORT))?;
    let identity = rcgen::generate_simple_self_signed(vec![ip.to_string()])?;
    let der = identity.cert.der().clone();
    let fingerprint = digest::digest(&digest::SHA256, &der);
    let key = PrivatePkcs8KeyDer::from(identity.key_pair.serialize_der());
    let config = Arc::new(
        ServerConfig::builder_with_provider(rustls::crypto::ring::default_provider().into())
            .with_protocol_versions(&[&rustls::version::TLS13])?
            .with_no_client_auth()
            .with_single_cert(vec![der], key.into())?,
    );
    let mut token = [0; 16];
    SystemRandom::new()
        .fill(&mut token)
        .map_err(|_| "OS randomness unavailable")?;
    let code = QrCode::new(format!(
        "ML1:{ip}:{}:{}",
        hex(fingerprint.as_ref()),
        hex(&token)
    ))?;
    let mut renderer = code.render::<Dense1x2>();
    if !light {
        renderer
            .dark_color(Dense1x2::Light)
            .light_color(Dense1x2::Dark);
    }
    println!("MicLink | {ip}:{PORT} | Scan once within 2 min. Keep QR private.");
    println!("{}", renderer.build());
    io::stdout().flush()?;
    let until = Instant::now() + Duration::from_secs(120);
    listener.set_nonblocking(true)?;
    while Instant::now() < until {
        match listener.accept() {
            Ok((socket, addr)) => {
                socket.set_nonblocking(false)?;
                if let Ok(mut link) = authenticate(socket, config.clone(), &token) {
                    if Instant::now() >= until {
                        break;
                    }
                    drop(listener);
                    link.write_all(b"OK")?;
                    link.flush()?;
                    println!("Connected: {} | TLS 1.3 | mono PCM16 48 kHz", addr.ip());
                    return Ok(link);
                }
                eprintln!("Rejected a connection.");
            }
            Err(e) if e.kind() == io::ErrorKind::WouldBlock => {
                std::thread::sleep(Duration::from_millis(40))
            }
            Err(e) => return Err(e.into()),
        }
    }
    Err("QR expired. Restart MicLink.".into())
}

fn receive(mut link: Link, queue: Queue, meter: bool, failed: Arc<AtomicBool>) -> Result<()> {
    let mut bytes = [0; SAMPLES * 2];
    let mut samples = [0i16; SAMPLES];
    let mut peak = 0u16;
    let mut frames = 0u64;
    loop {
        if failed.load(Ordering::Acquire) {
            return Err("Windows audio device failed".into());
        }
        match link.read_exact(&mut bytes) {
            Ok(()) => (),
            Err(e) if e.kind() == io::ErrorKind::UnexpectedEof => break,
            Err(e) => return Err(e.into()),
        }
        for (out, pair) in samples.iter_mut().zip(bytes.chunks_exact(2)) {
            *out = i16::from_le_bytes([pair[0], pair[1]]);
            peak = peak.max(out.unsigned_abs());
        }
        frames += 1;
        if !meter {
            queue.lock().unwrap().push(&samples);
        }
        if frames % 25 == 0 {
            link.write_all(b".")?;
            link.flush()?;
            let (drops, gaps) = {
                let b = queue.lock().unwrap();
                (b.drops, b.underruns)
            };
            print!(
                "\rFrames {frames} | peak {:3}% | buffer resets {drops} | gaps {gaps}    ",
                u32::from(peak) * 100 / 32768
            );
            io::stdout().flush()?;
            peak = 0;
        }
    }
    println!("\nClosed after {frames} frames.");
    Ok(())
}

fn run() -> Result<()> {
    let mut bind = None;
    let mut meter = false;
    let mut light = false;
    let mut args = std::env::args().skip(1);
    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--bind" => bind = Some(args.next().ok_or("Missing IPv4")?.parse::<Ipv4Addr>()?),
            "--meter" => meter = true,
            "--light" => light = true,
            _ => return Err("Usage: miclink [--bind 192.168.1.12] [--meter] [--light]".into()),
        }
    }
    let ip = match bind {
        Some(ip) => ip,
        None => default_ip()?,
    };
    if !ip.is_private() && !(meter && ip.is_loopback()) {
        return Err("Choose a private LAN address with --bind".into());
    }
    let queue = Arc::new(Mutex::new(Buffer::new()));
    let failed = Arc::new(AtomicBool::new(false));
    if meter {
        println!("Meter only. No audio output.");
    }
    #[cfg(windows)]
    let _stream = if meter {
        None
    } else {
        Some(audio::open(queue.clone(), failed.clone())?)
    };
    #[cfg(not(windows))]
    if !meter {
        return Err("Audio output requires Windows. Use --meter for diagnostics.".into());
    }
    receive(pair(ip, light)?, queue, meter, failed)
}

fn main() {
    if let Err(e) = run() {
        eprintln!("MicLink: {e}");
        std::process::exit(1);
    }
}
