"""End-to-end and unit tests for the OpenTV recorder (stdlib unittest only).

Run from the server directory:   python3 -m unittest discover -s tests -v

The real server.py runs as a subprocess on 127.0.0.1 against a LOCAL origin that
this file generates with ffmpeg (live HLS master with two variants, a media
playlist, a live direct .ts, a flaky direct .ts, a finite .ts and a finite HLS).
Needs ffmpeg and ffprobe on PATH; takes about two minutes.
"""
from __future__ import annotations

import collections
import http.client
import http.server
import json
import os
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
SERVER_DIR = os.path.dirname(HERE)
SERVER_PY = os.path.join(SERVER_DIR, "server.py")
sys.path.insert(0, SERVER_DIR)
import server as srv  # noqa: E402  (unit tests call its pure functions directly)

CODE = "test-access-code-0123456789"
FFMPEG_QUIET = ["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error"]
LIVE_SRC = ["-f", "lavfi", "-i", "testsrc2=size=320x180:rate=15", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100"]
LIVE_ENC = ["-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency", "-g", "30", "-c:a", "aac", "-b:a", "48k"]


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def ffprobe(path: str) -> dict:
    out = subprocess.run(["ffprobe", "-v", "error", "-show_entries",
                          "format=duration:stream=codec_type,width,height", "-of", "json", path],
                         capture_output=True, text=True, timeout=60).stdout
    return json.loads(out or "{}")


def duration_of(path: str) -> float:
    return float(ffprobe(path).get("format", {}).get("duration", 0))


def max_video_gap(path: str) -> float:
    """Largest jump between two neighbouring video timestamps (a stretch that was left out shows up as a gap)."""
    out = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "packet=pts_time",
                          "-of", "csv=p=0", path], capture_output=True, text=True, timeout=60).stdout
    pts = []
    for token in out.split():
        try:
            pts.append(float(token.strip(",")))
        except ValueError:
            pass
    pts.sort()
    return max((b - a for a, b in zip(pts, pts[1:])), default=0.0)


def video_height(path: str) -> int:
    for st in ffprobe(path).get("streams", []):
        if st.get("codec_type") == "video":
            return int(st["height"])
    return 0


# --------------------------------------------------------------------------
# Local origin: generated live TV the recorder can record
# --------------------------------------------------------------------------
class Origin:
    def __init__(self):
        self.dir = tempfile.mkdtemp(prefix="opentv-origin-")
        self.hits = collections.Counter()
        self.gen = None
        self.httpd = None
        self.port = 0

    def start(self):
        live = os.path.join(self.dir, "live")
        os.makedirs(os.path.join(live, "v0"))
        os.makedirs(os.path.join(live, "v1"))
        # finite files first (fast, no -re)
        subprocess.run(FFMPEG_QUIET + LIVE_SRC + ["-t", "12"] + LIVE_ENC + ["-f", "mpegts", os.path.join(self.dir, "vod.ts")],
                       check=True, timeout=120)
        os.makedirs(os.path.join(self.dir, "vod"))
        subprocess.run(FFMPEG_QUIET + ["-i", os.path.join(self.dir, "vod.ts"), "-c", "copy", "-f", "hls", "-hls_time", "2",
                                       "-hls_playlist_type", "vod", "-hls_segment_filename",
                                       os.path.join(self.dir, "vod", "seg%d.ts"), os.path.join(self.dir, "vod", "index.m3u8")],
                       check=True, timeout=120)
        # live HLS master: v0 = 320x180, v1 = 960x540, both with audio
        self.gen = subprocess.Popen(
            FFMPEG_QUIET + ["-re", "-f", "lavfi", "-i", "testsrc2=size=960x540:rate=15", "-f", "lavfi", "-i",
                            "sine=frequency=440:sample_rate=44100",
                            "-map", "0:v", "-map", "1:a", "-map", "0:v", "-map", "1:a",
                            "-s:v:0", "320x180", "-s:v:1", "960x540", "-b:v:0", "150k", "-b:v:1", "500k"] + LIVE_ENC +
            ["-f", "hls", "-hls_time", "2", "-hls_list_size", "5", "-hls_flags", "delete_segments",
             "-var_stream_map", "v:0,a:0 v:1,a:1", "-master_pl_name", "master.m3u8",
             "-hls_segment_filename", "v%v/seg%d.ts", "v%v/index.m3u8"],
            cwd=live, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        origin = self

        class Handler(http.server.SimpleHTTPRequestHandler):
            protocol_version = "HTTP/1.0"

            def __init__(self, *a, **kw):
                super().__init__(*a, directory=origin.dir, **kw)

            def log_message(self, *a):
                pass

            def do_GET(self):
                parts = urllib.parse.urlsplit(self.path)
                origin.hits[parts.path] += 1
                if parts.path in ("/live.ts", "/flaky.ts", "/stalls.ts"):
                    secs = urllib.parse.parse_qs(parts.query).get("secs", [None])[0]
                    return self.stream_ts("8" if parts.path == "/stalls.ts" else secs, stall=parts.path == "/stalls.ts")
                super().do_GET()

            def stream_ts(self, secs, stall=False):
                cmd = FFMPEG_QUIET + ["-re"] + LIVE_SRC + (["-t", secs] if secs else []) + LIVE_ENC + ["-f", "mpegts", "pipe:1"]
                proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, stdin=subprocess.DEVNULL)
                try:
                    self.send_response(200)
                    self.send_header("Content-Type", "video/mp2t")
                    self.end_headers()
                    while True:
                        chunk = proc.stdout.read1(32768)
                        if not chunk:
                            break
                        self.wfile.write(chunk)
                        self.wfile.flush()
                    if stall:                         # keep the connection open but send nothing more (ffmpeg needs ~5 s of input before it writes)
                        for _ in range(120):
                            time.sleep(0.5)
                            try:
                                if self.connection.recv(1, socket.MSG_DONTWAIT | socket.MSG_PEEK) == b"":
                                    break                 # the recorder hung up
                            except BlockingIOError:
                                pass
                except (BrokenPipeError, ConnectionError):
                    pass
                finally:
                    proc.kill()
                    proc.wait()
                    proc.stdout.close()

        self.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.httpd.daemon_threads = True
        self.port = self.httpd.server_address[1]
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        # wait until the live HLS has a few segments in both variants
        deadline = time.time() + 40
        while time.time() < deadline:
            try:
                ok = True
                for v in ("v0", "v1"):
                    with open(os.path.join(live, v, "index.m3u8")) as f:
                        ok = ok and f.read().count("#EXTINF") >= 3
                if ok and os.path.exists(os.path.join(live, "master.m3u8")):
                    return
            except OSError:
                pass
            time.sleep(0.5)
        raise RuntimeError("origin did not become ready")

    def stop(self):
        if self.httpd:
            self.httpd.shutdown()
            self.httpd.server_close()
        if self.gen:
            self.gen.kill()
            self.gen.wait()
        shutil.rmtree(self.dir, ignore_errors=True)

    def url(self, path: str) -> str:
        return f"http://127.0.0.1:{self.port}{path}"


# --------------------------------------------------------------------------
# The server under test, run as a real subprocess
# --------------------------------------------------------------------------
class ServerProc:
    def __init__(self, code=CODE, data_dir=None, port=None, **env_extra):
        self.port = port or free_port()
        self.data_dir = data_dir or tempfile.mkdtemp(prefix="opentv-data-")
        self.owns_dir = data_dir is None
        self.log_path = os.path.join(tempfile.mkdtemp(prefix="opentv-log-"), "server.log")
        env = {k: v for k, v in os.environ.items() if "proxy" not in k.lower()}   # no proxy for 127.0.0.1
        env.update({"ACCESS_CODE": code, "PORT": str(self.port), "DATA_DIR": self.data_dir})
        env.update({k: str(v) for k, v in env_extra.items()})
        self.log = open(self.log_path, "ab")
        self.proc = subprocess.Popen([sys.executable, SERVER_PY], env=env, stdout=self.log, stderr=subprocess.STDOUT,
                                     stdin=subprocess.DEVNULL, start_new_session=True)
        deadline = time.time() + 15
        while time.time() < deadline:
            if self.proc.poll() is not None:
                raise RuntimeError("server exited: " + self.logs())
            try:
                if self.request("GET", "/ping", auth=False)[0] == 200:
                    return
            except OSError:
                time.sleep(0.1)
        raise RuntimeError("server did not start")

    # -- http helpers ---------------------------------------------------------
    def request(self, method, path, body=None, headers=None, auth=True, timeout=150):
        hdrs = dict(headers or {})
        if auth:
            hdrs.setdefault("Authorization", f"Bearer {CODE}")
        data = None
        if body is not None:
            data = body if isinstance(body, bytes) else json.dumps(body).encode()
            hdrs.setdefault("Content-Type", "application/json")
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=timeout)
        try:
            conn.request(method, path, body=data, headers=hdrs)
            resp = conn.getresponse()
            payload = resp.read()
            return resp.status, {k.lower(): v for k, v in resp.getheaders()}, payload
        finally:
            conn.close()

    def json(self, method, path, body=None, **kw):
        status, headers, payload = self.request(method, path, body, **kw)
        try:
            return status, json.loads(payload) if payload else None
        except ValueError:
            return status, payload

    def logs(self) -> str:
        self.log.flush()
        with open(self.log_path, "rb") as f:
            return f.read().decode("utf-8", "replace")

    # -- lifecycle ----------------------------------------------------------------
    def stop(self, sig=signal.SIGTERM, timeout=20):
        if self.proc.poll() is None:
            self.proc.send_signal(sig)
            try:
                self.proc.wait(timeout)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait()
        return self.proc.returncode

    def close(self):
        self.stop()
        self.log.close()
        shutil.rmtree(os.path.dirname(self.log_path), ignore_errors=True)
        if self.owns_dir:
            shutil.rmtree(self.data_dir, ignore_errors=True)


