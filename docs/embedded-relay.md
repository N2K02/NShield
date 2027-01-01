# Embedded Android relay

On the relay phone, install nShield and open Settings > Relay server > Start relay.
The service selects an available IPv4 address (Ethernet, Wi-Fi, then mobile),
generates a private CA and credentials using the same Rust code as the Linux
relay, and binds only that address on ports 8443/8444. No Shizuku, root, VPN,
registered domain, external TLS service or purchased certificate is needed.

Export the secret pairing file and transfer it privately to the client phone.
Import it via Settings > Bonding lab and Start. Delete exported copies when
finished. Private server identity and pairing material remain in app-private
storage so the same address can be reused. A changed server address generates
a different identity, requiring a new pairing. The pairing file contains a
client private key; never publish it. Only the generated client certificate
is accepted by the Rust TLS listener. No unauthenticated proxy is exposed.

Both client networks must independently reach the selected relay address.
A private LAN address often works only over Wi-Fi, not mobile data. The app
cannot automatically bypass carrier NAT, router isolation or a firewall.
Do not claim dual-path bonding without verifying both lanes.

The embedded endpoint uses the shared Rust sequence, scheduling and reordering
engine, with an in-process packet device rather than Linux kernel TUN/NAT.
It answers IPv4 ICMP echo to 10.77.0.1 and UDP echo on port 7007 from
10.77.0.2. It rejects other destinations, protocols, fragmented packets,
invalid lengths and checksums. It does not route arbitrary internet traffic.
Use an eligible external client test app (nShield itself is excluded from its
VPN), ping 10.77.0.1 or send UDP echo data to 10.77.0.1:7007, and check both
TLS lane counters. Stop/Quit closes the worker and sockets; the relay waits
for another authenticated session after the old session ends.

The next gate is a stock-Android userspace TCP/UDP/IP forwarding stack with
destination policy, DNS and IPv6, followed by authenticated Multipath QUIC,
seamless reattachment, security/throughput validation and automatic mode
selection. No root-only kernel routing or public open proxy is enabled.

## Internet forwarding increment
The authenticated embedded relay advertises ALPN `nshield-ipv4/1`. When both lanes negotiate it, the relay handles public IPv4 TCP via per-flow smoltcp termination and bounded kernel TCP sockets, and UDP via connected sockets. Client-side VPN installs the default IPv4 route and public DNS only after both handshakes confirm capability and explicit user approval. IPv6 is blocked by not allowing that family; private and reserved destinations, unsupported IP protocols and fragments are dropped. The default route is not installed for old Linux relays which do not negotiate this capability. Home chooses the paired internet mode after one-time approval; otherwise it uses native routing if authorized. No silent fallback from an active VPN to direct traffic is performed. Stop releases the VPN as requested. QR credentials are secret; display is protected by FLAG_SECURE, and file import remains available. This experimental implementation is not full dual-stack forwarding or proven TCP Boost. Validate DNS, TCP half-close, real throughput, long-lived flows and loss before use.
