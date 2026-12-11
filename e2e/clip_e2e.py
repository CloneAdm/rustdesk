"""Direct-IP RustDesk controller for the arboard#16 clipboard e2e.

Logs in to the local `rustdesk.exe --server`, sends image clipboards the way each kind of peer
sends them and inspects what the host put on the Windows clipboard, then changes the host
clipboard and records what the host sends back. The password comes from the environment.
"""
import argparse
import ctypes
import hashlib
import json
import os
import secrets
import socket
import struct
import subprocess
import sys
import time

import psutil
import zstandard

import message_pb2 as pb


def frame(data):
    n = len(data)
    if n <= 0x3F:
        head = (n << 2).to_bytes(1, "little")
    elif n <= 0x3FFF:
        head = ((n << 2) | 1).to_bytes(2, "little")
    elif n <= 0x3FFFFF:
        head = ((n << 2) | 2).to_bytes(3, "little")
    else:
        head = ((n << 2) | 3).to_bytes(4, "little")
    return head + data


class Conn:
    def __init__(self, port):
        self.sock = socket.create_connection(("127.0.0.1", port), timeout=10)
        self.buf = b""
        self.clips = []

    def _need(self, n, deadline):
        while len(self.buf) < n:
            left = deadline - time.time()
            if left <= 0:
                raise TimeoutError
            self.sock.settimeout(left)
            chunk = self.sock.recv(1 << 20)
            if not chunk:
                raise EOFError("peer closed the connection")
            self.buf += chunk

    def recv(self, timeout):
        deadline = time.time() + timeout
        self._need(1, deadline)
        head_len = (self.buf[0] & 3) + 1
        self._need(head_len, deadline)
        n = int.from_bytes(self.buf[:head_len], "little") >> 2
        self._need(head_len + n, deadline)
        data = self.buf[head_len:head_len + n]
        self.buf = self.buf[head_len + n:]
        msg = pb.Message()
        msg.ParseFromString(data)
        kind = msg.WhichOneof("union")
        if kind == "test_delay" and not msg.test_delay.from_client:
            self.send(msg)
        elif kind == "multi_clipboards":
            self.clips.append(list(msg.multi_clipboards.clipboards))
        return msg

    def send(self, msg):
        self.sock.sendall(frame(msg.SerializeToString()))

    def pump(self, seconds, until=None):
        deadline = time.time() + seconds
        while time.time() < deadline:
            if until and until():
                return True
            try:
                self.recv(min(0.5, max(0.05, deadline - time.time())))
            except TimeoutError:
                pass
        return bool(until and until())


