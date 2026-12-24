#!/usr/bin/env python3
"""A small in-memory JMAP server for tests and for trying the debug build without an account.

    python3 tools/mock_jmap.py [port]

Run "adb reverse tcp:8099 tcp:8099", then choose "Use test server" in a debug build.
Tests can also skip OAuth: the access token "demo" always works.
POST /ctl/deliver {"name","email","subject","text"} adds a message ("svg" gives it a verified logo, "auth" sets its verdict headers,
"files" [{"name","type","data" in base64}] attaches files, "html" is the HTML version, "thread" joins a conversation, "ago" is its age in
minutes, "unsubscribe" [addresses] and "oneClick" say how to leave the list), POST /ctl/patch {"id","keywords"|"mailboxIds"}
changes one as if from another device, POST /ctl/contact {card} adds a contact,
POST /ctl/plain makes it refuse to search by conversation, POST /ctl/forget drops the change history, POST /ctl/expire ends all access tokens, POST /ctl/revoke
ends all sign-ins, GET /ctl/log lists the method calls.
"""
import base64, hashlib, json, queue, secrets, socketserver, struct, sys, threading, time, zlib
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlencode, urlsplit

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8099
LOCK = threading.RLock()
EMAILS, BODIES, BLOBS, HISTORY, LISTENERS, LOG = {}, {}, {}, [], set(), []
PLAIN = []
state, oldest, counter = 0, 0, 0
CLIENTS, CODES, REFRESH, SPENT, ACCESS = {}, {}, {}, set(), set()
MAIL = "urn:ietf:params:oauth:scope:mail"
CARDS = [
    {"id": "K1", "name": {"full": "Zoë Köhler"}, "emails": {"a": {"address": "zoe.work@example.com", "pref": 2}, "b": {"address": "zoe@example.com", "pref": 1}}},
    {"id": "K2", "name": {"components": [{"kind": "surname", "value": "Meyer"}, {"kind": "given", "value": "Anna"}]}, "nicknames": {"n": {"name": "Mum"}}, "emails": {"a": {"address": "am@example.com"}}},
    {"id": "K3", "organizations": {"o": {"name": "Railway Company"}}, "emails": {"a": {"address": "tickets@example.com"}}},
    {"id": "K4", "name": {"full": "No Address"}},
    {"id": "K5", "name": {"full": "Alisa Gito-Contact"}, "emails": {"a": {"address": "Alisa@example.com"}}}]
BOXES = [("in", "Inbox", "inbox", 1), ("dr", "Drafts", "drafts", 2), ("se", "Sent", "sent", 3), ("ar", "Archive", "archive", 4),
         ("ju", "Spam", "junk", 5), ("tr", "Trash", "trash", 6), ("tv", "Travel", None, 10), ("rc", "Receipts", None, 11), ("ki", "Kitchen renovation", None, 12)]


def iso(t): return t.strftime("%Y-%m-%dT%H:%M:%SZ")


def record(kind, id):
    global state
    state += 1
    HISTORY.append((state, kind, id))
    for q in list(LISTENERS): q.put(state)


def add(name, email, subject, text, when=None, box="in", keywords=(), html=None, attachments=(), thread=None):
    global counter
    counter += 1
    id = f"M{counter}"
    EMAILS[id] = {"id": id, "threadId": thread or "T" + id, "blobId": "raw" + id, "mailboxIds": {box: True}, "keywords": {k: True for k in keywords},
                  "from": [{"name": name, "email": email}], "to": [{"name": "Demo User", "email": "demo@example.com"}], "cc": None,
                  "replyTo": None, "subject": subject, "receivedAt": iso(when or datetime.now(timezone.utc)),
                  "preview": " ".join(text.split())[:200], "hasAttachment": any(not a["cid"] for a in attachments),
                  "messageId": [f"{id}@example.com"], "references": None}
    BODIES[id] = (html, text, list(attachments))
    record("created", id)
    return id


