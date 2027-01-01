#!/usr/bin/env bash
# Build and run the self-hosted lab relay; never changes the default route,
# NAT, forwarding or firewall. No network lookup service is used.
set -euo pipefail
cd "$(dirname "$0")/.."
state="relay-state"
if [[ "$EUID" == 0 ]]; then
  echo "Run as your regular Linux user; sudo is only used to set up the lab TUN." >&2
  exit 1
fi
if [[ ! -d "$state" ]]; then
  host="${1:-}"
  if [[ -z "$host" ]]; then
    # Only offer locally assigned globally reachable IPv4 as an automatic
    # default. Private, shared NAT, link-local and documentation IPs are not
    # treated as public. A router's forwarded address cannot be inferred.
    host="$(ip -j -4 addr show scope global | python3 -c 'import json,sys,ipaddress
for iface in json.load(sys.stdin):
    for a in iface.get("addr_info",[]):
        ip=ipaddress.ip_address(a["local"])
        if ip.is_global:
            print(ip);sys.exit(0)')"
  fi
  if [[ -z "$host" ]]; then
    echo "No directly assigned public IPv4 found. Pass your reachable IPv4 or DNS name once." >&2
    exit 2
  fi
fi
cargo build --release --manifest-path relay/Cargo.toml
bin=relay/target/release/nshield-selfhost
if [[ ! -d "$state" ]]; then
  "$bin" init "$state" "$host"
fi
if ! ip link show nshield0 >/dev/null 2>&1; then
  sudo ip tuntap add dev nshield0 mode tun user "$(id -un)"
  sudo ip addr add 10.77.0.1 peer 10.77.0.2 dev nshield0
  sudo ip link set nshield0 mtu 1280 up
else
  # Never alter an existing interface with a conflicting address.
  if ! ip -4 addr show dev nshield0 | grep -Fq "10.77.0.1 peer 10.77.0.2"; then
    echo "Existing nshield0 does not match the private lab; inspect it before proceeding." >&2
    exit 3
  fi
fi
if [[ -f "$state/android.nshield-pairing.json" ]]; then
  echo "Import $state/android.nshield-pairing.json on Android; keep it private and delete after pairing."
fi
exec "$bin" serve "$state"
