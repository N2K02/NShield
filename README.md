# NShield — intelligent Wi-Fi + mobile internet accelerator

## Goal
Use as much of the available Wi-Fi and mobile-data bandwidth as the device, networks and destination can actually sustain. NShield automatically decides how to distribute network demand. No user-selected speed limit, bandwidth quota, permanent Wi-Fi preference or default app exclusions. The objective is higher aggregate useful throughput, low latency, stability and low resource overhead, not simply having two connected network icons.

## How it works today
NShield is a rootless stock-Android accelerator with a first-party Rust network engine and a private **in-process Rust planning worker**. Shizuku authorizes reversible Android per-UID cellular preferences while validated Wi-Fi and cellular networks are kept available. Android owns actual packet routing. Eligible apps participate by default; one app is assigned one preferred network, not a bonded socket. No VPN, firewall, DNS interception, external relay, public listening port, packet inspection or bulk background downloads.

### Intelligent Rust engine
- Capacity-aware allocation across both physical links and both directions (download/upload). The directional optimizer minimizes the largest estimated demand-to-capacity ratio. Uses 15-minute, 2-hour and 24-hour usage history if Android Usage Access is enabled, and requires foreground evidence before changing new preferences.
- A bounded private request/response worker in the existing libnshield.so handles planning and passive learning. It starts automatically with the accelerator, sleeps when idle, and terminates on Stop/Quit. No mqvpn SDK or new network dependency.
- Learn from real observed interface traffic only while both validated physical links are healthy and Android cellular policy is verified. Three valid consecutive samples establish an observed goodput lower bound for each direction; it can raise a planning estimate but low/idle traffic never reduces it. Evidence expires after five minutes, is tied to physical network handles, and is kept only in process memory. Short-gap, invalid or changed-link observations do not become sustained evidence. These observations are device-wide and may include calibration traffic, not per-app rates or proof of link maximum capacity.
- Automatic planning uses fresh manual calibration when available, Android capacity estimates otherwise, and incorporates valid passive evidence. Initial assignments take effect at Start. With Usage Access, fresh measured directional goodput lower bounds and verified routing, the engine can conservatively adjust one apparently idle app preference after recent accounting evidence indicates at least 15% predicted improvement. It checks every two minutes while interactive, protects recently foreground and recently traffic-active apps, and waits at least five minutes after a move. Android owns established sockets; delayed usage statistics cannot guarantee that a preference change never interrupts a connection. No claim of machine-learning model training: this is a deterministic adaptive controller implemented in Rust.
- Existing app opt-outs and third-party routing preferences are preserved. Core, shared, persistent, disabled, secondary-user, self and non-internet UIDs remain Android-managed. Verify assigned app identities during the session; restore original settings on mismatch or sustained network loss. For network-only interruptions, retain the active session and automatically retry with bounded backoff once both links are healthy; authorization, policy ownership and app identity failures still stop the session.

## Interface
Home: Start/Stop, separate observed download and upload rates, Wi-Fi and mobile activity.
Settings:
- App connections: enabled by default; one switch per eligible app. Search and All/Enabled/Disabled/System/Installed filters. Stop before changing selections.
- Shizuku: authorization, secure-settings grant, Usage Access for safe new routing changes, connection diagnostics.
- Network diagnostics: native capabilities, MPTCP socket check and manual parallel calibration.
- Updates: shared N2K02 updater. Theme follows system.

## Performance and validation
For a Wi-Fi link of 100 Mbps download / 30 Mbps upload and mobile of 20.5 Mbps download / 14.9 Mbps upload, theoretical independent aggregate ceilings are 120.5 Mbps download and 44.9 Mbps upload. They are not guaranteed speeds. Actual throughput depends on load, radio conditions, bottlenecks, protocol overhead and remote endpoints.

Manual calibration transfers about 8 MiB of data through independently bound HTTPS connections (up to 5.75 MiB mobile), including a capacity-weighted parallel phase. Read overlap and combined transfer rate are measured; recent valid results are used for the next Start when network handles match. This is not single-flow bonding.