ORIGIN: Origin = None
MAIN: ServerProc = None


def setUpModule():
    global ORIGIN, MAIN
    for tool in ("ffmpeg", "ffprobe"):
        if not shutil.which(tool):
            raise unittest.SkipTest(f"{tool} not found")
    ORIGIN = Origin()
    ORIGIN.start()
    # Shared server: private urls allowed (the origin is on 127.0.0.1) and a short away limit.
    MAIN = ServerProc(ALLOW_PRIVATE_URLS=1, AWAY_LIMIT_SECONDS=6)


def tearDownModule():
    if MAIN:
        MAIN.close()
    if ORIGIN:
        ORIGIN.stop()


class JobTestCase(unittest.TestCase):
    """Helpers for tests that drive jobs on a server."""
    srv_proc: ServerProc = None

    def S(self) -> ServerProc:
        return self.srv_proc or MAIN

    def create(self, path_or_url, expect=201, **fields):
        url = path_or_url if path_or_url.startswith("http") else ORIGIN.url(path_or_url)
        body = {"url": url, "quality": "SAME", "height": 0, "name": "Test channel", "channelId": "ch-1"}
        body.update(fields)
        status, job = self.S().json("POST", "/jobs", body)
        self.assertEqual(status, expect, job)
        if status == 201:
            self.addCleanup(self.cleanup_job, self.S(), job["id"])
        return job

    @staticmethod
    def cleanup_job(server, jid):
        try:
            server.request("DELETE", f"/jobs/{jid}")
        except OSError:
            pass                                    # server already stopped by the test

    def get(self, jid):
        status, job = self.S().json("GET", f"/jobs/{jid}")      # also the heartbeat
        self.assertEqual(status, 200, job)
        return job

    def wait(self, jid, pred, timeout=30, interval=0.4, what="condition"):
        deadline = time.time() + timeout
        while True:
            job = self.get(jid)
            if pred(job):
                return job
            if time.time() > deadline:
                self.fail(f"timeout waiting for {what}; last state: {job}")
            time.sleep(interval)

    def recording(self, jid, min_bytes=50_000, timeout=30):
        return self.wait(jid, lambda j: j["state"] == "recording" and j["bytes"] >= min_bytes, timeout,
                         what="recording with data")

    def download(self, jid, headers=None, method="GET"):
        return self.S().request(method, f"/jobs/{jid}/file", headers=headers)

    def save_file(self, jid, dest):
        status, headers, payload = self.download(jid)
        self.assertEqual(status, 200)
        with open(dest, "wb") as f:
            f.write(payload)
        return payload

    def tmp(self, name):
        d = tempfile.mkdtemp(prefix="opentv-t-")
        self.addCleanup(shutil.rmtree, d, True)
        return os.path.join(d, name)


# --------------------------------------------------------------------------
# Auth, throttle, configuration (own servers: failures must not hit MAIN's throttle)
# --------------------------------------------------------------------------
class AuthTests(unittest.TestCase):
    def setUp(self):
        self.s = ServerProc()
        self.addCleanup(self.s.close)

    def test_ping_needs_no_auth(self):
        status, headers, payload = self.s.request("GET", "/ping", auth=False)
        self.assertEqual((status, payload), (200, b"ok"))
        self.assertEqual(self.s.request("HEAD", "/ping", auth=False)[0], 200)

    def test_missing_or_wrong_credentials(self):
        for hdrs in ({}, {"Authorization": "Bearer wrong-code-0123456789"}, {"Authorization": f"Basic {CODE}"},
                     {"Authorization": CODE}, {"Authorization": f"Bearer {CODE}x"}, {"Authorization": f"Bearer {CODE[:-1]}"}):
            status, payload = self.s.json("GET", "/info", headers=hdrs, auth=False)      # 6 failures: below the throttle
            self.assertEqual((status, payload), (401, {"error": "unauthorized"}), hdrs)
        status, info = self.s.json("GET", "/info")
        self.assertEqual(status, 200)
        self.assertEqual(set(info), {"version", "jobs", "running", "maxRunning", "freeBytes", "awayLimitMs"})
        self.assertEqual((info["version"], info["maxRunning"], info["awayLimitMs"]), (1, 2, 1800000))
        self.assertGreater(info["freeBytes"], 0)

    def test_throttle_after_ten_failures(self):
        codes = [self.s.request("GET", "/info", auth=False, headers={"Authorization": "Bearer nope"})[0] for _ in range(13)]
        self.assertEqual(codes[:9], [401] * 9)
        self.assertEqual(codes[10:], [429] * 3)                     # blocked from the 11th request on
        status, payload = self.s.json("GET", "/info")               # even the right code: blocked for a minute
        self.assertEqual((status, payload["error"]), (429, "too_many_attempts"))
        self.assertEqual(self.s.request("GET", "/ping", auth=False)[0], 200)   # ping is never throttled

    def test_throttle_is_per_client_ip_via_x_forwarded_for(self):
        for _ in range(11):
            self.s.request("GET", "/info", auth=False, headers={"X-Forwarded-For": "198.51.100.7, 10.0.0.1"})
        self.assertEqual(self.s.request("GET", "/info", headers={"X-Forwarded-For": "198.51.100.7"})[0], 429)
        self.assertEqual(self.s.request("GET", "/info", headers={"X-Forwarded-For": "198.51.100.8"})[0], 200)
        self.assertEqual(self.s.request("GET", "/info")[0], 200)

    def test_refuses_weak_or_missing_access_code(self):
        for value in (None, "", "short-code-15char"[:15], "   "):
            env = {k: v for k, v in os.environ.items() if k != "ACCESS_CODE"}
            if value is not None:
                env["ACCESS_CODE"] = value
            env["PORT"] = str(free_port())
            env["DATA_DIR"] = tempfile.mkdtemp()
            self.addCleanup(shutil.rmtree, env["DATA_DIR"], True)
            res = subprocess.run([sys.executable, SERVER_PY], env=env, capture_output=True, text=True, timeout=20)
            self.assertEqual(res.returncode, 2, (value, res.stderr))
            self.assertIn("ACCESS_CODE", res.stderr)
            if value:
                self.assertNotIn(value, res.stderr + res.stdout)


# --------------------------------------------------------------------------
# SSRF protection (server started WITHOUT ALLOW_PRIVATE_URLS)
# --------------------------------------------------------------------------
class SsrfTests(unittest.TestCase):
    def setUp(self):
        self.s = ServerProc()
        self.addCleanup(self.s.close)

    def post(self, url):
        return self.s.json("POST", "/jobs", {"url": url, "quality": "SAME", "height": 0, "name": "x", "channelId": "x"})

    def test_private_and_special_addresses_are_rejected(self):
        urls = [f"http://127.0.0.1:{ORIGIN.port}/live.ts", "http://127.0.0.1/x.m3u8", "http://10.0.0.1/x.m3u8",
                "http://172.16.5.4/x", "http://192.168.1.1/x", "http://169.254.169.254/latest/meta-data/",
                "http://[::1]/x.m3u8", "http://[::1]:8080/x", "http://[::ffff:127.0.0.1]/x", "http://[fe80::1]/x",
                "http://[fd00::1]/x", "http://0.0.0.0/x", "http://100.64.0.1/x", "http://100.127.255.254/x",
                "http://224.0.0.1/x", "http://240.0.0.1/x", "http://2130706433/x", "http://0x7f000001/x",
                "http://127.1/x", "https://localhost/x", "http://[::]/x", "http://[2002:7f00:1::]/x"]
        for url in urls:
            status, body = self.post(url)
            self.assertEqual((status, body.get("error")), (400, "forbidden_address"), url)
            self.assertNotIn("127.0.0.1", json.dumps(body))
        self.assertEqual(self.s.json("GET", "/info")[1]["jobs"], 0)

    def test_non_http_schemes_and_garbage_are_bad_requests(self):
        for url in ("file:///etc/passwd", "ftp://example.com/x", "javascript:alert(1)", "concat:a|b", "rtmp://example.com/x",
                    "http://", "", "http://exa mple.com/x", "http://example.com/\nx", "http://[::1", 5, None, ["http://a/"]):
            status, body = self.post(url)
            self.assertEqual((status, body.get("error")), (400, "bad_request"), url)

    def test_public_literal_address_is_accepted(self):
        status, job = self.post("http://93.184.216.34/live.ts")        # example.com; egress is blocked here, not the check
        self.assertEqual(status, 201, job)
        self.assertEqual(self.s.request("DELETE", f"/jobs/{job['id']}")[0], 204)


