-keep class dev.n2k02.nshield.NativeCore { *; }

-keep class dev.n2k02.nshield.NetworkGrantService { public <init>(); *; }

# Native rustls calls this method by name, without exporting the private key.
-keep class dev.n2k02.nshield.NativeQuicSigner { public byte[] sign(byte[]); }
