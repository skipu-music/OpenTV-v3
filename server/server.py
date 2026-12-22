#!/usr/bin/env python3
"""OpenTV recorder: a tiny live-TV recording service for Render's free plan.

The phone starts a job with a stream address; ffmpeg copies the stream
(no re-encode) into one MPEG-TS file; the phone later downloads it with HTTP
Range resume.  Python 3.11+ standard library only; ffmpeg must be on PATH.

Design notes
* ffmpeg writes MPEG-TS to its stdout and a Python thread appends it to
  rec.ts.  That lets a relaunched ffmpeg append to the same file (concatenated
  MPEG-TS is valid) and gives exact byte counts.  ffmpeg's -progress output
  goes to a second pipe (an inherited fd) and only feeds durationMs.
* One runner thread per job owns its ffmpeg process; a single watchdog thread
  decides *when* to stop (phone away, disk, time limit, no data) by setting a
  stop reason on the job, which the runner then acts on.
* Nothing that identifies the stream (url, token) is ever logged, persisted
  or returned; job.json only holds the public job fields.
"""
from __future__ import annotations

import hmac
import http.server
import ipaddress
import json
import os
import re
import secrets
import shutil
import signal
import socket
import ssl
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import deque
from typing import NamedTuple, Optional

API_VERSION = 1
USER_AGENT = "Mozilla/5.0 (Linux; Android 14) OpenTV"
RUNNING = ("starting", "recording")
MAX_BODY = 64 * 1024          # request bodies are tiny JSON objects
CHUNK = 64 * 1024             # file download / pipe read chunk
TS_PACKET = 188               # MPEG-TS packet size: a recording resumes at a packet boundary
STOP_GRACE_S = 30             # SIGINT -> SIGKILL escalation
STOP_WAIT_S = 120             # how long POST /stop and DELETE block at most
TRIM_TIMEOUT_S = 600
MAX_ZERO_LAUNCHES = 3         # ffmpeg exits this many times with 0 bytes -> failed
JOB_ID_RE = re.compile(r"^[A-Za-z0-9_-]{16,64}$")


def child_env() -> dict:
    """Environment for ffmpeg: the access code has no business there."""
    return {k: v for k, v in os.environ.items() if k != "ACCESS_CODE"}


def now_ms() -> int:
    return int(time.time() * 1000)


def log(msg: str) -> None:
    """One short line to stderr. Callers must never pass urls or tokens."""
    print(time.strftime("%Y-%m-%d %H:%M:%S ") + msg, file=sys.stderr, flush=True)


# --------------------------------------------------------------------------
# Configuration
# --------------------------------------------------------------------------
class ConfigError(Exception):
    pass


def _num(env, name, default, minimum, cast=float):
    raw = env.get(name)
    if raw is None or raw.strip() == "":
        return default
    try:
        value = cast(raw.strip())
    except ValueError:
        raise ConfigError(f"{name} must be a number") from None
    if value < minimum:
        raise ConfigError(f"{name} must be >= {minimum}")
    return value


class Config:
    def __init__(self, env=None):
        env = os.environ if env is None else env
        self.port = _num(env, "PORT", 10000, 1, int)
        self.data_dir = env.get("DATA_DIR") or "/tmp/opentv-recordings"
        self.away_limit_ms = int(_num(env, "AWAY_LIMIT_SECONDS", 1800, 1) * 1000)
        self.max_job_s = _num(env, "MAX_JOB_SECONDS", 21600, 1)
        self.min_free_bytes = int(_num(env, "MIN_FREE_MB", 300, 0) * 1024 * 1024)
        self.retention_ms = int(_num(env, "RETENTION_HOURS", 72, 0) * 3600 * 1000)
        self.max_running = _num(env, "MAX_RUNNING", 2, 1, int)
        # Test only: skips the private-address (SSRF) check.
        self.allow_private = env.get("ALLOW_PRIVATE_URLS", "").strip().lower() in ("1", "true", "yes")
        # Advanced tuning (defaults are the documented behaviour).
        self.max_jobs = _num(env, "MAX_JOBS", 30, 1, int)
        self.start_timeout_s = _num(env, "START_TIMEOUT_SECONDS", 45, 1)
        self.no_data_s = _num(env, "NO_DATA_SECONDS", 90, 1)
        self.relaunch_delay_s = _num(env, "RELAUNCH_DELAY_SECONDS", 3, 0)
        code = env.get("ACCESS_CODE", "").strip()
        if len(code) < 16:
            raise ConfigError("ACCESS_CODE is required and must be at least 16 characters")
        self.access_code = code.encode("utf-8")


# --------------------------------------------------------------------------
# URL validation / SSRF protection
# --------------------------------------------------------------------------
class ApiError(Exception):
    def __init__(self, status: int, code: str, detail: Optional[str] = None):
        super().__init__(code)
        self.status, self.code, self.detail = status, code, detail


_CGNAT = ipaddress.ip_network("100.64.0.0/10")
_NAT64 = ipaddress.ip_network("64:ff9b::/96")


def ip_is_public(ip) -> bool:
    """True only for globally routable unicast addresses (v4 and v6)."""
    if ip.version == 6:
        # Look through addresses that embed an IPv4 address.
        if ip.ipv4_mapped is not None:
            return ip_is_public(ip.ipv4_mapped)
        if ip.sixtofour is not None:
            return ip_is_public(ip.sixtofour)
        if ip.teredo is not None:
            return all(ip_is_public(a) for a in ip.teredo)
        if ip in _NAT64:
            return ip_is_public(ipaddress.IPv4Address(int(ip) & 0xFFFFFFFF))
    if (ip.is_loopback or ip.is_private or ip.is_link_local or ip.is_multicast
            or ip.is_reserved or ip.is_unspecified):
        return False
    if ip.version == 4 and ip in _CGNAT:
        return False
    return ip.is_global


def check_url(url, allow_private: bool) -> None:
    """Raise ApiError(400, ...) unless `url` is an http(s) URL to a public host.

    Limitation (see README): the name is resolved here and again by ffmpeg, and
    ffmpeg follows redirects / playlist entries itself, so DNS rebinding and
    redirects to internal hosts are not fully prevented.
    """
    if not isinstance(url, str) or not url or len(url) > 4096:
        raise ApiError(400, "bad_request", "url must be a non-empty string")
    if any(ord(c) <= 32 or ord(c) == 127 for c in url):
        raise ApiError(400, "bad_request", "url contains spaces or control characters")
    try:
        parts = urllib.parse.urlsplit(url)
        port = parts.port
        host = parts.hostname
    except ValueError:
        raise ApiError(400, "bad_request", "url is not valid") from None
    if parts.scheme.lower() not in ("http", "https") or not host:
        raise ApiError(400, "bad_request", "only http and https addresses are allowed")
    if allow_private:
        return
    try:
        infos = socket.getaddrinfo(host, port or (443 if parts.scheme.lower() == "https" else 80),
                                   type=socket.SOCK_STREAM)
    except (socket.gaierror, UnicodeError, OSError):
        raise ApiError(400, "bad_request", "the host name could not be resolved") from None
    if not infos:
        raise ApiError(400, "bad_request", "the host name could not be resolved")
    for info in infos:
        try:
            ip = ipaddress.ip_address(info[4][0].split("%")[0])
        except ValueError:
            raise ApiError(400, "forbidden_address", "unusable address") from None
        if not ip_is_public(ip):
            raise ApiError(400, "forbidden_address",
                           "the address points to a private or internal network")


# --------------------------------------------------------------------------
# HLS playlist handling and quality selection
# --------------------------------------------------------------------------
_ATTR_RE = re.compile(r'([A-Za-z0-9_-]+)=("(?:[^"\\]|\\.)*"|[^,]*)')
_AUDIO_CODECS = {"mp4a", "ac-3", "ec-3", "ac-4", "opus", "flac", "mp3", "alac", "vorbis", "mhm1", "mhm2"}


