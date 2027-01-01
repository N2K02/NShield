//! Shared authenticated Multipath QUIC transport and TCP byte-stream bridge.
pub mod dual_socket;
use noq::{ClientConfig,ServerConfig,TransportConfig,Connection,FourTuple,Path,PathStatus,SendStream,RecvStream};
use std::{io,net::{IpAddr,SocketAddr},sync::Arc,time::Duration};
use tokio::{io::AsyncWriteExt,net::TcpStream,time::timeout};
type Result<T>=std::result::Result<T,Box<dyn std::error::Error+Send+Sync>>;
pub const ALPN:&[u8]=b"nshield-mpquic-lab/1";

pub fn transport()->Arc<TransportConfig>{
    let mut transport=TransportConfig::default();
    transport.max_concurrent_multipath_paths(4)
        .default_path_keep_alive_interval(Some(Duration::from_secs(5)))
        .default_path_max_idle_timeout(Some(Duration::from_secs(15)))
        .max_concurrent_bidi_streams(64u32.into())
        .max_concurrent_uni_streams(0u32.into())
        .datagram_receive_buffer_size(Some(256*1024))
        .datagram_send_buffer_size(256*1024)
        .stream_receive_window((256*1024u32).into())
        .receive_window((8*1024*1024u32).into())
        .send_window(8*1024*1024);
    Arc::new(transport)
}
pub fn client_config(tls:rustls::ClientConfig)->Result<ClientConfig>{client_config_for(tls,ALPN)}
pub fn client_config_for(mut tls:rustls::ClientConfig,alpn:&[u8])->Result<ClientConfig>{
    tls.alpn_protocols=vec![alpn.to_vec()];tls.enable_early_data=false;
    let mut client=ClientConfig::new(Arc::new(noq::crypto::rustls::QuicClientConfig::try_from(tls)?));
    client.transport_config(transport());Ok(client)
}
pub fn server_config(tls:rustls::ServerConfig)->Result<ServerConfig>{server_config_for(tls,ALPN)}
pub fn server_config_for(mut tls:rustls::ServerConfig,alpn:&[u8])->Result<ServerConfig>{
    tls.alpn_protocols=vec![alpn.to_vec()];tls.max_early_data_size=0;
    let mut server=ServerConfig::with_crypto(Arc::new(noq::crypto::rustls::QuicServerConfig::try_from(tls)?));
    server.transport_config(transport());Ok(server)
}
/// A second validated path of the SAME connection, not a second QUIC session.
/// The caller must supply the address of a network actually available locally.
pub async fn add_path(connection:&Connection,remote:SocketAddr,local:IpAddr)->Result<Path>{
    if !connection.is_multipath_enabled(){return Err(io::Error::other("Multipath not negotiated").into())}
    // The peer may issue its spare connection IDs asynchronously after the
    // handshake. Retry only that transient condition, within a fixed deadline.
    timeout(Duration::from_secs(10),async{
        loop{
            match connection.open_path(FourTuple::new(remote,Some(local)),PathStatus::Available).await{
                Ok(path)=>return Ok(path),
                Err(noq::PathError::RemoteCidsExhausted)=>tokio::time::sleep(Duration::from_millis(50)).await,
                Err(err)=>return Err(Box::new(err) as Box<dyn std::error::Error+Send+Sync>),
            }
        }
    }).await?
}
/// Caller has already authenticated and authorized the flow destination.
/// Connect externally before invoking this bridge; no untrusted address or
/// arbitrary listener is accepted by this function. End-to-end app TLS is
/// forwarded as opaque bytes. Each direction closes independently.
pub async fn bridge_tcp(mut send:SendStream,mut recv:RecvStream,upstream:TcpStream)->Result<(u64,u64)>{
    let (mut read,mut write)=upstream.into_split();
    let upload=async{
        let n=tokio::io::copy(&mut recv,&mut write).await?;
        write.shutdown().await?;
        Ok::<u64,io::Error>(n)
    };
    let download=async{
        let n=tokio::io::copy(&mut read,&mut send).await?;
        send.finish().map_err(io::Error::other)?;
        Ok::<u64,io::Error>(n)
    };
    Ok(tokio::try_join!(upload,download)?)
}

#[cfg(test)]
#[path="../../native/src/relay_identity.rs"]
mod relay_identity;
#[cfg(test)]
mod tests{
    use super::*;
    use base64::{Engine as _,engine::general_purpose::STANDARD};
    use rustls::{RootCertStore,pki_types::{CertificateDer,PrivateKeyDer,PrivatePkcs8KeyDer}};
    use noq::{Endpoint,PathId,StreamAffinity};
    use std::{fs,path::PathBuf};
    use tokio::{io::AsyncReadExt,net::TcpListener};

