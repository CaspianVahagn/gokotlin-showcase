"""The parts of scripts/loc-fair.sh its other tools do not cover: monitoring, a slow consumer, the login timeout, a drain."""
import socket,sys,time,json,threading,urllib.request
mode,port=sys.argv[1],int(sys.argv[2]); h=int(sys.argv[3]) if len(sys.argv)>3 else 0
def con(opt="{}"):
    s=socket.create_connection(("127.0.0.1",port)); s.settimeout(5); s.recv(4096); s.sendall(f'CONNECT {opt}\r\n'.encode()); return s
if mode=="monitor":
    a=con('{"verbose":false,"name":"n1","lang":"py","version":"1","protocol":1,"headers":true}'); b=con('{"verbose":false}')
    a.sendall(b"SUB foo.* 1\r\nSUB foo.> q 2\r\nUNSUB 1 50\r\nPING\r\n"); time.sleep(.2); b.sendall(b"PUB foo.x 2\r\nhi\r\nPING\r\n"); time.sleep(.3)
    for p in ["varz","connz","connz?subs=1&offset=0&limit=1","connz?offset=1","subsz","subsz?subs=1","healthz"]:
        r=urllib.request.urlopen(f"http://127.0.0.1:{h}/{p}",timeout=5); print(p,r.status,len(r.read()))
elif mode=="slow":
    s=con('{"verbose":false}'); s.sendall(b"SUB big 1\r\nPING\r\n"); time.sleep(.2)
    p=con('{"verbose":false}'); pay=b"PUB big 524288\r\n"+b"x"*524288+b"\r\n"; p.settimeout(30)
    try:
        for _ in range(300): p.sendall(pay)
        p.sendall(b"PING\r\n"); p.recv(100)
    except OSError as e: print("pub",e)
    time.sleep(1); print("slow_consumers",json.load(urllib.request.urlopen(f"http://127.0.0.1:{h}/varz"))["slow_consumers"])
elif mode=="idle":  # login timeout
    s=socket.create_connection(("127.0.0.1",port)); s.settimeout(5); d=b""
    try:
        while True:
            x=s.recv(4096)
            if not x: break
            d+=x
    except OSError: pass
    print(d[-60:])
elif mode=="ldm":
    s=con('{"verbose":false,"protocol":1}'); s.sendall(b"SUB a 1\r\nPING\r\n"); s.settimeout(40); d=b""
    try:
        while True:
            x=s.recv(4096)
            if not x: break
            d+=x
    except OSError: pass
    print("ldm" , b'"ldm":true' in d)
