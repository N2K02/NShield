# NShield adaptive demand forecast — isolated handover prototype

Base: experimental PR #1 at c1d7436ede664bf024aee98066a36dfe1c21065e.
This is a pure Rust domain prototype for review, not an active integration or a release.
No settings, permissions, VPN/relay, socket or packet forwarding behavior has changed.

## Existing behavior and intent

The exact current LiveDemandMeter keeps latest and previous cumulative-counter deltas.
Once a UID has been quiet for two intervals its demand becomes zero even if it was
recently substantial. Android NetworkStats is delayed and aggregated, so a zero delta
cannot prove an active socket is idle. SystemRouting.rebalance already locks fixed
UIDs, current/recent foreground, and latest busy UIDs; preserve all of those checks,
network validity, cooldown, permission/identity validation, journal and rollback.

The prototype adds a bounded session-memory forecast in native/src/demand_forecast.rs.
It deliberately does not persist package history to disk, classify from traffic
contents, modify permissions or change Android network settings.

## Input and output contract

- Keep one meter owned by the current routing session, using the existing native
  planning worker lifecycle or a checked bounded batch JNI transition. No extra timer
  or background thread. Reset when session stops.
- Supply sorted unique eligible Android UIDs and cumulative RX/TX counters for the
  same fixed accounting anchor. Caller maps each exact UID/package identity to its
  existing AppCatalog identity, and changes a generation whenever membership, identity,
  network handles, accounting anchor, time discontinuity or authorization changes.
  Do not derive the identity generation from an unchecked package-name hash.
- Pass monotonic sample time; accepted interval 30–180 seconds. Normalize directional
  deltas to 120 seconds. Reject counter rollback, malformed/oversize values, missing
  query and changed generation. Keep the current Kotlin fail-closed fallback;
  no native result or unverifiable accounting means no live preference mutation.
- Forecast each direction independently (recent max with 25% weight decay per
  reference interval, bounded integer arithmetic, hard expiry after 12 minutes
  without positive directional evidence). Maximum 10,000 UIDs; reject more than
  1 TiB normalized delta per UID/direction, not silently cap implausible demand.
- Busy/uncertain protects latest traffic plus fewer than two fresh globally-accounted
  quiet windows. All-zero global accounting decays demand but resets quiet evidence
  and returns no recommendation. It never proves a UID is idle.
- Output parallel IDs/down/up and busy-or-uncertain IDs. The unchanged live_allocation
  function accepts the same directional arrays and lock union. Preserve SystemRouting's
  existing foreground/fixed checks at actual mutation and nextMove cooldown. Recheck
  sampled app identities/network/permission, keep current reset after applied policy.

## Service-aware decisions

A service class is explicit verified metadata for a future idle session; it is not
inferred from package names, content, observed bitrate, or foreground alone.
Unknown classification uses only the existing conservative throughput allocator.
Real-time classification must come from an authorized, trustworthy host signal
with exact UID association. If Android cannot prove that association, keep Unknown.
An active call, foreground app or active video never becomes an eligible candidate
merely because another network measures better.

For each same-generation link accept only fresh measured directional capacity.
Real-time decisions additionally require measured RTT, jitter and loss rather than
capacity alone, meaningful quality improvement (at least 10 score units and 15%),
no materially worse jitter/loss, projected destination capacity <=80%, and no
material aggregate throughput degradation. Formula is an explainable heuristic,
not measured application-level call quality. Bulk/Unknown uses the existing
directional max-utilization allocator and its 15% meaningful headroom threshold.
Return at most one UID preference recommendation per existing cooldown; policy
restriction, unknown foreground, stale capacity, inadequate accounting or no safe
candidate returns zero. No fixed 50/50 split, active socket migration or bonding.

Current c1d7436 link weighting can use estimates; do not pass those as measured
capacity. Only validated recent actual directional probe evidence with matching
network generation may set capacity_measured. If required evidence is unavailable,
hold; do not generate extra probe traffic just to force a link to appear busy.
Preserve thermal, metered/data-saver, network-validation, health and routing audit
policy before evaluating and again immediately before actual mutation.

## Observed distribution is not forecast or capacity

ObservedBalance compares forecast directional mobile shares to verified paired
counter deltas on the same generation. Ignore unverified, empty/small or stale
intervals. After three consecutive materially divergent windows (25 percentage points),
report a forecast/observed mismatch, **not** a capacity penalty, artificial traffic,
or forced move. Interface-level observations cannot be represented as per-app routing
proof. Keep exact generation, timestamps and observed-vs-predicted metrics separate.
A 75/25 download and 20/80 upload split can be consistent without being equal.

## Tests and limitations

Compiled natively as a standalone host test harness against the unmodified exact
live_allocation.rs, pinned Rust 1.101.0, optimised and warnings-as-errors:
14/14 tests (11 new + three existing allocator).

- A quiet candidate once accounting for 4 MB RX and 2 MB TX remains 2.25 MB / 1.125 MB
  after two 120-second quiet windows, while the predecessor would predict zero.
  Existing Wi-Fi busy demand remains protected; a measured, materially improving
  headroom move is possible only for the idle candidate. Expiry is enforced.
- All-zero/ambiguous accounting, delayed/missing, counter rollback, UID/network
  generation, stale time and malformed/outlier/max-bound input.
- Synthetic mixed real-time and bulk workload: ongoing call and video are locked;
  future idle real-time candidate can prefer lower measured latency with ample
  directional headroom while larger download stays on its suitable link.
  Worse loss/jitter, congestion and unknown latency prohibit that move; reversal,
  unknown foreground, policy restriction and cooldown covered.
- Near-all-Wi-Fi paired traffic despite a high forecast produces a separate mismatch
  diagnostic after three verified intervals, never a false claim of combined speed.
- Existing allocator untouched; full 10,000-UID bound tested without overflow.

No JNI integration, Android build, signed release, live Pixel tests, latency
classification proof, measured power improvement, or end-to-end bonding claim.
Before promotion verify linked JNI bounds/lifetimes, existing signed route/journal
regressions, actual mixed workloads and network-change behavior on the owner's
device through authorized read-only telemetry. Compare matched Wi-Fi-only vs dual
link workload windows; do not claim summed throughput without observed evidence.
