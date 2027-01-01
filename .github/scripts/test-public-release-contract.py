#!/usr/bin/env python3
"""Guard the public release contract without Android builds or credentials."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]

class PublicReleaseContract(unittest.TestCase):
    def test_curated_release_notes(self):
        import release_notes
        raw=(ROOT/"RELEASE_NOTES.md").read_bytes()
        self.assertNotEqual(release_notes.validate(raw,"Stable"),release_notes.validate(raw,"Experimental"))
        with self.assertRaises(ValueError):release_notes.validate(raw.replace(b"## Stable",b"## Experimental"),"Experimental")
        self.assertNotIn("git log",(ROOT/".github/workflows/build.yml").read_text())

    def test_optional_notification_lint_exception_is_exact(self):
        import xml.etree.ElementTree as ET
        entries = ET.parse(ROOT/"app/lint-baseline.xml").getroot().findall("issue")
        self.assertEqual(len(entries), 1)
        self.assertEqual(entries[0].get("id"), "NotificationPermission")
        self.assertIn("(usage from dev.n2k02.updater.AutoUpdateNotification)", entries[0].get("message"))
        self.assertEqual(entries[0].find("location").get("file"), "src/main/AndroidManifest.xml")
        self.assertNotIn('tools:ignore="NotificationPermission"', (ROOT/"app/src/main/AndroidManifest.xml").read_text())

    def test_single_link_and_parallelism_scope(self):
        source=ROOT/"app/src/main/java/dev/n2k02/nshield"
        mode=(source/"CellularAvailability.kt").read_text()
        passive=(source/"WifiOnlyDiagnostics.kt").read_text()
        service=(source/"NativeRoutingService.kt").read_text()
        run=(source/"ShieldRun.kt").read_text()
        probe=(source/"ParallelLinkProbe.kt").read_text()
        # No new privileged telephony permission or network mutation in adapter/display.
        self.assertNotIn("READ_PHONE_STATE",(ROOT/"app/src/main/AndroidManifest.xml").read_text())
        self.assertNotIn(".requestNetwork(",mode+passive)
        self.assertNotIn(".openConnection(",passive)
        self.assertIn("cellularStartPath(mode,existing.pending,single)",run)
        self.assertIn("cellularStartPath(mode,routing.pending,ShieldState.singleLink.value)",service)
        self.assertIn("singleLink!=SingleLink.NONE->if(ownedJournalPending)CellularStartPath.RESTORE_ONLY else CellularStartPath.PASSIVE",mode)
        self.assertIn("CellularAvailability.singleLink(context)==link",probe)
        self.assertIn("cm.activeNetwork==w&&valid(caps,transport)",probe)
        self.assertIn("runSingle(context,SingleLink.MOBILE)",probe)
        self.assertIn("runSingle(context,SingleLink.WIFI)",probe)
        self.assertIn("link==SingleLink.MOBILE||caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)==true",probe)
        self.assertIn("AdaptiveLivePolicy.communicationClear(context)",probe)
        self.assertIn("transport==NetworkCapabilities.TRANSPORT_CELLULAR&&!CellularAvailability.refresh(this).dualEligible",service)
        self.assertIn("NET_CAPABILITY_NOT_METERED",probe)
        self.assertIn("ShieldRun.admission.reserve",probe)
        self.assertIn("transfer(w,PAYLOAD/2,::allowed)",probe)
        self.assertIn("checked=desiredEnabled",(source/"MainActivity.kt").read_text())

    def test_token_free_source(self):
        for p in (ROOT / '.github/workflows').glob('*.yml'):
            source = p.read_text()
            self.assertNotIn('secrets.ANDROID_DISTRIBUTION_TOKEN', source, str(p))
            self.assertNotIn('publish-distribution.sh', source, str(p))
        self.assertFalse((ROOT / '.github/scripts/publish-distribution.sh').exists())

    def test_runtime_uses_public_release_adapter(self):
        build = (ROOT / 'app/build.gradle.kts').read_text()
        self.assertIn('val updaterVersion = "0.1.0-exp-11a68d0c2f74"', build)
        self.assertIn('strictly(updaterVersion)', build)
        self.assertIn('detachedConfiguration(dependency)', build)
        self.assertIn('163ef0ec28efa79f458cea2901d2da613fb25ce2d61aad7d2fc956963621f698', build)
        for p in (ROOT / 'app/src').rglob('*.kt'):
            if '/test/' not in str(p):
                self.assertNotIn('publishedSource = PublishedUpdateSource(', p.read_text(), str(p))

    def test_stable_has_one_automatic_trigger(self):
        build = (ROOT / '.github/workflows/build.yml').read_text()
        events = re.search(r'(?m)^on:\n((?:[ \t].*\n)+)', build).group(1)
        self.assertEqual(
            set(re.findall(r'(?m)^  (\w+):', events)),
            {'push', 'pull_request', 'workflow_dispatch'},
        )
        self.assertRegex(events, r'(?m)^  push:\n    branches: \[\s*main\s*\]$')
        self.assertRegex(
            events, r'(?m)^    types: \[opened, synchronize, reopened\]$'
        )
        self.assertNotIn('pull_request_target', build)
        self.assertIn(
            "github.event_name != 'pull_request' || "
            "github.event.pull_request.head.repo.full_name == github.repository",
            build,
        )

    def test_dependabot_cannot_enter_signing_lane(self):
        build = (ROOT / '.github/workflows/build.yml').read_text()
        self.assertRegex(build, r"(?m)^permissions:\n  contents: read$")
        self.assertRegex(build, r"(?m)^    permissions:\n      contents: write$")
        condition = re.search(r"(?m)^    if: >-\n((?:^      .*\n)+)", build)
        self.assertIsNotNone(condition)
        self.assertEqual(
            ' '.join(condition.group(1).split()),
            "github.event_name != 'pull_request' || "
            "github.event.pull_request.head.repo.full_name == github.repository && "
            "github.actor != 'dependabot[bot]' && "
            "github.event.pull_request.user.login != 'dependabot[bot]' && "
            "!startsWith(github.event.pull_request.head.ref, 'dependabot/')",
        )
        self.assertIn(
            "- name: Publish signed experimental APK to source PR release\n"
            "        if: github.event_name == 'pull_request'",
            build,
        )
        validation = (ROOT / '.github/workflows/validate-pr.yml').read_text()
        self.assertIn('pull_request:', validation)
        self.assertIn('contents: read', validation)
        self.assertNotIn('contents: write', validation)
        self.assertNotIn('SIGNING_PASSPHRASE', validation)
        self.assertNotIn('apksigner', validation)
        for task in ('testDebugUnitTest', 'lintDebug', 'assembleDebug'):
            self.assertIn(task, validation)

    def test_background_without_notification_permission(self):
        import xml.etree.ElementTree as ET
        manifest = ET.parse(ROOT / 'app/src/main/AndroidManifest.xml').getroot()
        android = '{http://schemas.android.com/apk/res/android}'
        tools = '{http://schemas.android.com/tools}'
        permissions = manifest.findall('uses-permission')
        declarations = [p for p in permissions if p.get(android + 'name') == 'android.permission.POST_NOTIFICATIONS']
        self.assertTrue(all(p.get(tools + 'node') == 'remove' for p in declarations))
        self.assertTrue(any(p.get(android + 'name') == 'android.permission.FOREGROUND_SERVICE' for p in permissions))
        service = next(s for s in manifest.findall('application/service') if s.get(android + 'name') == '.NativeRoutingService')
        self.assertEqual(service.get(android + 'foregroundServiceType'), 'specialUse')
        src = ROOT / 'app/src/main/java/dev/n2k02/nshield'
        self.assertIn('startForeground(', (src / 'NativeRoutingService.kt').read_text())
        for p in src.rglob('*.kt'):
            self.assertNotIn('POST_NOTIFICATIONS', p.read_text(), str(p))

    def test_network_diagnostics_separate_from_shizuku(self):
        src = ROOT / 'app/src/main/java/dev/n2k02/nshield'
        shizuku = (src / 'ShizukuSettingsPage.kt').read_text()
        diagnostics = (src / 'NetworkDiagnosticsPage.kt').read_text()
        navigation = (src / 'MainActivity.kt').read_text()
        for title in ('Native network capabilities', 'Parallel link calibration'):
            self.assertNotIn(title, shizuku)
            self.assertIn(title, diagnostics)
        self.assertNotIn('ParallelLinkProbe.run', shizuku)
        self.assertIn('ParallelLinkProbe.run', diagnostics)
        self.assertIn('page="Network diagnostics"', navigation)
        self.assertIn('"Network diagnostics"->NetworkDiagnosticsPage(permission,busy)', navigation)
        self.assertIn('if(page=="Settings")"Home" else "Settings"', navigation)

    def test_local_rust_engine_no_external_sdk_or_vpn(self):
        src = ROOT / 'app/src/main'
        self.assertNotIn('BIND_VPN_SERVICE', (src / 'AndroidManifest.xml').read_text())
        build = (ROOT / 'app/build.gradle.kts').read_text()
        manifest = (src / 'AndroidManifest.xml').read_text()
        for unwanted in ('EmbeddedRelayService', 'BondingLabService', 'ACCESS_LOCAL_NETWORK', 'android.hardware.camera'):
            self.assertNotIn(unwanted, manifest)
        for unwanted in ('mqvpn', 'zxing'):
            self.assertNotIn(unwanted, build)
        navigation = (src / 'java/dev/n2k02/nshield/MainActivity.kt').read_text()
        for unwanted in ('Bonding lab', 'Relay server', 'VpnService', 'RelayLaunch'):
            self.assertNotIn(unwanted, navigation)
        native = (ROOT / 'native/Cargo.toml').read_text()
        for unwanted in ('noq', 'rustls', 'smoltcp', 'rcgen', 'quic-lab'):
            self.assertNotIn(unwanted, native)
        self.assertFalse((ROOT / 'native/src/bin/nshield-relay.rs').exists())
        self.assertFalse((ROOT / 'quic-lab/Cargo.toml').exists())
        self.assertFalse((ROOT / 'relay/Cargo.toml').exists())
        engine = (ROOT / 'native/src/local_engine.rs').read_text()
        self.assertIn('sync_channel(8)', engine)
        self.assertNotIn('TcpListener', engine)
        service = (src / 'java/dev/n2k02/nshield/NativeRoutingService.kt').read_text()
        self.assertIn('NativeCore.startPlanningWorker()', service)
        self.assertIn('NativeCore.stopPlanningWorker()', service)
        self.assertIn('NativeCore.observePlanningWorker(', service)

    def test_signed_release_completes_and_verifies_asset(self):
        build = (ROOT / '.github/workflows/build.yml').read_text()
        self.assertIn('cancel-in-progress: false', build)
        self.assertIn('testDebugUnitTest lintDebug', build)
        self.assertIn('verify-apk.py --published', build)
        self.assertIn('Check signed APK contents and metadata', build)

    def test_both_channels_keep_real_version_metadata(self):
        workflows = [p.read_text() for p in (ROOT / '.github/workflows').glob('*.yml')]
        publishers = [t for t in workflows if '--notes-file release-notes.md' in t or 'body_path: release-notes.md' in t]
        self.assertTrue(publishers)
        for t in publishers:
            self.assertIn('Version code:', t)
            self.assertIn('--prerelease', t)
            self.assertIn('--latest=false', t)
            self.assertRegex(t, r'(make_latest: true|--latest[)\s])')

if __name__ == '__main__':
    unittest.main()
