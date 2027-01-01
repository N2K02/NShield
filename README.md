# NShield — intelligent Wi-Fi + mobile internet accelerator

## Goal
Use as much of the available Wi-Fi and mobile-data bandwidth as the device, networks and destination can actually sustain. NShield automatically decides how to distribute network demand. No user-selected speed limit, bandwidth quota, permanent Wi-Fi preference or default app exclusions. The objective is higher aggregate useful throughput, low latency, stability and low resource overhead, not simply having two connected network icons.

## How it works today
NShield is a rootless stock-Android accelerator with a first-party Rust network engine and a private **in-app planning server**. Shizuku authorizes reversible Android per-UID cellular preferences while validated Wi-Fi and cellular networks are kept available. Android owns actual packet routing. Eligible apps participate by default; one app is assigned one preferred network, not a bonded socket. No VPN, firewall, DNS interception, external relay, public listening port, packet inspection or bulk background downloads.

### Intelligent Rust engine
- Capacity-aware allocation across both physical links and both directions (download/upload). The directional optimizer minimizes the largest estimated demand-to-capacity ratio. Uses 2-hour and 24-hour usage history if Android Usage Access is enabled, otherwise uses app count and link estimates.
- A bounded private request/response worker in the existing libnshield.so handles planning and passive learning. It starts automatically with the accelerator, sleeps when idle, and terminates on Stop/Quit. No mqvpn SDK or new network dependency.
- Learn from real observed interface traffic only while both validated physical links are healthy and Android cellular policy is verified. Three valid consecutive samples establish an observed goodput lower bound for each direction; it can raise a planning estimate but low/idle traffic never reduces it. Evidence expires after five minutes, is tied to physical network handles, and is kept only in process memory. Short-gap, invalid or changed-link observations do not become sustained evidence. These observations are device-wide and may include calibration traffic, not per-app rates or proof of link maximum capacity.
- Automatic planning uses fresh manual calibration when available, Android capacity estimates otherwise, and incorporates valid passive evidence. New assignments take effect at Start; no rewriting established app routes mid-session. No claim of machine-learning model training: this is a deterministic adaptive controller implemented in Rust.
- Existing app opt-outs and third-party routing preferences are preserved. Core, shared, persistent, disabled, secondary-user, self and non-internet UIDs remain Android-managed. Verify assigned app identities during the session; restore original settings on mismatch or sustained network loss.

## Interface
Home: Start/Stop, separate observed download and upload rates, Wi-Fi and mobile activity.
Settings:
- App connections: enabled by default; one switch per eligible app. Search and All/Enabled/Disabled/System/Installed filters. Stop before changing selections.
- Shizuku: authorization, secure-settings grant, optional Usage Access, connection diagnostics.
- Network diagnostics: native capabilities, MPTCP socket check and manual parallel calibration.
- Updates: shared N2K02 updater. Theme follows system.

## Performance and validation
For a Wi-Fi link of 100 Mbps download / 30 Mbps upload and mobile of 20.5 Mbps download / 14.9 Mbps upload, theoretical independent aggregate ceilings are 120.5 Mbps download and 44.9 Mbps upload. They are not guaranteed speeds. Actual throughput depends on load, radio conditions, bottlenecks, protocol overhead and remote endpoints.

Manual calibration transfers about 8 MiB of data through independently bound HTTPS connections (up to 5.75 MiB mobile), including a capacity-weighted parallel phase. Read overlap and combined transfer rate are measured; recent valid results are used for the next Start when network handles match. This is not single-flow bonding.

Logs distinguish framework verification, physical reachability, observed interface traffic, paired samples, configured allocation, historical demand, passive learned weights, and process resource usage. Counters are device-wide. PSS and CPU are diagnostic samples, not guarantees. Do not infer single-app acceleration from aggregate counters.

## Transparent single-connection bonding — research boundary
The long-term goal is to accelerate a single application's Internet connections too. A local server alone cannot make an ordinary remote TCP connection combine two independent IP paths. It requires cooperating endpoints or a multipath tunnel to a remote reassembly relay. The Pixel tested rejects MPTCP socket creation; Android per-UID preferences and test networks do not provide transparent packet striping. A Rust local planning server is implemented here, not a remote relay, TCP/IP proxy, VPN tunnel or complete transport bonding implementation.

Potential future research: a first-party Rust data plane with explicit traffic capture, network-bound sockets, authenticated transport, congestion control, ordered reassembly and a cooperating remote endpoint; or range-based parallel downloads for cooperating servers. Use proven cryptography rather than inventing crypto. mqvpn is an architectural reference only, not embedded or required. No external service is deployed. See [architecture and validation](docs/architecture.md).

A separate **experimental Linux Rust TUN-to-TUN relay** now exists in `native/src/bin/nshield-relay.rs`. It forwards validated IPv4/IPv6 packets over two independently secured Unix-stream forwards, with bounded reordering, weighted byte scheduling, queue backpressure and surviving-lane forwarding. The shared Rust forwarding loop is now also wired to an explicit Android **Bonding lab** VPN through two separately network-bound mutual-TLS streams; only the private 10.77.0.1/32 test address is routed, and a configured remote relay/client certificate are required. This does not implement Multipath QUIC/TCP Boost or change the default native routing mode. Android now probes native UDP socket binding on each validated physical network without sending traffic. See [relay prototype and validation](docs/bonding-prototype.md).

