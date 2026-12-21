import subprocess,re,time,os,io
ADB=r"C:\Users\Tyler Zhang\AppData\Local\Android\Sdk\platform-tools\adb.exe"
def sh(*a): return subprocess.run([ADB,"-s","emulator-5554",*a],capture_output=True,text=True,encoding="utf-8",errors="replace").stdout
def dump():
    sh("shell","uiautomator","dump","/sdcard/w.xml"); return sh("shell","cat","/sdcard/w.xml")
def nodes(x):
    out=[]
    for m in re.finditer(r'<node[^>]*>',x):
        t=m.group(0); b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',t)
        if not b: continue
        v=[int(i) for i in b.groups()]
        tx=re.search(r'text="([^"]*)"',t); ds=re.search(r'content-desc="([^"]*)"',t)
        out.append({"t":(tx.group(1) if tx else ""),"d":(ds.group(1) if ds else ""),"c":((v[0]+v[2])//2,(v[1]+v[3])//2)})
    return out
def tn(n,w=1.5): sh("shell","input","tap",str(n["c"][0]),str(n["c"][1])); time.sleep(w)
PAGES=[("外观","ap"),("画面与环境","env"),("头部动作","head"),("播放与显示","show"),
       ("界面与操作","uiop"),("更新","upd"),("关于","about"),("运行日志","log")]
def to_dir():
    for _ in range(6):
        ns=nodes(dump())
        if any(n["t"]=="设置" for n in ns): return True
        b=[n for n in ns if n["d"]=="返回"]
        if b: tn(b[0],1.3); continue
        time.sleep(1.2)
    return False
def cap(tag):
    for _ in range(3):
        sh("shell","input","swipe","540","700","540","1600","160"); time.sleep(0.5)
    time.sleep(0.8)
    xml=dump(); io.open(r"output\shots\s_%s.xml"%tag,"w",encoding="utf-8").write(xml)
    open(r"output\shots\s_%s.png"%tag,"wb").write(subprocess.run([ADB,"-s","emulator-5554","exec-out","screencap","-p"],capture_output=True).stdout)
    t=[n["t"] for n in nodes(xml) if n["t"]][:1]
    print(tag,os.path.getsize(r"output\shots\s_%s.png"%tag),t)
print(sh("install","-r","-d",max(__import__("glob").glob(r"app\build\outputs\apk\debug\*.apk"),key=__import__("os").path.getmtime))[-30:])
sh("shell","am","force-stop","com.gazereel.vr")
sh("shell","am","start","-n","com.gazereel.vr/com.gazereel.vr.ui.SetupActivity"); time.sleep(9)
ns=nodes(dump())
g=[n for n in ns if n["d"]=="设置"]
if g: tn(g[0],1.6)
cap("dir")
for title,tag in PAGES:
    to_dir()
    ns=nodes(dump())
    hit=[n for n in ns if n["t"]==title]
    if not hit: print("MISS",title); continue
    tn(hit[0],2.0)
    cap(tag)
print("done")
