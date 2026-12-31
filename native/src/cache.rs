//! Bounded, conservative positive A/AAAA cache. No EDNS, negative, DNSSEC,
 //! CNAME, additional or authority records cached. Preserve exact question case
 //! and flags; rewrite only transaction ID and remaining TTL on lookup.
use std::collections::VecDeque;
use crate::dns;
const CAP:usize=256;
const MAX_TTL:u32=300;
#[derive(Default)]
pub struct Cache { entries:VecDeque<Entry> }
struct Entry { key:Vec<u8>, response:Vec<u8>, ttls:Vec<(usize,u32)>, inserted:u64, expiry:u64 }
fn word(p:&[u8],i:usize)->Option<u16>{Some(u16::from_be_bytes([*p.get(i)?,*p.get(i+1)?]))}
fn key(q:&[u8])->Option<Vec<u8>>{
    let (_,end)=dns::question(q)?;
    if !dns::valid_query(q)||end!=q.len()||q[10..12]!=[0,0]||q[2]!=1||q[3]!=0||word(q,end-2)?!=1||!matches!(word(q,end-4)?,1|28){return None;}
    Some(q[2..].to_vec())
}
impl Cache{
    pub fn clear(&mut self){self.entries.clear();}
    pub fn get(&mut self,q:&[u8],now:u64)->Option<Vec<u8>>{
        let k=key(q)?;
        self.entries.retain(|e|now>=e.inserted&&now<e.expiry);
        let i=self.entries.iter().position(|e|e.key==k)?;
        let e=self.entries.remove(i)?;
        let elapsed=((now-e.inserted)/1000)as u32;
        let mut r=e.response.clone();r[..2].copy_from_slice(&q[..2]);
        for &(offset,ttl) in &e.ttls{r[offset..offset+4].copy_from_slice(&ttl.saturating_sub(elapsed).to_be_bytes());}
        self.entries.push_back(e);Some(r)
    }
    pub fn put(&mut self,q:&[u8],a:&[u8],now:u64)->Option<()>{
        let k=key(q)?;
        let (_,end)=dns::question(q)?;
        if !dns::matches(q,a)||a.len()>1232||a[2]&2!=0||a[3]&0x7f!=0||a[8..12]!=[0,0,0,0]||a.get(12..end)?!=&q[12..end]{return None;}
        let count=word(a,6)? as usize;if !(1..=32).contains(&count){return None;}
        let typ=word(q,end-4)?;
        let mut pos=end;let mut ttls=Vec::with_capacity(count);let mut minimum=MAX_TTL;
        for _ in 0..count{
            // Only owner compression pointer to the original question is accepted.
            if a.get(pos..pos+2)?!=[0xc0,0x0c]{return None;}
            pos+=2;
            if word(a,pos)?!=typ||word(a,pos+2)?!=1{return None;}
            let ttl=u32::from_be_bytes(a.get(pos+4..pos+8)?.try_into().ok()?).min(MAX_TTL);
            if ttl==0{return None;}
            let len=word(a,pos+8)? as usize;
            if len!=if typ==1{4}else{16}{return None;}
            ttls.push((pos+4,ttl));minimum=minimum.min(ttl);pos=pos.checked_add(10+len)?;
            if pos>a.len(){return None;}
        }
        if pos!=a.len(){return None;}
        let expiry=now.checked_add(u64::from(minimum)*1000)?;
        self.entries.retain(|e|e.key!=k&&now>=e.inserted&&now<e.expiry);
        while self.entries.len()>=CAP{self.entries.pop_front();}
        self.entries.push_back(Entry{key:k,response:a.to_vec(),ttls,inserted:now,expiry});Some(())
    }
}
#[cfg(test)]
mod tests{
 use super::*;
 fn query()->Vec<u8>{vec![0,1,1,0,0,1,0,0,0,0,0,0,1,b'a',0,0,1,0,1]}
 fn answer(q:&[u8],ttl:u32)->Vec<u8>{let mut a=q.to_vec();a[2]=0x81;a[3]=0x80;a[7]=1;a.extend([0xc0,12,0,1,0,1]);a.extend(ttl.to_be_bytes());a.extend([0,4,1,2,3,4]);a}
 #[test]fn expiry_and_id(){let q=query();let a=answer(&q,5);let mut c=Cache::default();assert_eq!(c.put(&q,&a,100),Some(()));let mut q2=q.clone();q2[1]=2;let r=c.get(&q2,2100).unwrap();assert_eq!(r[1],2);assert_eq!(r[25..29],[0,0,0,3]);assert!(c.get(&q,5100).is_none());}
 #[test]fn unsupported_and_truncation(){let q=query();let mut c=Cache::default();let a=answer(&q,60);for n in 0..a.len(){assert!(c.put(&q,&a[..n],1).is_none());}assert!(c.put(&q,&answer(&q,0),1).is_none());let mut x=a.clone();x[2]|=2;assert!(c.put(&q,&x,1).is_none());assert!(c.put(&q,&a,1).is_some());assert!(c.get(&q,0).is_none());c.clear();assert!(c.get(&q,1).is_none());}
}