class Variant(NamedTuple):
    uri: str
    bandwidth: int
    height: int          # 0 = unknown
    audio_group: Optional[str]
    audio_only: bool


class Source(NamedTuple):
    """What ffmpeg should read and what we know about it."""
    url: str                       # argument for ffmpeg -i
    is_hls: bool                   # enables HLS-only ffmpeg options
    endlist_url: Optional[str]     # media playlist to check for #EXT-X-ENDLIST


def parse_attrs(text: str) -> dict:
    out = {}
    for m in _ATTR_RE.finditer(text):
        value = m.group(2).strip()
        if len(value) >= 2 and value[0] == '"' and value[-1] == '"':
            value = value[1:-1]
        out[m.group(1).upper()] = value
    return out


def _to_int(value, default=0) -> int:
    try:
        return int(value)
    except (TypeError, ValueError):
        return default


def parse_master(text: str, base_url: str):
    """Parse a master playlist -> (variants, audio_groups_with_uri)."""
    variants, audio_groups = [], set()
    pending = None
    for raw in text.splitlines():
        line = raw.strip()
        if not line:
            continue
        if line.startswith("#EXT-X-STREAM-INF:"):
            pending = parse_attrs(line.split(":", 1)[1])
        elif line.startswith("#EXT-X-MEDIA:"):
            attrs = parse_attrs(line.split(":", 1)[1])
            if attrs.get("TYPE", "").upper() == "AUDIO" and attrs.get("URI"):
                audio_groups.add(attrs.get("GROUP-ID", ""))
        elif line.startswith("#"):
            continue                      # other tags may sit between tag and URI
        elif pending is not None:
            m = re.match(r"^(\d+)\s*x\s*(\d+)$", pending.get("RESOLUTION", ""), re.I)
            height = int(m.group(2)) if m else 0
            codecs = [c.strip().split(".")[0].lower() for c in pending.get("CODECS", "").split(",") if c.strip()]
            audio_only = (not height and bool(codecs) and all(c in _AUDIO_CODECS for c in codecs))
            bandwidth = _to_int(pending.get("BANDWIDTH")) or _to_int(pending.get("AVERAGE-BANDWIDTH"))
            variants.append(Variant(urllib.parse.urljoin(base_url, line), bandwidth, height,
                                    pending.get("AUDIO"), audio_only))
            pending = None
    return variants, audio_groups


def pick_variant(variants, quality: str, height: int) -> Optional[Variant]:
    """SAME = nearest height (tie: lower bandwidth), BEST = highest bandwidth,
    SAVER = tallest variant <= 480 px, else the smallest one."""
    cands = [v for v in variants if not v.audio_only]
    if not cands:
        return None
    best = lambda: max(cands, key=lambda v: (v.bandwidth, v.height))
    quality = (quality or "SAME").upper()
    if quality == "BEST":
        return best()
    if quality == "SAVER":
        small = [v for v in cands if 0 < v.height <= 480]
        if small:
            return max(small, key=lambda v: (v.height, v.bandwidth))
        pool = [v for v in cands if v.height] or cands
        return min(pool, key=lambda v: (v.height, v.bandwidth))
    # SAME
    known = [v for v in cands if v.height]
    if not height or height <= 0 or not known:
        return best()
    return min(known, key=lambda v: (abs(v.height - height), v.bandwidth))


class _CheckedRedirects(urllib.request.HTTPRedirectHandler):
    """Re-validates every redirect target (the probe only; ffmpeg follows
    redirects on its own)."""

    def __init__(self, allow_private: bool):
        self.allow_private = allow_private

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        check_url(urllib.parse.urljoin(req.full_url, newurl), self.allow_private)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def _opener(allow_private: bool):
    opener = urllib.request.OpenerDirector()
    for handler in (urllib.request.ProxyHandler({}), urllib.request.HTTPHandler(),
                    urllib.request.HTTPSHandler(context=ssl.create_default_context()),
                    urllib.request.HTTPDefaultErrorHandler(), urllib.request.HTTPErrorProcessor(),
                    _CheckedRedirects(allow_private)):
        opener.add_handler(handler)
    return opener


def fetch_playlist(url: str, allow_private: bool, max_bytes: int = 2 * 1024 * 1024, timeout: float = 10):
    """GET `url`; return (final_url, text) or (final_url, None) when the body
    is not an HLS playlist (e.g. a live .ts stream: only 16 bytes are read)."""
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "*/*"})
    deadline = time.monotonic() + timeout + 5
    with _opener(allow_private).open(req, timeout=timeout) as resp:
        final_url = resp.geturl()
        head = resp.read(16)
        if not head.lstrip(b"\xef\xbb\xbf \t\r\n").startswith(b"#EXTM3U"):
            return final_url, None
        buf = bytearray(head)
        while len(buf) <= max_bytes:
            if time.monotonic() > deadline:
                raise TimeoutError("playlist download too slow")
            chunk = resp.read(CHUNK)
            if not chunk:
                break
            buf += chunk
    if len(buf) > max_bytes:
        raise ValueError("playlist too large")
    return final_url, buf.decode("utf-8", "replace")


def playlist_has_endlist(url: str, allow_private: bool) -> bool:
    try:
        _, text = fetch_playlist(url, allow_private)
    except Exception:
        return False
    return bool(text) and "#EXT-X-ENDLIST" in text


def _should_probe(url: str) -> bool:
    """Only look at addresses that look like HLS playlists.  Direct streams
    are never opened by us first: some providers use single-use tokens or
    limit connections, and ffmpeg must get the first (only) connection."""
    low = url.lower()
    return ".m3u8" in low or urllib.parse.urlsplit(low).path.endswith(".m3u")


def resolve_source(url: str, quality: str, height: int, allow_private: bool) -> Source:
    if not _should_probe(url):
        return Source(url, False, None)
    try:
        final_url, text = fetch_playlist(url, allow_private)
    except Exception:
        return Source(url, True, None)       # unknown: let ffmpeg try the original
    if text is None:
        return Source(url, False, None)      # not a playlist after all
    if "#EXT-X-STREAM-INF" not in text:
        return Source(url, True, final_url)  # media playlist: untouched
    try:
        variants, audio_groups = parse_master(text, final_url)
        chosen = pick_variant(variants, quality, height)
    except Exception:
        return Source(url, True, None)
    if chosen is None:
        return Source(url, True, None)
    # The variant URL comes from the (untrusted) playlist: apply the same checks.
    check_url(chosen.uri, allow_private)
    if chosen.audio_group is not None and chosen.audio_group in audio_groups:
        # Audio lives in a separate rendition: hand ffmpeg the master and let
        # it pick the best streams (see README: quality is not honoured then).
        return Source(url, True, chosen.uri)
    return Source(chosen.uri, True, chosen.uri)


# --------------------------------------------------------------------------
# ffmpeg error text -> short human sentence
# --------------------------------------------------------------------------
_HTTP_TEXT = {
    401: "The channel asked for a login (HTTP 401)",
    403: "The channel refused the connection (HTTP 403); it may be blocked for the server's country",
    404: "The channel address was not found (HTTP 404)",
    410: "The channel is no longer available (HTTP 410)",
    429: "The channel limits connections or is busy (HTTP 429)",
}


