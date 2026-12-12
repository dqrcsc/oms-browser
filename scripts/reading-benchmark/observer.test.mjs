import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { runInNewContext } from 'node:vm';

const html = readFileSync(new URL('./article.html', import.meta.url), 'utf8');
const script = html.match(/<script>([\s\S]*?)<\/script>/)[1];

function reader() {
  const events = [];
  const photo = { complete: false, naturalWidth: 0 };
  let top = 80;
  let now = 0;
  let frames = [];
  const target = { id: 'record-32', getBoundingClientRect: () => ({ top }) };
  runInNewContext(script.replace('RUN_CONFIG', JSON.stringify({id: 1, seed: false, top})), {
    document: { getElementById: id => id === target.id ? target : photo },
    innerHeight: 800, scrollY: 4200,
    requestAnimationFrame: fn => frames.push(fn),
    fetch: (path, options) => events.push({ event: path.split('/').pop(), now, ...JSON.parse(options.body) })
  });
  return { events, frame(time, y, loaded) {
    now = time;
    top = y;
    photo.complete = loaded;
    photo.naturalWidth = loaded ? 400 : 0;
    const batch = frames;
    frames = [];
    for (const fn of batch) fn(time);
  }};
}

test('waits for the original paragraph after layout shift and for continuous observations', () => {
  const r = reader();
  r.frame(10, 80, false);
  r.frame(26, 220, false);
  r.frame(100, 80, true);
  r.frame(500, 80, true);
  for (let t = 550; t <= 800; t += 50) r.frame(t, 80, true);
  assert.deepEqual(r.events.map(e => [e.event, e.now]), [['ready', 26], ['stable', 800]]);
  assert.equal(r.events[1].lost, true);
});

test('a visible but displaced paragraph is recorded as a miss', () => {
  const r = reader();
  for (let t = 10; t < 6600; t += 50) r.frame(t, 190, true);
  assert.deepEqual(r.events.map(e => e.event), ['ready', 'miss']);
  assert.equal(r.events[1].matched, false);
});