def seed():
    now = datetime.now(timezone.utc)
    BLOBS["pdf"] = (b"Quarterly numbers\n", "text/plain")
    BLOBS["dot"] = (b'<svg xmlns="http://www.w3.org/2000/svg" width="240" height="80"><rect width="240" height="80" rx="12" fill="#007aff"/>'
                    b'<text x="24" y="50" font-size="26" fill="white">Inline image</text></svg>', "image/svg+xml")
    pdf = {"partId": None, "blobId": "pdf", "name": "agenda.txt", "type": "text/plain", "size": 18, "cid": None}
    dot = {"partId": None, "blobId": "dot", "name": "dot.svg", "type": "image/svg+xml", "size": 200, "cid": "dot@x"}
    html = ('<h2 style="color:#007aff">New opportunities</h2><p>Hello! This is an <b>HTML</b> message with an inline picture:</p>'
            '<img src="cid:dot@x"><p><a href="https://example.com/">A link</a></p><img src="https://example.com/tracker.png" width="1">'
            '<script>document.body.innerHTML="SCRIPT RAN"</script>')
    top = [("Alisa Gito", "alisa@example.com", "Briefing suggestion", "Tomorrow we will hold a meeting in the hall in the east wing.\n\nPlease bring the agenda.", ("$flagged", "$muted"), None, [pdf]),
           ("Gadget Guild", "news@example.com", "New opportunities for developers all over the world", "This week we have a lot of news for you.", ("$seen",), html, [dot]),
           ("Frederico Pettichinni", "fred@example.com", "Report evaluation reminder", "Please, take a moment to evaluate my report", (), None, [pdf]),
           ("Alisha Edwardson", "alisha@example.com", "Report evaluation reminder", "Please, take a moment to evaluate my report", (), None, []),
           ("Star Exploration", "jobs@example.com", "Second stage interview", "We are happy to invite you to participate in a second interview.", (), None, [pdf]),
           ("Garrold Bikemforth", "garrold@example.com", "M&A challenges session", "Early birds tickets are now available 🎟️", ("$seen",), None, []),
           ("Nawimbe Mbape", "nawimbe@example.com", "Action required 🚨", "Few days are left till the registration closes!", ("$seen", "$answered"), None, []),
           ("Nellie Gloriana", "nellie@example.com", "Briefing suggestion", "Tomorrow we will hold a meeting in the hall.", ("$seen",), None, [pdf])]
    for i in range(130, 0, -1):
        n, e, *_ = top[i % len(top)]
        add(n, e, f"Older message {i}", f"This is older message number {i}.", now - timedelta(hours=20 + 5 * i), keywords=("$seen", "$flagged") if i == 100 else ("$seen",))
    for i in range(3): add("Railway", "tickets@example.com", f"Your ticket {i + 1}", "Have a good trip.", now - timedelta(days=3 + i), "tv", ("$seen",))
    for i, (n, e, s, t, k, h, a) in reversed(list(enumerate(top))): add(n, e, s, t, now - timedelta(minutes=4 + 47 * i), keywords=k, html=h, attachments=a)