def humanize_ffmpeg(tail) -> str:
    """Turn the last bit of ffmpeg's stderr into a short sentence without any URL."""
    text = tail.decode("utf-8", "replace") if isinstance(tail, (bytes, bytearray)) else str(tail or "")
    codes = re.findall(r"(?:HTTP error|Server returned)\s+(\d{3})", text)
    if codes:
        code = int(codes[-1])
        if code in _HTTP_TEXT:
            return _HTTP_TEXT[code]
        if 400 <= code < 500:
            return f"The channel rejected the request (HTTP {code})"
        if code >= 500:
            return f"The channel's server has a problem (HTTP {code})"
    rules = (
        (r"Connection refused", "The channel's server refused the connection"),
        (r"timed out|timeout", "The channel's server did not answer in time"),
        (r"Failed to resolve hostname|Name or service not known|Temporary failure in name resolution",
         "The channel's address could not be found (DNS)"),
        (r"Invalid data found when processing input", "The address did not return a playable stream"),
        (r"SSL|TLS|certificate", "The secure connection to the channel failed"),
        (r"not on whitelist|Protocol not found", "This kind of address is not supported"),
        (r"No route to host|Network is unreachable", "The channel's server cannot be reached"),
    )
    for pattern, sentence in rules:
        if re.search(pattern, text, re.I):
            return sentence
    # Fallback: last non-empty line with anything URL- or path-like removed.
    for line in reversed([ln.strip() for ln in text.splitlines() if ln.strip()]):
        line = re.sub(r"\[[^\]]*\]\s*", "", line)
        line = " ".join(tok for tok in line.split() if "/" not in tok and "://" not in tok)
        line = line.strip(" :")
        if line:
            return ("Recording failed: " + line)[:160]
    return "The recording stopped unexpectedly"


# --------------------------------------------------------------------------
# MPEG-TS clock: how far into the programme a chunk of the recording is
# --------------------------------------------------------------------------
PCR_WRAP = (1 << 33) * 300         # the PCR is a 33-bit counter of 90 kHz ticks plus a 9-bit 27 MHz extension
PCR_JUMP_MAX = 30 * 27_000_000     # a larger step forward than this (30 s) is a discontinuity, not time passing


def pcr_of_chunk(chunk: bytes, first_packet: int) -> Optional[int]:
    """The last PCR (27 MHz ticks) in the whole 188-byte packets of `chunk` that start at index `first_packet`,
    or None when there is none."""
    last = None
    i, n = first_packet, len(chunk)
    while i + 12 <= n:
        # sync byte, adaptation field present, long enough for flags + PCR, PCR flag set
        if chunk[i] == 0x47 and chunk[i + 3] & 0x20 and chunk[i + 4] >= 7 and chunk[i + 5] & 0x10:
            b = chunk[i + 6:i + 12]
            base = (b[0] << 25) | (b[1] << 17) | (b[2] << 9) | (b[3] << 1) | (b[4] >> 7)
            last = base * 300 + (((b[4] & 1) << 8) | b[5])
        i += TS_PACKET
    return last


class PcrClock:
    """Media time of one ffmpeg run, read from the PCRs in its output: milliseconds since its first PCR.

    Never goes backwards; a counter wrap is handled, a jump is ignored."""

    def __init__(self):
        self.prev: Optional[int] = None
        self.acc = 0
        self.ms = 0

    def feed(self, chunk: bytes, pos: int) -> int:
        """`pos` = how many bytes of this run came before `chunk` (it tells where the packets start)."""
        pcr = pcr_of_chunk(chunk, (-pos) % TS_PACKET)
        if pcr is None:
            return self.ms
        if self.prev is not None:
            delta = (pcr - self.prev) % PCR_WRAP
            if delta <= PCR_JUMP_MAX:
                self.acc += delta
        self.prev = pcr
        self.ms = self.acc // 27_000
        return self.ms


# --------------------------------------------------------------------------
# The viewer's timer: when to stop, and which stretches to leave out
# --------------------------------------------------------------------------
MAX_PLAN_MS = 24 * 3600 * 1000     # the longest custom stop time: one day
MAX_BREAKS = 40


class RecordPlan:
    """stop_after_ms (0 = none) and break windows, both measured on the recording's own (media) clock.

    Breaks count towards the stop time: stop after 60 min with a break from minute 12 to 15 ends at minute 60 and
    keeps 57 minutes of video.  Pure logic, no I/O."""

    def __init__(self, stop_after_ms: int = 0, breaks=()):
        self.stop_after_ms = max(0, int(stop_after_ms))
        self.breaks = self.normalise(breaks, self.stop_after_ms)

    @staticmethod
    def normalise(raw, stop_after_ms: int):
        """Drop empty windows, order them, join those that touch or overlap, cut them to the stop time."""
        cleaned = []
        for start, length in raw:
            if length <= 0:
                continue
            end = int(start + length)                        # (a window that begins before 0 is cut at 0)
            start = max(0, int(start))
            if end > start:
                cleaned.append((start, end))
        cleaned.sort()
        joined: list = []
        for start, end in cleaned:
            if joined and start <= joined[-1][1]:
                joined[-1] = (joined[-1][0], max(joined[-1][1], end))
            else:
                joined.append((start, end))
        if stop_after_ms > 0:
            joined = [(a, min(b, stop_after_ms)) for a, b in joined if a < stop_after_ms]
        return joined[:MAX_BREAKS]

    @property
    def is_plain(self) -> bool:
        return self.stop_after_ms <= 0 and not self.breaks

    def in_break(self, t_ms: float) -> bool:
        return any(a <= t_ms < b for a, b in self.breaks)

    def stop_due(self, t_ms: float) -> bool:
        return self.stop_after_ms > 0 and t_ms >= self.stop_after_ms

    @classmethod
    def parse(cls, body: dict) -> "RecordPlan":
        """The optional "stopAfterMs" and "breaks" of POST /jobs; raises ApiError(400) for nonsense."""
        stop = body.get("stopAfterMs", 0)
        if stop is None:
            stop = 0
        if isinstance(stop, bool) or not isinstance(stop, int) or stop < 0 or stop > MAX_PLAN_MS:
            raise ApiError(400, "bad_request", "stopAfterMs must be an integer from 0 to 86400000")
        raw = body.get("breaks", [])
        if raw is None:
            raw = []
        if not isinstance(raw, list) or len(raw) > MAX_BREAKS:
            raise ApiError(400, "bad_request", f"breaks must be a list of at most {MAX_BREAKS} items")
        windows = []
        for item in raw:
            if not isinstance(item, dict):
                raise ApiError(400, "bad_request", "each break must be an object with startMs and lengthMs")
            start, length = item.get("startMs"), item.get("lengthMs")
            for v in (start, length):
                if isinstance(v, bool) or not isinstance(v, int) or v < 0 or v > MAX_PLAN_MS:
                    raise ApiError(400, "bad_request", "startMs and lengthMs must be integers from 0 to 86400000")
            windows.append((start, length))
        return cls(stop, windows)


