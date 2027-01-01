#!/usr/bin/env python3
"""Guard the public release contract without Android builds or credentials."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]

class PublicReleaseContract(unittest.TestCase):
    def test_token_free_source(self):
        for p in (ROOT / '.github/workflows').glob('*.yml'):
            source = p.read_text()
            self.assertNotIn('secrets.ANDROID_DISTRIBUTION_TOKEN', source, str(p))
            self.assertNotIn('publish-distribution.sh', source, str(p))
        self.assertFalse((ROOT / '.github/scripts/publish-distribution.sh').exists())

    def test_runtime_uses_public_release_adapter(self):
        build = (ROOT / 'app/build.gradle.kts').read_text()
        versions = re.findall(r'dev.n2k02:updater:(\d+\.\d+\.\d+)', build)
        self.assertTrue(versions)
        self.assertTrue(all(tuple(map(int, v.split('.'))) >= (0, 1, 34) for v in versions))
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

    def test_native_engine_isolated_from_opt_in_bonding_vpn(self):
        src = ROOT / 'app/src/main'
        import xml.etree.ElementTree as ET
        manifest = ET.parse(src / 'AndroidManifest.xml').getroot()
        android = '{http://schemas.android.com/apk/res/android}'
        vpn = [s for s in manifest.findall('application/service')
               if s.get(android + 'permission') == 'android.permission.BIND_VPN_SERVICE']
        self.assertEqual(len(vpn), 1)
        self.assertEqual(vpn[0].get(android + 'name'), '.BondingLabService')
        self.assertTrue(any(m.get(android + 'name') == 'android.net.VpnService.SUPPORTS_ALWAYS_ON'
                            and m.get(android + 'value') == 'false' for m in vpn[0].findall('meta-data')))
        lab = (src / 'java/dev/n2k02/nshield/BondingLabService.kt').read_text()
        self.assertIn('.addRoute("10.77.0.1",32)', lab)
        self.assertIn('if(internet){', lab)
        self.assertIn('wifi.tls.applicationProtocol==BondingLaunch.INTERNET_ALPN&&mobile.tls.applicationProtocol==BondingLaunch.INTERNET_ALPN', lab)
        self.assertIn('builder.addRoute("0.0.0.0",0)', lab)
        self.assertIn('BondingPreferences.load(this)', lab)
        self.assertIn('SSLHandshakeException("Relay does not support IPv4 internet egress")', lab)
        self.assertIn('check(protect(raw))', lab)
        self.assertIn('network.bindSocket(raw)', lab)
        self.assertIn('endpointIdentificationAlgorithm="HTTPS"', lab)
        self.assertIn('prepare(this)!=null', lab)
        self.assertIn('network.getAllByName(config.host)', lab)
        self.assertIn('RelayDiscovery.find(this,BondingPreferences.quicCa(this,config))', lab)
        self.assertIn('connect(network,address,config.host,port,context,internet)', lab)
        self.assertIn('NativeCore.runQuic(id,wifiFd,mobileFd,config.host,remote', lab)
        self.assertIn('if(!ready||stopping)return false\n            BondingPreferences.rememberAddress', lab)
        relay = (src / 'java/dev/n2k02/nshield/EmbeddedRelayService.kt').read_text()
        self.assertIn('File(parent,"stable")', relay)
        self.assertIn('NativeCore.stopEmbeddedRelay(token)', relay)
        self.assertNotIn('mqvpn', (ROOT / 'app/build.gradle.kts').read_text())
        engine = (ROOT / 'native/src/local_engine.rs').read_text()
        self.assertIn('sync_channel(8)', engine)
        self.assertNotIn('TcpListener', engine)
        service = (src / 'java/dev/n2k02/nshield/NativeRoutingService.kt').read_text()
        self.assertIn('NativeCore.startLocalServer()', service)
        self.assertIn('NativeCore.stopLocalServer()', service)
        self.assertIn('NativeCore.observeLocalServer(', service)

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
