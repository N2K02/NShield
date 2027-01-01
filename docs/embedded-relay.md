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

## Multipath QUIC transport research
The `quic-lab` crate uses Noq 1.7.0 with rustls and the shared generated credentials. The test uses one authenticated QUIC connection and two loopback path addresses, transfers bytes through one stream to a controlled TCP origin, closes the first path, and continues on the second. This is a real MPQUIC host test, not an Android dual-network speed test. It is not automatically used in the app. Production integration must keep the AndroidKeyStore key non-exportable by implementing a rustls SigningKey backed by Android Signature, supply an abstract UDP socket that dispatches by the actual protected physical Network, then connect client-side TCP termination to per-flow QUIC streams. Do not claim TCP Boost until that client path exists and is validated.

## Embedded Android QUIC increment
The relay listens on UDP 8443 as well as its existing TCP ports. The client independently resolves the relay on both physical networks, protects and binds each UDP socket, and uses their distinct IPv4 addresses to select one of two sockets in a single Noq endpoint. Rustls signs using a JNI callback to AndroidKeyStore; only certificate DER and signatures cross JNI. The new ALPN and tunnel hello confirm the relay supports the IPv4 packet protocol. Both paths must validate before Android creates the default route. If QUIC preflight fails, the client may try the existing mutually authenticated TLS tunnel, never plaintext. The initial tunnel multiplexes IP packets on a reliable QUIC stream; it does not yet implement client-side TCP Boost, independent flow streams, seamless path reattachment, FEC or IPv6. Stop/Quit signals cancellation and waits for the native worker to release resources. Requires CI and real two-device verification.

## Client-side TCP Boost
The v2 QUIC tunnel separates IPv4 TCP from the packet tunnel. Each bounded client smoltcp flow uses a local Unix stream bridged to a distinct QUIC stream; the relay validates the destination, opens a normal TCP socket, acknowledges, and forwards opaque bytes with independent half-closes. Both paths share one QUIC connection and its congestion/retransmission mechanisms. Raw TCP packets do not use the packet stream in this mode. No external proxy or third-party provider is required. Flow and queue limits cap memory. UDP continues using the packet tunnel. No FEC, address-change reattachment or IPv6 yet; no claim of aggregate speed until physical-device measurements.

The v3 packet tunnel uses QUIC DATAGRAM frames for small UDP/IP packets that fit the negotiated path MTU. Four data frames may carry one XOR parity frame, selected automatically from recent QUIC loss (2% enable, 1% disable, disabled under severe congestion). The receiver bounds its reorder/deduplication state to 64 groups and can recover one missing frame per group. Oversized UDP and ICMP retain reliable stream framing. FEC is not applied to already reliable TCP streams; it is experimental, not a loss-free guarantee. Same-address lost QUIC paths are retried automatically; new Android network handles/IPs are not reattached yet.

## Dual-stack and network-address replacement
QUIC v4 negotiates IPv4 and IPv6 TCP/UDP forwarding together. Both default routes are installed only after authenticated capability negotiation. IPv6 private, reserved, mapped, NAT64, transition, documentation and relay-local addresses are denied. IPv6 extension headers, fragments and ICMPv6 are not forwarded. The relay needs its own working IPv6 internet access. Legacy TLS is IPv4-only. A change of client Android Network or local IPv4 address creates a new protected socket on that exact physical network; Rust replaces the corresponding slot and validates a new QUIC path without recreating the VPN or other TCP streams. If both paths disappear beyond the QUIC connection timeout, seamless survival is not guaranteed. No software-only solution removes the need for a reachable peer for arbitrary single-flow bonding.

When the complete QUIC session is lost (including both paths), the Android service retains the original TUN/default routes and automatically retries authenticated setup with backoff, rather than silently allowing direct traffic. A new session creates new relay-side origin sockets, so outstanding application TCP connections cannot be promised seamless survival through total outage. The host test now replaces one physical socket with a new source address and transfers additional bytes over the same open QUIC/TCP stream. IPv4 and IPv6 userspace TCP tests exercise bidirectional byte transfer.

## One-button automatic start
Home selects the approved remote bonding client, native accelerator with companion relay, or relay-only mode without Shizuku. The relay owns its separate foreground service and does not alter native routing state when it starts or exits as a companion. Stop/Quit stops both services; native accelerator termination also releases its companion. A local address is awaited automatically. Pair another device via the Home card when credentials are ready. This starts the server only on explicit nShield Start, not boot or mere app launch. A reachable second endpoint is required for single-flow bonding, and the first secure pairing cannot be skipped. A server address change may require pairing again.

## Persistent identity and discovery
Android stores one stable relay identity independent of its listener IPv4 address. A previous address-scoped identity is migrated when it matches the current address or is the only saved identity. Newly generated certificates use a stable private TLS name. The service restarts its listeners on address changes without replacing its credentials. The pairing profile carries an address hint, and Android NSD advertises a service name derived from the paired CA fingerprint. Discovery is an untrusted locator only: the original CA and hostname must still authenticate the relay. The client caches addresses only after authentication and retains the existing VPN on full QUIC reconnect. Android 17 (target API 37) requires local network permission for discovery; request once on Start, never bypass it. VPN consent is reused while Android permits it. An initial trusted QR/file pairing remains required. mDNS works on reachable local networks only, not across arbitrary mobile CGNAT; both physical paths still must reach the relay. A relay certificate expiry, deleted identity or ambiguous legacy migration can require re-pairing.
