//! Experimental Linux TUN-to-TUN packet transport over two independently secured
//! Unix stream forwards. No public listener, no custom cryptography. The Android
//! APK does not start this program or route traffic through it.
#[cfg(not(target_os = "linux"))]
fn main() {
    eprintln!("The experimental relay is a Linux host tool.");
}

#[cfg(target_os = "linux")]
#[path = "../bonding.rs"]
mod bonding;
#[cfg(target_os = "linux")]
mod linux {
    use crate::bonding::forward;
    use std::{
        fs::{self, File, OpenOptions},
        io,
        os::{fd::AsRawFd, unix::{fs::{OpenOptionsExt, PermissionsExt}, net::{UnixListener, UnixStream}}},
        path::{Path, PathBuf},
    };

    fn invalid(message: &str) -> io::Error {
        io::Error::new(io::ErrorKind::InvalidData, message)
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
        if weights.contains(&0) { return Err(invalid("weights must be positive")); }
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


}
#[cfg(target_os = "linux")]
fn main() -> std::io::Result<()> { linux::main() }
