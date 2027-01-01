#![deny(unsafe_op_in_unsafe_fn)]
mod distribution;
mod adaptive;
mod calibration;
mod local_engine;
use jni::{JNIEnv, objects::JClass};
use std::ptr::null_mut;

#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_rate(mut env: JNIEnv, _: JClass, rx:i64, tx:i64, now:i64, last_rx:i64,last_tx:i64,last_ms:i64,vpn:u8) -> jni::sys::jdoubleArray {
    use n2k02_network_core::passive::{sample,Reading};
    let r=sample(true,true,vpn!=0,true,rx,tx,now,last_rx,last_tx,last_ms);
    match r { Reading::Rate{down_bps,up_bps} => {
        if let Ok(a)=env.new_double_array(2) { if env.set_double_array_region(&a,0,&[down_bps,up_bps]).is_ok(){return a.into_raw();} }
        null_mut()
    }, _ => null_mut() }
}

#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_distribute(env:JNIEnv,_:JClass,uids:jni::objects::JIntArray,existing:jni::objects::JIntArray,wifi:i32,cell:i32)->jni::sys::jintArray {
    fn read(env:&JNIEnv,a:&jni::objects::JIntArray)->Option<Vec<i32>>{
        let n=env.get_array_length(a).ok()?;
        if !(0..=10000).contains(&n){return None;}
        let mut values=vec![0;n as usize];
        env.get_int_array_region(a,0,&mut values).ok()?;
        Some(values)
    }
    let Some(u)=read(&env,&uids)else{return null_mut()};
    let Some(e)=read(&env,&existing)else{return null_mut()};
    let Some(result)=local_engine::plan(local_engine::Plan::Count(u,e,wifi.max(0)as u32,cell.max(0)as u32))else{return null_mut()};
    let Ok(out)=env.new_int_array(result.len()as i32)else{return null_mut()};
    if env.set_int_array_region(&out,0,&result).is_err(){return null_mut();}
    out.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_distributeWeighted(env:JNIEnv,_:JClass,uids:jni::objects::JIntArray,weights:jni::objects::JLongArray,existing:jni::objects::JIntArray,wifi:i32,cell:i32)->jni::sys::jintArray{
    fn ints(e:&JNIEnv,a:&jni::objects::JIntArray)->Option<Vec<i32>>{
        let n=e.get_array_length(a).ok()?;if !(0..=10000).contains(&n){return None;}
        let mut v=vec![0;n as usize];e.get_int_array_region(a,0,&mut v).ok()?;Some(v)
    }
    let Some(ids)=ints(&env,&uids)else{return null_mut()};
    let Some(fixed)=ints(&env,&existing)else{return null_mut()};
    if env.get_array_length(&weights).ok()!=Some(ids.len() as i32){return null_mut();}
    let mut bytes=vec![0i64;ids.len()];
    if env.get_long_array_region(&weights,0,&mut bytes).is_err(){return null_mut();}
    let Some(result)=local_engine::plan(local_engine::Plan::Weighted(ids,bytes,fixed,wifi.max(0)as u32,cell.max(0)as u32))else{return null_mut()};
    let Ok(out)=env.new_int_array(result.len() as i32)else{return null_mut()};
    if env.set_int_array_region(&out,0,&result).is_err(){return null_mut();}
    out.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_feedbackWeight(_:JNIEnv,_:JClass,wifi:i64,mobile:i64,intervals:i32,wifi_weight:i32,mobile_weight:i32)->i32{
    adaptive::feedback(wifi,mobile,intervals,wifi_weight,mobile_weight)
}

#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_calibratedWeights(env:JNIEnv,_:JClass,wifi_solo:i32,mobile_solo:i32,wifi_parallel:i32,mobile_parallel:i32)->jni::sys::jintArray{
    let Some(weights)=calibration::weights(wifi_solo,mobile_solo,wifi_parallel,mobile_parallel)else{return null_mut()};
    let Ok(out)=env.new_int_array(2)else{return null_mut()};
    if env.set_int_array_region(&out,0,&weights).is_err(){return null_mut();}
    out.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_parallelPayloads(env:JNIEnv,_:JClass,wifi:i32,mobile:i32,total:i32)->jni::sys::jintArray{
    let Some(values)=calibration::payloads(wifi,mobile,total)else{return null_mut()};
    let Ok(out)=env.new_int_array(2)else{return null_mut()};
    if env.set_int_array_region(&out,0,&values).is_err(){return null_mut();}
    out.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_distributeDirectional(env:JNIEnv,_:JClass,uids:jni::objects::JIntArray,down:jni::objects::JLongArray,up:jni::objects::JLongArray,existing:jni::objects::JIntArray,wd:i32,wu:i32,md:i32,mu:i32)->jni::sys::jintArray{
    fn ints(e:&JNIEnv,a:&jni::objects::JIntArray)->Option<Vec<i32>>{
        let n=e.get_array_length(a).ok()?;if !(0..=10000).contains(&n){return None;}
        let mut v=vec![0;n as usize];e.get_int_array_region(a,0,&mut v).ok()?;Some(v)
    }
    let Some(ids)=ints(&env,&uids)else{return null_mut()};
    let Some(fixed)=ints(&env,&existing)else{return null_mut()};
    let n=ids.len();if env.get_array_length(&down).ok()!=Some(n as i32)||env.get_array_length(&up).ok()!=Some(n as i32){return null_mut();}
    let mut rx=vec![0i64;n];let mut tx=vec![0i64;n];
    if env.get_long_array_region(&down,0,&mut rx).is_err()||env.get_long_array_region(&up,0,&mut tx).is_err(){return null_mut();}
    let Some(result)=local_engine::plan(local_engine::Plan::Directional(ids,rx,tx,fixed,[wd.max(0) as u32,wu.max(0) as u32,md.max(0) as u32,mu.max(0) as u32]))else{return null_mut()};
    let Ok(out)=env.new_int_array(result.len() as i32)else{return null_mut()};
    if env.set_int_array_region(&out,0,&result).is_err(){return null_mut();}
    out.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_startLocalServer(_:JNIEnv,_:JClass)->jni::sys::jboolean{local_engine::start() as u8}
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_stopLocalServer(_:JNIEnv,_:JClass){local_engine::stop();}
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_observeLocalServer(_:JNIEnv,_:JClass,w:i64,m:i64,now:i64,elapsed:i64,wr:i64,wt:i64,mr:i64,mt:i64){
    local_engine::observe([w,m],now,elapsed,[wr,wt,mr,mt]);
}
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_localWeights(env:JNIEnv,_:JClass,w:i64,m:i64,now:i64,wd:i32,wu:i32,md:i32,mu:i32)->jni::sys::jintArray{
    let base=[wd.max(0)as u32,wu.max(0)as u32,md.max(0)as u32,mu.max(0)as u32];
    let result=local_engine::weights([w,m],now,base).map(|n|n.min(i32::MAX as u32)as i32);
    let Ok(out)=env.new_int_array(4)else{return null_mut()};
    if env.set_int_array_region(&out,0,&result).is_err(){return null_mut();}
    out.into_raw()
}


// Non-invasive native socket-binding capability probe. No destination is
// contacted and no process-wide or per-UID routing state is changed.
#[cfg(target_os = "android")]
#[link(name = "android")]
extern "C" {
    fn android_setsocknetwork(network: u64, fd: i32) -> i32;
}
fn socket_binding_probe(network: i64) -> i32 {
    if network == 0 { return -2; }
    #[cfg(target_os = "android")]
    {
        use std::{net::UdpSocket, os::fd::AsRawFd};
        let socket = match UdpSocket::bind("0.0.0.0:0") {
            Ok(socket) => socket,
            Err(e) => return e.raw_os_error().unwrap_or(-3),
        };
        // SAFETY: socket is valid and unconnected, remains owned here, and the
        // signed Java Network handle is converted to its native u64 bit pattern.
        if unsafe { android_setsocknetwork(network as u64, socket.as_raw_fd()) } == 0 {
            0
        } else {
            std::io::Error::last_os_error().raw_os_error().unwrap_or(-3)
        }
    }
    #[cfg(not(target_os = "android"))]
    { -1 }
}
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_probeSocketBinding(_: JNIEnv, _: JClass, network: i64) -> i32 {
    socket_binding_probe(network)
}
#[cfg(test)]
mod binding_tests {
    #[test]
    fn rejects_unspecified_network() { assert_eq!(super::socket_binding_probe(0), -2); }
    #[cfg(not(target_os = "android"))]
    #[test]
    fn host_does_not_claim_android_binding() { assert_eq!(super::socket_binding_probe(1), -1); }
}


#[cfg(any(target_os = "android", target_os = "linux"))]
mod bonding;

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_runBonding(
    _: JNIEnv, _: JClass, tun: i32, wifi: i32, mobile: i32, ww: i32, mw: i32,
) -> i32 {
    use std::{fs::File, os::fd::{BorrowedFd, OwnedFd}, os::unix::net::UnixStream};
    if tun < 0 || wifi < 0 || mobile < 0 || tun == wifi || tun == mobile || wifi == mobile || ww <= 0 || mw <= 0 {
        return -2;
    }
    // Java holds its descriptor owners until this synchronous invocation returns.
    // Duplicate rather than take ownership, so all Rust error paths close safely.
    fn duplicate(fd: i32) -> std::io::Result<OwnedFd> {
        // SAFETY: this internal JNI entry requires live owned Java descriptors.
        unsafe { BorrowedFd::borrow_raw(fd) }.try_clone_to_owned()
    }
    let Ok(tun) = duplicate(tun) else { return -3; };
    let Ok(wifi) = duplicate(wifi) else { return -3; };
    let Ok(mobile) = duplicate(mobile) else { return -3; };
    match bonding::forward(File::from(tun), [UnixStream::from(wifi), UnixStream::from(mobile)], [ww as u32, mw as u32]) {
        Ok(()) => 0,
        Err(_) => -4,
    }
}

#[cfg(any(target_os = "android", target_os = "linux"))]
mod relay_identity;
#[cfg(any(target_os = "android", target_os = "linux"))]
mod embedded_relay;

#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_reserveEmbeddedRelay(_: JNIEnv, _: JClass)->i64 {
    #[cfg(any(target_os="android",target_os="linux"))]
    { embedded_relay::reserve() }
    #[cfg(not(any(target_os="android",target_os="linux")))]
    { 0 }
}
#[cfg(any(target_os="android",target_os="linux"))]
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_runEmbeddedRelay(mut env:JNIEnv,_:JClass,id:i64,dir:jni::objects::JString,host:jni::objects::JString)->i32{
    let result=(||{
        let dir:String=env.get_string(&dir).ok()?.into();
        let host:String=env.get_string(&host).ok()?.into();
        Some(embedded_relay::run(id,std::path::Path::new(&dir),&host).is_ok())
    })();
    embedded_relay::release(id);
    if result==Some(true){0}else{-1}
}
#[cfg(any(target_os="android",target_os="linux"))]
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_stopEmbeddedRelay(_:JNIEnv,_:JClass,id:i64){embedded_relay::stop(id)}
#[cfg(any(target_os="android",target_os="linux"))]
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_embeddedRelayStatus(_:JNIEnv,_:JClass,id:i64)->i32{embedded_relay::status(id)}

#[cfg(any(target_os="android",target_os="linux"))]
mod internet_egress;

#[cfg(any(target_os="android",target_os="linux"))]
mod quic_transport;

#[cfg(target_os="android")]
mod android_quic_signer;
#[cfg(target_os="android")]
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_reserveQuic(_:JNIEnv,_:JClass)->i64{quic_transport::reserve()}
#[cfg(target_os="android")]
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_quicStatus(_:JNIEnv,_:JClass,id:i64)->i32{quic_transport::status(id)}
#[cfg(target_os="android")]
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_stopQuic(_:JNIEnv,_:JClass,id:i64){quic_transport::stop(id)}
#[cfg(target_os="android")]
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_releaseQuic(_:JNIEnv,_:JClass,id:i64){quic_transport::release(id)}
#[cfg(target_os="android")]
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_attachQuicTun(_:JNIEnv,_:JClass,id:i64,fd:i32)->jni::sys::jboolean{
    use std::os::fd::BorrowedFd;
    if fd<0{return 0}
    // Java retains ownership until this call returns.
    let Ok(owned)=unsafe{BorrowedFd::borrow_raw(fd)}.try_clone_to_owned()else{return 0};
    if quic_transport::attach(id,std::fs::File::from(owned)){1}else{0}
}
#[cfg(target_os="android")]
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_runQuic(
    mut env:JNIEnv,_:JClass,id:i64,wifi:i32,mobile:i32,host:jni::objects::JString,address:jni::objects::JString,
    leaf:jni::objects::JByteArray,ca:jni::objects::JByteArray,signer:jni::objects::JObject,
)->i32{
    use std::{net::{UdpSocket,Ipv4Addr,SocketAddrV4},os::fd::{BorrowedFd,OwnedFd}};
    let result=(||{
        if wifi<0||mobile<0||wifi==mobile{return None}
        fn dup(fd:i32)->Option<OwnedFd>{unsafe{BorrowedFd::borrow_raw(fd)}.try_clone_to_owned().ok()}
        let wifi=UdpSocket::from(dup(wifi)?);let mobile=UdpSocket::from(dup(mobile)?);
        let host:String=env.get_string(&host).ok()?.into();
        let address:String=env.get_string(&address).ok()?.into();
        let address=address.parse::<Ipv4Addr>().ok()?;
        let leaf=env.convert_byte_array(leaf).ok()?;let ca=env.convert_byte_array(ca).ok()?;
        let tls=android_quic_signer::config(env.get_java_vm().ok()?,env.new_global_ref(signer).ok()?,leaf,ca).ok()?;
        Some(quic_transport::run_client(id,[wifi,mobile],SocketAddrV4::new(address,quic_transport::PORT).into(),host,tls).is_ok())
    })();
    quic_transport::release(id);
    if result==Some(true){0}else{-1}
}

#[cfg(target_os="android")]
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_quicTraffic(env:JNIEnv,_:JClass,id:i64)->jni::sys::jlongArray{
    let Some(bytes)=quic_transport::traffic(id)else{return std::ptr::null_mut()};
    let Ok(array)=env.new_long_array(4)else{return std::ptr::null_mut()};
    let values=bytes.map(|v|v.min(i64::MAX as u64)as i64);
    if env.set_long_array_region(&array,0,&values).is_err(){return std::ptr::null_mut()}
    array.into_raw()
}

#[cfg(any(target_os="android",target_os="linux"))]
mod udp_fec;

#[cfg(target_os="android")]
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_replaceQuicSocket(_:JNIEnv,_:JClass,id:i64,lane:i32,fd:i32)->jni::sys::jboolean{
    use std::{net::UdpSocket,os::fd::BorrowedFd};
    if fd<0||!(0..2).contains(&lane){return 0}
    // The Java owner remains live during this synchronous call.
    let Ok(owned)=unsafe{BorrowedFd::borrow_raw(fd)}.try_clone_to_owned()else{return 0};
    if quic_transport::replace_socket(id,lane as usize,UdpSocket::from(owned)){1}else{0}
}