## Safety, build and release
Native policy writes are journaled before mutation and verified after writing. Stop restores the original setting; process death can leave an orphan journal that must be restored, and NShield refuses to overwrite unrelated external changes. Shizuku caller validation requires the actual Binder UID and exact package output. No notification permission requested; Android foreground-service requirements and Active apps visibility remain.
Native core uses Rust, shared N2K02 NetworkCore passive arithmetic and JNI bindings. Android lifecycle/UI and platform network APIs use minimal Kotlin integration; existing shared theme/updater are retained. No new Cargo dependencies. CI runs Rust tests, Android unit tests, lint, APK verification across four ABIs and signed release checks. Existing experimental PR is used; do not release stable until device validation. See [GitHub Actions](../../actions).

The bonding lab stores the trusted hostname and Android client certificate alias once. Per-network DNS resolution, default ports 8443/8444, link weights and bounded initial connection retries are automatic. No relay is selected without the user's setup.

### Free self-hosted relay pairing
The optional lab now accepts a single pairing file from our own [Rust relay](docs/self-hosted-relay.md). The relay creates its private CA and both credentials automatically. No purchased domain or certificate, external TLS terminator, or manual port settings are required. A reachable Linux host is still required. The Home accelerator remains relay-free.

### Embedded Android relay
Settings > Relay server starts a first-party Rust mutual-TLS server on this phone's automatically selected IPv4 address. Export one pairing file and import it on the other phone. The initial stock-Android userspace endpoint handles only private ICMP and UDP echo, not arbitrary Internet egress. No Linux host, Shizuku, VPN or root is required on the server phone; both client networks must actually reach it. Home accelerator remains separate. See [embedded relay](docs/embedded-relay.md).

### Experimental internet bonding and QR pairing
The embedded server now offers authenticated IPv4 TCP/UDP egress through a bounded Rust smoltcp stack. On the client, scan the relay QR (or import a file) and explicitly approve internet bonding once; subsequent Home Start selects it automatically. Both TLS lanes must negotiate `nshield-ipv4/1` before a default route is installed. Private/reserved destinations and IPv6 are intentionally unsupported. This is relay-side split TCP, not client-side TCP Boost, and uses TLS/TCP rather than Multipath QUIC. No speed or seamless migration claim. See [embedded relay](docs/embedded-relay.md).

The separate [`quic-lab`](quic-lab/) Rust crate exercises actual Noq Multipath QUIC negotiation, a second validated path on one connection, path switching within one stream, and an opaque TCP byte-stream bridge. It is a host-only integration test and is not used by the APK yet. AndroidKeyStore signing and two physical UDP sockets are the remaining integration gates.

### Android Multipath QUIC integration
Approved internet bonding attempts the embedded authenticated Noq QUIC packet tunnel first. It creates independent protected UDP sockets bound to Wi-Fi/mobile, keeps the client key in AndroidKeyStore through a rustls signing callback, and waits for path validation and relay capability before establishing the IPv4 VPN. When preflight fails, the existing mutually authenticated TLS lanes are tried instead. The live QUIC packet tunnel uses a single reliable stream; per-flow client TCP termination, live path reattachment after address changes and IPv6 are not implemented yet. New code requires CI and two-device testing.

TCP Boost increment: Android's QUIC VPN now terminates each public IPv4 TCP flow locally in smoltcp and maps its byte stream onto an independent QUIC bidirectional stream on the shared multipath connection. The relay validates numeric destinations and opens the onward TCP socket. Application TLS remains end-to-end. UDP and private test echo continue through the packet tunnel. This is experimental and not a measured performance claim.

Dual-stack QUIC v4 now routes public IPv4/IPv6 TCP and UDP, including per-flow TCP Boost and UDP FEC. Android detects changed physical networks/IPv4 addresses and replaces the protected QUIC socket while preserving the other lane and connection where possible. Relay IPv6 connectivity and a reachable second endpoint are still necessary; full simultaneous loss can terminate flows. Await CI and device validation.

Complete QUIC session loss triggers authenticated reconnection with the original VPN interface retained; existing TCP flows may reset. Individual path changes are intended to preserve the open connection. The new source-address-change and IPv6 TCP tests are included in CI.

### Automatic relay lifecycle
Home Start on an unpaired device starts native acceleration plus the authenticated Rust relay when Shizuku is ready, or the relay alone without Shizuku. An approved paired client starts the remote bonding VPN instead; it does not listen locally. The Home card exposes pairing when the server is ready. Stop/Quit and the native service's cleanup release the relay; no boot autostart, automatic trust of unknown peers, or external provider. The relay waits automatically for a local IPv4 address. A reachable peer and initial secure pairing remain necessary.

Automatic discovery uses a permanent app-private relay certificate identity and an mDNS service identifier derived from the paired CA. Local address changes no longer regenerate credentials; listeners restart and clients rediscover the trusted relay. Initial QR pairing, Android local-network permission (API 37) and VPN consent remain explicit; no public rendezvous or CGNAT traversal is included.