def picture():
    """A small PNG with a gradient."""
    chunk = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    rows = b"".join(b"\0" + b"".join(bytes((x * 255 // 95, 90, y * 255 // 95)) for x in range(96)) for y in range(96))
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 96, 96, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")


PICTURES = {hashlib.sha256(a.encode()).hexdigest() for a in ("news@example.com", "alisha@example.com", "nellie@example.com")}


VERDICT = "header:Authentication-Results:asText:all"


def verdicts(domain):
    """The headers Fastmail writes for a verified company, in its order and layout."""
    mx = "phl-mx-01.messagingengine.com;"
    return [f"{mx} x-csa=none; x-me-sender=none; x-ptr=pass smtp.helo=mail.{domain} policy.ptr=mail.{domain}",
            f'{mx} bimi=pass header.d={domain} header.selector=default policy.authority=pass policy.mark-type="Registered Mark" policy.authority-uri=https://{domain}/logo.pem',
            f"{mx} arc=none (no signatures found)",
            f"{mx} dkim=pass (2048-bit rsa key sha256) header.d={domain}; dmarc=pass policy.published-domain-policy=reject (p=reject,d=none,d.eval=none) policy.policy-from=p header.from={domain}; spf=pass smtp.mailfrom=a@{domain}"]


def matches(e, f):
    if "inMailbox" in f and f["inMailbox"] not in e["mailboxIds"]: return False
    if "inMailboxOtherThan" in f and not set(e["mailboxIds"]) - set(f["inMailboxOtherThan"]): return False
    if "before" in f and not e["receivedAt"] < f["before"]: return False
    if "notKeyword" in f and f["notKeyword"] in e["keywords"]: return False
    if "hasKeyword" in f and f["hasKeyword"] not in e["keywords"]: return False
    if "someInThreadHaveKeyword" in f and not any(m["threadId"] == e["threadId"] and f["someInThreadHaveKeyword"] in m["keywords"] for m in EMAILS.values()): return False
    if "hasAttachment" in f and e["hasAttachment"] != f["hasAttachment"]: return False
    if "text" in f and f["text"].lower() not in json.dumps([e, BODIES[e["id"]][1]], ensure_ascii=False).lower(): return False
    return True


def patch(e, p):
    for path, v in p.items():
        if "/" not in path: e[path] = v
        else:
            field, key = path.split("/", 1)
            if v is None: e[field].pop(key, None)
            else: e[field][key] = v
    assert e["mailboxIds"], "a message needs a mailbox"


def run(name, a, made):
    global counter
    if name.startswith("ContactCard/"):
        if a["accountId"] != "C1": raise KeyError("accountNotFound")
        if name == "ContactCard/query": return {"ids": [c["id"] for c in CARDS][a.get("position", 0):][:min(a["limit"], 2)], "queryState": str(len(CARDS))}
        return {"state": str(len(CARDS)), "list": [{k: v for k, v in c.items() if k in a.get("properties", c)} for c in CARDS if c["id"] in a["ids"]], "notFound": []}
    if name == "Mailbox/get":
        unread = lambda b: sum(b in e["mailboxIds"] and "$seen" not in e["keywords"] for e in EMAILS.values())
        return {"state": str(state), "list": [{"id": i, "name": n, "role": r, "parentId": None, "sortOrder": o, "unreadEmails": unread(i)} for i, n, r, o in BOXES]}
    if name == "Email/query":
        if PLAIN and "someInThreadHaveKeyword" in a["filter"]: raise KeyError("unsupportedFilter")
        hits = sorted((e for e in EMAILS.values() if matches(e, a.get("filter") or {})), key=lambda e: e["receivedAt"], reverse=True)
        if a.get("collapseThreads"): hits = list({e["threadId"]: e for e in reversed(hits)}.values())[::-1]
        hits.sort(key=lambda e: e["receivedAt"], reverse=True)
        return {"ids": [e["id"] for e in hits[:a.get("limit", 500)]], "queryState": str(state)}
    if name == "Email/get":
        out = []
        for id in a["ids"]:
            if id not in EMAILS: continue
            e = dict(EMAILS[id])
            if "bodyValues" in a.get("properties", []):
                html, text, att = BODIES[id]
                limit = a.get("maxBodyValueBytes") or 10 ** 9
                t = {"partId": "1", "type": "text/plain", "blobId": "b1"}
                h = {"partId": "2", "type": "text/html", "blobId": "b2"} if html else t
                e.update(textBody=[t], htmlBody=[h], attachments=att, bodyValues={
                    p: {"value": v[:limit], "isTruncated": len(v) > limit} for p, v in (("1", text), ("2", html)) if v})
            out.append({k: v for k, v in e.items() if k == "id" or k in a.get("properties", e)})
        return {"state": str(state), "list": out, "notFound": [i for i in a["ids"] if i not in EMAILS]}
    if name == "Thread/get":
        members = lambda t: [e["id"] for e in sorted(EMAILS.values(), key=lambda e: e["receivedAt"]) if e["threadId"] == t]
        return {"state": str(state), "list": [{"id": t, "emailIds": members(t)} for t in a["ids"] if members(t)], "notFound": [t for t in a["ids"] if not members(t)]}
    if name == "Email/changes":
        since = int(a["sinceState"])
        if since < oldest: raise KeyError("cannotCalculateChanges")
        rows = [h for h in HISTORY if h[0] > since]
        cut, rows = len(rows) > a["maxChanges"], rows[:a["maxChanges"]]
        by = lambda k: {i for _, kind, i in rows if kind == k}
        c, d = by("created"), by("destroyed")
        return {"oldState": str(since), "newState": str(rows[-1][0] if rows else state), "hasMoreChanges": cut,
                "created": sorted(c - d), "updated": sorted(by("updated") - c - d), "destroyed": sorted(d - c)}
    if name == "Email/set":
        r = {"created": {}, "updated": {}, "destroyed": [], "notCreated": {}, "notUpdated": {}, "notDestroyed": {}}
        for key, e in (a.get("create") or {}).items():
            f = e["from"][0]
            known = next((m["threadId"] for m in EMAILS.values() if set(m["messageId"]) & set(e.get("references") or [])), None)
            id = add(f["name"], f["email"], e["subject"], e["bodyValues"]["t"]["value"], thread=known)
            EMAILS[id].update({k: e.get(k) for k in ("mailboxIds", "keywords", "to", "cc", "references")})
            made["#" + key] = id
            r["created"][key] = {"id": id}
        for id, p in (a.get("update") or {}).items():
            if id not in EMAILS: r["notUpdated"][id] = {"type": "notFound"}; continue
            patch(EMAILS[id], p); record("updated", id); r["updated"][id] = None
        for id in a.get("destroy") or []:
            if id not in EMAILS: r["notDestroyed"][id] = {"type": "notFound"}; continue
            del EMAILS[id]; record("destroyed", id); r["destroyed"].append(id)
        return r
    if name == "Identity/get":
        return {"list": [{"id": "I1", "name": "Demo User", "email": "demo@example.com"}, {"id": "I2", "name": "", "email": "*@example.com"}]}
    if name == "EmailSubmission/set":
        s = a["create"]["s"]
        id = made[s["emailId"]]
        if any("reject" in t["email"] for t in EMAILS[id]["to"]):
            return {"notCreated": {"s": {"type": "forbiddenToSend", "description": "The recipient was refused."}}}
        patch(EMAILS[id], a["onSuccessUpdateEmail"]["#s"]); record("updated", id)
        return {"created": {"s": {"id": "S" + id}}}
    raise KeyError("unknownMethod")


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass

    def reply(self, data, code=200, kind="application/json"):
        body = data if isinstance(data, bytes) else json.dumps(data).encode()
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def allowed(self):
        token = (self.headers.get("Authorization") or "").removeprefix("Bearer ")
        if token == "demo" or token in ACCESS: return True
        self.reply({}, 401)

    def authorize(self, base):
        q = {k: v[0] for k, v in parse_qs(urlsplit(self.path).query).items()}
        ok = (q.get("redirect_uri") in CLIENTS.get(q.get("client_id"), []) and q["response_type"] == "code" and q["code_challenge_method"] == "S256"
              and q["resource"] == base + "/jmap/session" and MAIL in q["scope"].split() and len(q["state"]) > 20)
        if not ok: return self.reply({"error": "bad request", "got": q}, 400)
        code = secrets.token_urlsafe(16)
        CODES[code] = (q["client_id"], q["redirect_uri"], q["code_challenge"])
        link = lambda **a: q["redirect_uri"] + "?" + urlencode({**a, "state": q["state"], "iss": base}).replace("&", "&amp;")
        self.reply(f"""<meta name=viewport content="width=device-width"><body style="font:18px sans-serif;padding:32px"><h2>Allow MailFast?</h2>
            <p><a href="{link(code=code)}">Allow</a></p><p><a href="{link(error='access_denied')}">Deny</a></p>""".encode(), kind="text/html")

    def tokens(self, client):
        access, refresh = "a-" + secrets.token_urlsafe(16), "r-" + secrets.token_urlsafe(16)
        ACCESS.add(access); REFRESH[refresh] = client
        self.reply({"access_token": access, "refresh_token": refresh, "token_type": "bearer", "expires_in": 3600, "scope": MAIL + " urn:ietf:params:oauth:scope:contacts offline_access"})

    def oauth(self, body):
        if self.path == "/oauth/register":
            a = json.loads(body)
            if a["token_endpoint_auth_method"] != "none" or not a["client_name"]: return self.reply({"error": "invalid_client_metadata"}, 400)
            id = "c-" + secrets.token_urlsafe(8)
            CLIENTS[id] = a["redirect_uris"]
            return self.reply({**a, "client_id": id}, 201)
        a = {k: v[0] for k, v in parse_qs(body.decode()).items()}
        if self.path == "/oauth/revoke":
            REFRESH.pop(a["token"], None); ACCESS.clear()
            return self.reply({})
        LOG.append(a["grant_type"])
        if a["grant_type"] == "authorization_code":
            proof = base64.urlsafe_b64encode(hashlib.sha256(a["code_verifier"].encode()).digest()).decode().rstrip("=")
            if CODES.pop(a["code"], None) == (a["client_id"], a["redirect_uri"], proof): return self.tokens(a["client_id"])
        elif a["refresh_token"] in SPENT:  # a refresh token used twice counts as stolen
            REFRESH.clear(); ACCESS.clear()
        elif REFRESH.pop(a["refresh_token"], None) == a["client_id"]:
            SPENT.add(a["refresh_token"])
            return self.tokens(a["client_id"])
        self.reply({"error": "invalid_grant"}, 400)

    def do_GET(self):
        if self.path == "/ctl/log": return self.reply(LOG)
        base = f"http://{self.headers['Host']}"
        if self.path.startswith("/avatar/"):
            LOG.append("avatar")
            known = urlsplit(self.path).path.split("/")[2] in PICTURES
            return self.reply(picture() if known else b"", 200 if known else 404, "image/png")
        if self.path.startswith("/site/"):  # stands in for company websites
            LOG.append(self.path)
            if self.path == "/site/paper.example/": return self.reply(b'<html><head><link rel="icon" sizes="32x32" href="small.png"><link rel="apple-touch-icon" href="/site/paper.example/big.png?a=1&amp;b=2"></head>', 200, "text/html")
            known = self.path in ("/site/paper.example/big.png?a=1&b=2", "/site/market.example/apple-touch-icon.png")
            return self.reply(picture() if known else b"", 200 if known else 404, "image/png")
        if self.path.startswith("/oauth/authorize?"): return self.authorize(base)
        if not self.allowed(): return
        if self.path == "/jmap/session":
            return self.reply({"username": "demo@example.com", "primaryAccounts": {"urn:ietf:params:jmap:mail": "A1", "urn:ietf:params:jmap:contacts": "C1"}, "apiUrl": base + "/api",
                               "downloadUrl": base + "/dl/{accountId}/{blobId}/{name}?type={type}", "uploadUrl": base + "/up/{accountId}/",
                               "eventSourceUrl": base + "/events?types={types}&closeafter={closeafter}&ping={ping}"})
        if self.path.startswith("/dl/"):
            LOG.append("download")
            data, kind = BLOBS[self.path.split("/")[3]]
            return self.reply(data, kind=kind)
        if self.path.startswith("/events"):
            q = queue.Queue()
            LISTENERS.add(q)
            try:
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.send_header("Connection", "close")
                self.end_headers()
                self.wfile.write(b": hello\n\n"); self.wfile.flush()
                while True:
                    try: msg = f'event: state\ndata: {{"changed":{{"A1":{{"Email":"{q.get(timeout=20)}"}}}}}}\n\n'
                    except queue.Empty: msg = "event: ping\ndata: {}\n\n"
                    self.wfile.write(msg.encode()); self.wfile.flush()
            except OSError: pass
            finally: LISTENERS.discard(q); self.close_connection = True
            return
        self.reply({}, 404)

    def do_POST(self):
        global oldest, counter
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        if self.path.startswith("/oauth/"):
            with LOCK: return self.oauth(body)
        if self.path.startswith("/leave"):  # stands in for the server of a mailing list
            LOG.append(f"{self.path} {body.decode()}")
            return self.reply({}, 200 if self.path == "/leave" else 302)
        if self.path.startswith("/ctl/"):
            a = json.loads(body or b"{}")
            with LOCK:
                if self.path == "/ctl/deliver":
                    files = []
                    for f in a.get("files", []):
                        blob = f"file{len(BLOBS)}"
                        BLOBS[blob] = (base64.b64decode(f["data"]), f["type"])
                        files.append({"partId": None, "blobId": blob, "name": f["name"], "type": f["type"], "size": f.get("size", len(BLOBS[blob][0])), "cid": None})
                    id = add(a["name"], a["email"], a["subject"], a["text"], box=a.get("box", "in"), attachments=files, html=a.get("html"), thread=a.get("thread"),
                             when=datetime.now(timezone.utc) - timedelta(minutes=a.get("ago", 0)), keywords=a.get("keywords", ()))
                    EMAILS[id]["header:List-Unsubscribe:asURLs"] = a.get("unsubscribe")
                    EMAILS[id]["header:List-Unsubscribe-Post:asText"] = "List-Unsubscribe=One-Click" if a.get("oneClick") else None
                    EMAILS[id][VERDICT] = a.get("auth") or (verdicts(a["email"].split("@")[1]) if "svg" in a else [])
                    code = base64.b64encode(a.get("svg", "").encode()).decode()
                    EMAILS[id]["header:BIMI-Indicator:asRaw"] = " " + "\r\n    ".join(code[i:i + 70] for i in range(0, len(code), 70)) if code else None
                    return self.reply({"id": id})
                if self.path == "/ctl/patch": patch(EMAILS[a["id"]], {k: v for k, v in a.items() if k != "id"}); record("updated", a["id"])
                if self.path == "/ctl/plain": PLAIN.append(True)
                if self.path == "/ctl/contact": CARDS.append(a)
                if self.path == "/ctl/forget": record("updated", next(iter(EMAILS))); oldest = state
                if self.path in ("/ctl/expire", "/ctl/revoke"): ACCESS.clear()
                if self.path == "/ctl/revoke": REFRESH.clear()
                if self.path == "/ctl/clearlog": LOG.clear()
            return self.reply({})
        if not self.allowed(): return
        if self.path.startswith("/up/"):
            counter += 1
            BLOBS[f"up{counter}"] = (body, self.headers.get("Content-Type") or "application/octet-stream")
            return self.reply({"blobId": f"up{counter}", "type": self.headers.get("Content-Type"), "size": len(body)}, 201)
        with LOCK:
            out, made = [], {}
            for name, args, cid in json.loads(body)["methodCalls"]:
                LOG.append(name)
                try:
                    for k in [k for k in args if k.startswith("#")]:
                        ref = args.pop(k)
                        source = next(r[1] for r in out if r[2] == ref["resultOf"] and r[0] == ref["name"])
                        args[k[1:]] = source[ref["path"].strip("/")]
                    out.append([name, run(name, args, made), cid])
                except KeyError as e: out.append(["error", {"type": e.args[0]}, cid])
                except StopIteration: out.append(["error", {"type": "invalidResultReference"}, cid])
        self.reply({"methodResponses": out, "sessionState": "1"})


class Server(ThreadingHTTPServer):
    daemon_threads = True
    def server_bind(self):  # the standard version does a reverse DNS lookup, which can take many seconds
        socketserver.TCPServer.server_bind(self)
        self.server_name, self.server_port = self.server_address[:2]


seed()
server = Server(("127.0.0.1", PORT), Handler)
print(f"JMAP mock on http://localhost:{PORT}", flush=True)  # only now is the port open
server.serve_forever()
