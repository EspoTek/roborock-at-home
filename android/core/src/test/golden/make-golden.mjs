// Writes the expected answers the floor-plan tests in :core compare the Kotlin port against, by
// running the web page's own functions, lifted out of index.html, on the maps in resources/maps.
// Run it from the android directory whenever the page's map code changes, then run :core:test:
//   node core/src/test/golden/make-golden.mjs ../src/roborock_at_home/static/index.html
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import { gzipSync } from 'node:zlib';

const page = process.argv[2];
if (!page) throw new Error('Give the path of index.html, the page whose answers are wanted.');
const html = readFileSync(page, 'utf8');
const mapsDir = new URL('../resources/maps/', import.meta.url), out = new URL('../resources/golden/', import.meta.url);

// The source from `start` up to (not including) `end`, or to the end of the line when `end` is '\n'.
function slice(start, end) {
  const a = html.indexOf(start);
  if (a < 0 || html.indexOf(start, a + 1) >= 0) throw new Error(`"${start}" is not in the page exactly once`);
  const b = html.indexOf(end, a);
  if (b < 0) throw new Error(`Nothing ends "${start}" with "${end}"`);
  return html.slice(a, b);
}
const src = [
  slice('const need = (o, k) =>', '\n'),
  slice('const ROOM_PALETTE = {', 'const cssRGB = '),
  slice('const pack = c =>', '\n'),
  slice('function paint(id) {', 'function overlay(r) {'),
  slice('const RAYS = ', '// A tap toggles the room'),
  slice('const ZONE_MAX', '// ---------- Drawing a zone'),
].join('\n');

// Stand-ins for the page state the lifted functions read: one robot, 'r', shown with the identity
// view transform, so screen and map coordinates are the same and a reach is in map pixels.
const HT = {dataset: {theme: 'light'}}, maps = new Map(), M = {id: 'r', hov: null, w: 0, h: 0, bytes: null, s: 1, tx: 0, ty: 0};
let robot = null, sel = new Set();
const P = new Function('HT', 'maps', 'R', 'selOf', 'M', src + '\nreturn {ROOM_PALETTE, oklab, slotD, adjacency, assignSlots, slotsOf, paint, hit, cleanable, zoneMask, zoneBands, fitZones};')(
  HT, maps, () => robot, () => sel, M);

function show(map, rooms) {
  robot = {id: 'r', rooms: rooms.map(id => ({id})), map: {}};
  maps.set('r', {rev: `${map.name}|${rooms}`, w: map.w, h: map.h, bytes: map.bytes, img: {data: new Uint8ClampedArray(map.w * map.h * 4)}, ctx: {putImageData() {}}, key: ''});
  Object.assign(M, {w: map.w, h: map.h, bytes: map.bytes});
}
const argb = c => ((255 << 24) | (c[0] << 16) | (c[1] << 8) | c[2]) | 0;
const rle = a => { const r = []; for (const v of a) { const l = r[r.length - 1]; if (l && l[0] === v) l[1]++; else r.push([v, 1]); } return r; };
const write = (name, obj) => writeFileSync(new URL(name, out), '{\n' + Object.entries(obj).map(([k, v]) => ` ${JSON.stringify(k)}: ${JSON.stringify(v)}`).join(',\n') + '\n}\n');
mkdirSync(new URL('paint/', out), {recursive: true});

const tones = t => { const T = P.ROOM_PALETTE[t]; return {wall: argb(T.wall), floor: argb(T.floor), seen: argb(T.seen), slots: T.slots.map(s => [argb(s.normal), argb(s.selected), argb(s.edge)])}; };
write('palette.json', {
  light: tones('light'), dark: tones('dark'),
  oklab: Object.fromEntries(['light', 'dark'].map(t => [t, P.ROOM_PALETTE[t].slots.map(s => P.oklab(s.normal))])),
  distances: P.slotD.map(row => [...row]),
});
// The page's own edge cases: rooms with no map take the slots in room order; 32 rooms in a row.
const chain = new Map(Array.from({length: 31}, (_, i) => [`${i},${i + 1}`, 20]));
write('edge-cases.json', {
  noMap: {rooms: [18, 16, 17], slots: [...P.assignSlots([18, 16, 17], new Map(), P.slotD)]},
  chain: {rooms: [...Array(32).keys()], contacts: [...chain].map(([k, n]) => [...k.split(',').map(Number), n]), slots: [...P.assignSlots([...Array(32).keys()], chain, P.slotD)]},
});
console.log('palette.json, edge-cases.json');

