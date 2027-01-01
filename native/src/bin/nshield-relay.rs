//! Experimental Linux TUN-to-TUN packet transport over two independently secured
//! Unix stream forwards. No public listener, no custom cryptography. The Android
//! APK does not start this program or route traffic through it.
#[cfg(not(target_os = "linux"))]
fn main() {
    eprintln!("The experimental relay is a Linux host tool.");
}

#[cfg(target_os = "linux")]
mod linux {
    use std::{
        collections::BTreeMap,
        fs::{self, File, OpenOptions},
        io::{self, Read, Write},
        net::Shutdown,
        os::{fd::AsRawFd, unix::{fs::{OpenOptionsExt, PermissionsExt}, net::{UnixListener, UnixStream}}},
        path::{Path, PathBuf},
        sync::{atomic::{AtomicBool, Ordering}, mpsc::{self, SyncSender, TrySendError}, Arc},
        thread,
        time::{Duration, Instant},
    };

    const MAX_PACKET: usize = 1500;
    const MAGIC: [u8; 4] = *b"NSB1";
    const WINDOW: usize = 256;
    const GAP: Duration = Duration::from_millis(80);
    const QUEUE: usize = 64;

    fn invalid(message: &str) -> io::Error {
        io::Error::new(io::ErrorKind::InvalidData, message)
    }

    fn valid_ip(p: &[u8]) -> bool {
        if p.len() > MAX_PACKET { return false; }
        match p.first().map(|b| b >> 4) {
            Some(4) if p.len() >= 20 => {
                let header = usize::from(p[0] & 15) * 4;
                let total = usize::from(u16::from_be_bytes([p[2], p[3]]));
                header >= 20 && header <= total && total == p.len()
            }
            Some(6) if p.len() >= 40 => {
                let payload = usize::from(u16::from_be_bytes([p[4], p[5]]));
                40 + payload == p.len()
            }
            _ => false,
        }
    }

    #[derive(Debug, PartialEq, Eq)]
    struct Frame { seq: u64, packet: Vec<u8> }

    impl Frame {
        fn write_to(&self, w: &mut impl Write) -> io::Result<()> {
            if self.seq == u64::MAX || !valid_ip(&self.packet) { return Err(invalid("invalid outgoing frame")); }
            let mut header = [0u8; 14];
            header[..4].copy_from_slice(&MAGIC);
            header[4..12].copy_from_slice(&self.seq.to_be_bytes());
            header[12..14].copy_from_slice(&(self.packet.len() as u16).to_be_bytes());
            w.write_all(&header)?;
            w.write_all(&self.packet)
        }

        fn read_from(r: &mut impl Read) -> io::Result<Self> {
            let mut header = [0u8; 14];
            r.read_exact(&mut header)?;
            if header[..4] != MAGIC { return Err(invalid("protocol magic/version")); }
            let seq = u64::from_be_bytes(header[4..12].try_into().unwrap());
            let len = usize::from(u16::from_be_bytes([header[12], header[13]]));
            if seq == u64::MAX || !(20..=MAX_PACKET).contains(&len) {
                return Err(invalid("frame length or sequence"));
            }
            let mut packet = vec![0; len];
            r.read_exact(&mut packet)?;
            if !valid_ip(&packet) { return Err(invalid("invalid incoming IP packet")); }
            Ok(Self { seq, packet })
        }
    }

    // Count-weighted byte scheduling, not a claim of congestion measurement.
    // A full or failed queue is skipped so that one blocked path cannot stall
    // the other. Independent stream transports provide their own congestion
    // control. Counters represent enqueued bytes, not acknowledged goodput.
    struct Scheduler { weights: [u32; 2], sent: [u64; 2] }
    impl Scheduler {
        fn new(weights: [u32; 2]) -> io::Result<Self> {
            if weights.contains(&0) { return Err(invalid("weights must be positive")); }
            Ok(Self { weights, sent: [0; 2] })
        }
        fn order(&self) -> [usize; 2] {
            let a = u128::from(self.sent[0]) * u128::from(self.weights[1]);
            let b = u128::from(self.sent[1]) * u128::from(self.weights[0]);
            if a <= b { [0, 1] } else { [1, 0] }
        }
        fn sent(&mut self, lane: usize, bytes: usize) {
            self.sent[lane] = self.sent[lane].saturating_add(bytes as u64);
        }
    }