# --------------------------------------------------------------------------
# Job model
# --------------------------------------------------------------------------
class Job:
    def __init__(self, job_id, name, channel_id, away_limit_ms, directory, url=None,
                 quality="SAME", height=0, plan=None):
        self.id = job_id
        self.name = name
        self.channel_id = channel_id
        self.away_limit_ms = away_limit_ms
        self.dir = directory
        self.rec_path = os.path.join(directory, "rec.ts")
        self.url, self.quality, self.height = url, quality, height   # memory only, never persisted
        self.plan = plan or RecordPlan()
        self.paused = False          # the viewer pressed Pause (nothing is written until Resume)
        self.timeline_ms = 0         # where the recording is on its media clock (kept and left-out parts together)
        self.seen_bytes = 0          # bytes that arrived from ffmpeg, kept or not
        self.skipped_ms = 0          # media time left out so far (breaks and pauses)
        self.state = "starting"
        self.reason: Optional[str] = None
        self.detail: Optional[str] = None
        self.created_ms = now_ms()
        self.started_ms: Optional[int] = None
        self.ended_ms: Optional[int] = None
        self.bytes = 0
        self.final_duration_ms = 0
        # runtime-only state
        self.created_mono = time.monotonic()
        self.last_beat = self.created_mono
        self.last_data_t: Optional[float] = None
        self.stop_reason: Optional[str] = None
        self.keep_ms: Optional[int] = None
        self.stop_event = threading.Event()
        self.done_event = threading.Event()
        self.deleted = False
        self.prior_ms = 0            # media time of finished ffmpeg runs
        self.run_out_ms = 0          # media time of the current run (from -progress)
        self.run_data_t0: Optional[float] = None
        self.fail_detail: Optional[str] = None
        self.late_trim = False       # a stop with keepMs arrived after the job had ended by itself
        self.file_rev = 0            # grows when the file is rewritten (a trim): bytes a client already fetched no longer match
        self.out = None              # open rec.ts

    # -- derived values -----------------------------------------------------
    def skipping(self, timeline_ms: Optional[int] = None) -> bool:
        """True while nothing should be written: paused, or inside a break."""
        return self.paused or self.plan.in_break(self.timeline_ms if timeline_ms is None else timeline_ms)

    def limit_ms(self, cfg) -> int:
        """The longest this job may record: the server's limit, or the viewer's own (longer) stop time."""
        base = int(cfg.max_job_s * 1000)
        return self.plan.stop_after_ms + 60_000 if self.plan.stop_after_ms > base else base

    def duration_ms(self) -> int:
        """Length of the video that was kept (what the file holds)."""
        if self.state not in RUNNING:
            return self.final_duration_ms
        cur = self.run_out_ms
        if cur <= 0 and self.run_data_t0 is not None:     # no -progress yet: wall clock
            cur = int((time.monotonic() - self.run_data_t0) * 1000)
        return max(0, self.prior_ms + max(cur, 0) - self.skipped_ms)

    def away_ignored(self) -> bool:
        """A recording with a stop time of the viewer's own ends at that time, whether the phone is around or not."""
        return self.plan.stop_after_ms > 0

    def away_left_ms(self) -> Optional[int]:
        if self.state not in RUNNING or self.away_ignored():
            return None
        age = (time.monotonic() - self.last_beat) * 1000
        return max(0, int(self.away_limit_ms - age))

    def to_json(self) -> dict:
        running = self.state in RUNNING
        return {
            "id": self.id, "state": self.state, "reason": self.reason, "detail": self.detail,
            "name": self.name, "channelId": self.channel_id,
            "createdAtMs": self.created_ms, "startedAtMs": self.started_ms, "endedAtMs": self.ended_ms,
            "durationMs": self.duration_ms(), "bytes": self.bytes,
            "awayLimitMs": 0 if self.away_ignored() else self.away_limit_ms, "awayLeftMs": self.away_left_ms(),
            "extension": "ts",
            # grows when the file was rewritten (cut): what a client fetched before no longer matches
            "fileRev": self.file_rev,
            # the viewer's timer: what was asked for and where the recording is on its clock
            "stopAfterMs": self.plan.stop_after_ms,
            "elapsedMs": self.timeline_ms if running else 0,
            "paused": bool(self.paused and running),
            "onBreak": bool(running and self.plan.in_break(self.timeline_ms)),
        }

    @classmethod
    def from_json(cls, data: dict, directory: str) -> "Job":
        job = cls(str(data["id"]), str(data.get("name", "")), str(data.get("channelId", "")),
                  int(data.get("awayLimitMs", 0)), directory)
        job.state = data.get("state", "failed")
        job.reason, job.detail = data.get("reason"), data.get("detail")
        job.created_ms = int(data.get("createdAtMs") or now_ms())
        job.started_ms = data.get("startedAtMs")
        job.ended_ms = data.get("endedAtMs")
        job.final_duration_ms = int(data.get("durationMs") or 0)
        job.prior_ms = job.final_duration_ms
        job.bytes = int(data.get("bytes") or 0)
        job.file_rev = int(data.get("fileRev") or 0)
        return job


def probe_duration_ms(path: str) -> int:
    """Best-effort duration of a recording via ffprobe (0 when unknown)."""
    ffprobe = shutil.which("ffprobe")
    if not ffprobe:
        return 0
    try:
        out = subprocess.run([ffprobe, "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", path],
                             stdin=subprocess.DEVNULL, capture_output=True, timeout=30, text=True).stdout
        return int(float(out.strip().splitlines()[0]) * 1000)
    except (OSError, ValueError, IndexError, subprocess.SubprocessError):
        return 0


def safe_filename(name: str, created_ms: int) -> str:
    base = re.sub(r"[^A-Za-z0-9._-]+", "_", name.encode("ascii", "ignore").decode()).strip("._-")[:50]
    stamp = time.strftime("%Y%m%d-%H%M", time.gmtime(created_ms / 1000))
    return f"{base or 'recording'}-{stamp}.ts"


# --------------------------------------------------------------------------
# Job manager: lifecycle, ffmpeg runners, watchdog, persistence
# --------------------------------------------------------------------------
class RunResult(NamedTuple):
    rc: int
    stderr_tail: bytes
    wall_ms: int
    media_ms: int


