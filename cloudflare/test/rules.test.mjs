import { test } from 'node:test';
import assert from 'node:assert/strict';
import { absolute, attributes, hexIv, ivForSequence, parsePlaylist, pickVariant, sniff, startSequence } from '../src/hls.js';
import { decide, fileName, normaliseBreaks, parsePlan, parseRange, setting } from '../src/rules.js';

test('attributes keep quoted commas', () => {
  assert.deepEqual(attributes('BANDWIDTH=10,CODECS="avc1.4d,mp4a",RESOLUTION=1x2'),
    { BANDWIDTH: '10', CODECS: 'avc1.4d,mp4a', RESOLUTION: '1x2' });
});

test('only web addresses are followed', () => {
  assert.equal(absolute('https://a.test/x/y.m3u8', 'z.ts'), 'https://a.test/x/z.ts');
  assert.equal(absolute('https://a.test/x/y.m3u8', 'file:///etc/passwd'), '');
});

test('media playlist: keys, byte ranges, end', () => {
  const p = parsePlaylist(['#EXTM3U', '#EXT-X-TARGETDURATION:4', '#EXT-X-MEDIA-SEQUENCE:7',
    '#EXT-X-KEY:METHOD=AES-128,URI="k.bin"', '#EXTINF:4.0,', '#EXT-X-BYTERANGE:100@0', 'all.ts',
    '#EXTINF:3.5,', '#EXT-X-BYTERANGE:50', 'all.ts', '#EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://x"',
    '#EXTINF:4,', 'b.ts', '#EXT-X-ENDLIST'].join('\r\n'), 'https://h.test/a/i.m3u8');
  assert.equal(p.ended, true);
  assert.deepEqual(p.segments.map((s) => [s.sequence, s.durationMs, s.offset, s.length]),
    [[7, 4000, 0, 100], [8, 3500, 100, 50], [9, 4000, null, null]]);
  assert.equal(p.segments[0].key.uri, 'https://h.test/a/k.bin');
  assert.equal(p.segments[2].key.unsupported, true);
  assert.equal(startSequence(p), 7);
});

test('master playlist and the choice of quality', () => {
  const p = parsePlaylist(['#EXTM3U', '#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="x",URI="a.m3u8"',
    '#EXT-X-STREAM-INF:BANDWIDTH=3000,RESOLUTION=1920x1080', 'hi.m3u8',
    '#EXT-X-STREAM-INF:BANDWIDTH=900,RESOLUTION=854x480', 'sd.m3u8',
    '#EXT-X-STREAM-INF:BANDWIDTH=200,RESOLUTION=426x240', 'low.m3u8',
    '#EXT-X-STREAM-INF:BANDWIDTH=64,CODECS="mp4a.40.2"', 'radio.m3u8',
    '#EXT-X-STREAM-INF:BANDWIDTH=4000,RESOLUTION=1920x1080,AUDIO="a"', 'split.m3u8'].join('\n'), 'https://h.test/m.m3u8');
  assert.equal(p.variants.length, 5);
  const joined = p.variants.filter((v) => !v.separateAudio);
  assert.match(pickVariant(joined, 'BEST', 0).url, /hi\.m3u8$/);
  assert.match(pickVariant(joined, 'SAVER', 0).url, /sd\.m3u8$/);
  assert.match(pickVariant(joined, 'SAME', 250).url, /low\.m3u8$/);
  assert.equal(p.variants[3].audioOnly, true);
  assert.equal(p.variants[4].separateAudio, true);
});

test('IVs', () => {
  assert.equal(hexIv('0x1')[15], 1);
  assert.equal(ivForSequence(258)[14], 1);
  assert.equal(ivForSequence(258)[15], 2);
});

test('file kind from the first bytes', () => {
  assert.equal(sniff(Uint8Array.of(0x47, 0, 0)), 'ts');
  assert.equal(sniff(new TextEncoder().encode('\0\0\0\x18ftypiso5')), 'mp4');
  assert.equal(sniff(Uint8Array.of(0xff, 0xf1, 0)), 'aac');
});

test('timer and breaks, like the old server', () => {
  assert.deepEqual(normaliseBreaks([[5000, 1000], [0, 0], [1000, 2000], [2500, 1000]], 0), [[1000, 3500], [5000, 6000]]);
  assert.deepEqual(parsePlan({ stopAfterMs: 5500, breaks: [{ startMs: 5000, lengthMs: 1000 }, { startMs: 9000, lengthMs: 1 }] }),
    { stopAfterMs: 5500, breaks: [[5000, 5500]] });
  assert.throws(() => parsePlan({ stopAfterMs: -1 }));
  assert.throws(() => parsePlan({ breaks: [{ startMs: 1.5, lengthMs: 1 }] }));
  const plan = { stopAfterMs: 10000, breaks: [[2000, 4000]] };
  assert.equal(decide(plan, 0, 2000), 'keep');
  assert.equal(decide(plan, 2000, 2000), 'skip');
  assert.equal(decide(plan, 10000, 2000), 'stop');
});

test('byte ranges', () => {
  assert.deepEqual(parseRange('bytes=0-', 10), [0, 9]);
  assert.deepEqual(parseRange('bytes=-3', 10), [7, 9]);
  assert.deepEqual(parseRange('bytes=2-100', 10), [2, 9]);
  assert.equal(parseRange('bytes=10-', 10), 'unsatisfiable');
  assert.equal(parseRange('nonsense', 10), null);
});

test('file names and settings', () => {
  assert.equal(fileName('Somoy TV!', Date.UTC(2026, 11, 25, 6, 5), 'ts'), 'Somoy_TV-20261225-0605.ts');
  assert.equal(fileName('সময়', 0, null), 'recording-19700101-0000.ts');
  assert.equal(setting({ A: '5' }, 'A', 1, 1), 5);
  assert.equal(setting({ A: 'x' }, 'A', 1), 1);
  assert.equal(setting({}, 'A', 2), 2);
});