# --------------------------------------------------------------------------
# Pure functions
# --------------------------------------------------------------------------
MASTER = """#EXTM3U
#EXT-X-VERSION:6
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="en",DEFAULT=YES,URI="audio/en.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2",AUDIO="aud"
low/index.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,CODECS="avc1.64001f,mp4a.40.2",AUDIO="aud"

https://cdn.example.com/hi/index.m3u8?t=1
#EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS="mp4a.40.2"
audio-only.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=426x240,CODECS="avc1.42c00d,mp4a.40.2"
#EXT-X-PROGRAM-DATE-TIME:2024-01-01T00:00:00Z
tiny.m3u8
#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=100000,RESOLUTION=1280x720,URI="iframe.m3u8"
"""


class PureFunctionTests(unittest.TestCase):
    def variants(self):
        variants, groups = srv.parse_master(MASTER, "https://host.example/path/master.m3u8")
        return variants, groups

    def test_parse_master(self):
        variants, groups = self.variants()
        self.assertEqual([v.height for v in variants], [360, 720, 0, 240])
        self.assertEqual(variants[0].uri, "https://host.example/path/low/index.m3u8")      # relative -> absolute
        self.assertEqual(variants[1].uri, "https://cdn.example.com/hi/index.m3u8?t=1")     # blank line skipped
        self.assertTrue(variants[2].audio_only)
        self.assertEqual(variants[3].uri, "https://host.example/path/tiny.m3u8")           # tag between STREAM-INF and URI
        self.assertEqual(groups, {"aud"})
        self.assertEqual(srv.parse_attrs('A=1,CODECS="avc1,mp4a",B="x"'), {"A": "1", "CODECS": "avc1,mp4a", "B": "x"})

    def test_pick_variant(self):
        variants, _ = self.variants()
        pick = lambda q, h: srv.pick_variant(variants, q, h).height
        self.assertEqual(pick("BEST", 0), 720)
        self.assertEqual(pick("SAME", 0), 720)                  # unknown screen height -> BEST
        self.assertEqual(pick("SAME", 300), 240)                # 60 vs 60: tie -> lower bandwidth
        self.assertEqual(pick("SAME", 400), 360)
        self.assertEqual(pick("SAME", 1080), 720)
        self.assertEqual(pick("SAVER", 1080), 360)              # tallest <= 480, audio-only ignored
        self.assertIsNone(srv.pick_variant([], "BEST", 0))
        only_big = [v for v in variants if v.height == 720]
        self.assertEqual(srv.pick_variant(only_big, "SAVER", 0).height, 720)   # nothing <= 480 -> the lowest we have

    def test_pick_variant_unknown_heights(self):
        vs = [srv.Variant("a", 100, 0, None, False), srv.Variant("b", 900, 0, None, False)]
        self.assertEqual(srv.pick_variant(vs, "BEST", 500).uri, "b")
        self.assertEqual(srv.pick_variant(vs, "SAME", 500).uri, "b")
        self.assertEqual(srv.pick_variant(vs, "SAVER", 500).uri, "a")

    def test_ip_is_public(self):
        import ipaddress
        for bad in ("127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.0.1", "169.254.169.254", "100.64.0.1", "0.0.0.0",
                    "224.0.0.1", "240.0.0.1", "255.255.255.255", "::1", "::", "fe80::1", "fc00::1", "ff02::1",
                    "::ffff:10.0.0.1", "2002:0a00:0001::", "64:ff9b::7f00:1"):
            self.assertFalse(srv.ip_is_public(ipaddress.ip_address(bad)), bad)
        for good in ("8.8.8.8", "93.184.216.34", "2606:4700:4700::1111"):
            self.assertTrue(srv.ip_is_public(ipaddress.ip_address(good)), good)

    def test_parse_range(self):
        pr = srv.parse_range
        self.assertEqual(pr("bytes=10-", 100), (10, 99))
        self.assertEqual(pr("bytes=10-20", 100), (10, 20))
        self.assertEqual(pr("bytes=90-500", 100), (90, 99))
        self.assertEqual(pr("bytes=-10", 100), (90, 99))
        self.assertEqual(pr("bytes=-500", 100), (0, 99))
        self.assertEqual(pr("bytes=100-", 100), "unsatisfiable")
        self.assertEqual(pr("bytes=-0", 100), "unsatisfiable")
        for ignored in (None, "", "bytes=0-1,5-6", "items=0-1", "bytes=-", "bytes=5-2", "bytes=a-b", "bytes=" + "9" * 5000 + "-"):
            self.assertIsNone(pr(ignored, 100), ignored)

    def test_humanize_never_leaks_urls(self):
        tail = (b"[http @ 0x5581] HTTP error 403 Forbidden\n[in#0 @ 0x55] Error opening input: Server returned 403 Forbidden "
                b"(access denied)\nError opening input file https://secret.example/live/TOKEN123/index.m3u8?sig=abc.\n")
        text = srv.humanize_ffmpeg(tail)
        self.assertIn("403", text)
        for leak in ("secret", "TOKEN123", "sig=", "http"):
            self.assertNotIn(leak, text)
        odd = srv.humanize_ffmpeg(b"[mpegts @ 0x1] Something odd /tmp/opentv-recordings/abc/rec.ts https://x.example/y happened\n")
        self.assertNotIn("x.example", odd)
        self.assertNotIn("/tmp", odd)
        self.assertEqual(srv.humanize_ffmpeg(b"[tcp @ 0x1] Connection to tcp://h:1 failed: Connection refused\n"),
                         "The channel's server refused the connection")
        self.assertTrue(srv.humanize_ffmpeg(b""))

    def test_safe_filename(self):
        name = srv.safe_filename('Das Erste "HD" ünï/../x', 1_700_000_000_000)
        self.assertTrue(name.isascii() and name.endswith(".ts"), name)
        self.assertNotIn('"', name)
        self.assertNotIn("/", name)
        self.assertTrue(srv.safe_filename("", 0).startswith("recording-"))

    def test_config_validation(self):
        with self.assertRaises(srv.ConfigError):
            srv.Config({"ACCESS_CODE": "x" * 15})
        with self.assertRaises(srv.ConfigError):
            srv.Config({"ACCESS_CODE": "x" * 16, "MAX_RUNNING": "lots"})
        cfg = srv.Config({"ACCESS_CODE": "x" * 16})
        self.assertEqual((cfg.port, cfg.data_dir, cfg.away_limit_ms, cfg.max_job_s, cfg.max_running, cfg.max_jobs),
                         (10000, "/tmp/opentv-recordings", 1800000, 21600, 2, 30))
        self.assertEqual((cfg.min_free_bytes, cfg.retention_ms, cfg.allow_private), (300 * 2**20, 72 * 3600 * 1000, False))

    def test_prune_keeps_at_most_max_jobs(self):
        d = tempfile.mkdtemp(prefix="opentv-prune-")
        self.addCleanup(shutil.rmtree, d, True)
        mgr = srv.JobManager(srv.Config({"ACCESS_CODE": "x" * 16, "DATA_DIR": d, "MAX_JOBS": "5"}))
        now = srv.now_ms()
        for i in range(8):
            jid = f"job-{i:02d}-" + "a" * 12
            job = srv.Job(jid, "n", "c", 1000, os.path.join(d, jid))
            os.makedirs(job.dir)
            job.state, job.reason, job.bytes = "done", "USER", 10
            job.created_ms, job.ended_ms = now - (100 - i) * 1000, now - (100 - i) * 1000
            job.done_event.set()
            mgr.jobs[jid] = job
        mgr.prune()
        self.assertEqual(sorted(mgr.jobs), [f"job-{i:02d}-" + "a" * 12 for i in range(3, 8)])      # oldest three dropped
        self.assertEqual(len(os.listdir(d)), 5)
        mgr.prune(limit=4)                                                                    # room for one more
        self.assertEqual(len(mgr.jobs), 4)


