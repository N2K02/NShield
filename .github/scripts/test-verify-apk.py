import importlib.util
import tempfile
import unittest
import zipfile
from pathlib import Path

spec = importlib.util.spec_from_file_location("verify", Path(__file__).with_name("verify-apk.py"))
v = importlib.util.module_from_spec(spec)
spec.loader.exec_module(v)

class ReleaseVerification(unittest.TestCase):
    def test_apk_and_release(self):
        with tempfile.TemporaryDirectory() as tmp:
            apk = Path(tmp) / "NShield-1.0-experimental.7.apk"
            with zipfile.ZipFile(apk, "w") as z:
                z.writestr("AndroidManifest.xml", b"manifest")
                for abi in v.ABIS:
                    z.writestr(f"lib/{abi}/libnshield.so", b"native")
            v.verify_apk(apk, "package: name='dev.n2k02.nshield' versionCode='100' versionName='1.0-experimental.7'", "1.0-experimental.7", "100")
            release = {"draft":False,"prerelease":True,"body":"Version code: 100","assets":[{"name":apk.name,"state":"uploaded","size":apk.stat().st_size,"browser_download_url":"https://example.invalid/apk"}]}
            v.verify_release(apk, release, "experimental", "100")
            release["assets"] = []
            with self.assertRaises(AssertionError):
                v.verify_release(apk, release, "experimental", "100")
if __name__ == "__main__":
    unittest.main()
