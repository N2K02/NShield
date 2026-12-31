//! IPv4/IPv6 UDP DNS only. Deliberately rejects fragments, IPv6 extensions and other protocols.
use crate::dns;
pub struct Packet<'a>{src:&'a[u8],dst:&'a[u8],port:u16,pub payload:&'a[u8],v6:bool}
const V4:[u8;4]=[10,111,0,53];
const V6:[u8;16]=[0xfd,0x11,0x11,0,0,0,0,0,0,0,0,0,0,0,0,0x53];
fn u16at(p:&[u8],i:usize)->Option<u16>{Some(u16::from_be_bytes([*p.get(i)?,*p.get(i+1)?]))}
pub fn parse(p:&[u8])->Option<Packet<'_>>{
    let (off,src,dst,v6)=match p.first()?>>4{
        4=>{let h=(p[0]&15)as usize*4;if h<20||p.len()<h+8||p[9]!=17||u16at(p,2)? as usize!=p.len()||u16at(p,6)?&0x3fff!=0{return None;}(h,&p[12..16],&p[16..20],false)},
        6=>{if p.len()<48||p[6]!=17||u16at(p,4)? as usize+40!=p.len(){return None;}(40,&p[8..24],&p[24..40],true)},
        _=>return None
    };
    if (!v6&&dst!=V4)||(v6&&dst!=V6)||u16at(p,off+2)?!=53||u16at(p,off+4)? as usize!=p.len()-off{return None;}
    let port=u16at(p,off)?;let payload=&p[off+8..];if port==0||!dns::valid_query(payload){return None;}
    Some(Packet{src,dst,port,payload,v6})
}
fn sum(parts:&[&[u8]])->u16{
    let mut s=0u32;for p in parts{for c in p.chunks(2){s+=u16::from_be_bytes([c[0],*c.get(1).unwrap_or(&0)])as u32;}}
    while s>>16!=0{s=(s&0xffff)+(s>>16);}!(s as u16)
}
pub fn reply(p:&Packet,body:&[u8])->Option<Vec<u8>>{
    let h=if p.v6{40}else{20};let ulen=8+body.len();let total=h+ulen;
    if total>1500{return None;}
    let mut out=vec![0;total];
    if p.v6{out[0]=0x60;out[4..6].copy_from_slice(&(ulen as u16).to_be_bytes());out[6]=17;out[7]=64;out[8..24].copy_from_slice(p.dst);out[24..40].copy_from_slice(p.src);}
    else{out[0]=0x45;out[2..4].copy_from_slice(&(total as u16).to_be_bytes());out[8]=64;out[9]=17;out[12..16].copy_from_slice(p.dst);out[16..20].copy_from_slice(p.src);let c=sum(&[&out[..20]]);out[10..12].copy_from_slice(&c.to_be_bytes());}
    out[h..h+2].copy_from_slice(&53u16.to_be_bytes());out[h+2..h+4].copy_from_slice(&p.port.to_be_bytes());out[h+4..h+6].copy_from_slice(&(ulen as u16).to_be_bytes());out[h+8..].copy_from_slice(body);
    let proto=[0,17];let len=(ulen as u16).to_be_bytes();let c=sum(&[p.dst,p.src,&proto,&len,&out[h..]]);out[h+6..h+8].copy_from_slice(&(if c==0{65535}else{c}).to_be_bytes());Some(out)
}
#[cfg(test)]
mod tests{
 use super::*;
 fn raw(v6:bool)->Vec<u8>{let q=[1,2,1,0,0,1,0,0,0,0,0,0,1,b'a',0,0,1,0,1];let h=if v6{40}else{20};let mut p=vec![0;h+8+q.len()];let n=p.len()as u16;if v6{p[0]=0x60;p[4..6].copy_from_slice(&(n-40).to_be_bytes());p[6]=17;p[8]=0xfd;p[23]=2;p[24..40].copy_from_slice(&V6);}else{p[0]=0x45;p[2..4].copy_from_slice(&n.to_be_bytes());p[9]=17;p[12..16].copy_from_slice(&[10,111,0,2]);p[16..20].copy_from_slice(&V4);}p[h..h+2].copy_from_slice(&5000u16.to_be_bytes());p[h+2..h+4].copy_from_slice(&53u16.to_be_bytes());p[h+4..h+6].copy_from_slice(&(8+q.len()as u16).to_be_bytes());p[h+8..].copy_from_slice(&q);p}
 #[test]fn both_families(){for v6 in [false,true]{let raw=raw(v6);let p=parse(&raw).unwrap();let a=dns::error(p.payload,3).unwrap();let r=reply(&p,&a).unwrap();assert_eq!(r.len(),raw.len());let h=if v6{40}else{20};assert_eq!(u16at(&r,h),Some(53));assert_eq!(u16at(&r,h+2),Some(5000));assert_ne!(u16at(&r,h+6),Some(0));if !v6{assert_eq!(sum(&[&r[..20]]),0);}}}
 #[test]fn malformed(){for v6 in [false,true]{let p=raw(v6);for i in 0..p.len(){assert!(parse(&p[..i]).is_none());}}let mut p=raw(false);p[6]=0x20;assert!(parse(&p).is_none());}
}
