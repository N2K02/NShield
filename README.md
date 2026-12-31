# NShield

Rust-first Android network privacy and optimisation, using N2K02 shared libraries. Experimental only.

## First experimental implementation
- DNS-only local VPN: intercepts IPv4/IPv6 UDP DNS sent to the virtual resolver, filters configured domains in Rust, forwards permitted questions using HTTPS to a validated default physical network, and returns SERVFAIL on failure. No TLS interception.
- Native bounded IPv4/IPv6/UDP and DNS parsing, response construction, checksum generation, suffix firewall, candidate network policy and passive counter arithmetic from n2k02NetworkCore.
- Shared N2K02Theme and updater; standard Home / Settings / Quit, single header, logs, updates.
- DNS VPN is opt-in. This is not a full traffic firewall or encrypted traffic tunnel. Private DNS, apps using their own resolvers and TCP DNS are not covered; TCP DNS to virtual resolver is not forwarded yet. No always-on/lockdown support. No cellular acquisition, per-app routing or true bonding enabled.
- No root or privileged permission required for DNS mode. ADB/Shizuku integration is deferred until a specific capability is verified.

## Build
Use the same versioning, experimental-release naming and signed APK convention as NetSpeed. CI checks out the exact NetworkCore commit in networkcore/ (see networkcore.rev), runs native unit tests, builds all four Android ABIs with 16 KiB alignment, then Android tests and APK. Gradle 9.9.4 and JDK 17. Use N2K02_PACKAGES_TOKEN with package read and NetworkCore repository read access if required. NShield requires its own encrypted signing/keys.tar.enc with release.p12 and release.pass and SIGNING_PASSPHRASE; never reuse another application's private key. Without signing configuration PR builds produce debug artifacts only, never published releases. Stable publication is blocked until signing is configured and owner approves merge.

## Remaining release gates
Full TCP/UDP forwarding, UID attribution, per-app rules, TCP DNS, bounded cache and resolver choice, live dual-network selection and persisted mobile quota, privileged capability audit, tunnel relay for true multipath, device testing, performance and battery benchmarks. Keep each incomplete mode disabled. Full tunnel must protect outbound sockets, respect Android VPN and network policy, preserve IPv6 and handle network changes without stale routing or leaks. No stable cutover until validated.
