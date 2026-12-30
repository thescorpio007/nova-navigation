#!/usr/bin/env python3
"""Tiny uiautomator helper: ui.py tap <regex> | has <regex> | rows | edit"""
import subprocess, sys, re, xml.etree.ElementTree as ET
def dump():
    for _ in range(5):
        try:
            subprocess.run(["adb","shell","uiautomator","dump","/sdcard/u.xml"],capture_output=True,timeout=40)
            x=subprocess.run(["adb","exec-out","cat","/sdcard/u.xml"],capture_output=True,timeout=40).stdout.decode("utf8","ignore")
            r=ET.fromstring(x[x.index("<"):])
            # slow emulator: a system "isn't responding" dialog may be on top; press Wait
            for n in r.iter("node"):
                if re.search(r"isn't responding|keeps stopping",(n.get("text") or ""),re.I):
                    for m in r.iter("node"):
                        if (m.get("text") or "")=="Wait" and center(m):
                            subprocess.run(["adb","shell","input","tap",*map(str,center(m))]); break
                    raise ValueError("dialog")
            return r
        except Exception:
            subprocess.run(["sleep","3"])
    return None
def center(n):
    m=re.findall(r"\d+",n.get("bounds",""))
    if len(m)<4: return None
    a,b,c,d=map(int,m[:4]); return (a+c)//2,(b+d)//2
def match(n,rx):
    return re.search(rx,(n.get("text") or "")+"|"+(n.get("content-desc") or ""),re.I) is not None
def main():
    cmd=sys.argv[1]; root=dump()
    if root is None: print("NODUMP"); sys.exit(2)
    nodes=list(root.iter("node"))
    if cmd=="has":
        sys.exit(0 if any(match(n,sys.argv[2]) for n in nodes) else 1)
    if cmd=="tap":
        for n in nodes:
            if match(n,sys.argv[2]) and center(n):
                x,y=center(n); subprocess.run(["adb","shell","input","tap",str(x),str(y)]); print("tap",x,y); return
        print("NOTFOUND",sys.argv[2]); sys.exit(1)
    if cmd=="edit":
        for n in nodes:
            if "EditText" in (n.get("class") or "") and center(n):
                x,y=center(n); subprocess.run(["adb","shell","input","tap",str(x),str(y)]); print("tap edit",x,y); return
        print("NOEDIT"); sys.exit(1)
    if cmd=="rows":
        # clickable rows, one per line: index x y label
        i=0
        for n in nodes:
            if n.get("clickable")=="true" and center(n):
                x,y=center(n); print(i,x,y,(n.get("text") or n.get("content-desc") or "")[:40].replace("\n"," ")); i+=1
main()