# --------------------------------------------------------------------------
# The recorder against the local origin
# --------------------------------------------------------------------------
class RecorderTests(JobTestCase):
    def test_validation_and_unknown_routes(self):
        s = self.S()
        for body in (b"", b"not json", b"[]", b'{"quality":"BEST"}', b'{"url":"http://127.0.0.1/x","quality":"ULTRA"}',
                     b'{"url":"http://127.0.0.1/x","height":"tall"}', b'{"url":"http://127.0.0.1/x","height":-1}',
                     b'{"url":"http://127.0.0.1/x","height":true}', b'{"url":"http://127.0.0.1/x","name":5}'):
            status, payload = s.json("POST", "/jobs", body)
            self.assertEqual((status, payload["error"]), (400, "bad_request"), body)
        self.assertIn("detail", s.json("POST", "/jobs", b"not json")[1])
        self.assertEqual(s.json("GET", "/jobs/" + "a" * 22), (404, {"error": "not_found", "detail": "no such job"}))
        self.assertEqual(s.json("GET", "/jobs/short")[0], 404)
        self.assertEqual(s.json("GET", "/jobs/../etc/passwd")[0], 404)
        self.assertEqual(s.json("POST", "/jobs/" + "a" * 22 + "/stop", {})[0], 404)
        self.assertEqual(s.request("GET", "/jobs/" + "a" * 22 + "/file")[0], 404)
        self.assertEqual(s.request("DELETE", "/jobs/" + "a" * 22)[0], 404)
        self.assertEqual(s.json("GET", "/nope")[0], 404)
        self.assertEqual(s.json("PUT", "/jobs")[0], 405)
        # a rejected request with a body must not corrupt a keep-alive connection
        conn = http.client.HTTPConnection("127.0.0.1", s.port, timeout=10)
        hdrs = {"Authorization": f"Bearer {CODE}"}
        conn.request("POST", "/jobs/" + "a" * 22 + "/stop", body=b'{"keepMs": 5}', headers=hdrs)
        r = conn.getresponse(); r.read()
        self.assertEqual(r.status, 404)
        conn.request("GET", "/info", headers=hdrs)
        r = conn.getresponse(); r.read()
        self.assertEqual(r.status, 200)
        conn.close()

    def test_lifecycle_download_ranges_delete(self):
        s = self.S()
        job = self.create("/live/v1/index.m3u8", name="Chan: One/é \"x\"", channelId="ch-42")
        self.assertEqual(len(job["id"]) >= 16, True)
        self.assertEqual(job["state"], "starting")
        self.assertEqual((job["name"], job["channelId"], job["extension"], job["awayLimitMs"]), ("Chan: One/é \"x\"", "ch-42", "ts", 6000))
        self.assertEqual(set(job), {"id", "state", "reason", "detail", "name", "channelId", "createdAtMs", "startedAtMs", "endedAtMs",
                                    "durationMs", "bytes", "awayLimitMs", "awayLeftMs", "extension", "fileRev",
                                    "stopAfterMs", "elapsedMs", "paused", "onBreak"})
        self.assertNotIn(str(ORIGIN.port), json.dumps(job))
        jid = job["id"]
        first = self.recording(jid)
        self.assertIsNotNone(first["startedAtMs"])
        self.assertLessEqual(first["awayLeftMs"], 6000)
        # listed (newest first) and bytes keep growing
        listing = s.json("GET", "/jobs")[1]["jobs"]
        self.assertEqual(listing[0]["id"], jid)
        later = self.wait(jid, lambda j: j["bytes"] > first["bytes"] + 20_000, 20, what="growing file")
        self.assertGreater(later["durationMs"], 0)
        # a heartbeat resets awayLeftMs
        time.sleep(2.5)
        self.assertLess(s.json("GET", "/jobs")[1]["jobs"][0]["awayLeftMs"], 4500)     # list is not a heartbeat
        self.assertGreater(self.get(jid)["awayLeftMs"], 5000)                          # GET /jobs/{id} is
        # the file can be fetched while recording, as far as it has got
        for method in ("GET", "HEAD"):
            self.assertEqual(self.download(jid, method=method)[0], 200)
        # stop (idempotent)
        stopped = s.json("POST", f"/jobs/{jid}/stop", {"keepMs": None})
        self.assertEqual(stopped[0], 200)
        done = stopped[1]
        self.assertEqual((done["state"], done["reason"], done["awayLeftMs"]), ("done", "USER", None))
        self.assertGreater(done["bytes"], later["bytes"] - 1)
        self.assertIsNotNone(done["endedAtMs"])
        self.assertEqual(s.json("POST", f"/jobs/{jid}/stop", {"keepMs": 1000})[1], done)       # no re-trim
        self.assertEqual(s.json("POST", f"/jobs/{jid}/stop")[1], done)                           # empty body is fine
        self.assertEqual(self.get(jid), done)
        # full download
        status, headers, payload = self.download(jid)
        self.assertEqual(status, 200)
        self.assertEqual(len(payload), done["bytes"])
        self.assertEqual(headers["content-length"], str(done["bytes"]))
        self.assertEqual((headers["content-type"], headers["accept-ranges"]), ("video/mp2t", "bytes"))
        disposition = headers["content-disposition"]
        self.assertTrue(disposition.startswith('attachment; filename="') and disposition.isascii(), disposition)
        self.assertNotIn("/", disposition)
        path = self.tmp("full.ts")
        with open(path, "wb") as f:
            f.write(payload)
        self.assertGreater(duration_of(path), 3)
        # HEAD
        status, hh, body = self.download(jid, method="HEAD")
        self.assertEqual((status, hh["content-length"], body), (200, str(len(payload)), b""))
        # ranges
        size = len(payload)
        cases = {"bytes=1000-": (1000, size - 1), "bytes=0-": (0, size - 1), "bytes=100-199": (100, 199),
                 f"bytes={size - 50}-{size + 999}": (size - 50, size - 1), "bytes=-300": (size - 300, size - 1),
                 f"bytes=-{size + 5}": (0, size - 1)}
        for header, (a, b) in cases.items():
            status, rh, body = self.download(jid, headers={"Range": header})
            self.assertEqual(status, 206, header)
            self.assertEqual(rh["content-range"], f"bytes {a}-{b}/{size}", header)
            self.assertEqual(body, payload[a:b + 1], header)
            self.assertEqual(rh["content-length"], str(b - a + 1))
        for header in (f"bytes={size}-", f"bytes={size + 10}-{size + 20}", "bytes=-0"):
            status, rh, body = self.download(jid, headers={"Range": header})
            self.assertEqual(status, 416, header)
            self.assertEqual(rh["content-range"], f"bytes */{size}")
        self.assertEqual(self.download(jid, headers={"Range": "bytes=5-9"}, method="HEAD")[0], 206)
        # resume: first 1000 bytes, then bytes=1000- must complete the same file
        part1 = self.download(jid, headers={"Range": "bytes=0-999"})[2]
        part2 = self.download(jid, headers={"Range": "bytes=1000-"})[2]
        self.assertEqual(part1 + part2, payload)
        # delete (idempotent: second call 404) removes the files
        job_dir = os.path.join(s.data_dir, jid)
        self.assertTrue(os.path.isdir(job_dir))
        self.assertEqual(s.request("DELETE", f"/jobs/{jid}")[0], 204)
        self.assertFalse(os.path.exists(job_dir))
        self.assertEqual(s.json("GET", f"/jobs/{jid}")[0], 404)
        self.assertEqual(s.request("DELETE", f"/jobs/{jid}")[0], 404)
        self.assertEqual(s.request("GET", f"/jobs/{jid}/file")[0], 404)

    def test_stop_with_keep_ms_trims_the_file(self):
        s = self.S()
        a = self.create("/live/v0/index.m3u8", name="trim")
        b = self.create("/live/v0/index.m3u8", name="no trim")
        deadline = time.time() + 40
        while not all(self.get(j["id"])["durationMs"] >= 9000 for j in (a, b)):      # polls both: both stay alive
            self.assertLess(time.time(), deadline, "9 s of recording")
            time.sleep(0.4)
        for bad in (-5, 0, "x", 1.5, True):
            self.assertEqual(s.json("POST", f"/jobs/{a['id']}/stop", {"keepMs": bad})[0], 400, bad)
        self.assertEqual(self.get(a["id"])["state"], "recording")
        status, trimmed = s.json("POST", f"/jobs/{a['id']}/stop", {"keepMs": 4000})
        self.assertEqual((status, trimmed["state"], trimmed["reason"]), (200, "done", "USER"))
        status, whole = s.json("POST", f"/jobs/{b['id']}/stop", {"keepMs": 10 ** 9})   # larger than recorded: untouched
        self.assertEqual((status, whole["state"], whole["reason"]), (200, "done", "USER"))
        pa, pb = self.tmp("a.ts"), self.tmp("b.ts")
        self.save_file(a["id"], pa)
        self.save_file(b["id"], pb)
        da, db = duration_of(pa), duration_of(pb)
        self.assertAlmostEqual(da, 4.0, delta=2.0)
        self.assertGreater(db, 8.0)
        self.assertEqual(os.path.getsize(pa), trimmed["bytes"])
        self.assertLess(trimmed["bytes"], whole["bytes"])
        self.assertAlmostEqual(trimmed["durationMs"], 4000, delta=500)
        self.assertEqual(s.json("POST", f"/jobs/{a['id']}/stop", {"keepMs": 1000})[1], trimmed)    # idempotent, no re-trim
        self.assertFalse(os.path.exists(os.path.join(s.data_dir, a["id"], "trim.ts")))

    def test_quality_selection_end_to_end(self):
        master = "/live/master.m3u8"
        jobs = {"SAVER": self.create(master, quality="SAVER", height=1080),
                "BEST": self.create(master, quality="BEST", height=0)}
        for job in jobs.values():
            self.wait(job["id"], lambda j: j["state"] == "recording" and j["bytes"] > 150_000, 40, what="data")
        got = {}
        for name, job in jobs.items():
            self.S().json("POST", f"/jobs/{job['id']}/stop", {})
            path = self.tmp(name + ".ts")
            self.save_file(job["id"], path)
            got[name] = video_height(path)
        self.assertEqual(got, {"SAVER": 180, "BEST": 540})
        # SAME follows the phone's height
        same = self.create(master, quality="SAME", height=200)
        self.recording(same["id"], 100_000)
        self.S().json("POST", f"/jobs/{same['id']}/stop", {})
        path = self.tmp("same.ts")
        self.save_file(same["id"], path)
        self.assertEqual(video_height(path), 180)

    def test_direct_live_ts(self):
        before = ORIGIN.hits["/live.ts"]
        job = self.create("/live.ts", name="direct")
        first = self.recording(job["id"], 60_000)
        self.wait(job["id"], lambda j: j["bytes"] > first["bytes"] + 30_000 and j["durationMs"] >= 3000, 20, what="growth")
        done = self.S().json("POST", f"/jobs/{job['id']}/stop", {})[1]
        self.assertEqual((done["state"], done["reason"]), ("done", "USER"))
        self.assertEqual(ORIGIN.hits["/live.ts"] - before, 1)             # no probe connection, ffmpeg got the only one
        path = self.tmp("d.ts")
        self.save_file(job["id"], path)
        self.assertEqual(video_height(path), 180)

    def test_finite_streams_end_by_themselves(self):
        direct = self.create("/vod.ts", name="finite ts")
        hls = self.create("/vod/index.m3u8", name="finite hls")
        for job in (direct, hls):
            done = self.wait(job["id"], lambda j: j["state"] in ("done", "failed"), 40, what="end of stream")
            self.assertEqual((done["state"], done["reason"]), ("done", "ENDED"), done)
            self.assertGreater(done["bytes"], 50_000)
            self.assertAlmostEqual(done["durationMs"], 12000, delta=3000)
            self.assertIsNone(done["awayLeftMs"])
            path = self.tmp("v.ts")
            self.save_file(job["id"], path)
            self.assertAlmostEqual(duration_of(path), 12, delta=3)

    def test_relaunch_appends_after_the_stream_drops(self):
        before = ORIGIN.hits["/flaky.ts"]
        job = self.create("/flaky.ts?secs=4", name="flaky")
        first = self.wait(job["id"], lambda j: j["state"] == "recording" and j["bytes"] > 100_000, 20, what="first run")
        self.wait(job["id"], lambda j: ORIGIN.hits["/flaky.ts"] - before >= 2, 25, what="relaunch")
        later = self.wait(job["id"], lambda j: j["bytes"] > first["bytes"] + 100_000 and j["durationMs"] >= 6500, 25,
                          what="more bytes after relaunch")
        self.assertEqual(later["state"], "recording")
        self.S().json("POST", f"/jobs/{job['id']}/stop", {})
        path = self.tmp("flaky.ts")
        self.save_file(job["id"], path)
        self.assertGreater(duration_of(path), 6)                          # both runs are in the one file

    def test_unreachable_streams_fail_with_a_readable_detail(self):
        missing = self.create("/does-not-exist.m3u8", name="missing")
        refused = self.create("http://127.0.0.1:1/x.ts", name="refused")
        for job, word in ((missing, "404"), (refused, "refused")):
            failed = self.wait(job["id"], lambda j: j["state"] == "failed", 40, what="failure")
            self.assertIn(failed["reason"], ("ERROR", "NO_DATA"))
            self.assertEqual(failed["bytes"], 0)
            self.assertIn(word, failed["detail"])
            for leak in ("127.0.0.1", "does-not-exist", ".m3u8", "http"):
                self.assertNotIn(leak, failed["detail"])
            self.assertIsNone(failed["awayLeftMs"])
            self.assertEqual(self.download(job["id"])[0], 404)
            self.assertEqual(self.S().json("POST", f"/jobs/{job['id']}/stop", {})[1], failed)

    def test_phone_away_stops_but_heartbeats_keep_it_alive(self):
        s = self.S()
        job = self.create("/live/v0/index.m3u8", name="away")
        jid = job["id"]
        self.recording(jid)
        end = time.time() + 8.5                         # longer than AWAY_LIMIT_SECONDS=6
        while time.time() < end:
            current = self.get(jid)                     # heartbeat
            self.assertEqual(current["state"], "recording", current)
            time.sleep(1)
        # now go silent (the list endpoint is not a heartbeat) and wait for the watchdog
        deadline = time.time() + 20
        while time.time() < deadline:
            row = [j for j in s.json("GET", "/jobs")[1]["jobs"] if j["id"] == jid][0]
            if row["state"] != "recording":
                break
            time.sleep(0.5)
        self.assertEqual((row["state"], row["reason"]), ("done", "PHONE_AWAY"), row)
        self.assertGreater(row["bytes"], 50_000)
        self.assertGreaterEqual(row["endedAtMs"] - row["createdAtMs"], 6000)
        self.assertEqual(len(self.download(jid)[2]), row["bytes"])      # the file is kept

    def test_late_stop_after_phone_away_trims_to_where_the_viewer_stopped(self):
        s = self.S()
        job = self.create("/live/v0/index.m3u8", name="late")
        jid = job["id"]
        self.recording(jid)
        deadline = time.time() + 30                     # go silent: the watchdog ends it (AWAY_LIMIT_SECONDS=6)
        while time.time() < deadline:
            row = [j for j in s.json("GET", "/jobs")[1]["jobs"] if j["id"] == jid][0]
            if row["state"] != "recording":
                break
            time.sleep(0.5)
        self.assertEqual((row["state"], row["reason"]), ("done", "PHONE_AWAY"), row)
        self.assertGreater(row["durationMs"], 5000)
        self.assertEqual(row["fileRev"], 0)
        # a stop without a length changes nothing (the phone was away: that is what the note will say)
        self.assertEqual(s.json("POST", f"/jobs/{jid}/stop", {"keepMs": None})[1]["reason"], "PHONE_AWAY")
        # a stop that the phone pressed earlier arrives late: cut back to that point
        status, cut = s.json("POST", f"/jobs/{jid}/stop", {"keepMs": 3000})
        self.assertEqual((status, cut["state"], cut["reason"]), (200, "done", "USER"), cut)
        self.assertAlmostEqual(cut["durationMs"], 3000, delta=500)
        self.assertEqual(cut["fileRev"], 1, "the file was rewritten: what a client fetched before no longer matches")
        self.assertLess(cut["bytes"], row["bytes"])
        path = self.tmp("late.ts")
        self.save_file(jid, path)
        self.assertAlmostEqual(duration_of(path), 3.0, delta=2.0)
        self.assertEqual(os.path.getsize(path), cut["bytes"])
        # only once, and it is remembered
        self.assertEqual(s.json("POST", f"/jobs/{jid}/stop", {"keepMs": 1000})[1], cut)
        self.assertEqual(self.get(jid), cut)

    def test_busy_when_max_running_reached(self):
        s = self.S()
        a, b = self.create("/live/v0/index.m3u8"), self.create("/live/v0/index.m3u8")
        status, payload = s.json("POST", "/jobs", {"url": ORIGIN.url("/live/v0/index.m3u8"), "name": "3rd"})
        self.assertEqual((status, payload["error"]), (429, "busy"))
        self.assertEqual(s.json("GET", "/info")[1]["running"], 2)
        self.assertEqual(s.request("DELETE", f"/jobs/{a['id']}")[0], 204)
        c = self.create("/live/v0/index.m3u8")                         # a slot is free again
        self.assertEqual(c["state"], "starting")


