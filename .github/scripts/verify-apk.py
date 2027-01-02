#!/usr/bin/env python3
"""Verify the actual signed APK and published release asset, not only a successful build."""
import hashlib
import json
from pathlib import Path
import re
import sys
import zipfile

ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")

def verify_apk(apk, badging, version, code):
    package = re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", badging, re.M)
    assert package and package.groups() == ("dev.n2k02.nshield", code, version), "APK identity/version mismatch"
    assert "android.permission.BIND_VPN_SERVICE" not in badging, "Unexpected VPN permission"
    assert "android.permission.POST_NOTIFICATIONS" not in badging, "Unexpected notification permission"
    with zipfile.ZipFile(apk) as archive:
        assert archive.testzip() is None, "Corrupt APK entry"
        for abi in ABIS:
            info = archive.getinfo(f"lib/{abi}/libnshield.so")
            assert info.file_size > 0, f"Empty native library: {abi}"
        assert archive.getinfo("AndroidManifest.xml").file_size > 0

def verify_release(apk, release, channel, code):
    assert not release["draft"] and release["prerelease"] == (channel == "experimental"), "Wrong release channel"
    assert re.search(r"^Version code:\s*" + re.escape(code) + r"\s*$", release.get("body") or "", re.M), "Missing version metadata"
    assets = [a for a in release["assets"] if a["name"] == apk.name]
    assert len(assets) == 1, "Signed APK missing from release"
    asset = assets[0]
    assert asset["state"] == "uploaded" and asset["size"] == apk.stat().st_size > 0, "Incomplete APK upload"
    if asset.get("digest"):
        with apk.open("rb") as stream:
            assert asset["digest"] == "sha256:" + hashlib.file_digest(stream, "sha256").hexdigest(), "Published APK digest mismatch"
    assert asset.get("browser_download_url"), "Download link missing"
    print(asset["browser_download_url"])

if __name__ == "__main__":
    if sys.argv[1] == "--published":
        verify_release(Path(sys.argv[2]), json.loads(Path(sys.argv[3]).read_text()), sys.argv[4], sys.argv[5])
    else:
        verify_apk(Path(sys.argv[1]), Path(sys.argv[2]).read_text(), sys.argv[3], sys.argv[4])