    struct Temp(PathBuf);
    impl Drop for Temp{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
    fn credentials()->(Temp,ClientConfig,ServerConfig,Vec<u8>){
        let _=rustls::crypto::ring::default_provider().install_default();
        let dir=Temp(std::env::temp_dir().join(format!("nshield-quic-{}-{:?}",std::process::id(),std::thread::current().id())));
        relay_identity::initialize(&dir.0,"relay.example.org").unwrap();
        let (server,expected)=relay_identity::configuration(&dir.0).unwrap();
        let profile:serde_json::Value=serde_json::from_slice(&fs::read(dir.0.join("android.nshield-pairing.json")).unwrap()).unwrap();
        let ca=CertificateDer::from(STANDARD.decode(profile["ca"].as_str().unwrap()).unwrap());
        let cert=CertificateDer::from(STANDARD.decode(profile["client_cert"].as_str().unwrap()).unwrap());
        let key=PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(STANDARD.decode(profile["client_key"].as_str().unwrap()).unwrap()));
        let mut roots=RootCertStore::empty();roots.add(ca.clone()).unwrap();
        let client=rustls::ClientConfig::builder().with_root_certificates(roots).with_client_auth_cert(vec![cert,ca],key).unwrap();
        (dir,client_config(client).unwrap(),server_config((*server).clone()).unwrap(),expected)
    }
    #[tokio::test(flavor="multi_thread",worker_threads=2)]
    async fn single_quic_stream_survives_path_switch_and_bridges_tcp(){
        timeout(Duration::from_secs(30),async{
            let (_dir,client_config,server_config,expected)=credentials();
            let server=Endpoint::server(server_config,"127.0.0.1:0".parse().unwrap()).unwrap();
            let remote=server.local_addr().unwrap();
            let (client,sockets)=dual_socket::replaceable_endpoint([std::net::UdpSocket::bind("127.0.0.1:0").unwrap(),std::net::UdpSocket::bind("127.0.0.2:0").unwrap()]).unwrap();
            client.set_default_client_config(client_config);
            let origin=TcpListener::bind("127.0.0.1:0").await.unwrap();
            let origin_addr=origin.local_addr().unwrap();
            let origin_task=tokio::spawn(async move{
                let (mut socket,_)=origin.accept().await.unwrap();
                let mut buf=[0;4096];
                loop{
                    let n=socket.read(&mut buf).await.unwrap();
                    if n==0{break}
                    socket.write_all(&buf[..n]).await.unwrap();
                }
                socket.shutdown().await.unwrap();
            });
            let server_task=tokio::spawn(async move{
                let conn=server.accept().await.unwrap().await.unwrap();
                assert!(conn.is_multipath_enabled());
                let certs=conn.peer_identity().unwrap().downcast::<Vec<CertificateDer<'static>>>().unwrap();
                assert_eq!(certs[0].as_ref(),expected.as_slice());
                let (send,recv)=conn.accept_bi().await.unwrap();
                let upstream=TcpStream::connect(origin_addr).await.unwrap();
                let totals=bridge_tcp(send,recv,upstream).await.unwrap();
                assert_eq!(totals,(24576,24576));
                // The client is the last receiver and closes after reading.
                let _=conn.closed().await;
            });
            let conn=client.connect(remote,"relay.example.org").unwrap().await.unwrap();
            assert!(conn.is_multipath_enabled());
            let initial=conn.path(PathId::ZERO).unwrap();
            let second=add_path(&conn,remote,"127.0.0.2".parse().unwrap()).await.unwrap();
            assert_ne!(initial.id(),second.id());
            let (mut send,mut recv)=conn.open_bi().await.unwrap();
            let first=vec![0x2a;8192];let later=vec![0x5a;8192];
            // Same QUIC stream carries data on each path and remains alive
            // after closing the initial path. Explicit affinity makes the
            // test deterministic, not a claim of measured aggregate speed.
            send.set_affinity(StreamAffinity::Sticky(initial.id())).unwrap();
            send.write_all(&first).await.unwrap();
            let mut got=vec![0;8192];recv.read_exact(&mut got).await.unwrap();assert_eq!(got,first);
            send.set_affinity(StreamAffinity::Any).unwrap();
            initial.close().unwrap();
            send.set_affinity(StreamAffinity::Sticky(second.id())).unwrap();
            send.write_all(&later).await.unwrap();
            recv.read_exact(&mut got).await.unwrap();assert_eq!(got,later);
            // Simulate a new network address with a new independently bound
            // socket. The second path and original TCP/QUIC stream stay live.
            let new=sockets.replace(0,std::net::UdpSocket::bind("127.0.0.3:0").unwrap()).unwrap();
            let third=add_path(&conn,remote,new.ip()).await.unwrap();
            assert_ne!(third.id(),second.id());
            send.set_affinity(StreamAffinity::Any).unwrap();second.close().unwrap();
            send.set_affinity(StreamAffinity::Sticky(third.id())).unwrap();
            let final_bytes=vec![0x77;8192];send.write_all(&final_bytes).await.unwrap();send.finish().unwrap();
            recv.read_exact(&mut got).await.unwrap();assert_eq!(got,final_bytes);
            assert!(recv.read_to_end(1).await.unwrap().is_empty());
            conn.close(0u32.into(),b"test complete");
            server_task.await.unwrap();origin_task.await.unwrap();
        }).await.expect("multipath lab timeout");
    }
}