class RestartTests(JobTestCase):
    def new_server(self, **env):
        s = ServerProc(ALLOW_PRIVATE_URLS=1, AWAY_LIMIT_SECONDS=120, **env)
        self.addCleanup(s.close)
        self.srv_proc = s
        return s

    def ffmpeg_children(self, data_dir):
        found = []
        for pid in os.listdir("/proc"):
            if pid.isdigit():
                try:
                    with open(f"/proc/{pid}/cmdline", "rb") as f:
                        cmd = f.read().decode("utf-8", "replace")
                except OSError:
                    continue
                if data_dir in cmd and "ffmpeg" in cmd:
                    found.append(pid)
        return found

    def test_sigkill_then_restart_marks_job_restart(self):
        s = self.new_server()
        job = self.create("/live.ts", name="crash")
        jid = job["id"]
        before = self.wait(jid, lambda j: j["state"] == "recording" and j["bytes"] > 300_000, 30, what="data")
        s.stop(signal.SIGKILL)                                          # no chance to clean up
        deadline = time.time() + 15
        while self.ffmpeg_children(s.data_dir) and time.time() < deadline:
            time.sleep(0.3)
        self.assertEqual(self.ffmpeg_children(s.data_dir), [], "ffmpeg orphan survived the server")
        s2 = ServerProc(data_dir=s.data_dir, port=s.port, ALLOW_PRIVATE_URLS=1, AWAY_LIMIT_SECONDS=120)
        self.addCleanup(s2.close)
        self.srv_proc = s2
        again = self.get(jid)
        self.assertEqual((again["state"], again["reason"]), ("done", "RESTART"), again)
        size = os.path.getsize(os.path.join(s.data_dir, jid, "rec.ts"))
        self.assertEqual(again["bytes"], size)
        self.assertGreaterEqual(again["bytes"], before["bytes"])
        self.assertGreater(again["durationMs"], 2000)
        self.assertIsNotNone(again["endedAtMs"])
        self.assertEqual(len(self.download(jid)[2]), size)
        with open(os.path.join(s.data_dir, jid, "job.json"), encoding="utf-8") as f:
            stored = f.read()
        self.assertNotIn(str(ORIGIN.port), stored)                       # the url is never persisted
        self.assertEqual(s2.json("GET", "/info")[1]["jobs"], 1)
        self.assertEqual(s2.request("DELETE", f"/jobs/{jid}")[0], 204)

    def test_sigterm_stops_ffmpeg_and_keeps_the_file(self):
        s = self.new_server()
        job = self.create("/live.ts", name="term")
        jid = job["id"]
        self.wait(jid, lambda j: j["state"] == "recording" and j["bytes"] > 200_000, 30, what="data")
        t0 = time.time()
        self.assertEqual(s.stop(signal.SIGTERM), 0)
        self.assertLess(time.time() - t0, 12)
        self.assertEqual(self.ffmpeg_children(s.data_dir), [])
        with open(os.path.join(s.data_dir, jid, "job.json"), encoding="utf-8") as f:
            stored = json.load(f)
        self.assertEqual((stored["state"], stored["reason"]), ("done", "RESTART"))
        self.assertGreater(stored["bytes"], 200_000)
        s2 = ServerProc(data_dir=s.data_dir, port=s.port, ALLOW_PRIVATE_URLS=1)
        self.addCleanup(s2.close)
        self.srv_proc = s2
        self.assertEqual(self.get(jid)["reason"], "RESTART")
        self.assertEqual(len(self.download(jid)[2]), stored["bytes"])

    def test_retention_removes_old_finished_jobs(self):
        s = self.new_server(RETENTION_HOURS="0.0008")                   # ~3 s
        job = self.create("/vod.ts")
        self.wait(job["id"], lambda j: j["state"] == "done", 30, what="done")
        deadline = time.time() + 20
        while time.time() < deadline and s.json("GET", f"/jobs/{job['id']}")[0] != 404:
            time.sleep(0.5)
        self.assertEqual(s.json("GET", f"/jobs/{job['id']}")[0], 404)
        self.assertFalse(os.path.exists(os.path.join(s.data_dir, job["id"])))

    def test_stalled_start_fails_with_no_data(self):
        # A server that accepts the connection but never answers: ffmpeg waits, the watchdog gives up.
        sock = socket.socket()
        sock.bind(("127.0.0.1", 0))
        sock.listen(8)
        self.addCleanup(sock.close)
        s = self.new_server(START_TIMEOUT_SECONDS=4)
        job = self.create(f"http://127.0.0.1:{sock.getsockname()[1]}/stall.ts")
        failed = self.wait(job["id"], lambda j: j["state"] == "failed", 20, what="start timeout")
        self.assertEqual(failed["reason"], "NO_DATA")
        self.assertIn("did not send any data", failed["detail"])
        self.assertEqual(self.ffmpeg_children(s.data_dir), [])