const meta = JSON.parse(readFileSync(new URL('meta.json', mapsDir), 'utf8'));
for (const [name, {w, h, rooms: listed}] of Object.entries(meta)) {
  const t0 = performance.now(), bytes = new Uint8Array(readFileSync(new URL(`${name}.map`, mapsDir)));
  if (bytes.length !== w * h) throw new Error(`${name}.map has ${bytes.length} bytes, expected ${w * h}`);
  const map = {name, w, h, bytes};
  // The robot lists its rooms in its own order, not by id; the partial list leaves one room out, as
  // when a segment of the map is not a room the robot offers.
  const full = [...listed].reverse(), dropped = full[1], partial = full.filter(id => id !== dropped);
  const adj = P.adjacency(bytes, w, h);
  const contacts = [...adj].map(([k, n]) => [...k.split(',').map(Number), n]).sort((p, q) => p[0] - q[0] || p[1] - q[1]);
  const [na, nb] = contacts.filter(([a, b]) => full.includes(a) && full.includes(b)).reduce((p, q) => q[2] > p[2] ? q : p);
  const slots = {};
  for (const [k, rooms] of [['full', full], ['partial', partial]]) { show(map, rooms); slots[k] = {rooms, slots: [...P.slotsOf(robot)]}; }

  // Points on a grid over the plan and 20 pixels beyond it, off the pixel centres.
  const grid = {x0: -20.25, y0: -20.25, step: 2.5, nx: Math.ceil((w + 40) / 2.5), ny: Math.ceil((h + 40) / 2.5)};
  const hits = [];
  for (const [list, reach] of [['full', 6], ['full', 12], ['full', 2.4], ['partial', 12]]) {
    show(map, slots[list].rooms);
    const got = [];
    for (let j = 0; j < grid.ny; j++) for (let i = 0; i < grid.nx; i++) got.push(P.hit(grid.x0 + i * grid.step, grid.y0 + j * grid.step, reach));
    hits.push({rooms: list, reach, rle: rle(got)});
  }

  const paints = [];
  for (const [list, selected] of [['full', []], ['full', [full[0]]], ['full', [na, nb]], ['partial', [dropped, partial[0]]]]) for (const theme of ['light', 'dark']) {
    show(map, slots[list].rooms);
    HT.dataset.theme = theme; sel = new Set(selected);
    P.paint('r');
    // ImageData holds RGBA bytes; the file holds one big-endian ARGB int per pixel.
    const rgba = maps.get('r').img.data, px = Buffer.alloc(w * h * 4);
    for (let i = 0; i < w * h; i++) px.writeInt32BE((rgba[4 * i + 3] << 24) | (rgba[4 * i] << 16) | (rgba[4 * i + 1] << 8) | rgba[4 * i + 2], 4 * i);
    const file = `paint/${name}-${list}-${selected.join('+') || 'none'}-${theme}.argb.gz`;
    writeFileSync(new URL(file, out), gzipSync(px, {level: 9}));
    paints.push({rooms: list, selected, theme, file});
  }
  write(`${name}.json`, {w, h, contacts, slots, grid, hits, paints});
  console.log(`${name}: ${contacts.length} contacts, ${hits.length} x ${grid.nx * grid.ny} hits, ${paints.length} paintings (${(performance.now() - t0).toFixed(0)} ms)`);
}

