# NShield bonding lab (experimental integration)

## Why a relay is necessary

Android's mobile_data_preferred_uids setting selects one preferred default network per UID; it does not stripe a socket. The tested Pixel rejects IPPROTO_MPTCP with errno 93, and even a supported MPTCP socket needs peer negotiation. Android's public VpnService is the supported way for an ordinary app to receive IP traffic from other opted-in applications. A remote relay is required to present one stable egress connection while the phone sends through different physical networks. A virtual test network alone does not solve remote reassembly.

## Architecture

Enabled apps → Android VPN TUN (explicit consent, per-app allowlist) → mqvpn embedded TCP lane → HTTP/3 stream over Multipath QUIC → user-controlled Linux relay → original destination. Non-TCP packets use the CONNECT-IP datagram lane. WLB_UDP_PIN requests balanced scheduling for TCP while pinning ordinary UDP flows to avoid excessive reordering. TCP stream mode asks the SDK to carry one TCP flow over the multipath transport. Both Wi-Fi and cellular are primary paths, no packet duplication or artificial byte quotas. The original Rust system allocator remains the default mode; do not run both modes simultaneously.

Upstream mqvpn v0.25.0, immutable commit 3bc608d483f6ab41714c0c9f1b459f7b1ad4cf9b, Apache-2.0. Source build includes its pinned xquic, BoringSSL and lwIP dependencies; no custom crypto, no proxy authentication bypass. The SDK handles socket protection, congestion control, path management and packet forwarding. NShield owns consent, app policy, lifecycle, UI, and mode exclusivity. This is intentionally a larger dependency than the native Rust-only engine.

## Build and relay

Standard signed APK and default Gradle build remain VPN-free. The optional arm64 build is compiled by the separate PR validation job. Do not install its debug APK over a signed release. After normal release review, the optional integration can be signed explicitly. Local build prerequisites: normal NShield toolchain, source-pinned SDK, Android platform 37/37.1, NDK 30.0.16248370, CMake 3.22.1.

    bash scripts/prepare-bonding-sdk.sh
    gradle -PnshieldBonding=true -PmqvpnAbiFilters=arm64-v8a testDebugUnitTest lintDebug assembleDebug

Use a Linux relay you control with the same mqvpn release, following upstream's authenticated server setup. Enable Hybrid / TCP boost and weighted balancing on the relay; keep egress ACL restrictive (do not expose private networks unless explicitly needed). Use a trusted CA certificate or the public-key pin in the generated private mqvpn:// connection link. No relay is configured by default, none is deployed by this repository. Do not paste a real link into issue trackers, CI logs or chat. In the optional build, stop native routing, open Settings > Bonding lab, paste the private link, and approve the Android VPN dialog. Config and key remain in process memory; no sticky restart or always-on mode. Do not bypass certificate verification.

## Acceptance tests before claiming single-app bonding

1. Verify the same signed APK, device ABI and relay release. Verify ordinary native mode still starts/stops and restores the original routing policy; no extra VPN service is present in the standard APK.
2. Verify opted-out apps and protected/shared UIDs bypass the tunnel; included apps can reach IPv4 and IPv6 as negotiated. With no IPv6 assignment, verify IPv6 does not escape for included apps.
3. Verify both physical paths are active, TCP boost is accepted and relay scheduler is suitable. Compare one TCP download/upload (iperf3 -P 1 from a controlled endpoint, or one HTTP response), first on Wi-Fi only, then mobile only, then both. Collect relay/client per-path bytes and single-flow counters during that same transfer. A generic two-file test is not proof.
4. Test one link lost, restored, relay refusal, wrong certificate/pin, consent denial, stop, quit, process death, and an existing VPN. Confirm no stale native policy, no accidental relay reconnect, and no credentials in logs or preferences.
5. Compare sustained throughput, RTT, loss, CPU, PSS and battery at identical load. No guarantee of the sum of advertised speeds. Do not mark a stable release or publish this mode as verified until these pass.

References:
- https://github.com/mqvpn/mqvpn/tree/v0.25.0
- https://docs.mqvpn.org/guide/architecture
- https://github.com/mqvpn/mqvpn/blob/main/website/guide/configuration.md
- https://developer.android.com/reference/android/net/VpnService
- https://docs.kernel.org/networking/mptcp.html
- https://android.googlesource.com/platform/packages/modules/Connectivity/+/refs/heads/main/service/src/com/android/server/ConnectivityService.java
