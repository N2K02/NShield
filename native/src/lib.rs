#![deny(unsafe_op_in_unsafe_fn)]
mod dns;
mod packet;
pub mod policy;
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
        if dns::matches(p.payload,a) { packet::reply(&p,a) } else { None }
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
