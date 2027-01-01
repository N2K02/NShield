//! Rustls client-auth signing via an AndroidKeyStore-backed Java object.
//! The private key never crosses JNI; only the public chain and signatures do.
use jni::{JavaVM,objects::{GlobalRef,JObject,JValue,JByteArray}};
use rustls::{ClientConfig,RootCertStore,SignatureScheme,SignatureAlgorithm,Error,
    client::ResolvesClientCert,sign::{CertifiedKey,Signer,SigningKey},pki_types::CertificateDer};
use std::{sync::Arc,fmt};
struct Key{vm:JavaVM,signer:GlobalRef}
impl fmt::Debug for Key{fn fmt(&self,f:&mut fmt::Formatter<'_>)->fmt::Result{f.write_str("AndroidKeyStore ECDSA signer")}}
#[derive(Debug)]
struct AndroidKey(Arc<Key>);
#[derive(Debug)]
struct AndroidSigner(Arc<Key>);
impl SigningKey for AndroidKey{
    fn choose_scheme(&self,offered:&[SignatureScheme])->Option<Box<dyn Signer>>{
        offered.contains(&SignatureScheme::ECDSA_NISTP256_SHA256).then(||Box::new(AndroidSigner(self.0.clone())) as Box<dyn Signer>)
    }
    fn algorithm(&self)->SignatureAlgorithm{SignatureAlgorithm::ECDSA}
}
impl Signer for AndroidSigner{
    fn scheme(&self)->SignatureScheme{SignatureScheme::ECDSA_NISTP256_SHA256}
    fn sign(&self,message:&[u8])->Result<Vec<u8>,Error>{
        let failed=||Error::General("AndroidKeyStore signing failed".into());
        if message.len()>65536{return Err(failed())}
        let mut env=self.0.vm.attach_current_thread().map_err(|_|failed())?;
        let result=(||{
            let input=JObject::from(env.byte_array_from_slice(message).ok()?);
            let value=env.call_method(self.0.signer.as_obj(),"sign","([B)[B",&[JValue::Object(&input)]).ok()?.l().ok()?;
            if value.is_null(){return None}
            env.convert_byte_array(JByteArray::from(value)).ok()
        })();
        if env.exception_check().unwrap_or(true){let _=env.exception_clear();return Err(failed())}
        result.filter(|sig|!sig.is_empty()&&sig.len()<=80).ok_or_else(failed)
    }
}
#[derive(Debug)]
struct Identity(Arc<CertifiedKey>);
impl ResolvesClientCert for Identity{
    fn resolve(&self,_hints:&[&[u8]],schemes:&[SignatureScheme])->Option<Arc<CertifiedKey>>{
        schemes.contains(&SignatureScheme::ECDSA_NISTP256_SHA256).then(||self.0.clone())
    }
    fn has_certs(&self)->bool{true}
}
pub fn config(vm:JavaVM,signer:GlobalRef,leaf:Vec<u8>,ca:Vec<u8>)->Result<ClientConfig,Error>{
    if leaf.is_empty()||ca.is_empty()||leaf.len()>16384||ca.len()>16384{return Err(Error::General("invalid pairing certificates".into()))}
    let _=rustls::crypto::ring::default_provider().install_default();
    let ca=CertificateDer::from(ca);
    let mut roots=RootCertStore::empty();roots.add(ca.clone())?;
    let key=Arc::new(AndroidKey(Arc::new(Key{vm,signer})));
    let cert=Arc::new(CertifiedKey::new(vec![CertificateDer::from(leaf),ca],key));
    Ok(ClientConfig::builder().with_root_certificates(roots).with_client_cert_resolver(Arc::new(Identity(cert))))
}
