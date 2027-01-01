# Self-hosted Rust relay (experimental)

No external VPN provider, purchased certificate, registered domain, OpenSSL command,
or stunnel is required. The standalone Linux relay uses rcgen and rustls with
the existing first-party packet engine. It generates a private CA, a server
certificate for a reachable IPv4 address or DNS name, and one authorized client
identity. The CA signing key is not saved. Credentials expire after one year;
rotate by creating a new directory and re-pairing.

On a reachable Linux host (an existing computer, Raspberry Pi, or Linux VM), the convenience script builds the relay, creates credentials and configures only the private TUN automatically:

    bash scripts/run-selfhost-relay.sh

If the machine is behind a router and has no directly assigned public IPv4, supply its reachable address once:

    bash scripts/run-selfhost-relay.sh YOUR_REACHABLE_IPV4_OR_DNS

The script requires Rust, iproute2, Python 3 and sudo for the one-time private TUN setup. It does not change the firewall, NAT or default route. Subsequent starts reuse relay-state.

Manual alternative:

    cargo build --release --manifest-path relay/Cargo.toml
    relay/target/release/nshield-selfhost init relay-state YOUR_REACHABLE_IPV4_OR_DNS

The host must be reachable over both physical networks. A home LAN address alone
will not work from mobile data; carrier NAT or a firewall can prevent inbound
connections. Use an existing reachable public IPv4 address or a reachable
self-managed network. No free public relay is supplied.

For the private-route lab, create the persistent TUN interface once as a host
administrator, then run the Rust program as the owning unprivileged account:

    sudo ip tuntap add dev nshield0 mode tun user "$USER"
    sudo ip addr add 10.77.0.1 peer 10.77.0.2 dev nshield0
    sudo ip link set nshield0 mtu 1280 up
    relay/target/release/nshield-selfhost serve relay-state

Allow TCP 8443 and 8444 on the host firewall and upstream router, restricted to
your intended clients where possible. Only the generated client certificate is
accepted. The listener is IPv4; a public IPv4 address is enough, no DNS required.

Transfer relay-state/android.nshield-pairing.json privately to your Android
device, open Settings > Bonding lab > Import pairing file, select it and Start.
Delete the original pairing file from both devices and any transfer locations.
It contains the client private key: do not commit, email or share it. Android
imports the key into AndroidKeyStore and stores only the alias and relay CA.
The private CA is trusted only for nShield relay TLS, not system-wide.
The relay does not retain the client key outside the pairing file.

The private route is intentionally restricted to 10.77.0.1; no internet-wide
VPN or QUIC transport is enabled yet. Existing Home Start needs no relay.
The server automatically accepts a new paired session when the previous one
ends. This is not seamless per-lane recovery. The paired credential is valid
for one device; do not copy it to multiple devices. No provider fee is required
for software, but host internet, electricity and infrastructure may have costs.

Run relay tests with cargo test --manifest-path relay/Cargo.toml.

For a second Android device, use the [embedded Rust relay](embedded-relay.md) instead of the Linux setup. The Android endpoint is a restricted private test server, not a Linux TUN/NAT exit.