class JobManager:
    def __init__(self, cfg: Config):
        self.cfg = cfg
        self.lock = threading.RLock()
        self.jobs: dict[str, Job] = {}
        self.closing = False
        self.ffmpeg = shutil.which("ffmpeg")
        os.makedirs(cfg.data_dir, exist_ok=True)
        self._load()

    # -- persistence ------------------------------------------------------------
    def _persist(self, job: Job) -> None:
        if job.deleted:
            return
        path = os.path.join(job.dir, "job.json")
        try:
            with open(path + ".tmp", "w", encoding="utf-8") as f:
                json.dump(job.to_json(), f)
            os.replace(path + ".tmp", path)                  # atomic
        except OSError as e:
            log(f"job {job.id} could not write job.json ({type(e).__name__})")

    def _load(self) -> None:
        """Re-read job directories after a (re)start."""
        for entry in sorted(os.listdir(self.cfg.data_dir)):
            directory = os.path.join(self.cfg.data_dir, entry)
            if not os.path.isdir(directory) or not JOB_ID_RE.match(entry):
                continue
            try:
                with open(os.path.join(directory, "job.json"), encoding="utf-8") as f:
                    job = Job.from_json(json.load(f), directory)
                if job.id != entry:
                    raise ValueError("id mismatch")
            except (OSError, ValueError, KeyError, TypeError):
                shutil.rmtree(directory, ignore_errors=True)    # unusable leftovers
                continue
            for leftover in ("job.json.tmp", "trim.ts"):
                try:
                    os.unlink(os.path.join(directory, leftover))
                except OSError:
                    pass
            try:
                st = os.stat(job.rec_path)
                job.bytes = st.st_size                           # the file is the truth
                mtime_ms = int(st.st_mtime * 1000)
            except OSError:
                job.bytes, mtime_ms = 0, now_ms()
            if job.state in RUNNING:                             # interrupted by the restart
                job.ended_ms = max(mtime_ms, job.started_ms or 0, job.created_ms)
                if job.bytes > 0:
                    # The persisted duration can be up to 10 s stale after a crash: re-measure.
                    job.final_duration_ms = probe_duration_ms(job.rec_path) or job.final_duration_ms
                    job.state, job.reason = "done", "RESTART"
                    job.detail = "The server restarted while recording; what was recorded is kept"
                else:
                    job.state, job.reason = "failed", "ERROR"
                    job.detail = "The server restarted before anything was recorded"
            elif job.state == "done" and job.bytes == 0:
                job.state, job.reason, job.detail = "failed", "ERROR", "The recording file is missing"
            job.done_event.set()
            self.jobs[job.id] = job
            self._persist(job)
        if self.jobs:
            log(f"loaded {len(self.jobs)} job(s) from disk")

    # -- queries ------------------------------------------------------------------
    def free_bytes(self) -> int:
        try:
            return shutil.disk_usage(self.cfg.data_dir).free
        except OSError:
            return 0

    def running_count(self) -> int:
        with self.lock:
            return sum(1 for j in self.jobs.values() if j.state in RUNNING)

    def get(self, job_id: str) -> Optional[Job]:
        with self.lock:
            return self.jobs.get(job_id)

    def list_jobs(self) -> list:
        with self.lock:
            return sorted(self.jobs.values(), key=lambda j: j.created_ms, reverse=True)

    def info(self) -> dict:
        with self.lock:
            return {"version": API_VERSION, "jobs": len(self.jobs), "running": self.running_count(),
                    "maxRunning": self.cfg.max_running, "freeBytes": self.free_bytes(),
                    "awayLimitMs": self.cfg.away_limit_ms}

    def heartbeat(self, job: Job) -> None:
        with self.lock:
            if job.state in RUNNING:
                job.last_beat = time.monotonic()

    # -- create / stop / delete -----------------------------------------------------
    def create(self, url: str, quality: str, height: int, name: str, channel_id: str,
               plan: Optional[RecordPlan] = None) -> Job:
        with self.lock:
            if self.closing:
                raise ApiError(503, "shutting_down", "the server is restarting")
            if self.running_count() >= self.cfg.max_running:
                raise ApiError(429, "busy", f"already recording {self.cfg.max_running} channel(s)")
            if self.free_bytes() < self.cfg.min_free_bytes:
                raise ApiError(507, "disk_full", "not enough free disk space on the server")
            self.prune(limit=self.cfg.max_jobs - 1)             # make room for one more
            job_id = secrets.token_urlsafe(16)
            directory = os.path.join(self.cfg.data_dir, job_id)
            os.makedirs(directory)
            job = Job(job_id, name, channel_id, self.cfg.away_limit_ms, directory, url, quality, height, plan)
            self.jobs[job_id] = job
            self._persist(job)
        log(f"job {job.id} start")
        threading.Thread(target=self._runner, args=(job,), name=f"job-{job.id[:6]}", daemon=True).start()
        return job

    def set_paused(self, job: Job, paused: bool) -> Job:
        """Pause / Resume (also a heartbeat). Idempotent; a finished job is returned unchanged."""
        with self.lock:
            if job.state in RUNNING:
                job.last_beat = time.monotonic()
                job.paused = paused
        return job

    def request_stop(self, job: Job, reason: str, keep_ms: Optional[int] = None) -> bool:
        with self.lock:
            if job.state not in RUNNING or job.stop_reason:
                return False
            job.stop_reason, job.keep_ms = reason, keep_ms
            job.stop_event.set()
            return True

    def stop(self, job: Job, keep_ms: Optional[int]) -> Job:
        """User stop (also counts as a heartbeat). Idempotent."""
        late = False
        with self.lock:
            if job.state in RUNNING:
                job.last_beat = time.monotonic()
                if job.stop_reason == "PHONE_AWAY":              # the phone is back: user stop wins
                    job.stop_reason, job.keep_ms = "USER", keep_ms
                else:
                    self.request_stop(job, "USER", keep_ms)
            elif (job.state == "done" and job.reason == "PHONE_AWAY" and keep_ms is not None
                  and 0 < keep_ms < job.final_duration_ms and job.bytes > 0 and job.skipped_ms == 0
                  and not job.deleted and not job.late_trim):
                # The viewer pressed stop while the phone was offline, but only got through after the server had
                # already given up waiting: cut the recording back to where they stopped (only once).
                job.late_trim = True
                late = True
        job.done_event.wait(STOP_WAIT_S)
        if late:
            note = self._trim(job, keep_ms)
            with self.lock:
                job.final_duration_ms = job.prior_ms
                job.reason, job.detail = "USER", note
                self._persist(job)
        return job

    def delete(self, job: Job) -> None:
        with self.lock:
            job.deleted = True
            self.request_stop(job, "USER")
        job.done_event.wait(STOP_GRACE_S + 10)
        with self.lock:
            self.jobs.pop(job.id, None)
        shutil.rmtree(job.dir, ignore_errors=True)

    def prune(self, limit: Optional[int] = None) -> None:
        """Drop finished jobs older than the retention time, then the oldest
        finished jobs beyond `limit` (default max_jobs)."""
        limit = self.cfg.max_jobs if limit is None else limit
        doomed = []
        with self.lock:
            now = now_ms()
            finished = sorted((j for j in self.jobs.values() if j.state not in RUNNING and j.done_event.is_set()),
                              key=lambda j: j.ended_ms or j.created_ms)
            for j in finished:
                if now - (j.ended_ms or j.created_ms) > self.cfg.retention_ms:
                    doomed.append(j)
            extra = len(self.jobs) - len(doomed) - limit
            for j in finished:
                if extra <= 0:
                    break
                if j not in doomed:
                    doomed.append(j)
                    extra -= 1
            for j in doomed:
                j.deleted = True
                self.jobs.pop(j.id, None)
        for j in doomed:
            shutil.rmtree(j.dir, ignore_errors=True)

    # -- runner (one thread per job) ----------------------------------------------
    def _runner(self, job: Job) -> None:
        try:
            src = Source(job.url, False, None)
            try:
                src = resolve_source(job.url, job.quality, job.height, self.cfg.allow_private)
            except ApiError:
                job.fail_detail = "The playlist points to a private or internal address"
                self.request_stop(job, "START_FAIL")
            if not job.stop_reason:
                self._record(job, src)
        except Exception as e:                                   # never let a runner die silently
            log(f"job {job.id} internal error ({type(e).__name__})")
            job.fail_detail = "Internal error while recording"
            with self.lock:
                job.stop_reason = job.stop_reason or "ERROR"
        finally:
            job.url = None
            self._finalize(job)

    def _record(self, job: Job, src: Source) -> None:
        job.out = open(job.rec_path, "ab")
        zero_launches = 0
        while not job.stop_reason:
            before = job.seen_bytes                              # (data that arrived, kept or not)
            result = self._run_ffmpeg(job, src)
            if job.stop_reason:
                break
            if job.seen_bytes == before:
                job.fail_detail = humanize_ffmpeg(result.stderr_tail)
            if result.rc == 0 and self._stream_finished(job, src, result):
                self.request_stop(job, "ENDED")
                break
            if job.seen_bytes == 0:
                zero_launches += 1
                if zero_launches >= MAX_ZERO_LAUNCHES:
                    self.request_stop(job, "START_FAIL")
                    break
            else:
                zero_launches = 0
            job.stop_event.wait(self.cfg.relaunch_delay_s)       # then relaunch (appends to rec.ts)

    def _stream_finished(self, job: Job, src: Source, result: RunResult) -> bool:
        """ffmpeg exited cleanly on its own: did the stream really end?"""
        if src.is_hls:
            return bool(src.endlist_url) and playlist_has_endlist(src.endlist_url, self.cfg.allow_private)
        # Direct stream: a finished file is read much faster than real time;
        # a live stream whose server just closed the connection is not.
        return result.media_ms >= 3 * result.wall_ms + 5000

    def _build_cmd(self, src: Source, progress_fd: int) -> list:
        cmd = [self.ffmpeg, "-nostdin", "-hide_banner", "-nostats", "-loglevel", "warning",
               "-user_agent", USER_AGENT,
               "-protocol_whitelist", "http,https,tcp,tls,crypto",     # no file:, concat:, ...
               "-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "15",
               "-rw_timeout", "15000000"]
        if src.is_hls:                  # HLS-only demuxer options: ffmpeg errors on other inputs
            cmd += ["-allowed_extensions", "ALL"]   # IPTV segments often have odd extensions
        cmd += ["-i", src.url, "-c", "copy", "-max_muxing_queue_size", "2048", "-f", "mpegts",
                "-progress", f"pipe:{progress_fd}", "pipe:1"]
        return cmd

    def _run_ffmpeg(self, job: Job, src: Source) -> RunResult:
        prog_r, prog_w = os.pipe()
        started = time.monotonic()
        try:
            proc = subprocess.Popen(self._build_cmd(src, prog_w), stdin=subprocess.DEVNULL,
                                    stdout=subprocess.PIPE, stderr=subprocess.PIPE, bufsize=0,
                                    pass_fds=(prog_w,), start_new_session=True, env=child_env())
        except OSError:
            os.close(prog_r)
            job.fail_detail = "ffmpeg could not be started on the server"
            self.request_stop(job, "START_FAIL")
            return RunResult(-1, b"", 0, 0)
        finally:
            os.close(prog_w)                                       # the child owns its copy now
        job.run_out_ms, job.run_data_t0 = 0, None
        tail = bytearray()
        threads = [threading.Thread(target=self._pump, args=(job, proc.stdout), daemon=True),
                   threading.Thread(target=self._read_progress, args=(job, prog_r), daemon=True),
                   threading.Thread(target=self._drain, args=(proc.stderr, tail), daemon=True)]
        for t in threads:
            t.start()
        sigint_at = None
        while True:
            try:
                rc = proc.wait(timeout=0.25)
                break
            except subprocess.TimeoutExpired:
                pass
            reason = job.stop_reason
            if not reason:
                continue
            if reason in ("NO_DATA", "START_TIMEOUT", "START_FAIL") or (
                    sigint_at is not None and time.monotonic() - sigint_at > STOP_GRACE_S):
                proc.kill()
            elif sigint_at is None:
                sigint_at = time.monotonic()
                try:
                    proc.send_signal(signal.SIGINT)               # graceful: MPEG-TS needs no trailer
                except OSError:
                    pass
        for t in threads:
            t.join(10)
        for stream in (proc.stdout, proc.stderr):
            try:
                stream.close()
            except OSError:
                pass
        media_ms = job.run_out_ms
        if media_ms <= 0 and job.run_data_t0 is not None:
            media_ms = int((time.monotonic() - job.run_data_t0) * 1000)
        job.prior_ms += max(media_ms, 0)
        job.run_out_ms, job.run_data_t0 = 0, None
        return RunResult(rc, bytes(tail), int((time.monotonic() - started) * 1000), max(media_ms, 0))

    # -- ffmpeg pipe readers --------------------------------------------------------
    def _pump(self, job: Job, stream) -> None:
        """stdout -> rec.ts, counting bytes; the first chunk flips starting -> recording.

        The viewer's timer is carried out here, on the recording's own clock (the PCRs in the stream, so it is the
        same clock the phone uses for its own recordings): while paused or inside a break the data is read (so ffmpeg
        keeps running and the channel stays connected) but not written, and writing starts again at the next whole
        188-byte MPEG-TS packet.  The chunk that reaches the stop time is the last one written."""
        writing = True
        clock = PcrClock()
        pos = 0                    # bytes of this ffmpeg run read so far (start of the current chunk)
        resync = False             # something was left out: carry on at the next whole packet
        while True:
            chunk = stream.read(CHUNK)
            if not chunk:
                return
            if not writing:
                continue                                          # keep draining so ffmpeg can exit
            now = time.monotonic()
            job.seen_bytes += len(chunk)
            job.last_data_t = now
            if job.run_data_t0 is None:
                job.run_data_t0 = now
            if job.state == "starting":
                with self.lock:
                    if job.state == "starting":
                        job.state, job.started_ms = "recording", now_ms()
                        self._persist(job)
            before = job.timeline_ms
            timeline = max(before, job.prior_ms + clock.feed(chunk, pos))
            job.timeline_ms = timeline
            skipping = job.skipping((before + timeline) // 2)           # decided by the middle of the chunk
            stop_now = job.plan.stop_due(timeline)
            if skipping:
                job.skipped_ms += timeline - before
                resync = True
            else:
                data = chunk
                if resync:
                    start = (-pos) % TS_PACKET
                    if start < len(chunk):
                        resync = False
                        data = chunk[start:] if start else chunk
                    else:
                        data = b""                                # the next whole packet is in a later chunk
                if data:
                    try:
                        job.out.write(data)
                        job.out.flush()
                    except (OSError, ValueError):                 # typically ENOSPC
                        writing = False
                        self.request_stop(job, "DISK_FULL")
                        continue
                    job.bytes += len(data)
            pos += len(chunk)
            if stop_now:
                self.request_stop(job, "TIMER")
                writing = False                                   # nothing after the stop time

    @staticmethod
    def _read_progress(job: Job, fd: int) -> None:
        with os.fdopen(fd, "r", encoding="utf-8", errors="replace") as f:
            for line in f:
                if line.startswith("out_time_us="):
                    value = _to_int(line.split("=", 1)[1].strip(), -1)
                    if value >= 0:
                        job.run_out_ms = value // 1000

    @staticmethod
    def _drain(stream, tail: bytearray) -> None:
        """Keep only the last ~2 KB of stderr."""
        while True:
            chunk = stream.read(4096)
            if not chunk:
                return
            tail += chunk
            if len(tail) > 2048:
                del tail[:-2048]

    # -- finishing -------------------------------------------------------------------
    def _finalize(self, job: Job) -> None:
        try:
            if job.out is not None:
                job.out.close()
        except OSError:
            pass
        reason = job.stop_reason or "ERROR"
        note = None
        # (A recording with parts left out cannot be cut by "keep this many ms": its clock is not the file's.)
        if (reason == "USER" and job.keep_ms is not None and job.bytes > 0 and job.skipped_ms == 0
                and job.keep_ms < job.duration_ms() and not job.deleted):
            note = self._trim(job, job.keep_ms)
        cfg = self.cfg
        with self.lock:
            job.final_duration_ms = max(0, job.prior_ms - job.skipped_ms)
            job.ended_ms = now_ms()
            if job.bytes > 0:
                job.state = "done"
                job.reason = {"START_TIMEOUT": "NO_DATA", "START_FAIL": "ERROR"}.get(reason, reason)
                job.detail = note or {
                    "PHONE_AWAY": "The phone was offline for too long",
                    "NO_DATA": "The channel stopped sending data",
                    "DISK_FULL": "The server ran out of disk space",
                    "TIME_LIMIT": "Reached the maximum recording length",
                    "TIMER": "Stopped at the time you set",
                    "RESTART": "The server restarted while recording; what was recorded is kept",
                    "ERROR": job.fail_detail or "The recording was interrupted by an error",
                }.get(job.reason)
            else:
                job.state = "failed"
                nodata = f"The channel did not send any data within {cfg.start_timeout_s:g} seconds"
                job.reason, job.detail = {
                    "USER": ("NO_DATA", "Stopped before the channel sent any data"),
                    "PHONE_AWAY": ("NO_DATA", "The phone went away before the channel sent any data"),
                    "ENDED": ("NO_DATA", "The stream ended without sending any data"),
                    "NO_DATA": ("NO_DATA", nodata),
                    "START_TIMEOUT": ("NO_DATA", nodata),
                    "TIME_LIMIT": ("ERROR", "The time limit was reached before any data arrived"),
                    "TIMER": ("NO_DATA", "The stop time came before the channel sent any data"),
                    "DISK_FULL": ("ERROR", "Not enough free disk space on the server"),
                    "RESTART": ("ERROR", "The server restarted before anything was recorded"),
                }.get(reason, ("ERROR", job.fail_detail or "The recording could not be started"))
            if job.state == "failed" and job.seen_bytes > 0 and reason in ("USER", "TIMER", "ENDED", "PHONE_AWAY"):
                # data did arrive, but all of it fell in a break or a pause
                job.reason = "NO_DATA"
                job.detail = "Nothing was recorded: the whole time was a break or a pause"
            self._persist(job)
            job.done_event.set()
        log(f"job {job.id} end reason={job.reason} state={job.state}")

    def _trim(self, job: Job, keep_ms: int) -> Optional[str]:
        """Cut the recording to its first keep_ms milliseconds (stream copy)."""
        tmp = os.path.join(job.dir, "trim.ts")
        cmd = [self.ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-i", job.rec_path,
               "-t", f"{keep_ms / 1000:.3f}", "-c", "copy", "-f", "mpegts", tmp]
        try:
            ok = subprocess.run(cmd, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                stderr=subprocess.DEVNULL, timeout=TRIM_TIMEOUT_S, env=child_env()).returncode == 0
            if ok and os.path.getsize(tmp) > 0:
                os.replace(tmp, job.rec_path)                     # atomic swap
                job.bytes = os.path.getsize(job.rec_path)
                job.prior_ms = keep_ms
                job.file_rev += 1
                return None
        except (OSError, subprocess.SubprocessError):
            pass
        try:
            os.unlink(tmp)
        except OSError:
            pass
        return "Could not trim the recording; the full recording was kept"

    # -- watchdog ----------------------------------------------------------------------
    def start_watchdog(self) -> None:
        threading.Thread(target=self._watchdog, name="watchdog", daemon=True).start()

    def _watchdog(self) -> None:
        last_persist = time.monotonic()
        while not self.closing:
            time.sleep(2)
            try:
                self._tick(persist=time.monotonic() - last_persist >= 10)
                if time.monotonic() - last_persist >= 10:
                    last_persist = time.monotonic()
            except Exception as e:
                log(f"watchdog error ({type(e).__name__})")

    def _tick(self, persist: bool) -> None:
        cfg, now = self.cfg, time.monotonic()
        low_disk = self.free_bytes() < cfg.min_free_bytes
        with self.lock:
            for job in list(self.jobs.values()):
                if job.state not in RUNNING:
                    continue
                if persist:
                    self._persist(job)                            # keeps durationMs fresh for crash recovery
                if job.stop_reason:
                    continue
                if not job.away_ignored() and (now - job.last_beat) * 1000 > cfg.away_limit_ms:
                    self.request_stop(job, "PHONE_AWAY")
                elif low_disk:
                    self.request_stop(job, "DISK_FULL")
                elif job.duration_ms() >= job.limit_ms(cfg):
                    self.request_stop(job, "TIME_LIMIT")
                elif job.seen_bytes == 0 and now - job.created_mono > cfg.start_timeout_s:
                    self.request_stop(job, "START_TIMEOUT")
                elif job.seen_bytes > 0 and job.last_data_t and now - job.last_data_t > cfg.no_data_s:
                    self.request_stop(job, "NO_DATA")
        self.prune()

    # -- shutdown ---------------------------------------------------------------------------
    def shutdown(self, timeout: float = 15) -> None:
        """SIGTERM path: stop every recording, keep what was written."""
        self.closing = True
        with self.lock:
            running = [j for j in self.jobs.values() if j.state in RUNNING]
            for j in running:
                self.request_stop(j, "RESTART")
        deadline = time.monotonic() + timeout
        for j in running:
            j.done_event.wait(max(0.1, deadline - time.monotonic()))


# --------------------------------------------------------------------------
# HTTP layer
# --------------------------------------------------------------------------
class Throttle:
    """10 failed logins per IP per minute -> that IP gets 429 for a minute."""

    def __init__(self, limit=10, window=60.0, block=60.0):
        self.limit, self.window, self.block = limit, window, block
        self.lock = threading.Lock()
        self.fails: dict[str, deque] = {}
        self.blocked_until: dict[str, float] = {}

    def is_blocked(self, ip: str) -> bool:
        with self.lock:
            return self.blocked_until.get(ip, 0) > time.monotonic()

    def record_failure(self, ip: str) -> None:
        now = time.monotonic()
        with self.lock:
            q = self.fails.setdefault(ip, deque())
            q.append(now)
            while q and now - q[0] > self.window:
                q.popleft()
            if len(q) >= self.limit:
                self.blocked_until[ip] = now + self.block
                q.clear()

    def gc(self) -> None:
        now = time.monotonic()
        with self.lock:
            for ip in [k for k, v in self.blocked_until.items() if v <= now]:
                del self.blocked_until[ip]
            for ip in [k for k, q in self.fails.items() if not q or now - q[-1] > self.window]:
                del self.fails[ip]


def parse_range(header: Optional[str], size: int):
    """Single byte range -> (start, end) inclusive, "unsatisfiable", or None
    (no / unsupported / malformed header: serve the whole file)."""
    if not header:
        return None
    m = re.fullmatch(r"\s*bytes\s*=\s*(\d*)\s*-\s*(\d*)\s*", header, re.I)
    if not m or (m.group(1) == "" and m.group(2) == ""):
        return None
    try:
        first = int(m.group(1)) if m.group(1) else None
        last = int(m.group(2)) if m.group(2) else None
    except ValueError:
        return None
    if first is None:                                   # bytes=-n : last n bytes
        if last == 0:
            return "unsatisfiable"
        return max(0, size - last), size - 1
    if last is not None and last < first:
        return None
    if first >= size:
        return "unsatisfiable"
    return first, min(last if last is not None else size - 1, size - 1)


class App:
    """Everything the request handlers share."""

    def __init__(self, cfg: Config, manager: JobManager):
        self.cfg, self.manager, self.throttle = cfg, manager, Throttle()


class Server(http.server.ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True
    request_queue_size = 64

    def __init__(self, addr, app: App):
        self.app = app
        super().__init__(addr, Handler)

    def handle_error(self, request, client_address):          # no tracebacks (they could echo urls)
        exc = sys.exc_info()[1]
        if not isinstance(exc, (BrokenPipeError, ConnectionError, TimeoutError)):
            log(f"connection error ({type(exc).__name__})")


_ID = r"([A-Za-z0-9_-]{16,64})"
_R_JOB = re.compile(rf"^/jobs/{_ID}$")
_R_STOP = re.compile(rf"^/jobs/{_ID}/stop$")
_R_PAUSE = re.compile(rf"^/jobs/{_ID}/(pause|resume)$")
_R_FILE = re.compile(rf"^/jobs/{_ID}/file$")
_QUALITIES = ("SAME", "BEST", "SAVER")


class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    timeout = 120

    def version_string(self):
        return "OpenTVRecorder"

    def log_message(self, *args):                              # silence the default access log
        pass

    # -- plumbing ------------------------------------------------------------
    def do_GET(self):
        self._dispatch("GET")

    def do_HEAD(self):
        self._dispatch("HEAD")

    def do_POST(self):
        self._dispatch("POST")

    def do_DELETE(self):
        self._dispatch("DELETE")

    def do_PUT(self):
        self._dispatch("PUT")

    def do_PATCH(self):
        self._dispatch("PATCH")

    def do_OPTIONS(self):
        self._dispatch("OPTIONS")

    def _client_ip(self) -> str:
        fwd = self.headers.get("X-Forwarded-For", "")
        first = fwd.split(",")[0].strip()
        if first and len(first) <= 64:
            return first
        return self.client_address[0]

    def _send(self, status, body=b"", ctype="application/json; charset=utf-8", extra=None,
              head=False, close=False):
        self.send_response(status)
        if status != 204:
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        if close:
            self.send_header("Connection", "close")
            self.close_connection = True
        self.end_headers()
        if body and not head and self.command != "HEAD" and status != 204:
            self.wfile.write(body)

    def _json(self, status, obj, **kw):
        self._send(status, json.dumps(obj, ensure_ascii=False).encode("utf-8"), **kw)

    def _error(self, status, code, detail=None, **kw):
        body = {"error": code}
        if detail:
            body["detail"] = detail
        self._json(status, body, **kw)

    def _read_json(self, required: bool):
        raw = self.headers.get("Content-Length")
        try:
            length = int(raw) if raw is not None else 0
        except ValueError:
            length = -1
        if length < 0 or length > MAX_BODY or self.headers.get("Transfer-Encoding"):
            self.close_connection = True
            raise ApiError(400, "bad_request", "invalid or too large request body")
        self._body_read = True
        data = self.rfile.read(length) if length else b""
        if not data.strip():
            if required:
                raise ApiError(400, "bad_request", "a JSON body is required")
            return {}
        try:
            obj = json.loads(data.decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            raise ApiError(400, "bad_request", "the body is not valid JSON") from None
        if not isinstance(obj, dict):
            raise ApiError(400, "bad_request", "the body must be a JSON object")
        return obj

    def _authorized(self) -> bool:
        header = self.headers.get("Authorization", "")
        if header[:7].lower() != "bearer ":
            return False
        token = header[7:].strip().encode("utf-8", "replace")
        return hmac.compare_digest(token, self.server.app.cfg.access_code)

    # -- dispatch ---------------------------------------------------------------
    def _finish_body(self) -> None:
        """Skip a request body the route never read, so a keep-alive
        connection does not misread it as the next request."""
        if self._body_read or self.close_connection:
            return
        try:
            n = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            n = -1
        if self.headers.get("Transfer-Encoding") or n < 0 or n > MAX_BODY:
            self.close_connection = True
        elif n:
            self.rfile.read(n)

    def _dispatch(self, method: str) -> None:
        self._body_read = False
        try:
            self._handle(method)
        except (BrokenPipeError, ConnectionError, TimeoutError):
            self.close_connection = True                              # client went away: stay quiet
            return
        try:
            self._finish_body()
        except (OSError, ValueError):
            self.close_connection = True

    def _handle(self, method: str) -> None:
        try:
            path = urllib.parse.urlsplit(self.path).path.rstrip("/") or "/"
            if path == "/ping" and method in ("GET", "HEAD"):      # no auth, no work, no logging
                self._send(200, b"ok", "text/plain; charset=utf-8", head=method == "HEAD")
                return
            app = self.server.app
            ip = self._client_ip()
            if app.throttle.is_blocked(ip):
                self._error(429, "too_many_attempts", "too many failed attempts; try again in a minute",
                            extra={"Retry-After": "60"}, close=True)
                return
            if not self._authorized():
                app.throttle.record_failure(ip)
                self._error(401, "unauthorized", extra={"WWW-Authenticate": "Bearer"}, close=True)
                return
            self._route(method, path)
        except ApiError as e:
            self._error(e.status, e.code, e.detail)
        except (BrokenPipeError, ConnectionError, TimeoutError):
            self.close_connection = True                              # client went away: stay quiet
        except Exception as e:
            log(f"request error ({type(e).__name__})")
            self.close_connection = True
            try:
                self._error(500, "internal", close=True)
            except OSError:
                pass

    def _route(self, method: str, path: str) -> None:
        mgr = self.server.app.manager
        if path == "/info":
            if method != "GET":
                raise ApiError(405, "method_not_allowed")
            return self._json(200, mgr.info())
        if path == "/jobs":
            if method == "GET":
                return self._json(200, {"jobs": [j.to_json() for j in mgr.list_jobs()]})
            if method == "POST":
                return self._create_job()
            raise ApiError(405, "method_not_allowed")
        m = _R_FILE.match(path)
        if m:
            if method not in ("GET", "HEAD"):
                raise ApiError(405, "method_not_allowed")
            return self._serve_file(self._job(m.group(1)), head=method == "HEAD")
        m = _R_STOP.match(path)
        if m:
            if method != "POST":
                raise ApiError(405, "method_not_allowed")
            job = self._job(m.group(1))
            body = self._read_json(required=False)
            keep = body.get("keepMs")
            if keep is not None and (isinstance(keep, bool) or not isinstance(keep, int) or keep <= 0):
                raise ApiError(400, "bad_request", "keepMs must be a positive integer or null")
            return self._json(200, mgr.stop(job, keep).to_json())
        m = _R_PAUSE.match(path)
        if m:
            if method != "POST":
                raise ApiError(405, "method_not_allowed")
            job = self._job(m.group(1))
            return self._json(200, mgr.set_paused(job, m.group(2) == "pause").to_json())
        m = _R_JOB.match(path)
        if m:
            if method == "GET":
                job = self._job(m.group(1))
                mgr.heartbeat(job)                                    # GET /jobs/{id} IS the heartbeat
                return self._json(200, job.to_json())
            if method == "DELETE":
                mgr.delete(self._job(m.group(1)))
                return self._send(204)
            raise ApiError(405, "method_not_allowed")
        raise ApiError(404, "not_found")

    def _job(self, job_id: str) -> Job:
        job = self.server.app.manager.get(job_id)
        if job is None:
            raise ApiError(404, "not_found", "no such job")
        return job

    # -- POST /jobs ---------------------------------------------------------------
    def _create_job(self) -> None:
        app = self.server.app
        body = self._read_json(required=True)
        url = body.get("url")
        quality = body.get("quality", "SAME")
        height = body.get("height", 0)
        name, channel_id = body.get("name", ""), body.get("channelId", "")
        if not isinstance(quality, str) or quality.upper() not in _QUALITIES:
            raise ApiError(400, "bad_request", "quality must be SAME, BEST or SAVER")
        if isinstance(height, bool) or not isinstance(height, int) or height < 0:
            raise ApiError(400, "bad_request", "height must be a non-negative integer")
        if not isinstance(name, str) or not isinstance(channel_id, str):
            raise ApiError(400, "bad_request", "name and channelId must be strings")
        plan = RecordPlan.parse(body)
        check_url(url, app.cfg.allow_private)
        job = app.manager.create(url, quality.upper(), min(height, 10000), name[:200], channel_id[:200], plan)
        self._json(201, job.to_json())

    # -- GET/HEAD /jobs/{id}/file ----------------------------------------------------
    def _serve_file(self, job: Job, head: bool) -> None:
        running = job.state in RUNNING
        try:
            size = os.stat(job.rec_path).st_size
        except OSError:
            size = 0
        if running:
            # A recording in progress can be fetched as far as it has got (the phone does so while it records, and
            # carries on from where it stopped). Fetching counts as a sign of life from the phone. Nothing new
            # (or nothing at all yet) is answered like "nothing after that byte".
            job.last_beat = time.monotonic()
            if size <= 0:
                self._error(416, "range_not_satisfiable", extra={"Content-Range": "bytes */0"})
                return
        elif job.state != "done" or size <= 0:
            raise ApiError(404, "not_found", "this job has no file")
        rng = parse_range(self.headers.get("Range"), size)
        headers = {"Accept-Ranges": "bytes",
                   "Content-Disposition": f'attachment; filename="{safe_filename(job.name, job.created_ms)}"'}
        if rng == "unsatisfiable":
            self._error(416, "range_not_satisfiable", extra={"Content-Range": f"bytes */{size}"})
            return
        if rng is None:
            status, start, end = 200, 0, size - 1
        else:
            status, (start, end) = 206, rng
            headers["Content-Range"] = f"bytes {start}-{end}/{size}"
        length = end - start + 1
        self.send_response(status)
        self.send_header("Content-Type", "video/mp2t")
        self.send_header("Content-Length", str(length))
        self.send_header("Cache-Control", "no-store")
        for k, v in headers.items():
            self.send_header(k, v)
        self.end_headers()
        if head:
            return
        try:
            with open(job.rec_path, "rb") as f:
                f.seek(start)
                left = length
                while left > 0:
                    chunk = f.read(min(CHUNK, left))
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    left -= len(chunk)
            if left > 0:                                   # file shrank under us: cannot honour Content-Length
                self.close_connection = True
        except (BrokenPipeError, ConnectionError, TimeoutError):
            self.close_connection = True                   # phone went away mid-download: normal


# --------------------------------------------------------------------------
# Entry point
# --------------------------------------------------------------------------
def main() -> int:
    try:
        cfg = Config()
    except ConfigError as e:
        print(f"configuration error: {e}", file=sys.stderr)
        return 2
    if shutil.which("ffmpeg") is None:
        print("configuration error: ffmpeg was not found on PATH", file=sys.stderr)
        return 2
    try:
        manager = JobManager(cfg)
    except OSError as e:
        print(f"configuration error: cannot use DATA_DIR ({type(e).__name__})", file=sys.stderr)
        return 2
    manager.start_watchdog()
    app = App(cfg, manager)
    server = Server(("0.0.0.0", cfg.port), app)
    stop = threading.Event()
    for sig in (signal.SIGTERM, signal.SIGINT):
        signal.signal(sig, lambda *_: stop.set())
    threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.5}, daemon=True).start()

    def gc_loop():
        while not stop.wait(30):
            app.throttle.gc()
    threading.Thread(target=gc_loop, daemon=True).start()

    log(f"listening on port {cfg.port}")
    while not stop.wait(1.0):
        pass
    log("shutting down")
    server.shutdown()
    manager.shutdown()
    server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
