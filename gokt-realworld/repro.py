#!/usr/bin/env python3
"""Reproduces two faults of the RealWorld service. Needs only Python 3 and the built program.

    python3 repro.py edits   build/gokt-realworld     concurrent edits, 8 connections to a database file
    python3 repro.py leavers build/gokt-realworld     clients that leave during a query, database in memory

Exit code: 0 = no fault seen, 1 = fault reproduced, 2 = the test could not run.
"""
import collections, json, os, socket, subprocess, sys, tempfile, threading, time
import urllib.error, urllib.request
from concurrent.futures import ThreadPoolExecutor

EDITS, CLIENTS, CHECKS, LEAVERS = 800, 16, 600, 6

if len(sys.argv) != 3 or sys.argv[1] not in ("edits", "leavers"):
    print(__doc__)
    sys.exit(2)
mode, program = sys.argv[1], os.path.abspath(sys.argv[2])
with socket.socket() as s:
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]


def call(method, path, body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Token " + token
    data = json.dumps(body).encode() if body else None
    request = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data, headers, method=method)
    try:
        with urllib.request.urlopen(request, timeout=30) as answer:
            return answer.status, answer.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode().strip()
    except OSError as e:
        return 0, repr(e)


def need(answer):
    if answer[0] not in (200, 201):
        raise RuntimeError(f"setup failed: {answer}")
    return json.loads(answer[1])


def report(answers):
    for (status, text), n in collections.Counter((s, "" if s == 200 else t[:120]) for s, t in answers).most_common():
        print(f"  {n:4} x {status} {text}")
    return 1 if any(s != 200 for s, _ in answers) else 0


def edits():
    user = {"username": "a", "email": "a@example.com", "password": "p"}
    need(call("POST", "/api/users", {"user": user}))
    token = need(call("POST", "/api/users/login", {"user": user}))["token"]
    slugs = []
    for i in range(CLIENTS):
        new = {"title": f"title {i}", "description": "d", "body": "b", "tagList": ["x"]}
        article = need(call("POST", "/api/articles", {"article": new}, token))
        slugs.append(article.get("article", article)["slug"])
    print(f"{EDITS} edits of {len(slugs)} articles by {CLIENTS} clients, 8 connections:")
    with ThreadPoolExecutor(CLIENTS) as pool:
        return report(list(pool.map(
            lambda i: call("PUT", f"/api/articles/{slugs[i % len(slugs)]}", {"article": {"body": f"b{i}"}}, token), range(EDITS))))


def leavers():
    need(call("GET", "/api/articles"))  # the tables are there
    stop = threading.Event()

    def leave():  # sends a request and hangs up without reading the answer
        while not stop.is_set():
            try:
                with socket.create_connection(("127.0.0.1", port), 5) as s:
                    s.sendall(b"GET /api/articles?limit=100 HTTP/1.1\r\nHost: x\r\n\r\n")
            except OSError:
                pass

    threads = [threading.Thread(target=leave) for _ in range(LEAVERS)]
    for t in threads:
        t.start()
    during = [call("GET", "/api/articles") for _ in range(CHECKS)]
    stop.set()
    for t in threads:
        t.join()
    time.sleep(1)
    print(f"{CHECKS} ordinary requests while other clients leave:")
    bad = report(during)
    print("10 ordinary requests after they are gone:")
    return report([call("GET", "/api/articles") for _ in range(10)]) or bad


with tempfile.TemporaryDirectory() as directory:
    env = {k: v for k, v in os.environ.items() if k != "REALWORLD_CONNECTIONS"}
    command = [program, "-port", str(port)]
    if mode == "edits":
        env["REALWORLD_CONNECTIONS"] = "8"
        command += ["-db", os.path.join(directory, "conduit.db")]
    server = subprocess.Popen(command, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        for _ in range(200):
            if server.poll() is not None:
                raise RuntimeError(f"the program ended at once with exit code {server.returncode}")
            if call("GET", "/health")[0] == 200:
                break
            time.sleep(0.05)
        else:
            raise RuntimeError("the program does not answer /health")
        result = edits() if mode == "edits" else leavers()
        print("FAULT REPRODUCED" if result else "no fault seen")
    except RuntimeError as e:
        print(e)
        result = 2
    finally:
        server.terminate()
        try:
            server.wait(15)
        except subprocess.TimeoutExpired:
            server.kill()
            server.wait()
sys.exit(result)
