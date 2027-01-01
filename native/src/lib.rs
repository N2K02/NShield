#![deny(unsafe_op_in_unsafe_fn)]
mod distribution;
mod adaptive;
mod calibration;
mod local_engine;
mod live_allocation;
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
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_startPlanningWorker(_:JNIEnv,_:JClass)->jni::sys::jboolean{local_engine::start() as u8}
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_stopPlanningWorker(_:JNIEnv,_:JClass){local_engine::stop();}
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_observePlanningWorker(_:JNIEnv,_:JClass,w:i64,m:i64,now:i64,elapsed:i64,wr:i64,wt:i64,mr:i64,mt:i64){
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

#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_liveMove(env:JNIEnv,_:JClass,
    uids:jni::objects::JIntArray,down:jni::objects::JLongArray,up:jni::objects::JLongArray,
    current:jni::objects::JIntArray,locked:jni::objects::JIntArray,wd:i32,wu:i32,md:i32,mu:i32)->i32{
    fn ints(e:&JNIEnv,a:&jni::objects::JIntArray)->Option<Vec<i32>>{
        let n=e.get_array_length(a).ok()?;if !(0..=10000).contains(&n){return None}
        let mut v=vec![0;n as usize];e.get_int_array_region(a,0,&mut v).ok()?;Some(v)
    }
    let Some(ids)=ints(&env,&uids)else{return 0};
    let Some(mobile)=ints(&env,&current)else{return 0};
    let Some(protected)=ints(&env,&locked)else{return 0};
    let n=ids.len();if env.get_array_length(&down).ok()!=Some(n as i32)||env.get_array_length(&up).ok()!=Some(n as i32){return 0}
    let mut rx=vec![0i64;n];let mut tx=vec![0i64;n];
    if env.get_long_array_region(&down,0,&mut rx).is_err()||env.get_long_array_region(&up,0,&mut tx).is_err(){return 0}
    local_engine::plan(local_engine::Plan::Live(ids,rx,tx,mobile,protected,[wd.max(0)as u32,wu.max(0)as u32,md.max(0)as u32,mu.max(0)as u32]))
        .and_then(|v|v.first().copied()).unwrap_or(0)
}