    // Sequence numbers are directional and reset only with a new session.
    // Bound memory and the time a missing packet can stall the other path.
    // A skipped packet is not recovered by this protocol; inner TCP may retry.
    struct Reorder {
        next: u64,
        pending: BTreeMap<u64, Vec<u8>>,
        gap_since: Option<Instant>,
        skipped: u64,
    }
    impl Reorder {
        fn new() -> Self { Self { next: 0, pending: BTreeMap::new(), gap_since: None, skipped: 0 } }
        fn push(&mut self, frame: Frame) {
            if frame.seq < self.next || self.pending.contains_key(&frame.seq) { return; }
            if self.pending.len() == WINDOW {
                // Retain the closest sequence numbers, especially the missing next.
                let last = *self.pending.last_key_value().unwrap().0;
                if frame.seq >= last { return; }
                self.pending.remove(&last);
            }
            self.pending.insert(frame.seq, frame.packet);
        }
        fn drain(&mut self, now: Instant) -> Vec<Vec<u8>> {
            let mut output = Vec::new();
            loop {
                if let Some(packet) = self.pending.remove(&self.next) {
                    self.next += 1;
                    self.gap_since = None;
                    output.push(packet);
                    continue;
                }
                let Some((&first, _)) = self.pending.first_key_value() else {
                    self.gap_since = None;
                    break;
                };
                let start = *self.gap_since.get_or_insert(now);
                if self.pending.len() == WINDOW || now.saturating_duration_since(start) >= GAP {
                    self.skipped = self.skipped.saturating_add(first - self.next);
                    self.next = first;
                    self.gap_since = None;
                    continue;
                }
                break;
            }
            output
        }
    }

    struct Lane {
        active: Arc<AtomicBool>,
        tx: SyncSender<Frame>,
        control: UnixStream,
        threads: Vec<thread::JoinHandle<()>>,
    }
    impl Drop for Lane {
        fn drop(&mut self) {
            self.active.store(false, Ordering::Release);
            let _ = self.control.shutdown(Shutdown::Both);
            for worker in self.threads.drain(..) { let _ = worker.join(); }
        }
    }

    fn lane(stream: UnixStream, inbound: SyncSender<Frame>) -> io::Result<Lane> {
        let mut reader = stream.try_clone()?;
        let mut writer = stream.try_clone()?;
        writer.set_write_timeout(Some(Duration::from_secs(3)))?;
        let control = stream;
        let active = Arc::new(AtomicBool::new(true));
        let (tx, rx) = mpsc::sync_channel::<Frame>(QUEUE);
        let read_active = active.clone();
        let write_active = active.clone();
        let read_thread = thread::spawn(move || {
            while read_active.load(Ordering::Acquire) {
                match Frame::read_from(&mut reader) {
                    Ok(frame) => match inbound.try_send(frame) {
                        Ok(()) | Err(TrySendError::Full(_)) => {},
                        Err(TrySendError::Disconnected(_)) => break,
                    },
                    Err(_) => break,
                }
            }
            read_active.store(false, Ordering::Release);
            let _ = reader.shutdown(Shutdown::Both);
        });
        let write_thread = thread::spawn(move || {
            while write_active.load(Ordering::Acquire) {
                match rx.recv_timeout(Duration::from_millis(50)) {
                    Ok(frame) => if frame.write_to(&mut writer).is_err() { break; },
                    Err(mpsc::RecvTimeoutError::Timeout) => continue,
                    Err(mpsc::RecvTimeoutError::Disconnected) => break,
                }
            }
            write_active.store(false, Ordering::Release);
            let _ = writer.shutdown(Shutdown::Both);
        });
        Ok(Lane { active, tx, control, threads: vec![read_thread, write_thread] })
    }

