//! Self-hosted, single-device lab relay. No hosted dependencies or external TLS
//! terminator. Reuses the native Android packet plane. Linux only.
#[path="../../native/src/bonding.rs"]
mod bonding;
use base64::{Engine as _, engine::general_purpose::STANDARD};
use rcgen::{CertificateParams, BasicConstraints, IsCa, KeyPair, KeyUsagePurpose, ExtendedKeyUsagePurpose};
use rustls::{RootCertStore, ServerConfig, pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer}, server::WebPkiClientVerifier};
use std::{error::Error, fs::{self, File, OpenOptions, DirBuilder}, io::{self, Write}, os::{fd::AsRawFd, unix::{fs::{DirBuilderExt, OpenOptionsExt, PermissionsExt}, net::UnixStream}}, path::Path, sync::Arc, time::Duration};
use tokio::{net::{TcpListener, UnixStream as AsyncUnix}, time::timeout};
use tokio_rustls::{TlsAcceptor, server::TlsStream};
type Result<T> = std::result::Result<T, Box<dyn Error + Send + Sync>>;
const WIFI: u16=8443;
const MOBILE: u16=8444;
fn valid_host(host:&str)->bool{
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
fn initialize(dir:&Path,host:&str)->Result<()>{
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
fn configuration(dir:&Path)->Result<(Arc<ServerConfig>,Vec<u8>)>{
    if fs::metadata(dir)?.permissions().mode()&0o077!=0{return Err("identity directory must be private (0700)".into())}
    let ca=CertificateDer::from(fs::read(dir.join("ca.der"))?);
    let server=CertificateDer::from(fs::read(dir.join("server.der"))?);
    let key=PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(fs::read(dir.join("server.key"))?));
    let mut roots=RootCertStore::empty();roots.add(ca.clone())?;
    let verifier=WebPkiClientVerifier::builder(Arc::new(roots)).build()?;
    let cfg=ServerConfig::builder().with_client_cert_verifier(verifier).with_single_cert(vec![server,ca],key)?;
    Ok((Arc::new(cfg),fs::read(dir.join("client.der"))?))
}
async fn accept(listener:&TcpListener,acceptor:&TlsAcceptor,client:&[u8])->Result<TlsStream<tokio::net::TcpStream>>{
    loop{
        let (socket,_)=listener.accept().await?;
        if let Ok(Ok(tls))=timeout(Duration::from_secs(10),acceptor.accept(socket)).await{
            if tls.get_ref().1.peer_certificates().and_then(|c|c.first()).is_some_and(|c|c.as_ref()==client){return Ok(tls)}
        }
        // Do not log peer addresses or unauthenticated data.
    }
}
#[repr(C,align(8))]
struct Ifreq([u8;40]);
fn tun()->Result<File>{
    let f=OpenOptions::new().read(true).write(true).custom_flags(libc::O_NONBLOCK).open("/dev/net/tun")?;
    let mut req=Ifreq([0;40]);req.0[..8].copy_from_slice(b"nshield0");
    req.0[16..18].copy_from_slice(&0x1001u16.to_ne_bytes());
    // Linux TUNSETIFF, initialized ifreq, live descriptor.
    if unsafe{libc::ioctl(f.as_raw_fd(),0x400454cau64 as libc::c_ulong,&mut req)}<0{return Err(io::Error::last_os_error().into())}
    Ok(f)
}
async fn bridge(mut tls:TlsStream<tokio::net::TcpStream>,local:UnixStream)->Result<()>{
    local.set_nonblocking(true)?;
    let mut local=AsyncUnix::from_std(local)?;
    let (mut tr,mut tw)=tokio::io::split(&mut tls);
    let (mut lr,mut lw)=local.split();
    // Any lane EOF or error closes both directions, allowing the surviving
    // lane to continue and the forwarding worker to exit if both are lost.
    tokio::select!{
        result=tokio::io::copy(&mut tr,&mut lw)=>{result?;},
        result=tokio::io::copy(&mut lr,&mut tw)=>{result?;},
    }
    Ok(())
}
async fn serve(dir:&Path)->Result<()>{
    let (cfg,client)=configuration(dir)?;
    let acceptor=TlsAcceptor::from(cfg);
    let w=TcpListener::bind(("0.0.0.0",WIFI)).await?;
    let m=TcpListener::bind(("0.0.0.0",MOBILE)).await?;
    eprintln!("nShield relay ready; authenticated client only, ports {WIFI}/{MOBILE}");
    loop{
        // One paired identity, one simultaneous session. A half-open session
        // expires so it cannot indefinitely occupy the other lane.
        let pair=timeout(Duration::from_secs(120),async{
            tokio::try_join!(accept(&w,&acceptor,&client),accept(&m,&acceptor,&client))
        }).await;
        let (wifi,mobile)=match pair{Ok(Ok(p))=>p,Ok(Err(e))=>return Err(e),Err(_)=>continue};
        let file=tun()?;
        let (a,aa)=UnixStream::pair()?;let(b,bb)=UnixStream::pair()?;
        let wa=tokio::spawn(bridge(wifi,aa));let ma=tokio::spawn(bridge(mobile,bb));
        let worker=tokio::task::spawn_blocking(move||bonding::forward(file,[a,b],[1,1]));
        let result=worker.await;
        wa.abort();ma.abort();let _=wa.await;let _=ma.await;
        result?;
        eprintln!("nShield session ended; ready for a new pair of lanes");
    }
}
#[tokio::main]
async fn main()->Result<()>{
    let _=rustls::crypto::ring::default_provider().install_default();
    let args:Vec<_>=std::env::args().collect();
    match args.as_slice(){
        [_,cmd,dir,host] if cmd=="init"=>{initialize(Path::new(dir),host)?;println!("Created secret android.nshield-pairing.json. Transfer privately, import once, delete the file.");Ok(())},
        [_,cmd,dir] if cmd=="serve"=>serve(Path::new(dir)).await,
        _=>Err("usage: nshield-selfhost init NEW_DIRECTORY REACHABLE_IPV4_OR_DNS | serve DIRECTORY".into())
    }
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn address_validation(){
        for h in ["192.0.2.1","relay.example.org"]{assert!(valid_host(h))}
        for h in ["127.0.0.1","0.0.0.0","10.77.0.1","192.00.2.1","http://relay.example.org","-a.org"]{assert!(!valid_host(h))}
    }
    #[test]
    fn generates_private_credentials(){
        let _=rustls::crypto::ring::default_provider().install_default();
        let dir=std::env::temp_dir().join(format!("nshield-test-{}-{:?}",std::process::id(),std::thread::current().id()));
        initialize(&dir,"192.0.2.1").unwrap();
        assert_eq!(fs::metadata(&dir).unwrap().permissions().mode()&0o777,0o700);
        assert_eq!(fs::metadata(dir.join("android.nshield-pairing.json")).unwrap().permissions().mode()&0o777,0o600);
        configuration(&dir).unwrap();
        assert!(initialize(&dir,"192.0.2.1").is_err());
        fs::remove_dir_all(dir).unwrap();
    }
    #[tokio::test]
    async fn generated_identity_authenticates_and_wrong_identity_is_rejected(){
        use rustls::{ClientConfig,pki_types::ServerName};
        use tokio::net::TcpStream;
        use tokio_rustls::TlsConnector;
        let _=rustls::crypto::ring::default_provider().install_default();
        let dir=std::env::temp_dir().join(format!("nshield-tls-test-{}-{:?}",std::process::id(),std::thread::current().id()));
        initialize(&dir,"192.0.2.1").unwrap();
        let (cfg,expected)=configuration(&dir).unwrap();
        let profile:serde_json::Value=serde_json::from_slice(&fs::read(dir.join("android.nshield-pairing.json")).unwrap()).unwrap();
        let ca=CertificateDer::from(STANDARD.decode(profile["ca"].as_str().unwrap()).unwrap());
        let cert=CertificateDer::from(STANDARD.decode(profile["client_cert"].as_str().unwrap()).unwrap());
        let key=PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(STANDARD.decode(profile["client_key"].as_str().unwrap()).unwrap()));
        let mut roots=RootCertStore::empty();roots.add(ca.clone()).unwrap();
        let client=ClientConfig::builder().with_root_certificates(roots.clone()).with_client_auth_cert(vec![cert,ca],key).unwrap();
        let listener=TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr=listener.local_addr().unwrap();
        let acceptor=TlsAcceptor::from(cfg.clone());
        let server=tokio::spawn(async move{
            let(s,_)=listener.accept().await.unwrap();
            let tls=acceptor.accept(s).await.unwrap();
            assert_eq!(tls.get_ref().1.peer_certificates().unwrap()[0].as_ref(),expected.as_slice());
        });
        let connector=TlsConnector::from(Arc::new(client));
        let stream=TcpStream::connect(addr).await.unwrap();
        let _tls=connector.connect(ServerName::try_from("192.0.2.1").unwrap(),stream).await.unwrap();
        timeout(Duration::from_secs(5),server).await.unwrap().unwrap();
        let listener=TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr=listener.local_addr().unwrap();
        let acceptor=TlsAcceptor::from(cfg);
        let server=tokio::spawn(async move{
            let(s,_)=listener.accept().await.unwrap();
            assert!(acceptor.accept(s).await.is_err());
        });
        let anonymous=ClientConfig::builder().with_root_certificates(roots).with_no_client_auth();
        let connector=TlsConnector::from(Arc::new(anonymous));
        let stream=TcpStream::connect(addr).await.unwrap();
        let _result=connector.connect(ServerName::try_from("192.0.2.1").unwrap(),stream).await;
        timeout(Duration::from_secs(5),server).await.unwrap().unwrap();
        fs::remove_dir_all(dir).unwrap();
    }

}
