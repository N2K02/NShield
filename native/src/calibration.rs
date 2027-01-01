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
