"""End-to-end check of the TV API and the bundled web client. Run on a free TV."""
import io
import ipaddress
import subprocess
import sys
import time
import uuid
import wave

import requests
from PIL import Image
from playwright.sync_api import sync_playwright


def fixtures():
    photo, audio = io.BytesIO(), io.BytesIO()
    Image.new("RGB", (640, 360), "#314a78").save(photo, "JPEG")
    with wave.open(audio, "wb") as track:
        track.setparams((1, 2, 16000, 0, "NONE", "NONE"))
        track.writeframes(bytes(16000 * 2 * 30))
    video = subprocess.check_output([
        "ffmpeg", "-v", "error", "-f", "lavfi", "-i", "color=c=0x143457:s=640x360:r=24",
        "-t", "30", "-an", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-preset", "ultrafast",
        "-movflags", "frag_keyframe+empty_moov", "-f", "mp4", "pipe:1",
    ], timeout=20)
    return {
        "photo": ("1.jpg", photo.getvalue()),
        "photo2": ("2.jpg", photo.getvalue()),
        "document": ("sample.txt", b"SendToTV test"),
        "audio": ("silence.wav", audio.getvalue()),
        "video": ("sample.mp4", video),
    }


controls = {
    "photo": ["prev", "toggle", "next"],
    "document": ["prev", "zoomOut", "zoomIn", "next"],
    "audio": ["prev", "seekBy", "toggle", "seekBy", "next"],
    "video": ["prev", "seekBy", "toggle", "seekBy", "next"],
    "browser": ["prev", "next", "reload", "@remote"],
}


def check_tv(host, viewport_width):
    origin = f"http://{ipaddress.IPv4Address(host)}:8570"
    session = requests.Session()
    session.trust_env = False
    created = {}
    folder = "QA-" + uuid.uuid4().hex[:12]
    files = fixtures()

    def api(route, method="GET", **kwargs):
        response = session.request(method, origin + "/api/" + route, timeout=10, **kwargs)
        response.raise_for_status()
        return response.json() if response.content else None

    def check(kind=None, item=None):
        expected_id = created.get(item or kind)
        end = time.monotonic() + 10
        while time.monotonic() < end:
            remote = api("player")
            status = api("status")
            ui = page.evaluate("""() => {
                const card = document.querySelector('#now');
                if (card.hidden) return {kind: null};
                return {
                    kind: card.dataset.kind,
                    seek: !document.querySelector('#nowSeekRow').hidden,
                    volume: !document.querySelector('#nowVolume').hidden,
                    buttons: Array.from(document.querySelectorAll('#nowControls button'), b => b.dataset.cmd)
                };
            }""")
            if (remote.get("kind") == kind == ui["kind"] and remote["active"] == bool(kind)
                    and (not expected_id or remote.get("id") == expected_id)
                    and status["browserOpen"] == (kind == "browser") and status["visible"]
                    and not status["screensaver"]):
                if not kind:
                    break
                media = kind in ("audio", "video")
                if ui["buttons"] == controls[kind] and ui["seek"] == ui["volume"] == media:
                    break
            page.wait_for_timeout(250)
        else:
            raise AssertionError((kind, remote.get("kind"), ui))
        print(kind or "home", "OK", flush=True)

    before = api("status")
    if not before["visible"] or before["session"]["busy"] or api("player")["active"]:
        sys.exit("Open SendToTV on the home screen and release the session first.")
    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel="chrome", headless=True, args=["--no-proxy-server"])
        page = browser.new_page(viewport={"width": viewport_width, "height": 800})
        errors = []
        page.on("pageerror", lambda error: errors.append(str(error)))
        page.goto(origin)
        page.wait_for_function("() => !!localStorage.getItem('sendtotv.token')", timeout=8000)
        session.headers["X-Session"] = page.evaluate("localStorage.getItem('sendtotv.token')")
        try:
            for kind, (name, data) in files.items():
                entry = api("upload/stream", "POST", params={"name": name, "folder": folder}, data=data)
                created[kind] = entry["id"]
                assert entry["folder"] == folder
            for kind in ("photo", "document", "audio", "video"):
                api("files/" + created[kind] + "/show", "POST", json={"player": "exo"})
                check(kind)
                if kind == "photo":
                    page.locator('#nowControls [data-cmd="next"]').click(timeout=5000)
                    check("photo", "photo2")
            api("remote", "POST", json={"type": "open", "url": "http://127.0.0.1:8570/start.html"})
            check("browser")
            api("player", "POST", json={"action": "stop"})
            check()
            assert not errors, errors
        finally:
            try:
                if api("player").get("id") in created.values():
                    api("player", "POST", json={"action": "stop"})
                for entry_id in created.values():
                    api("files/" + entry_id, "DELETE")
            finally:
                api("session", "DELETE")
                browser.close()
    assert before["counts"] == api("status")["counts"]
    print("Cleanup OK")


if __name__ == "__main__":
    check_tv(sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 1366)
