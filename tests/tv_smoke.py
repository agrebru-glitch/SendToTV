"""Run with python tests/tv_smoke.py TV_IP on a free TV with SendToTV visible.
Requires requests and Pillow. Uses disposable files and never takes over a session.
"""
import io
import ipaddress
import sys
import time
import uuid
from urllib.parse import quote

import requests
from PIL import Image

ip = ipaddress.IPv4Address(sys.argv[1])
base = f"http://{ip}:8570/api/"
session = requests.Session()
session.trust_env = False
tag = "QA-" + uuid.uuid4().hex[:12]
created = []


def call(method, route, code=200, **kwargs):
    response = session.request(method, base + route, timeout=12, **kwargs)
    assert response.status_code == code, (method, route, response.status_code, code)
    return response


def player():
    return call("GET", "player").json()


def wait_for(kind, item=None):
    until = time.monotonic() + 8
    while time.monotonic() < until:
        state = player()
        if state["active"] == bool(kind) and state.get("kind") == kind and state.get("id") == item:
            return state
        time.sleep(0.25)
    raise AssertionError(f"Expected {kind}, got {state.get('kind')}")


def upload(name, data, folder):
    item = call("POST", "upload/stream", 201, params={"name": name, "folder": folder}, data=data).json()
    created.append(item["id"])
    assert item["folder"] == folder
    return item["id"]


status = call("GET", "status").json()
if not status.get("visible") or status["session"]["busy"] or player()["active"]:
    sys.exit("Open SendToTV on the home screen and release the session first.")
call("POST", "player", 401, json={"action": "pause"})
token = call("POST", "session", json={"clientId": tag, "name": "TV QA"}).json()["token"]
session.headers["X-Session"] = token
try:
    call("POST", "session", 423, json={"clientId": tag + "-other"})
    call("GET", "missing", 404)
    call("POST", "upload/stream?name=empty.txt", 400, data=b"")
    call("POST", "upload/stream?name=invalid.xyz", 415, data=b"x")
    call("POST", "remote", 400, json={"type": "open", "url": ""})
    call("POST", "player", 409, json={"action": "pause"})
    print("Session and error responses OK")
    album = tag + "/Фото"
    for index, color in enumerate(("navy", "green", "maroon")):
        buf = io.BytesIO()
        Image.new("RGB", (640, 360), color).save(buf, "JPEG")
        data = buf.getvalue()
        photo = upload(str(index) + ".jpg", data, album if index < 2 else album + "/other")
        assert call("GET", "files/" + photo + "/raw", 206, headers={"Range": "bytes=0-9"}).content == data[:10]
        call("GET", "files/" + photo + "/raw", 416, headers={"Range": "bytes=9999999-"})
    call("POST", "files/" + created[0] + "/show", json={})
    state = wait_for("photo", created[0])
    assert state["count"] == 2 and state["hasNext"] and not state["hasPrev"]
    call("POST", "player", json={"action": "next"})
    assert not wait_for("photo", created[1])["hasNext"]
    call("POST", "player", json={"action": "prev"})
    wait_for("photo", created[0])
    call("POST", "player", 409, json={"action": "seek", "value": 500})
    print("Folder boundaries, HTTP ranges and photo controls OK")
    doc = upload(tag + ".txt", b"SendToTV test", tag)
    call("POST", "files/" + doc + "/show", json={})
    wait_for("document", doc)
    call("POST", "player", json={"action": "zoomIn"})
    call("POST", "remote", json={"type": "open", "url": "http://127.0.0.1:8570/start.html"})
    wait_for("browser")
    assert call("GET", "status").json()["browserOpen"]
    call("POST", "player", 409, json={"action": "toggle"})
    call("POST", "player", json={"action": "stop"})
    wait_for(None)
    time.sleep(1)
    assert not player()["active"]
    print("Document, browser and return to home OK")
finally:
    try:
        if player().get("id") in created:
            call("POST", "player", json={"action": "stop"})
        for item in created:
            call("DELETE", "files/" + quote(item), 204)
    finally:
        call("DELETE", "session")
assert call("GET", "status").json()["counts"] == status["counts"]
print("Cleanup OK")
