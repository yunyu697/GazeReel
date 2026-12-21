import io,re,glob,os
K=2.625
def load(p):
    x=io.open(p,encoding="utf-8").read(); rows=[]
    for m in re.finditer(r'<node[^>]*>',x):
        t=m.group(0); b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',t)
        if not b: continue
        v=[int(i) for i in b.groups()]
        tx=re.search(r'text="([^"]*)"',t); cd=re.search(r'content-desc="([^"]*)"',t)
        nm=(tx.group(1) if tx and tx.group(1) else (cd.group(1) if cd and cd.group(1) else ""))
        rows.append((re.search(r'class="([^"]+)"',t).group(1).split(".")[-1],
                     v[0]/K,v[2]/K,v[1]/K,v[3]/K,nm))
    return rows
order=["dir","ap","env","head","show","uiop","upd","about","log"]
names={"dir":"设置","ap":"外观","env":"画面与环境","head":"头部动作","show":"播放与显示",
       "uiop":"界面与操作","upd":"更新","about":"关于","log":"运行日志"}
for tag in order:
    p=r"output\shots\s_%s.xml"%tag
    if not os.path.exists(p): print(tag,"no xml"); continue
    rows=load(p)
    nav=[r for r in rows if r[5]==names[tag]]
    # 页分隔线（首条细 View，宽>350）
    hr=[r for r in rows if r[0]=="View" and abs(r[4]-r[3])<2.2 and r[2]-r[1]>350]
    base=hr[0][4] if hr else 0
    cards=[r for r in rows if r[0]=="LinearLayout" and 18<r[1]<21.5 and r[2]-r[1]>360 and r[4]>base]
    hs=[]
    for c in cards: hs.append(round(c[4]-c[3],1))
    divs=[round(r[4]-r[3],1) for r in hr[1:4]]
    navh=round(nav[0][4]-nav[0][3],1) if nav else None
    navy=round(nav[0][3],1) if nav else None
    print(f"{tag:6} {names[tag]:6} nav高={navh} 卡数={len(cards)} 卡x={[ (round(c[1],1),round(c[2],1)) for c in cards][:3]} 卡宽={[round(c[2]-c[1],1) for c in cards][:4]} 卡高={hs[:6]} 线={divs}")
