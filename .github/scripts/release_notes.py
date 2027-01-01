#!/usr/bin/env python3
import re,sys
from pathlib import Path
def validate(raw,channel):
    if not 0<len(raw)<=4096 or channel not in ("Experimental","Stable"): raise ValueError("Invalid release notes")
    sections=re.fullmatch(r"## Experimental\n(.+?)\n\n## Stable\n(.+)",raw.decode("utf-8").strip("\n"),re.DOTALL)
    if not sections: raise ValueError("Separate Experimental and Stable notes required")
    for section in sections.groups():
        lines=section.split("\n")
        if not 3<=len(lines)<=8 or len(set(lines))!=len(lines): raise ValueError("Use 3–8 unique bullets per channel")
        if any(not re.fullmatch(r"- (?:Added|Fixed|Improved|Changed): [^\s\x00-\x1f\x7f][^\x00-\x1f\x7f]{0,219}",line) or line!=line.rstrip() for line in lines): raise ValueError("Invalid release bullet")
    return sections.group(1 if channel=="Experimental" else 2)
if __name__=="__main__":
    with Path(sys.argv[1]).open("rb") as file: print(validate(file.read(4097),sys.argv[2]))
