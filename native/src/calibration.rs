//! Conservative planning capacities from a bounded, network-bound measurement.
pub fn weights(wifi_solo:i32,mobile_solo:i32,wifi_parallel:i32,mobile_parallel:i32)->Option<[i32;2]>{
    let all=[wifi_solo,mobile_solo,wifi_parallel,mobile_parallel];
    if all.iter().any(|&v|!(1..=10_000_000).contains(&v)){return None;}
    // Avoid assuming an isolated burst is sustainable under concurrent load.
    Some([wifi_solo.min(wifi_parallel),mobile_solo.min(mobile_parallel)])
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn conservative_parallel(){assert_eq!(weights(100_000,30_000,80_000,25_000),Some([80_000,25_000]));}
    #[test]fn rejects_invalid(){assert_eq!(weights(0,10,20,30),None);assert_eq!(weights(100,10,20,i32::MAX),None);}
    #[test]fn no_fixed_split(){assert_eq!(weights(30,90,40,70),Some([30,70]));}
}

// Schedule a fixed test payload in proportion to solo goodput, so faster links
// do not sit idle waiting for a slower link to finish an equal-sized download.
pub fn payloads(wifi:i32,mobile:i32,total:i32)->Option<[i32;2]>{
    if wifi<=0||mobile<=0||total<524288||total>16*1024*1024{return None;}
    let sum=wifi as i64+mobile as i64;
    let w=((total as i64*wifi as i64+sum/2)/sum).clamp(262144,total as i64-262144) as i32;
    Some([w,total-w])
}
#[cfg(test)]
mod payload_tests{
    use super::*;
    #[test]fn uneven_links(){let p=payloads(100000,20500,4194304).unwrap();assert_eq!(p[0]+p[1],4194304);assert!((p[0] as f64/4194304.0-100.0/120.5).abs()<0.001);}
    #[test]fn extreme_and_invalid(){assert_eq!(payloads(i32::MAX,1,4194304),Some([3932160,262144]));assert_eq!(payloads(1,1,4194304),Some([2097152,2097152]));assert_eq!(payloads(0,1,4194304),None);}
}
