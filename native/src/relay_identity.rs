//! Shared credential generator and TLS server trust configuration.
use base64::{Engine as _, engine::general_purpose::STANDARD};
use rcgen::{CertificateParams, BasicConstraints, IsCa, KeyPair, KeyUsagePurpose, ExtendedKeyUsagePurpose};
use rustls::{RootCertStore, ServerConfig, pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer}, server::WebPkiClientVerifier};
use std::{error::Error, fs::{self, OpenOptions, DirBuilder}, io::Write, os::unix::fs::{DirBuilderExt, OpenOptionsExt, PermissionsExt}, path::Path, sync::Arc};
type Result<T> = std::result::Result<T, Box<dyn Error + Send + Sync>>;
pub(crate) fn valid_host(host:&str)->bool{
    if let Ok(ip)=host.parse::<std::net::Ipv4Addr>(){
        return !ip.is_unspecified()&&!ip.is_loopback()&&!ip.is_multicast()&&!ip.is_link_local()
            &&ip.octets()[0]!=0&&ip.octets()[0]<224&&host!="10.77.0.1"&&host!="10.77.0.2";
    }
    let labels:Vec<_>=host.split('.').collect();
    host.len()<=253&&labels.len()>=2&&labels.last().is_some_and(|s|s.bytes().any(|b|b.is_ascii_alphabetic()))
        &&labels.iter().all(|s|!s.is_empty()&&s.len()<=63&&s.as_bytes()[0].is_ascii_alphanumeric()
        &&s.as_bytes()[s.len()-1].is_ascii_alphanumeric()&&s.bytes().all(|b|b.is_ascii_alphanumeric()||b==b'-'))
}
fn secret(path:&Path,bytes:&[u8])->Result<()>{
    let mut f=OpenOptions::new().write(true).create_new(true).mode(0o600).open(path)?;
    f.write_all(bytes)?;f.sync_all()?;Ok(())
}
fn params(names:Vec<String>)->Result<CertificateParams>{
    let mut p=CertificateParams::new(names)?;
    let now=time::OffsetDateTime::now_utc();
    p.not_before=now-time::Duration::minutes(10);
    p.not_after=now+time::Duration::days(365);
    Ok(p)
}
pub(crate) fn initialize(dir:&Path,host:&str)->Result<()>{
    let host=host.to_ascii_lowercase();
    if !valid_host(&host){return Err("provide a reachable IPv4 address or DNS name".into())}
    DirBuilder::new().mode(0o700).create(dir)?;
    let ca_key=KeyPair::generate()?;
    let mut ca_p=params(vec![])?;
    ca_p.is_ca=IsCa::Ca(BasicConstraints::Constrained(0));
    ca_p.key_usages=vec![KeyUsagePurpose::KeyCertSign,KeyUsagePurpose::CrlSign,KeyUsagePurpose::DigitalSignature];
    ca_p.distinguished_name.push(rcgen::DnType::CommonName,"nShield private relay CA");
    let ca=ca_p.self_signed(&ca_key)?;
    let server_key=KeyPair::generate()?;
    let mut server_p=params(vec![host.clone()])?;
    server_p.extended_key_usages=vec![ExtendedKeyUsagePurpose::ServerAuth];
    server_p.key_usages=vec![KeyUsagePurpose::DigitalSignature];
    let server=server_p.signed_by(&server_key,&ca,&ca_key)?;
    let client_key=KeyPair::generate()?;
    let mut client_p=params(vec![])?;
    client_p.distinguished_name.push(rcgen::DnType::CommonName,"nShield paired Android");
    client_p.extended_key_usages=vec![ExtendedKeyUsagePurpose::ClientAuth];
    client_p.key_usages=vec![KeyUsagePurpose::DigitalSignature];
    let client=client_p.signed_by(&client_key,&ca,&ca_key)?;
    secret(&dir.join("ca.der"),ca.der().as_ref())?;
    secret(&dir.join("server.der"),server.der().as_ref())?;
    secret(&dir.join("server.key"),&server_key.serialize_der())?;
    secret(&dir.join("client.der"),client.der().as_ref())?;
    let profile=serde_json::json!({"version":1,"host":host,"ca":STANDARD.encode(ca.der().as_ref()),
        "client_cert":STANDARD.encode(client.der().as_ref()),"client_key":STANDARD.encode(client_key.serialize_der())});
    secret(&dir.join("android.nshield-pairing.json"),&serde_json::to_vec(&profile)?)?;
    // The CA signing key is deliberately not saved. Rotate by creating a new
    // directory and re-pairing. Delete the secret pairing file after transfer.
    Ok(())
}
pub(crate) fn configuration(dir:&Path)->Result<(Arc<ServerConfig>,Vec<u8>)>{
    if fs::metadata(dir)?.permissions().mode()&0o077!=0{return Err("identity directory must be private (0700)".into())}
    let ca=CertificateDer::from(fs::read(dir.join("ca.der"))?);
    let server=CertificateDer::from(fs::read(dir.join("server.der"))?);
    let key=PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(fs::read(dir.join("server.key"))?));
    let mut roots=RootCertStore::empty();roots.add(ca.clone())?;
    let verifier=WebPkiClientVerifier::builder(Arc::new(roots)).build()?;
    let cfg=ServerConfig::builder().with_client_cert_verifier(verifier).with_single_cert(vec![server,ca],key)?;
    Ok((Arc::new(cfg),fs::read(dir.join("client.der"))?))
}