class LimitTests(JobTestCase):
    """Safety limits: each case gets its own server with tiny limits."""

    def new_server(self, **env):
        s = ServerProc(ALLOW_PRIVATE_URLS=1, AWAY_LIMIT_SECONDS=120, **env)
        self.addCleanup(s.close)
        self.srv_proc = s
        return s

    def test_time_limit(self):
        self.new_server(MAX_JOB_SECONDS=4)
        job = self.create("/live.ts")
        done = self.wait(job["id"], lambda j: j["state"] != "recording" and j["state"] != "starting", 30, what="time limit")
        self.assertEqual((done["state"], done["reason"]), ("done", "TIME_LIMIT"), done)
        self.assertGreaterEqual(done["durationMs"], 4000)
        self.assertGreater(len(self.download(job["id"])[2]), 10_000)

    def test_no_data_after_the_channel_goes_silent(self):
        self.new_server(NO_DATA_SECONDS=4)
        job = self.create("/stalls.ts")
        first = self.wait(job["id"], lambda j: j["bytes"] > 0, 20, what="first bytes")
        done = self.wait(job["id"], lambda j: j["state"] == "done", 30, what="NO_DATA stop")
        self.assertEqual(done["reason"], "NO_DATA", done)
        self.assertGreaterEqual(done["bytes"], first["bytes"])
        self.assertIn("stopped sending", done["detail"])
        self.assertEqual(len(self.download(job["id"])[2]), done["bytes"])      # what arrived is kept

    def test_disk_full_rejects_new_jobs(self):
        s = self.new_server(MIN_FREE_MB=100_000_000)
        status, payload = s.json("POST", "/jobs", {"url": ORIGIN.url("/live.ts"), "name": "x"})
        self.assertEqual((status, payload["error"]), (507, "disk_full"))

    def test_disk_full_stops_a_running_job(self):
        # In-process manager so free space can be faked.
        d = tempfile.mkdtemp(prefix="opentv-disk-")
        self.addCleanup(shutil.rmtree, d, True)
        mgr = srv.JobManager(srv.Config({"ACCESS_CODE": "x" * 16, "DATA_DIR": d, "ALLOW_PRIVATE_URLS": "1"}))
        mgr.start_watchdog()
        job = mgr.create(ORIGIN.url("/live.ts"), "SAME", 0, "disk", "c")
        self.addCleanup(lambda: (setattr(mgr, "closing", True), mgr.request_stop(job, "USER"), job.done_event.wait(20)))
        deadline = time.time() + 20
        while job.bytes < 30_000 and time.time() < deadline:
            time.sleep(0.2)
        self.assertGreater(job.bytes, 0)
        mgr.free_bytes = lambda: 0                                              # the disk "fills up"
        self.assertTrue(job.done_event.wait(15), "job did not stop")
        self.assertEqual((job.state, job.reason), ("done", "DISK_FULL"))
        self.assertGreater(job.bytes, 0)


# --------------------------------------------------------------------------
# The viewer's timer: stop time, breaks, pause / resume
# --------------------------------------------------------------------------
def ts_packet(pcr_ticks=None, pid=0x100, payload_byte=0xAB) -> bytes:
    """One 188-byte MPEG-TS packet, with a PCR (27 MHz ticks) in its adaptation field when given."""
    if pcr_ticks is None:
        return bytes([0x47, pid >> 8, pid & 0xFF, 0x10]) + bytes([payload_byte]) * 184
    base, ext = divmod(pcr_ticks, 300)
    pcr = bytes([(base >> 25) & 0xFF, (base >> 17) & 0xFF, (base >> 9) & 0xFF, (base >> 1) & 0xFF,
                 ((base & 1) << 7) | 0x7E | (ext >> 8), ext & 0xFF])
    adaptation = bytes([7, 0x10]) + pcr                       # length 7: flags + 6 bytes of PCR
    body = adaptation + bytes([0xFF]) * (184 - len(adaptation))
    return bytes([0x47, pid >> 8, pid & 0xFF, 0x30]) + body