// ---------- Zones: loops drawn on each plan, and on small made-up plans ----------
// For each loop: the pixels it takes (zoneMask, as runs of 0 and 1), the bands across and down
// (zoneBands, each with its cost) and the zones the page sends (fitZones).
mkdirSync(new URL('zones/', out), {recursive: true});
function zoneCase(map, name, points) {
  const {w, h, bytes} = map, W = w + 1, H = h + 1;
  // The floor counts zoneBands is given, made as fitZones makes them.
  const F = new Int32Array(W * H), Ft = new Int32Array(H * W), mt = new Uint8Array(w * h);
  const mask = P.zoneMask(bytes, w, h, points);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const v = P.cleanable(bytes[y * w + x]) ? 1 : 0;
    F[(y + 1) * W + x + 1] = v + F[y * W + x + 1] + F[(y + 1) * W + x] - F[y * W + x];
    Ft[(x + 1) * H + y + 1] = v + Ft[x * H + y + 1] + Ft[(x + 1) * H + y] - Ft[x * H + y];
    mt[x * h + y] = mask[y * w + x];
  }
  const across = P.zoneBands(mask, w, h, F), down = P.zoneBands(mt, h, w, Ft);
  return {name, points, mask: rle(mask), across, down, zones: P.fitZones(bytes, w, h, points)};
}
// A fixed sequence of numbers in [0, 1), so a wobbly loop is the same every run (mulberry32).
function random(seed) {
  return () => {
    seed = (seed + 0x6D2B79F5) | 0;
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
// Corners given as fractions of the box [x0, x1) x [y0, y1).
const within = (box, fractions) => fractions.flatMap(([fx, fy], i) => [box.x0 + fx * (box.x1 - box.x0), box.y0 + fy * (box.y1 - box.y0)]);
function round(cx, cy, rx, ry, n, wobble) {
  const pts = [];
  for (let k = 0; k < n; k++) {
    const a = 2 * Math.PI * k / n, r = 1 + wobble(a);
    pts.push(cx + rx * r * Math.cos(a), cy + ry * r * Math.sin(a));
  }
  return pts;
}
function planLoops(map, seed) {
  const {w, h, bytes} = map;
  let x0 = w, y0 = h, x1 = -1, y1 = -1;
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) if (P.cleanable(bytes[y * w + x])) { x0 = Math.min(x0, x); x1 = Math.max(x1, x); y0 = Math.min(y0, y); y1 = Math.max(y1, y); }
  const box = {x0, y0, x1: x1 + 1, y1: y1 + 1}, cx = (box.x0 + box.x1) / 2, cy = (box.y0 + box.y1) / 2;
  const bw = box.x1 - box.x0, bh = box.y1 - box.y0, rnd = random(seed);
  return [
    ['ellipse', round(cx, cy, bw * .25, bh * .2, 48, () => 0)],
    ['L', within(box, [[.1, .1], [.45, .1], [.45, .6], [.85, .6], [.85, .9], [.1, .9]])],
    ['U', within(box, [[.1, .1], [.3, .1], [.3, .7], [.7, .7], [.7, .1], [.9, .1], [.9, .9], [.1, .9]])],
    // A hand-drawn loop round the middle of the plan, across the walls between rooms.
    ['wobbly', round(cx + bw * .03, cy - bh * .02, bw * .3, bh * .28, 140, a => .14 * Math.sin(5 * a) + .06 * Math.cos(11 * a) + .04 * (rnd() - .5))],
    // Clockwise this time, and crossing itself: the even-odd rule leaves the middle of the eight out.
    ['eight', within(box, [[.2, .2], [.8, .8], [.8, .2], [.2, .8]])],
    ['whole', [-3.7, -2.2, w + 4.1, -2.2, w + 4.1, h + 3.3, -3.7, h + 3.3]],
    ['off the plan', [-40, -30, -8, -30, -8, -6.5, -40, -6.5]],
    ['outside the floor', [.6, .6, box.x0 - .9, .6, .6, box.y0 - .9]],
    ['two points', [box.x0 + 10, box.y0 + 10, box.x1 - 10, box.y1 - 10]],
    ['no points', []],
  ];
}
function checkZones(map, c) {
  const rooms = new Set(), mask = c.mask.flatMap(([v, n]) => Array(n).fill(v));
  mask.forEach((v, i) => { if (v && map.bytes[i] >= 32) rooms.add(map.bytes[i]); });
  const empty = ['off the plan', 'outside the floor', 'two points', 'no points'].includes(c.name);
  if (empty !== !c.zones.length) throw new Error(`${map.name}, ${c.name}: ${c.zones.length} zones`);
  if (c.name === 'wobbly' && rooms.size < 2) throw new Error(`${map.name}: the wobbly loop stays in one room`);
  if (c.zones.length > 5) throw new Error(`${map.name}, ${c.name}: ${c.zones.length} zones`);
}
for (const name of Object.keys(meta)) {
  const {w, h} = meta[name], map = {name, w, h, bytes: new Uint8Array(readFileSync(new URL(`${name}.map`, mapsDir)))};
  const cases = planLoops(map, name.length * 7919).map(([n, pts]) => zoneCase(map, n, pts));
  cases.forEach(c => checkZones(map, c));
  write(`zones/${name}.json`, {w, h, cases});
  console.log(`zones/${name}.json: ${cases.map(c => `${c.name} ${c.zones.length}`).join(', ')}`);
}

// Made-up plans for the edges of the rules: all floor, and one with walls, rooms and unexplored space.
function madePlan(name, w, h, cls) {
  const bytes = new Uint8Array(w * h);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) bytes[y * w + x] = cls(x, y);
  return {name, w, h, bytes};
}
const open = madePlan('open', 60, 40, () => 2);
const rooms = madePlan('rooms', 60, 40, (x, y) => x < 2 || y < 2 || x >= 58 || y >= 38 ? 0 : x === 30 ? 1 : y > 30 && x > 40 ? 3 : x < 30 ? 48 : y === 20 && x < 45 ? 1 : 49);
// A comb of seven teeth hanging from a bar, with gaps of 25 x 44 pixels between them: each gap saves
// more than ZONE_SPLIT_PX, so the bands would follow every tooth, and ZONE_MAX stops them.
const wide = madePlan('wide', 200, 60, () => 2), comb = [4, 4, 196, 4];
for (let t = 6; t >= 0; t--) { const x = 4 + t * 31; comb.push(x + 6, 56, x, 56); if (t > 0) comb.push(x, 12, x - 25, 12); }
const hand = [
  // Edges on pixel centres: which pixels a vertex row and an edge column take.
  [open, 'square on centres', [10.5, 5.5, 20.5, 5.5, 20.5, 15.5, 10.5, 15.5]],
  [open, 'square on edges', [10, 5, 20, 5, 20, 15, 10, 15]],
  [open, 'triangle', [30.5, 2.5, 50, 30.5, 8.25, 22]],
  // Two bands save exactly ZONE_SPLIT_PX, which is not enough, and across and down cost the same.
  [open, 'split saves exactly enough', [5, 5, 45, 5, 45, 15, 25, 15, 25, 35, 5, 35]],
  [open, 'split saves one more', [5, 5, 45, 5, 45, 15, 25, 15, 25, 36, 5, 36]],
  [open, 'plus', [20, 10, 30, 10, 30, 2, 40, 2, 40, 10, 50, 10, 50, 20, 40, 20, 40, 28, 30, 28, 30, 20, 20, 20]],
  [wide, 'comb', comb],
  [open, 'sliver between pixel centres', [3.2, 7.9, 56.8, 8.4, 56.8, 8.45, 3.2, 8.2]],
  [rooms, 'across the wall', [10, 8, 50, 8, 50, 34, 10, 34]],
  [rooms, 'unexplored corner', [42, 31, 57, 31, 57, 37, 42, 37]],
  [rooms, 'wall alone', [29.6, 5, 30.4, 5, 30.4, 30, 29.6, 30]],
  [rooms, 'border', [0, 0, 60, 0, 60, 1.9, 0, 1.9]],
];
const madeCases = hand.map(([map, n, pts]) => ({plan: map.name, ...zoneCase(map, n, pts)}));
write('zones/made.json', {plans: Object.fromEntries([open, rooms, wide].map(m => [m.name, {w: m.w, h: m.h, classes: rle(m.bytes)}])), cases: madeCases});
console.log(`zones/made.json: ${madeCases.map(c => `${c.name} ${c.zones.length}`).join(', ')}`);
