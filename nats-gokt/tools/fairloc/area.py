"""Sums the marks of tools/fairloc per area for nats-server, the generated Go and the Kotlin sources (scripts/loc-fair.sh).

DROP: nats-server helpers without a counterpart in nats-gokt, picked by hand. CONF: its config file parser (nats-gokt's
configuration is code). Both are left out of nats-server's count, and reported. Streams are left out of nats-gokt's count.
"""
import re, collections, glob, sys
F = sys.argv[1]
DROP=set("""healthz saveClosedClient decodeState diskIOWaitStats startRateLimitLogExpiration setBlockProfileRate setGoRoutineLabels setAllowedAlgorithmsLocked
keyAlgorithmsLocked updateRemoteSubscription numRemotes isRemoteQSub qsubWeight weightedQSubIndex addLocalSub addNodeToSubs collectLocalSubs localSubs
getNonLocalIPsIfHostIsIPAny getClientConnectURLs getConnectURLs Clone clone RedactArgs convertPanicToErrorList convertPanicToError unwrapValue
optsNeedsLargeConnectLine connectionTypeAllowed validateAllowedConnectionTypes validateNoAuthUser validateResponsePermissions reconnect kindString
clientTypeString clientType isReservedReply RemoveBatch add Stats reduceCacheCount numLevels standAloneMode readyForConnections normalizeBasePath basePath
isClientAuthorizedWithReload checkAuthforWarnings getAuthUser getAuthUserLabel getRawAuthUser signalPullConsumers formatClientSuffix SubjectsCollide""".split())
CONF=set("""ProcessConfigFile processConfigFile processConfigFileLine setupUsersAndNKeysDuplicateCheckMap parseDuration applyDefaultPermissions parseAuthorization
parseUsers parseUserPermissions parseVariablePermissions parsePermSubjects parseSubjectPermission checkPermSubjectArray""".split())
def load(n):
    st={}
    for l in open(f"{F}/{n}.lines"):
        k,s=l.split(); f,i=k.rsplit(":",1); st.setdefault(f,{})[int(i)]=s
    return st
def code(p):
    out=set(); inb=False
    for i,t in enumerate(open(p),1):
        t=t.strip()
        if not t or t.startswith("//"): continue
        if t.startswith("/*"): inb=True
        if inb:
            if "*/" in t: inb=False
            continue
        if t.startswith("*"): continue
        out.add(i)
    return out
AR={"parser":"protocol","sublist":"subjects","client":"server","server":"server","auth":"auth","monitor":"monitoring","opts":"config"}
N=collections.defaultdict(lambda:[0,0]); dropped=[0,0]; conf=[0,0]
st=load("nats")
for f,a in AR.items():
    p=f"server/{f}.go"; cur=None
    for i,t in enumerate(open(f"{F}/nats/{p}"),1):
        m=re.match(r"func (?:\([^)]*\) )?(\w+)",t)
        if m: cur=m[1]
        s=st[p].get(i,"-")
        if s!="-":
            d=dropped if cur in DROP else conf if cur in CONF else N[a]
            d[1]+=1; d[0]+=s=="A"
        if t.startswith("}"): cur=None
def area(p):
    if "/stream/" in p or "/testkit/" in p: return None
    if p.endswith(("Monitor.kt","Monitor.go")): return "monitoring"
    for k,v in(("/protocol/","protocol"),("/subject/","subjects"),("/server/","server"),("/auth/","auth"),("/config/","config"),("Main.","config"),("Profiles.","config")):
        if k in p: return v
G=collections.defaultdict(lambda:[0,0]); gs=load("gokt")
kmap=collections.defaultdict(set)
for f,l in gs.items():
    a=area("/"+f)
    if not a: continue
    for i,s in l.items():
        G[a][0]+=s=="A"; G[a][1]+=s in"AB"
    d=None
    for i,t in enumerate(open(f"{F}/gokt/{f}"),1):
        m=re.match(r"// line .*?(src/main/kotlin/\S+?):(\d+)",t.strip())
        if m: d=(m[1],int(m[2])); continue
        if d and i in l: kmap[d].add(l[i]); 
        if t.strip() and not t.strip().startswith("//"): d=None
K=collections.defaultdict(lambda:[0,0,0]); ST=re.compile(r"[sS]tream|[sS]qlite|\bstore|Store|[cC]onsumerBuilder|ConsumerOptions")
for p in glob.glob(F+"/gokt/src/main/kotlin/**/*.kt",recursive=True):
    a=area(p)
    if not a: continue
    rel=p[p.index("src/main"):]; L=open(p).read().split("\n"); cs=code(p); drop=set(); i=0
    while i<len(L):
        t=L[i]; m=re.match(r"( *)(?:(?:internal|private|override|inline|data|sealed|abstract) )*(?:class|fun|interface|object|val) ?(.*)",t)
        if (i+1) in cs and ST.search(t):
            drop.add(i+1)
            if m and t.rstrip().endswith(("{","(")):
                ind=m[1]; j=i+1
                while j<len(L) and not re.match(ind+r"[})]",L[j]): j+=1
                drop|=set(range(i+1,j+2)) ; i=j
        i+=1
    k=cs-drop; ex={i for i in k if not(kmap.get((rel,i)) and "A" not in kmap[(rel,i)])}
    K[a][0]+=len(ex); K[a][1]+=len(k); K[a][2]+=len(cs)
print(f"{'':11} {'ran':^29} | {'whole used functions':^29}")
print(f"{'area':11} {'kotlin':>8} {'gen-go':>8} {'nats-server':>11} | {'kotlin':>8} {'gen-go':>8} {'nats-server':>11}")
rows = [(a, K[a][0], G[a][0], N[a][0], K[a][1], G[a][1], N[a][1]) for a in ["protocol", "subjects", "server", "auth", "monitoring", "config"]]
rows.append(("total", *[sum(r[i] for r in rows) for i in range(1, 7)]))
for r in rows:
    print(f"{r[0]:11} {r[1]:8} {r[2]:8} {r[3]:11} | {r[4]:8} {r[5]:8} {r[6]:11}")
t = rows[-1]
print(f"{'ratio':11} {t[1]/t[3]:8.2f} {t[2]/t[3]:8.2f} {'1':>11} | {t[4]/t[6]:8.2f} {t[5]/t[6]:8.2f} {'1':>11}")
print(f"left out of nats-server (ran / whole functions): helpers {dropped[0]} / {dropped[1]}, config file parser {conf[0]} / {conf[1]}")
