# NShield architecture and verification

## Current data and control flow

Android apps -> Android per-UID policy -> validated Wi-Fi or cellular -> Internet.

Android network callbacks + passive interface counters + optional usage history -> private Rust in-process planning worker -> capacity and directional demand optimizer -> checked reversible UID preference write. The worker is in-process, uses bounded typed channels, has no listening socket, does not forward packets, and retains only short-lived per-network capacity evidence. Native mode never sends user data to a new relay.

The Rust engine owns decisions; Kotlin uses the Android SDK for permissions, lifecycle, network leasing and the reversible system setting. Existing theme/updater and JNI remain. Observed goodput is a lower bound; lack of traffic cannot establish low capacity. The worker never sets a rate limit. A full queue may drop telemetry; a failed plan is rejected. The native engine does not manipulate established sockets. Live preference adjustments use bounded usage-accounting snapshots, a minimum predicted improvement, a one-UID move, recent foreground/traffic exclusions, and a five-minute cooldown. The original session journal remains intact, including both possible owned policy values during a transition. Android may still change routing for existing connections; no seamless socket migration is promised. Network-only interruptions restore ordinary routing before an automatic retry; failure to restore, authorization loss or unexpected policy/UID changes stop the session.

## Verification checklist
1. Both links validated and physical checks pass. Verify full app inventory, opt-outs and protected app restrictions.
2. Start/Stop/Quit multiple times; ensure local worker starts and stops, original policy restored, no orphan service; test authorization loss and changed UID.
3. Compare equal-load Wi-Fi-only and dual-link tests, with down/up rates separately. Verify the same physical networks for reused evidence. Confirm learning expires and does not lower estimates from idle traffic.
4. Verify ordinary multi-app workload with both interfaces carrying useful data, not just the manual calibration. Compare CPU, PSS, latency, throughput and battery at equivalent workload.
5. Only claim single-flow bonding if one controlled flow is independently demonstrated across two paths to a cooperating endpoint; no such data plane exists in this build.

## Open-source research references
- [AOSP ConnectivityService](https://android.googlesource.com/platform/packages/modules/Connectivity/+/refs/heads/main/service/src/com/android/server/ConnectivityService.java): UID policy and network selection.
- [Android Network](https://developer.android.com/reference/android/net/Network): network-specific connections.
- [Linux MPTCP](https://docs.kernel.org/networking/mptcp.html): endpoint-negotiated multipath TCP.

Startup demand uses short, recent and daily accounting; the short-window relative distribution is blended only with adequate evidence. The live allocator skips package scans without Usage Access and queries foreground history only for potential adjustments. Long-running foreground activities remain protected where Android event history is available.