class PcrClockTests(unittest.TestCase):
    def test_reads_a_pcr(self):
        self.assertIsNone(srv.pcr_of_chunk(ts_packet() * 3, 0))
        for ticks in (0, 1, 299, 300, 27_000_000, 123_456_789_012):
            self.assertEqual(srv.pcr_of_chunk(ts_packet(ticks), 0), ticks)

    def test_takes_the_last_pcr_of_a_chunk_and_respects_the_start_offset(self):
        chunk = ts_packet(27_000_000) + ts_packet() + ts_packet(54_000_000) + ts_packet()
        self.assertEqual(srv.pcr_of_chunk(chunk, 0), 54_000_000)
        shifted = b"\x01\x02\x03" + chunk                          # the chunk starts 3 bytes into a packet
        self.assertEqual(srv.pcr_of_chunk(shifted, 3), 54_000_000)
        self.assertIsNone(srv.pcr_of_chunk(b"", 0))
        self.assertIsNone(srv.pcr_of_chunk(b"\x47" * 20, 0))

    def test_clock_counts_milliseconds_from_the_first_pcr(self):
        clock = srv.PcrClock()
        self.assertEqual(clock.feed(ts_packet(), 0), 0)                         # no PCR yet
        self.assertEqual(clock.feed(ts_packet(90_000_000), 188), 0)             # the first PCR is time zero
        self.assertEqual(clock.feed(ts_packet(90_000_000 + 27_000_000 * 5), 376), 5_000)
        self.assertEqual(clock.feed(ts_packet(), 564), 5_000)                   # a chunk without PCR: unchanged

    def test_clock_never_goes_backwards_and_survives_a_wrap_or_a_jump(self):
        clock = srv.PcrClock()
        clock.feed(ts_packet(27_000_000 * 100), 0)
        self.assertEqual(clock.feed(ts_packet(27_000_000 * 102), 188), 2_000)
        self.assertEqual(clock.feed(ts_packet(27_000_000 * 90), 376), 2_000)    # jumped back: ignored
        self.assertEqual(clock.feed(ts_packet(27_000_000 * 91), 564), 3_000)    # and counting carries on from there
        self.assertEqual(clock.feed(ts_packet(27_000_000 * 91 + 27_000_000 * 3600), 752), 3_000)   # a huge jump: ignored
        wrap = srv.PCR_WRAP
        clock = srv.PcrClock()
        clock.feed(ts_packet(wrap - 27_000_000), 0)                             # 1 s before the counter wraps
        self.assertEqual(clock.feed(ts_packet(27_000_000), 188), 2_000)         # 1 s after it


class RecordPlanUnitTests(unittest.TestCase):
    def test_a_plain_plan_does_nothing(self):
        plan = srv.RecordPlan()
        self.assertTrue(plan.is_plain)
        self.assertFalse(plan.stop_due(10 ** 12))
        self.assertFalse(plan.in_break(5))

    def test_stop_time_and_breaks(self):
        plan = srv.RecordPlan(60_000, [(10_000, 5_000)])
        self.assertFalse(plan.is_plain)
        self.assertFalse(plan.stop_due(59_999))
        self.assertTrue(plan.stop_due(60_000))
        self.assertFalse(plan.in_break(9_999))
        self.assertTrue(plan.in_break(10_000))
        self.assertTrue(plan.in_break(14_999))
        self.assertFalse(plan.in_break(15_000))                                  # the end is not part of the break

    def test_breaks_are_sorted_joined_and_cleaned(self):
        plan = srv.RecordPlan(0, [(30_000, 5_000), (10_000, 5_000), (12_000, 10_000), (50_000, 0), (70_000, -3000), (-5000, 8000)])
        self.assertEqual(plan.breaks, [(0, 3_000), (10_000, 22_000), (30_000, 35_000)])
        self.assertEqual(srv.RecordPlan(0, [(10_000, 5_000), (15_000, 5_000)]).breaks, [(10_000, 20_000)])   # touching

    def test_breaks_are_cut_to_the_stop_time_and_limited_in_number(self):
        self.assertEqual(srv.RecordPlan(60_000, [(50_000, 30_000), (70_000, 5_000)]).breaks, [(50_000, 60_000)])
        many = [(i * 10_000, 5_000) for i in range(100)]
        self.assertEqual(len(srv.RecordPlan(0, many).breaks), srv.MAX_BREAKS)

    def test_parse_accepts_good_bodies(self):
        self.assertTrue(srv.RecordPlan.parse({}).is_plain)
        self.assertTrue(srv.RecordPlan.parse({"stopAfterMs": None, "breaks": None}).is_plain)
        plan = srv.RecordPlan.parse({"stopAfterMs": 90_000, "breaks": [{"startMs": 1000, "lengthMs": 500}]})
        self.assertEqual((plan.stop_after_ms, plan.breaks), (90_000, [(1000, 1500)]))
        self.assertEqual(srv.RecordPlan.parse({"stopAfterMs": srv.MAX_PLAN_MS}).stop_after_ms, srv.MAX_PLAN_MS)

    def test_parse_rejects_nonsense(self):
        bad = [{"stopAfterMs": -1}, {"stopAfterMs": True}, {"stopAfterMs": "5"}, {"stopAfterMs": 1.5},
               {"stopAfterMs": srv.MAX_PLAN_MS + 1}, {"breaks": "x"}, {"breaks": [1]}, {"breaks": [{"startMs": 1}]},
               {"breaks": [{"startMs": -1, "lengthMs": 5}]}, {"breaks": [{"startMs": 1, "lengthMs": -5}]},
               {"breaks": [{"startMs": "1", "lengthMs": 5}]}, {"breaks": [{"startMs": True, "lengthMs": 5}]},
               {"breaks": [{"startMs": 0, "lengthMs": 1}] * (srv.MAX_BREAKS + 1)}]
        for body in bad:
            with self.assertRaises(srv.ApiError, msg=str(body)) as ctx:
                srv.RecordPlan.parse(body)
            self.assertEqual(ctx.exception.status, 400)

    def test_skipping_follows_pause_and_breaks(self):
        job = srv.Job("j" * 20, "n", "c", 1000, "/nonexistent", plan=srv.RecordPlan(0, [(1_000, 2_000)]))
        self.assertFalse(job.skipping(500))
        self.assertTrue(job.skipping(1_500))                    # inside the break (1 s .. 3 s)
        self.assertFalse(job.skipping(3_500))
        job.paused = True
        self.assertTrue(job.skipping(3_500))                    # paused wins
        job.timeline_ms = 1_500
        job.paused = False
        self.assertTrue(job.skipping())                         # no argument: the job's own position

    def test_the_server_limit_gives_way_to_a_longer_stop_time(self):
        cfg = srv.Config({"ACCESS_CODE": "x" * 16})
        plain = srv.Job("j" * 20, "n", "c", 1000, "/x")
        self.assertEqual(plain.limit_ms(cfg), 21_600_000)
        long_plan = srv.Job("j" * 20, "n", "c", 1000, "/x", plan=srv.RecordPlan(10 * 3_600_000))
        self.assertEqual(long_plan.limit_ms(cfg), 10 * 3_600_000 + 60_000)
        short_plan = srv.Job("j" * 20, "n", "c", 1000, "/x", plan=srv.RecordPlan(3_600_000))
        self.assertEqual(short_plan.limit_ms(cfg), 21_600_000)


class LiveFetchTests(JobTestCase):
    """A recording can be fetched while it is still running (the phone does so, to have it already when it ends)."""

    def test_a_running_recording_can_be_fetched_in_pieces(self):
        s = self.S()
        job = self.create("/live/v0/index.m3u8", name="live fetch")
        jid = job["id"]
        first = self.recording(jid, min_bytes=60_000)
        status, headers, p1 = self.download(jid)
        self.assertEqual(status, 200)
        self.assertGreaterEqual(len(p1), first["bytes"])
        self.assertEqual(headers["content-length"], str(len(p1)))
        self.assertEqual(p1[0], 0x47, "an MPEG-TS packet starts the file")
        # the rest, from where it stopped (the recording has grown by then)
        self.wait(jid, lambda j: j["bytes"] > len(p1) + 20_000, 25, what="a growing file")
        status, headers, p2 = self.download(jid, headers={"Range": f"bytes={len(p1)}-"})
        self.assertEqual(status, 206)
        self.assertTrue(headers["content-range"].startswith(f"bytes {len(p1)}-"), headers["content-range"])
        self.assertGreater(len(p2), 0)
        # asking for what is not there yet is "nothing after that byte", not an error
        far = 10 ** 12
        status, headers, _ = self.download(jid, headers={"Range": f"bytes={far}-"})
        self.assertEqual(status, 416)
        # stop: the finished file starts with exactly what was fetched on the way
        done = s.json("POST", f"/jobs/{jid}/stop", {"keepMs": None})[1]
        self.assertEqual((done["state"], done["reason"], done["fileRev"]), ("done", "USER", 0))
        final = self.download(jid)[2]
        self.assertEqual(len(final), done["bytes"])
        self.assertEqual(final[: len(p1) + len(p2)], p1 + p2)

    def test_fetching_counts_as_a_sign_of_life(self):
        s = self.S()
        job = self.create("/live/v0/index.m3u8", name="beats")
        jid = job["id"]
        self.recording(jid)
        end = time.time() + 8.5                         # longer than AWAY_LIMIT_SECONDS=6
        while time.time() < end:
            self.download(jid, headers={"Range": "bytes=0-9"})          # no GET /jobs/{id} at all
            row = [j for j in s.json("GET", "/jobs")[1]["jobs"] if j["id"] == jid][0]    # the list is not a heartbeat
            self.assertEqual(row["state"], "recording", row)
            time.sleep(1)

    def test_nothing_to_fetch_yet(self):
        job = self.create("/live/v0/index.m3u8", name="early")
        # the very first moments: either nothing is there yet (416) or the first bytes are (200)
        self.assertIn(self.download(job["id"])[0], (200, 416))