    // Packet device must be nonblocking and preserve one packet per read/write.
    // No application TCP termination, FEC, retransmission or encryption here:
    // this is an IP forwarding baseline, over separately authenticated lanes.
    fn forward(mut tun: impl Read + Write, streams: [UnixStream; 2], weights: [u32; 2]) -> io::Result<()> {
        let mut scheduler = Scheduler::new(weights)?;
        let (incoming, rx) = mpsc::sync_channel(QUEUE * 2);
        let [a, b] = streams;
        let lanes = [lane(a, incoming.clone())?, lane(b, incoming)?];
        let mut reorder = Reorder::new();
        let mut seq = 0u64;
        let mut buf = [0u8; 65536];
        let mut previous = [true, true];
        let mut dropped = 0u64;
        let mut received = 0u64;
        let mut last_report = Instant::now();
        loop {
            let active = lanes.each_ref().map(|l| l.active.load(Ordering::Acquire));
            if active != previous {
                eprintln!("nshield relay: lane availability {:?}", active);
                previous = active;
            }
            if !active[0] && !active[1] {
                return Err(io::Error::new(io::ErrorKind::ConnectionAborted, "both lanes lost"));
            }
            let mut work = false;
            for _ in 0..32 {
                match rx.try_recv() {
                    Ok(frame) => { reorder.push(frame); work = true; }
                    Err(_) => break,
                }
            }
            for packet in reorder.drain(Instant::now()) {
                work = true;
                match tun.write(&packet) {
                    Ok(n) if n == packet.len() => received = received.saturating_add(n as u64),
                    Ok(_) => return Err(invalid("partial packet-device write")),
                    Err(e) if e.kind() == io::ErrorKind::WouldBlock => dropped = dropped.saturating_add(1),
                    Err(e) if e.kind() == io::ErrorKind::Interrupted => dropped = dropped.saturating_add(1),
                    Err(e) => return Err(e),
                }
            }
            for _ in 0..32 {
                match tun.read(&mut buf) {
                    Ok(0) => return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "packet device closed")),
                    Ok(n) => {
                        work = true;
                        if !valid_ip(&buf[..n]) { dropped = dropped.saturating_add(1); continue; }
                        if seq == u64::MAX { return Err(invalid("sequence exhausted")); }
                        let mut frame = Frame { seq, packet: buf[..n].to_vec() };
                        let mut sent = false;
                        for i in scheduler.order() {
                            if !lanes[i].active.load(Ordering::Acquire) { continue; }
                            match lanes[i].tx.try_send(frame) {
                                Ok(()) => { scheduler.sent(i, n); sent = true; break; }
                                Err(TrySendError::Full(f)) | Err(TrySendError::Disconnected(f)) => frame = f,
                            }
                        }
                        if sent { seq += 1; } else { dropped = dropped.saturating_add(1); }
                    }
                    Err(e) if e.kind() == io::ErrorKind::WouldBlock => break,
                    Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                    Err(e) => return Err(e),
                }
            }
            if last_report.elapsed() >= Duration::from_secs(10) {
                eprintln!("nshield relay: queued_bytes={:?} received_bytes={} skipped_sequences={} local_drops={}", scheduler.sent, received, reorder.skipped, dropped);
                last_report = Instant::now();
            }
            if !work { thread::sleep(Duration::from_millis(2)); }
        }
    }

    // Linux TUNSETIFF ABI. Use a sufficiently large, aligned ifreq buffer for
    // 32- and 64-bit Linux; name is IFNAMSIZ and flags immediately follow it.
    // The caller configures addresses, MTU, routes and firewall separately.
    #[repr(C, align(8))]
    struct Ifreq([u8; 40]);
    extern "C" { fn ioctl(fd: i32, request: std::os::raw::c_ulong, ...) -> i32; }
    fn open_tun(name: &str) -> io::Result<File> {
        if name.is_empty() || name.len() >= 16 || !name.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-') {
            return Err(invalid("invalid TUN interface name"));
        }
        let file = OpenOptions::new().read(true).write(true).custom_flags(0x800).open("/dev/net/tun")?;
        let mut req = Ifreq([0; 40]);
        req.0[..name.len()].copy_from_slice(name.as_bytes());
        req.0[16..18].copy_from_slice(&0x1001u16.to_ne_bytes()); // IFF_TUN | IFF_NO_PI
        // SAFETY: file remains open, request is TUNSETIFF, req is aligned,
        // initialized and large enough for the Linux ifreq copied by the kernel.
        let result = unsafe { ioctl(file.as_raw_fd(), 0x400454cau64 as std::os::raw::c_ulong, &mut req as *mut Ifreq) };
        if result < 0 { return Err(io::Error::last_os_error()); }
        Ok(file)
    }

    // No TCP listener and no unauthenticated public access. Both Unix socket
    // paths must be in operator-owned private directories. Transport security
    // and peer authentication are supplied by SSH, not this framing protocol.
    fn private_parent(path: &Path) -> io::Result<()> {
        let parent = path.parent().ok_or_else(|| invalid("socket needs private directory"))?;
        let meta = fs::metadata(parent)?;
        if !path.is_absolute() || !meta.is_dir() || meta.permissions().mode() & 0o077 != 0 {
            return Err(invalid("use an absolute socket path in a private mode-0700 directory"));
        }
        Ok(())
    }
    struct SocketGuard(PathBuf);
    impl Drop for SocketGuard { fn drop(&mut self) { let _ = fs::remove_file(&self.0); } }
    fn listen(path: &Path) -> io::Result<(UnixListener, SocketGuard)> {
        private_parent(path)?;
        let listener = UnixListener::bind(path)?;
        let guard = SocketGuard(path.to_owned());
        fs::set_permissions(path, fs::Permissions::from_mode(0o600))?;
        Ok((listener, guard))
    }

    pub fn main() -> io::Result<()> {
        let args: Vec<String> = std::env::args().collect();
        if args.len() != 7 || !matches!(args[1].as_str(), "listen" | "connect") {
            return Err(invalid("usage: nshield-relay listen|connect TUN /private/wifi.sock /private/mobile.sock WIFI_WEIGHT MOBILE_WEIGHT"));
        }
        let weights = [
            args[5].parse::<u32>().map_err(|_| invalid("wifi weight"))?,
            args[6].parse::<u32>().map_err(|_| invalid("mobile weight"))?,
        ];
        Scheduler::new(weights)?;
        let a = Path::new(&args[3]);
        let b = Path::new(&args[4]);
        if a == b { return Err(invalid("distinct lane sockets required")); }
        private_parent(a)?;
        private_parent(b)?;
        let tun = open_tun(&args[2])?;
        if args[1] == "listen" {
            let (la, _ga) = listen(a)?;
            let (lb, _gb) = listen(b)?;
            eprintln!("nshield relay: waiting for two authenticated local forwards");
            let (sa, _) = la.accept()?;
            let (sb, _) = lb.accept()?;
            drop(la); drop(lb);
            forward(tun, [sa, sb], weights)
        } else {
            forward(tun, [UnixStream::connect(a)?, UnixStream::connect(b)?], weights)
        }
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        fn ip(id: u8) -> Vec<u8> {
            let mut p = vec![0u8; 20];
            p[0] = 0x45; p[3] = 20; p[19] = id; p
        }
        fn f(seq: u64) -> Frame { Frame { seq, packet: ip(seq as u8) } }
        #[test]
        fn framing_and_validation() {
            let mut bytes = Vec::new();
            f(7).write_to(&mut bytes).unwrap();
            assert_eq!(Frame::read_from(&mut bytes.as_slice()).unwrap(), f(7));
            let mut bad = bytes.clone(); bad[0] = 0;
            assert!(Frame::read_from(&mut bad.as_slice()).is_err());
            assert!(Frame::read_from(&mut &bytes[..bytes.len()-1]).is_err());
            let mut bad = bytes; bad[12] = 255;
            assert!(Frame::read_from(&mut bad.as_slice()).is_err());
            let mut v6 = vec![0u8; 40]; v6[0] = 0x60;
            assert!(valid_ip(&v6)); v6[5] = 1; assert!(!valid_ip(&v6));
            let mut p = ip(0); p[0] = 0x4f; assert!(!valid_ip(&p));
            assert!(!valid_ip(&vec![0; MAX_PACKET+1]));
        }
        #[test]
        fn schedule_weighted_bytes() {
            assert!(Scheduler::new([0, 1]).is_err());
            let mut s = Scheduler::new([5, 1]).unwrap();
            for _ in 0..600 { let i = s.order()[0]; s.sent(i, 100); }
            assert_eq!(s.sent, [50_000, 10_000]);
        }
        #[test]
        fn reorder_duplicate_gap_and_window() {
            let t = Instant::now(); let mut r = Reorder::new();
            r.push(f(2)); r.push(f(2)); assert!(r.drain(t).is_empty());
            r.push(f(0)); assert_eq!(r.drain(t), vec![ip(0)]);
            assert_eq!(r.drain(t+GAP), vec![ip(2)]);
            assert_eq!(r.skipped, 1);
            r.push(f(1)); assert!(r.drain(t+GAP).is_empty());
            for n in 10..1000 { r.push(f(n)); }
            assert_eq!(r.pending.len(), WINDOW);
            assert_eq!(r.drain(t+GAP).len(), WINDOW);
        }
        struct Datagram(std::os::unix::net::UnixDatagram);
        impl Read for Datagram {
            fn read(&mut self, p: &mut [u8]) -> io::Result<usize> { self.0.recv(p) }
        }
        impl Write for Datagram {
            fn write(&mut self, p: &[u8]) -> io::Result<usize> { self.0.send(p) }
            fn flush(&mut self) -> io::Result<()> { Ok(()) }
        }
        #[test]
        fn forwarding_bidirectional_and_surviving_lane() {
            use std::os::unix::net::UnixDatagram;
            let (a0, b0) = UnixStream::pair().unwrap();
            let (a1, b1) = UnixStream::pair().unwrap();
            let cut0 = a0.try_clone().unwrap(); let cut1 = a1.try_clone().unwrap();
            let (at, app_a) = UnixDatagram::pair().unwrap();
            let (bt, app_b) = UnixDatagram::pair().unwrap();
            at.set_nonblocking(true).unwrap(); bt.set_nonblocking(true).unwrap();
            for app in [&app_a, &app_b] { app.set_read_timeout(Some(Duration::from_secs(3))).unwrap(); }
            let a = thread::spawn(move || forward(Datagram(at), [a0,a1], [1,1]));
            let b = thread::spawn(move || forward(Datagram(bt), [b0,b1], [1,1]));
            let mut buf = [0u8; MAX_PACKET];
            for id in 1..=4 { app_a.send(&ip(id)).unwrap(); }
            for id in 1..=4 {
                let n = app_b.recv(&mut buf).unwrap(); assert_eq!(&buf[..n], ip(id).as_slice());
            }
            app_b.send(&ip(42)).unwrap();
            let n = app_a.recv(&mut buf).unwrap(); assert_eq!(&buf[..n], ip(42).as_slice());
            cut0.shutdown(Shutdown::Both).unwrap();
            // Allow the reader to mark lane zero failed; no timed throughput claims.
            thread::sleep(Duration::from_millis(200));
            app_a.send(&ip(55)).unwrap();
            let n = app_b.recv(&mut buf).unwrap(); assert_eq!(&buf[..n], ip(55).as_slice());
            cut1.shutdown(Shutdown::Both).unwrap();
            assert!(a.join().unwrap().is_err()); assert!(b.join().unwrap().is_err());
        }
    }
}
#[cfg(target_os = "linux")]
fn main() -> std::io::Result<()> { linux::main() }
