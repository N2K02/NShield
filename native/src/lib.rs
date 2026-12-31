#![deny(unsafe_op_in_unsafe_fn)]
mod dns;
mod cache;
use std::sync::{Mutex,OnceLock};
static CACHE:OnceLock<Mutex<(i64,cache::Cache)>>=OnceLock::new();
fn cache()->&'static Mutex<(i64,cache::Cache)>{CACHE.get_or_init(||Mutex::new((0,cache::Cache::default())))}
mod packet;
pub mod policy;
mod distribution;
use jni::{JNIEnv, objects::{JByteArray,JClass,JString}, sys::jbyteArray};
use std::ptr::null_mut;

fn output(env: &mut JNIEnv, data: Option<Vec<u8>>) -> jbyteArray {
    data.and_then(|v| env.byte_array_from_slice(&v).ok()).map(|v| v.into_raw()).unwrap_or(null_mut())
}
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_query(mut env: JNIEnv, _: JClass, raw: JByteArray) -> jbyteArray {
    let data = env.convert_byte_array(raw).ok();
    let result = data.as_deref().and_then(packet::parse).map(|p| p.payload.to_vec());
    output(&mut env,result)
}
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_blocked(mut env: JNIEnv, _: JClass, raw: JByteArray, rules: JString) -> jni::sys::jboolean {
    let data=env.convert_byte_array(raw).ok();
    let rules=env.get_string(&rules).ok().map(|s| String::from(s));
    u8::from(data.as_deref().zip(rules.as_deref()).is_some_and(|(q,r)| dns::blocked(q,r)))
}
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_error(mut env: JNIEnv, _: JClass, raw: JByteArray, code: i32) -> jbyteArray {
    let result=env.convert_byte_array(raw).ok().and_then(|q| dns::error(&q,code as u8));
    output(&mut env,result)
}
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_reply(mut env: JNIEnv, _: JClass, raw: JByteArray, answer: JByteArray) -> jbyteArray {
    let a=env.convert_byte_array(raw).ok();
    let b=env.convert_byte_array(answer).ok();
    let result=a.as_deref().and_then(packet::parse).zip(b.as_deref()).and_then(|(p,a)| {
        if dns::matches(p.payload,a) { packet::reply(&p,a).or_else(||dns::truncated(p.payload).and_then(|r|packet::reply(&p,&r))) } else { None }
    });
    output(&mut env,result)
}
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
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_cacheReset(_:JNIEnv,_:JClass,session:i64){
    if let Ok(mut c)=cache().lock(){c.0=session;c.1.clear();}
}
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_cacheGet(mut env:JNIEnv,_:JClass,session:i64,q:JByteArray,now:i64)->jbyteArray{
    let q=env.convert_byte_array(q).ok();
    let data=if now>=0 { q.and_then(|q|cache().lock().ok().and_then(|mut c|if c.0==session{c.1.get(&q,now as u64)}else{None})) }else{None};
    output(&mut env,data)
}
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_cachePut(env:JNIEnv,_:JClass,session:i64,q:JByteArray,a:JByteArray,now:i64){
    if now<0{return;}
    if let (Ok(q),Ok(a),Ok(mut c))=(env.convert_byte_array(q),env.convert_byte_array(a),cache().lock()){
        if c.0==session{c.1.put(&q,&a,now as u64);}
    }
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
    let result=distribution::plan(u,&e,wifi.max(0)as u32,cell.max(0)as u32);
    let Ok(out)=env.new_int_array(result.len()as i32)else{return null_mut()};
    if env.set_int_array_region(&out,0,&result).is_err(){return null_mut();}
    out.into_raw()
}

mod flow_policy;
#[cfg(target_os="android")] mod forward;
#[cfg(target_os="android")]
#[no_mangle] pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_forwardPrepare(_:JNIEnv,_:JClass,id:i64)->u8{u8::from(forward::prepare(id))}
#[cfg(target_os="android")]
#[no_mangle] pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_forwardUpdate(_:JNIEnv,_:JClass,id:i64,w:i64,m:i64,wk:i32,mk:i32){forward::update(id,w,m,wk,mk)}
#[cfg(target_os="android")]
#[no_mangle] pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_forwardStop(_:JNIEnv,_:JClass,id:i64){forward::stop(id)}
#[cfg(target_os="android")]
#[no_mangle] pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_forwardRun(mut env:JNIEnv,_:JClass,service:jni::objects::JObject,fd:i32,id:i64)->i32{forward::start(&mut env,service,fd,id)}
#[cfg(target_os="android")]
#[no_mangle] pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_forwardStats(env:JNIEnv,_:JClass,id:i64)->jni::sys::jlongArray{
    let Ok(a)=env.new_long_array(13)else{return null_mut()};
    if env.set_long_array_region(&a,0,&forward::stats(id)).is_err(){return null_mut()} a.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_dev_n2k02_nshield_NativeCore_matchesDns(env:JNIEnv,_:JClass,q:JByteArray,a:JByteArray)->jni::sys::jboolean {
    let q=env.convert_byte_array(q).ok();
    let a=env.convert_byte_array(a).ok();
    u8::from(q.as_deref().zip(a.as_deref()).is_some_and(|(q,a)|dns::matches(q,a)))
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
    let result=distribution::plan_weighted(&ids,&bytes,&fixed,wifi.max(0)as u32,cell.max(0)as u32);
    let Ok(out)=env.new_int_array(result.len() as i32)else{return null_mut()};
    if env.set_int_array_region(&out,0,&result).is_err(){return null_mut();}
    out.into_raw()
}