class TimerTests(JobTestCase):
    def test_a_bad_plan_is_a_bad_request(self):
        for fields in ({"stopAfterMs": -5}, {"stopAfterMs": "soon"}, {"breaks": [{"startMs": 1}]}, {"breaks": 7}):
            status, payload = self.S().json("POST", "/jobs", dict(
                {"url": ORIGIN.url("/live.ts"), "name": "x", "channelId": "c"}, **fields))
            self.assertEqual((status, payload["error"]), (400, "bad_request"), fields)

    def test_a_stop_time_ignores_the_phone_being_away(self):
        # MAIN's away limit is 6 s: without a stop time the job would end at that point (see the PHONE_AWAY tests)
        job = self.create("/live.ts", stopAfterMs=13_000)
        self.assertEqual((job["awayLimitMs"], job["awayLeftMs"]), (0, None))
        jid = job["id"]
        self.recording(jid)
        deadline = time.time() + 60                     # silent: the list is not a heartbeat
        while True:
            row = [j for j in self.S().json("GET", "/jobs")[1]["jobs"] if j["id"] == jid][0]
            if row["state"] != "recording":
                break
            self.assertLess(time.time(), deadline, "the stop time")
            time.sleep(0.5)
        self.assertEqual((row["state"], row["reason"]), ("done", "TIMER"), row)
        self.assertAlmostEqual(row["durationMs"], 13_000, delta=3_000)
        self.assertGreater(row["endedAtMs"] - row["createdAtMs"], 9_000, "it ran well past the 6 s away limit")

    def test_a_job_without_a_stop_time_keeps_the_away_limit(self):
        job = self.create("/live.ts")
        self.assertEqual(job["awayLimitMs"], 6000)

    def test_the_job_reports_its_timer(self):
        job = self.create("/live.ts", stopAfterMs=600_000, breaks=[{"startMs": 120_000, "lengthMs": 60_000}])
        self.assertEqual((job["stopAfterMs"], job["paused"], job["onBreak"]), (600_000, False, False))
        plain = self.create("/vod.ts", name="plain")
        self.assertEqual((plain["stopAfterMs"], plain["elapsedMs"]), (0, 0))

    def test_the_stop_time_ends_the_recording(self):
        job = self.create("/live.ts", stopAfterMs=7_000)
        done = self.wait(job["id"], lambda j: j["state"] in ("done", "failed"), 50, what="the stop time")
        self.assertEqual((done["state"], done["reason"]), ("done", "TIMER"), done)
        self.assertEqual(done["detail"], "Stopped at the time you set")
        self.assertAlmostEqual(done["durationMs"], 7_000, delta=2_500)
        path = self.tmp("t.ts")
        self.save_file(job["id"], path)
        self.assertAlmostEqual(duration_of(path), 7, delta=3)
        self.assertEqual(os.path.getsize(path) % srv.TS_PACKET, 0)

    def test_a_break_is_left_out_of_the_file(self):
        job = self.create("/live.ts", stopAfterMs=14_000, breaks=[{"startMs": 4_000, "lengthMs": 5_000}])
        seen_break = False
        deadline = time.time() + 60
        while True:
            j = self.get(job["id"])
            seen_break = seen_break or j["onBreak"]
            if j["state"] in ("done", "failed"):
                break
            self.assertLess(time.time(), deadline, "the stop time")
            time.sleep(0.4)
        self.assertEqual((j["state"], j["reason"]), ("done", "TIMER"), j)
        self.assertTrue(seen_break, "the job said it was on a break")
        self.assertAlmostEqual(j["durationMs"], 9_000, delta=2_500)            # 14 s minus the 5 s break
        path = self.tmp("b.ts")
        self.save_file(job["id"], path)
        self.assertEqual(os.path.getsize(path) % srv.TS_PACKET, 0, "resumed at a whole packet")
        self.assertGreaterEqual(max_video_gap(path), 3.5, "the break shows as a gap in the timestamps")
        self.assertGreater(duration_of(path), 5)                                 # and the file still plays

    def test_a_break_at_the_start_does_not_fail_the_job(self):
        job = self.create("/live.ts", stopAfterMs=9_000, breaks=[{"startMs": 0, "lengthMs": 6_000}])
        early = self.wait(job["id"], lambda j: j["state"] == "recording", 40, what="the first data")
        self.assertEqual(early["bytes"], 0)
        self.assertTrue(early["onBreak"])
        done = self.wait(job["id"], lambda j: j["state"] in ("done", "failed"), 50, what="the stop time")
        self.assertEqual((done["state"], done["reason"]), ("done", "TIMER"), done)
        self.assertGreater(done["bytes"], 0)
        self.assertAlmostEqual(done["durationMs"], 3_000, delta=2_500)

    def test_a_plan_that_keeps_nothing_says_so(self):
        job = self.create("/live.ts", stopAfterMs=5_000, breaks=[{"startMs": 0, "lengthMs": 5_000}])
        done = self.wait(job["id"], lambda j: j["state"] in ("done", "failed"), 50, what="the stop time")
        self.assertEqual((done["state"], done["reason"]), ("failed", "NO_DATA"), done)
        self.assertIn("Nothing was recorded", done["detail"])
        self.assertEqual(self.download(job["id"])[0], 404)

    def test_pause_and_resume(self):
        s = self.S()
        started = time.time()
        job = self.create("/live.ts", name="pausable")
        jid = job["id"]
        self.recording(jid, 60_000)
        self.wait(jid, lambda j: j["durationMs"] >= 2_000, 20, what="2 s of video")
        status, paused = s.json("POST", f"/jobs/{jid}/pause")
        self.assertEqual((status, paused["paused"], paused["state"]), (200, True, "recording"))
        self.assertEqual(s.json("POST", f"/jobs/{jid}/pause")[1]["paused"], True)               # idempotent
        time.sleep(1.0)                                                                          # what was in flight lands
        frozen = self.get(jid)
        self.assertTrue(frozen["paused"])
        for _ in range(8):                                                                       # 4 s, polling = heartbeat
            time.sleep(0.5)
            self.get(jid)
        later = self.get(jid)
        self.assertLessEqual(later["bytes"] - frozen["bytes"], 2 * srv.CHUNK, "nothing is written while paused")
        self.assertAlmostEqual(later["durationMs"], frozen["durationMs"], delta=1_500)
        status, resumed = s.json("POST", f"/jobs/{jid}/resume")
        self.assertEqual((status, resumed["paused"]), (200, False))
        grown = self.wait(jid, lambda j: j["bytes"] > later["bytes"] + 40_000, 20, what="recording again")
        self.assertFalse(grown["paused"])
        done = s.json("POST", f"/jobs/{jid}/stop", {})[1]
        self.assertEqual((done["state"], done["reason"], done["paused"]), ("done", "USER", False))
        wall_ms = (time.time() - started) * 1000
        self.assertGreater(wall_ms - done["durationMs"], 3_000, "the paused time is not in the recording's length")
        path = self.tmp("p.ts")
        self.save_file(jid, path)
        self.assertEqual(os.path.getsize(path) % srv.TS_PACKET, 0)
        self.assertGreaterEqual(max_video_gap(path), 3.0)

    def test_pause_routes_are_safe(self):
        s = self.S()
        self.assertEqual(s.json("POST", "/jobs/" + "a" * 22 + "/pause")[0], 404)
        self.assertEqual(s.json("POST", "/jobs/" + "a" * 22 + "/resume")[0], 404)
        job = self.create("/vod.ts", name="short")
        self.assertEqual(s.json("GET", f"/jobs/{job['id']}/pause")[0], 405)
        done = self.wait(job["id"], lambda j: j["state"] in ("done", "failed"), 40, what="end of stream")
        status, after = s.json("POST", f"/jobs/{job['id']}/pause")                # a finished job is returned unchanged
        self.assertEqual((status, after["state"], after["paused"]), (200, done["state"], False))


class ZLogHygieneTests(unittest.TestCase):
    """Runs last (alphabetical): nothing sensitive may be in the shared server's log."""

    def test_logs_contain_no_secrets_or_urls(self):
        self.assertIsNotNone(MAIN)
        text = MAIN.logs()
        self.assertIn("listening on port", text)
        self.assertIn(" start", text)
        self.assertIn("reason=", text)
        for forbidden in (CODE, "Authorization", "Bearer", "127.0.0.1", f":{ORIGIN.port}", "http", ".m3u8", "live.ts",
                          "vod.ts", "does-not-exist", "Traceback"):
            self.assertNotIn(forbidden, text, forbidden)


if __name__ == "__main__":
    unittest.main(verbosity=2)
