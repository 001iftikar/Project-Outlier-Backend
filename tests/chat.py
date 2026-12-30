"""Run only against a local test deployment with a disposable database."""
import base64, hashlib, hmac, json, os, time, uuid
from urllib.request import Request, urlopen
from urllib.error import HTTPError
import psycopg
from websockets.sync.client import connect
from websockets.exceptions import InvalidStatus, ConnectionClosed

assert __debug__, "Run without -O"
base = "127.0.0.1:" + os.getenv("PORT", "18080") + "/api/v1"
db_url = os.environ["DATABASE_URL"].removeprefix("jdbc:")
assert db_url.startswith("postgresql://127.0.0.1:")
a,b,c = [str(uuid.uuid4()) for _ in range(3)]

def encode(value):
    return base64.urlsafe_b64encode(value).rstrip(b"=")

def headers(user, kind="access", ttl=300):
    payload = dict(sub=user, type=kind, username=user, isDeveloper="DEVELOPER",
                   exp=int(time.time())+ttl)
    body = encode(b'{"alg":"HS256"}') + b"." + encode(json.dumps(payload).encode())
    sig = hmac.new(os.environ["JWT_SECRET"].encode(),body,hashlib.sha256).digest()
    return {"Authorization":"Bearer "+(body+b"."+encode(sig)).decode()}

def get(user, path=""):
    request = Request("http://"+base+"/chats"+path,headers=headers(user))
    with urlopen(request,timeout=5) as response:
        return json.load(response)["data"]

def socket(auth):
    return connect("ws://"+base+"/ws/chat",additional_headers=auth,proxy=None,open_timeout=5)

def receive(ws, kind):
    event = json.loads(ws.recv(timeout=5))
    assert event["type"] == kind, event
    return event["data"]

def profile(user, path):
    request = Request("http://"+base+"/profiles/"+path, headers=headers(user))
    with urlopen(request,timeout=5) as response:
        return json.load(response)["data"]

def run():
    assert profile(a,"me")["own"]
    other = profile(a,b)
    assert other["id"] == b and not other["own"]
    assert other["projects"]["posts"] == []
    assert "email" not in other and "passwordHash" not in other

    for auth in [{},headers(a,"refresh"),headers(a,ttl=-2)]:
        try:
            with socket(auth):
                raise AssertionError("Unauthorized socket")
        except InvalidStatus as e:
            assert e.response.status_code==401
    path = "/"+a+"/messages"
    with socket(headers(a)) as x, socket(headers(b)) as y, socket(headers(c)) as z:
        for ws,user in [(x,a),(y,b),(z,c)]:
            assert receive(ws,"READY")["userId"]==user
        send = dict(type="SEND",peerId=b,text="Hello 👋",clientId=str(uuid.uuid4()))
        for bad in [dict(send,peerId=a),dict(send,text=" "),dict(send,peerId=str(uuid.uuid4()))]:
            x.send(json.dumps(bad))
            receive(x,"ERROR")
        x.send(json.dumps(send))
        msg = receive(x,"MESSAGE")
        assert msg == receive(y,"MESSAGE") and msg["senderId"]==a
        x.send(json.dumps(send))
        assert receive(x,"MESSAGE")==msg
        x.send(json.dumps(dict(send,text="changed")))
        assert receive(x,"ERROR")["code"]=="CLIENT_ID_CONFLICT"
        assert get(b)["items"][0]["unreadCount"]==1
        assert not get(c,path)["messages"]["items"]
        read = dict(type="READ",peerId=a,messageId=msg["id"])
        z.send(json.dumps(read))
        receive(z,"ERROR")
        y.send(json.dumps(read))
        assert receive(y,"READ")==receive(x,"READ")
        assert get(b)["items"][0]["unreadCount"]==0
        y.close()
        for i in range(3):
            x.send(json.dumps(dict(send,text=str(i),clientId=str(uuid.uuid4()))))
            receive(x,"MESSAGE")
        page = get(b,path+"?size=2")["messages"]
        assert [m["text"] for m in page["items"]]==["2","1"]
        older = get(b,path+"?before="+str(page["nextCursor"]))["messages"]
        assert [m["text"] for m in older["items"]]==["0",send["text"]]
        assert len(get(b,path+"?after="+str(msg["id"]))["messages"]["items"])==3
        assert get(b)["items"][0]["unreadCount"]==3
        try:
            get(b,path+"?size=101")
            raise AssertionError("Invalid page accepted")
        except HTTPError as e:
            assert e.code==400
    # A concurrent retry from two installations produces one persisted row.
    with socket(headers(a)) as first, socket(headers(a)) as second, socket(headers(c)) as third:
        for ws in (first,second,third):
            receive(ws,"READY")
        command = json.dumps(dict(type="SEND",peerId=c,clientId=str(uuid.uuid4()),text="Once"))
        first.send(command)
        second.send(command)
        message = receive(third,"MESSAGE")
        assert receive(first,"MESSAGE")==message==receive(second,"MESSAGE")
        assert len(get(c,path)["messages"]["items"])==1
        inbox = get(a,"?size=1")
        assert inbox["items"][0]["peer"]["id"]==c
        assert get(a,"?before="+str(inbox["nextCursor"]))["items"][0]["peer"]["id"]==b
    with socket(headers(a,ttl=3)) as ws:
        receive(ws,"READY")
        try:
            ws.recv(timeout=6)
            raise AssertionError("Unexpected data")
        except ConnectionClosed as e:
            assert e.rcvd.code==4001
    print("PASS: authentication, delivery, retries, isolation, receipts, offline history, paging, expiry")

def connection():
    return psycopg.connect(db_url, user=os.environ["DATABASE_USERNAME"],
                           password=os.environ["DATABASE_PASSWORD"], autocommit=True)

def fixtures(test):
    with connection() as db:
        try:
            for user in [a,b,c]:
                db.execute("""INSERT INTO users (id,username,email,password_hash,name,role,created_at,updated_at)
                    VALUES (%s,%s,%s,'unused','Test','DEVELOPER',now(),now())""",
                    (user,user,user+"@example.invalid"))
            test(db)
        finally:
            db.execute("DELETE FROM users WHERE id IN (%s,%s,%s)",(a,b,c))

if __name__ == "__main__":
    fixtures(lambda db: run())
