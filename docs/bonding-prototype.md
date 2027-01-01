# Experimental Rust bonding data plane

## Status and boundaries

The current Android accelerator remains the existing native per-UID planner.
This increment adds a separate, executable Linux TUN-to-TUN forwarding baseline
and an Android NDK per-network UDP socket binding probe. The Linux binary is
not packaged as an Android feature. No public server has been deployed.

The baseline uses independently authenticated SSH stream-local forwards rather
than implementing cryptography or claiming Multipath QUIC interoperability.
It supports a single trusted client/session, two full-duplex lanes, bounded
packet framing, IPv4/IPv6 length validation, weighted byte scheduling with
bounded queues, sequence reordering with an 80 ms gap deadline, and continued
forwarding on the remaining lane after one stream fails. Counters are enqueued
bytes, received TUN bytes, skipped sequences and local drops, not acknowledged
goodput or measured acceleration. A lost lane is not reattached in-session;
lost packets are not retransmitted by this layer. Inner TCP may recover.
TCP-over-TCP head-of-line blocking and RTT asymmetry can reduce performance.
There is no native FEC, TCP termination, QUIC, dynamic congestion estimator,
remote credential provisioning or automatic Android VPN mode yet.

## Host build and tests

From the checkout, with the existing pinned NetworkCore checkout available:

    cargo +1.91.1 test --manifest-path native/Cargo.toml --bin nshield-relay
    cargo +1.91.1 build --manifest-path native/Cargo.toml --release --bin nshield-relay

The existing native host cargo test command discovers this binary's tests.
The test uses two independent UnixStream pairs and two packet-preserving
UnixDatagram mock TUN endpoints, sends bidirectional IP packets, cuts a lane
and checks that forwarding continues, then cuts the remaining lane and checks
that both forwarding loops exit. Separate tests cover frame bounds, IPv4/IPv6
length validation, scheduling, duplicate rejection, gap expiry and bounded
reorder storage. This is not a real-network throughput or Android device test.

## Isolated two-host lab

Use dedicated Linux test hosts/network namespaces. Do not replace the default
route of a production host. The operator must create persistent TUN devices
owned by the dedicated unprivileged relay/client account, assign disjoint
point-to-point addresses, set MTU <= 1500 (1280 recommended initially), and
enable only the forwarding/firewall rules needed for the chosen lab traffic.
The relay does not configure addresses, NAT, DNS, IP forwarding or routes.
For internet egress, a trusted administrator must restrict the TUN source
subnet and permitted destinations, block management/private networks as
appropriate, configure IPv4 NAT or an appropriate IPv6 routed prefix, and
account for DNS, IPv6 and MTU. Never give untrusted peers access to this
single-client experimental relay.

Create mode-0700 socket directories on each host, owned by the corresponding
operator. Example remote path /home/nshield/run (adjust for your system):

    nshield-relay listen nshield0 /home/nshield/run/wifi.sock /home/nshield/run/mobile.sock 100 20

On the client, create two separately authenticated OpenSSH connections with
strict host-key verification and the two physical source addresses. Example
placeholders (substitute actual absolute paths, IPs and a trusted host):

    ssh -N -o ExitOnForwardFailure=yes -o StrictHostKeyChecking=yes -o StreamLocalBindMask=0177 -b WIFI_SOURCE_IP -L /home/client/run/wifi.sock:/home/nshield/run/wifi.sock nshield@RELAY
    ssh -N -o ExitOnForwardFailure=yes -o StrictHostKeyChecking=yes -o StreamLocalBindMask=0177 -b CELL_SOURCE_IP -L /home/client/run/mobile.sock:/home/nshield/run/mobile.sock nshield@RELAY

Ensure host routing actually sends each SSH session over the intended physical
link and that the remote SSH account can access its corresponding socket.
The SSH connections must use trusted authentication; do not disable host-key
checking or make the sockets publicly accessible. Start the client:

    nshield-relay connect nshield0 /home/client/run/wifi.sock /home/client/run/mobile.sock 30 15

Weights are illustrative upload capacities on the client and download
capacities on the remote. Start with narrow test routes, verify ping in the
lab, then compare one-flow and multi-flow iperf3 in both directions with each
lane alone versus both. Verify both physical interfaces carry useful traffic,
unplug one lane, inspect counters, and measure loss, p95 latency and recovery.
Both paths must carry actual traffic before attributing gains to bonding.
Terminate the relay and SSH sessions and remove only the test routes,
interfaces and socket files you created. Interrupted sessions may leave
stale Unix socket paths; confirm the owning process has exited before removal.

## Android integration gates

* Use the actual Android Network handles for distinct physical sockets;
  the new JNI probe logs success/errno and sends no packets. It does not
  establish a tunnel, establish reachability or prove dual-link goodput.
* Port the reusable packet plane to an opt-in VpnService TUN session, protect
  upstream sockets from VPN recursion and preserve exclusions, IPv6, DNS,
  MTU, system VPN ownership and Stop/Quit semantics.
* Replace the SSH/TCP lab carrier with authenticated multipath QUIC or another
  validated UDP-based transport; use proven TLS and congestion control. Test
  Android NDK/ABI and licensing before dependency adoption.
* Implement TCP stream relay for single-flow performance, ACK-aware adaptive
  scheduling, migration/reconnect, optional measured FEC and per-flow metrics.
  Do not enable automatically until live forwarding, both-link utilization,
  single-flow performance, loss/recovery and security gates pass.
* Retain native allocation as the fallback, never silently route traffic via
  an unconfigured or untrusted remote endpoint.

References: https://github.com/mqvpn/mqvpn (architecture, hybrid TCP streams);
https://github.com/Tencent/tquic (Rust Multipath QUIC candidate);
https://developer.android.com/ndk/reference/group/networking (socket binding).
No code from these projects is embedded by this increment.
