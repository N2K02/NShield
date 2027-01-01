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
