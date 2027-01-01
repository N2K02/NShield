//! Bounded single-erasure XOR FEC for QUIC UDP payloads. Four data shards
//! plus one parity shard; lengths travel with parity, so padding is unambiguous.
use std::collections::BTreeMap;
const HEADER:usize=13;
const PARITY_HEADER:usize=21;
const MAX:usize=1280;
const WINDOW:u64=64;
const MAGIC:&[u8;4]=b"NFEC";
fn packet(p:&[u8])->bool{p.len()<=MAX&&match p.first().map(|v|v>>4){
    Some(4)=>p.len()>=28&&p[9]==17&&usize::from(u16::from_be_bytes([p[2],p[3]]))==p.len(),
    Some(6)=>p.len()>=48&&p[6]==17&&40+usize::from(u16::from_be_bytes([p[4],p[5]]))==p.len(),
    _=>false
}}
fn header(id:u64,index:u8)->Vec<u8>{
    let mut h=Vec::with_capacity(PARITY_HEADER+MAX);
    h.extend_from_slice(MAGIC);h.extend_from_slice(&id.to_be_bytes());h.push(index);h
}
#[derive(Default)]
pub(crate) struct Encoder{id:u64,shards:Vec<Vec<u8>>}
impl Encoder{
    pub(crate) fn fits(p:&[u8],max:usize)->bool{packet(p)&&p.len()+PARITY_HEADER<=max}
    pub(crate) fn push(&mut self,p:Vec<u8>,protect:bool,max:usize)->(Vec<u8>,Option<Vec<u8>>){
        let mut data=header(self.id,self.shards.len()as u8);data.extend_from_slice(&p);
        self.shards.push(p);
        if self.shards.len()!=4{return(data,None)}
        let longest=self.shards.iter().map(Vec::len).max().unwrap_or(0);
        let parity=if protect&&PARITY_HEADER+longest<=max{
            let mut frame=header(self.id,4);
            for shard in &self.shards{frame.extend_from_slice(&(shard.len()as u16).to_be_bytes())}
            frame.resize(PARITY_HEADER+longest,0);
            for shard in &self.shards{for(i,b)in shard.iter().enumerate(){frame[PARITY_HEADER+i]^=b}}
            Some(frame)
        }else{None};
        self.shards.clear();self.id=self.id.saturating_add(1);(data,parity)
    }
}
struct Parity{lengths:[usize;4],bytes:Vec<u8>}
#[derive(Default)]
struct Group{shards:[Option<Vec<u8>>;4],parity:Option<Parity>}
#[derive(Default)]
pub(crate) struct Decoder{groups:BTreeMap<u64,Group>,highest:Option<u64>}
impl Decoder{
    pub(crate) fn ingest(&mut self,frame:&[u8])->Vec<Vec<u8>>{
        let mut out=Vec::new();
        if frame.len()<HEADER||frame.len()>PARITY_HEADER+MAX||&frame[..4]!=MAGIC{return out}
        let id=u64::from_be_bytes(frame[4..12].try_into().unwrap());
        let index=frame[12]as usize;
        if index>4{return out}
        let data=&frame[HEADER..];
        let parity=if index==4{
            if data.len()<8{return out}
            let lengths=std::array::from_fn(|i|usize::from(u16::from_be_bytes([data[2*i],data[2*i+1]])));
            if lengths.iter().any(|&n|!(28..=MAX).contains(&n))||lengths.iter().max().copied()!=Some(data.len()-8){return out}
            Some(Parity{lengths,bytes:data[8..].to_vec()})
        }else{
            if !packet(data){return out}None
        };
        let highest=self.highest.unwrap_or(id).max(id);self.highest=Some(highest);
        let oldest=highest.saturating_sub(WINDOW-1);
        if id<oldest{return out}
        self.groups.retain(|&k,_|k>=oldest);
        let group=self.groups.entry(id).or_default();
        if let Some(parity)=parity{if group.parity.is_none(){group.parity=Some(parity)}}
        else if group.shards[index].is_none(){
            let p=data.to_vec();group.shards[index]=Some(p.clone());out.push(p);
        }
        if let Some(parity)=group.parity.as_ref(){
            let mut missing=None;let mut count=0;
            for (i,shard) in group.shards.iter().enumerate(){
                match shard{Some(p) if p.len()!=parity.lengths[i]=>return out,Some(_)=>{},None=>{missing=Some(i);count+=1}}
            }
            if count==1{
                let i=missing.unwrap();let mut recovered=parity.bytes.clone();
                for shard in group.shards.iter().flatten(){for(j,b)in shard.iter().enumerate(){recovered[j]^=b}}
                recovered.truncate(parity.lengths[i]);
                if packet(&recovered){group.shards[i]=Some(recovered.clone());out.push(recovered)}
            }
        }
        out
    }
}
/// Avoid adding parity during severe congestion. Use a bounded observation
/// window, enable at 2% loss, and disable below 1% (hysteresis).
pub(crate) fn protection(previous:bool,sent:u64,lost:u64)->bool{
    if sent<32{return previous}
    let percent=(u128::from(lost)*100)/u128::from(sent);
    percent<20&&if previous{percent>=1}else{percent>=2}
}
#[cfg(test)]
mod tests{
    use super::*;
    fn p(n:u8)->Vec<u8>{let len=28+usize::from(n);let mut p=vec![n;len];p[0]=0x45;p[2..4].copy_from_slice(&(len as u16).to_be_bytes());p[9]=17;p}
    #[test]fn recovers_one_missing_variable_length_packet_and_deduplicates(){
        for missing in 0..4{
            let mut enc=Encoder::default();let mut dec=Decoder::default();let mut frames=Vec::new();let mut parity=None;
            for i in 0..4{let(d,f)=enc.push(p(i),true,1400);frames.push(d);if f.is_some(){parity=f}}
            let parity=parity.unwrap();assert!(dec.ingest(&parity).is_empty());
            let mut got=Vec::new();
            for i in (0..4).rev(){if i!=missing{got.extend(dec.ingest(&frames[i]));}}
            assert_eq!(got.len(),4);for i in 0..4{assert!(got.contains(&p(i)))}
            assert!(dec.ingest(&frames[missing]).is_empty());
        }
    }
    #[test]fn two_losses_and_bad_frames_are_not_reconstructed(){
        let mut enc=Encoder::default();let mut dec=Decoder::default();
        let mut data=Vec::new();let mut parity=None;
        for i in 0..4{let(d,f)=enc.push(p(i),true,1400);data.push(d);if f.is_some(){parity=f}}
        assert_eq!(dec.ingest(&data[0]).len(),1);assert_eq!(dec.ingest(&data[1]).len(),1);
        assert!(dec.ingest(&parity.unwrap()).is_empty());assert!(dec.ingest(b"bad").is_empty());
        assert!(!Encoder::fits(&p(5),20));assert!(Encoder::fits(&p(5),1400));
    }
    #[test]fn protection_hysteresis_and_congestion_cap(){
        assert!(!protection(false,100,1));assert!(protection(false,100,2));
        assert!(protection(true,100,1));assert!(!protection(true,100,0));
        assert!(!protection(true,100,20));assert!(protection(true,10,0));
    }
}