def img(w, h, a, b):
    row = bytes(a) * (w // 2) + bytes(b) * (w - w // 2)
    return row * h


def png_of(w, h, rgba):
    import zlib
    raw = b"".join(b"\x00" + rgba[y * w * 4:(y + 1) * w * 4] for y in range(h))
    chunk = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


def run(cmd):
    r = subprocess.run(cmd, capture_output=True, text=True, timeout=120)
    return (r.stdout + r.stderr).strip()


def readers(probe_exe):
    return {
        "formats": run([probe_exe, "dump", "host"]),
        "winforms": run(["powershell.exe", "-NoProfile", "-STA", "-File", "probe/winforms.ps1"]),
        "qt6": run([sys.executable, "probe/qt_read.py"]),
    }


def gdi_by_pid():
    user32, kernel32 = ctypes.windll.user32, ctypes.windll.kernel32
    out = {}
    for p in psutil.process_iter(["name", "cmdline"]):
        if (p.info["name"] or "").lower() != "rustdesk.exe":
            continue
        h = kernel32.OpenProcess(0x1000, False, p.pid)
        if not h:
            continue
        out[p.pid] = {"gdi": user32.GetGuiResources(h, 0), "args": " ".join((p.info["cmdline"] or [])[1:])}
        kernel32.CloseHandle(h)
    return out


def describe(clips):
    res = []
    for c in clips:
        content = zstandard.ZstdDecompressor().decompress(c.content, max_output_size=1 << 28) if c.compress else c.content
        name = pb.ClipboardFormat.Name(c.format)
        d = {"format": name, "len": len(content)}
        if name == "ImageRgba":
            d["size"] = [c.width, c.height]
            d["px16"] = list(content[(16 * c.width + 16) * 4:(16 * c.width + 16) * 4 + 4])
        if name == "Special":
            d["special"] = c.special_name
        d["content"] = content
        res.append(d)
    return res


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--probe-exe", required=True)
    ap.add_argument("--port", type=int, default=21118)
    ap.add_argument("--leak-rounds", type=int, default=20)
    args = ap.parse_args()
    out = {}

    conn = Conn(args.port)
    while True:
        msg = conn.recv(20)
        if msg.WhichOneof("union") == "hash":
            break
    pw = os.environ["RD_PW"].encode()
    first = hashlib.sha256(pw + msg.hash.salt.encode()).digest()
    decoding = pb.SupportedDecoding(ability_vp8=1, prefer=pb.SupportedDecoding.VP8)
    conn.send(pb.Message(login_request=pb.LoginRequest(
        username="127.0.0.1", password=hashlib.sha256(first + msg.hash.challenge.encode()).digest(),
        my_id="e2eprobe", my_name="e2eprobe", session_id=secrets.randbits(63) + 1,
        version="1.5.5", my_platform="Windows",
        option=pb.OptionMessage(supported_decoding=decoding, disable_audio=pb.OptionMessage.Yes))))
    deadline = time.time() + 30
    while True:
        msg = conn.recv(max(1, deadline - time.time()))
        if msg.WhichOneof("union") == "login_response":
            lr = msg.login_response
            out["login"] = "error: " + lr.error if lr.WhichOneof("union") == "error" else "ok"
            break
    if out["login"] != "ok":
        print(json.dumps(out))
        return 1
    conn.pump(5)

    w, h = 64, 32
    cases = {
        # What the toolbar "copy screenshot" and any PNG-only peer send.
        "png_only": [("png", (255, 0, 0, 255), (0, 0, 255, 255))],
        # What macOS and Linux peers send: both an RGBA and a PNG of the same image.
        "rgba_and_png": [("rgba", (0, 160, 0, 255), (255, 255, 0, 255)), ("png", (0, 160, 0, 255), (255, 255, 0, 255))],
        # What a Windows peer on the current release sends for a screenshot.
        "rgba_only": [("rgba", (255, 0, 255, 255), (0, 255, 255, 255))],
    }
    out["controller_to_host"] = {}
    for name, items in cases.items():
        clips = []
        for kind, a, b in items:
            rgba = img(w, h, a, b)
            if kind == "rgba":
                clips.append(pb.Clipboard(compress=False, content=rgba, width=w, height=h, format=pb.ImageRgba))
            else:
                clips.append(pb.Clipboard(compress=False, content=png_of(w, h, rgba), format=pb.ImagePng))
        conn.send(pb.Message(multi_clipboards=pb.MultiClipboards(clipboards=clips)))
        conn.pump(3)
        r = readers(args.probe_exe)
        r["expected_px16"], r["expected_px48"] = list(items[0][1]), list(items[0][2])
        out["controller_to_host"][name] = r

    out["host_to_controller"] = {}
    for i, mode in enumerate(["place-png", "place-snip"]):
        conn.clips.clear()
        src = f"src-{mode}.png"
        print(run([args.probe_exe, mode, str(100 + i), src]))
        conn.pump(8, until=lambda: bool(conn.clips))
        with open(src, "rb") as f:
            src_png = f.read()
        got = describe(conn.clips[-1]) if conn.clips else []
        for d in got:
            if d["format"] == "ImagePng":
                d["equals_source_png"] = d["content"] == src_png
            d.pop("content")
        out["host_to_controller"][mode] = {"messages": len(conn.clips), "clipboards": got}

    before = gdi_by_pid()
    received = 0
    for i in range(args.leak_rounds):
        conn.clips.clear()
        run([args.probe_exe, "place-snip", str(200 + i), "leak.png"])
        conn.pump(6, until=lambda: bool(conn.clips))
        received += bool(conn.clips)
        conn.pump(0.5)
    after = gdi_by_pid()
    out["leak"] = {"rounds": args.leak_rounds, "rounds_sent_to_controller": received,
                   "gdi": {pid: {"args": v["args"], "before": v["gdi"], "after": after.get(pid, {}).get("gdi")}
                           for pid, v in before.items()}}
    bomb_path = os.environ.get("BOMB_PNG")
    if bomb_path:
        server = [p for p in psutil.process_iter(["name", "cmdline"])
                  if (p.info["name"] or "").lower() == "rustdesk.exe" and "--server" in (p.info["cmdline"] or [])]
        with open(bomb_path, "rb") as f:
            bomb = f.read()
        res = {"png_bytes": len(bomb)}
        conn.send(pb.Message(multi_clipboards=pb.MultiClipboards(clipboards=[
            pb.Clipboard(compress=False, content=bomb, format=pb.ImagePng)])))
        try:
            conn.pump(30)
            res["connection"] = "open"
        except (EOFError, OSError) as e:
            res["connection"] = f"closed: {e}"
        res["server_alive"] = [p.is_running() and p.status() != psutil.STATUS_ZOMBIE for p in server]
        try:
            res["server_peak_mb"] = [p.memory_info().peak_wset // (1 << 20) for p in server]
        except psutil.Error as e:
            res["server_peak_mb"] = str(e)
        res["formats"] = run([args.probe_exe, "dump", "host"])
        if res["connection"] == "open":
            rgba = img(w, h, (255, 128, 0, 255), (0, 0, 0, 255))
            conn.send(pb.Message(multi_clipboards=pb.MultiClipboards(clipboards=[
                pb.Clipboard(compress=False, content=png_of(w, h, rgba), format=pb.ImagePng)])))
            conn.pump(3)
            res["png_only_after_bomb"] = readers(args.probe_exe)
        out["bomb"] = res
    print(json.dumps(out, indent=1))
    return 0


if __name__ == "__main__":
    sys.exit(main())