Logs distinguish framework verification, physical reachability, observed interface traffic, paired samples, configured allocation, historical demand, passive learned weights, and process resource usage. Counters are device-wide. PSS and CPU are diagnostic samples, not guarantees. Do not infer single-app acceleration from aggregate counters.

## Transparent single-connection bonding — research boundary
A local server alone cannot make an ordinary remote TCP connection combine two independent IP paths. It requires cooperating endpoints or a multipath tunnel to a remote reassembly relay. The Pixel tested rejects MPTCP socket creation; Android per-UID preferences and test networks do not provide transparent packet striping. The Rust planning worker is strictly in-process; it is not a network server. The experimental relay and VPN features have been removed from the app to keep it focused on native acceleration.

The app deliberately does not require a peer, account, subscription, pairing, certificate, or VPN consent. Single-connection bonding is outside its current native-routing scope.

## Safety, build and release
Native policy writes are journaled before mutation and verified after writing. Stop restores the original setting; process death can leave an orphan journal that must be restored, and NShield refuses to overwrite unrelated external changes. Shizuku caller validation requires the actual Binder UID and exact package output. No notification permission requested; Android foreground-service requirements and Active apps visibility remain.
Native core uses Rust, shared N2K02 NetworkCore passive arithmetic and JNI bindings. Android lifecycle/UI and platform network APIs use minimal Kotlin integration; existing shared theme/updater are retained. No new Cargo dependencies. CI runs Rust tests, Android unit tests, lint, APK verification across four ABIs and signed release checks. Existing experimental PR is used; do not release stable until device validation. See [GitHub Actions](../../actions).

Cleanup migration removes obsolete app-private relay credentials and pairing preferences from earlier experimental versions. User-exported files are not touched. Passive peak evidence expires even if lower-rate traffic continues; a screen-off network wait uses a slower polling cadence. No relay process or VPN remains.

The latest short-window forecast blends relative demand with longer history only when enough data is present. Long-running foreground apps and recent resumes remain protected; optional usage accounting is skipped entirely when permission is absent. The Home card shows the live allocator state instead of silently implying a route change.

Persistent ON means NShield may resume only when Android permits it and Shizuku, foreground evidence and validated links permit safe routing. OFF and Quit cancel queued/retrying starts and restore only the saved, verified owned routing. Boot/replacement or network/authorization callbacks may request a foreground service; Android can deny background start, in which case ON remains pending until a permitted launch. An existing externally established split can remain read-only. No automatic privileged update is enabled by this change; current manual update guard still requires stopped/restored state. The future admission contract refuses active or unknown sessions.

### Automatic installation (optional)

The shared updater offers opt-in Shizuku self-updates, off by default. Enable only through Updates with a running and authorized shell Shizuku. The installer accepts only a verified newer NShield release with matching package/signature and an unmetered validated connection. It never stops an active accelerator or guesses active external application sockets are idle. NShield must be stopped, all owned routing restored, no queued starts, normal communication mode, and known clear foreground evidence through Usage Access. Unknown or busy states mark that release manual-only; this app retains its existing no-notification-permission policy, so use the in-app notice if notifications are unavailable. The Home power switch shows durable ON/OFF intent independently of runtime status. A stopped pending ON preference is retained across an idle lease and own APK replacement; failure or abandonment releases admission and allows only Android-permitted resume. For manual installation, turn NShield OFF and ensure its original routing is restored first.

### Wi-Fi-only devices

NShield checks public telephony data capability, every active SIM slot, the mobile data switch and observed validated cellular networks. Only confirmed no hardware or all slots absent hides Mobile data. Unknown, locked, disabled and temporary unavailable states do not start or retry cellular routing until eligible; an existing owned journal is restored before normal mode. In Wi-Fi-only mode the persistent ON switch keeps normal Android routing, with passive interface diagnostics while Home is visible and no background service, probes or Shizuku requirement. The optional Wi-Fi parallel diagnostic compares one 2 MiB request with two concurrent 1 MiB requests on the same validated unmetered Wi-Fi, only on explicit tap, bounded by session, communication, network and thermal checks. The measured result describes NShield's own finite transfers; there is no global connection splitting, arbitrary third-party TLS interception or extra Wi-Fi capacity claim. Supported verified APK downloads may use the shared ARNE Wi-Fi transfer option.
