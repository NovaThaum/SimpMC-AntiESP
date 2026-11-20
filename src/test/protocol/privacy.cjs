// NODE_PATH must contain minecraft-protocol, minecraft-data, prismarine-chunk and vec3.
// Run against an isolated offline Paper 1.21.11 test server with a localhost command bridge.
const mc = require('minecraft-protocol');
const data = require('minecraft-data')('1.21.11');
const Chunk = require('prismarine-chunk')('1.21.11');
const { Vec3 } = require('vec3');
const assert = require('node:assert/strict');
const port = Number(process.env.PRIVACY_PORT || 25587);
const bridge = process.env.PRIVACY_BRIDGE || 'http://127.0.0.1:25588';
const clients = [];
const sleep = ms => new Promise(r => setTimeout(r, ms));
async function command(body) {
  assert((await fetch(bridge + '/command', { method: 'POST', body })).ok);
  await sleep(180);
}
async function waitFor(check, label, timeout = 45000) {
  const until = Date.now() + timeout;
  while (Date.now() < until) { if (await check()) return; await sleep(50); }
  throw new Error('Timed out: ' + label);
}
function bot(name) {
  const c = mc.createClient({ host: '127.0.0.1', port, username: name, auth: 'offline', version: '1.21.11' });
  clients.push(c); c.packets = []; c.initial = new Map(); c.states = new Map(); c.present = new Set();c.mapCounts=new Map();
  c.on('error', e => { console.error(name, e.message); });
  c.on('kick_disconnect', p => { c.kicked = p; console.error(name, 'KICK', JSON.stringify(p)); });
  c.on('login', p => c.id = p.entityId);
  c.on('position', p => {
    c.write('teleport_confirm', { teleportId: p.teleportId });
    c.write('position', { x: p.x, y: p.y, z: p.z, flags: { onGround: true, hasHorizontalCollision: false } });
  });
  c.on('chunk_batch_finished', () => c.write('chunk_batch_received', { chunksPerTick: 4 }));
  c.on('map_chunk', p => {
    const chunk = new Chunk({ minY: -64, worldHeight: 384 }); chunk.load(p.chunkData);
    c.initial.set(`${p.x},${p.z}`, { chunk, tiles: p.blockEntities, heightmaps: p.heightmaps });
    c.mapCounts.set(`${p.x},${p.z}`,(c.mapCounts.get(`${p.x},${p.z}`)||0)+1);
    // A whole-column resend supersedes earlier deltas for exactly this chunk.
    for (const key of c.states.keys()) {
      const [x, y, z] = key.split(',').map(Number);
      if (x >> 4 === p.x && z >> 4 === p.z) c.states.delete(key);
    }
  });
  c.loaded=new Set();c.on('map_chunk',p=>c.loaded.add(`${p.x},${p.z}`));c.on('unload_chunk',p=>c.loaded.delete(`${p.chunkX},${p.chunkZ}`));
  c.on('block_change', p => c.states.set(`${p.location.x},${p.location.y},${p.location.z}`, p.type));
  c.on('multi_block_change', p => {
    for (const record of p.records) {
      const v = Number(record), { x, y, z } = p.chunkCoordinates;
      c.states.set(`${x * 16 + ((v >> 8) & 15)},${y * 16 + (v & 15)},${z * 16 + ((v >> 4) & 15)}`, Math.floor(v / 4096));
    }
  });
  c.on('spawn_entity', p => c.present.add(p.entityId));
  c.on('entity_destroy', p => p.entityIds.forEach(id => c.present.delete(id)));
  c.on('packet', (p, m) => {
    if (m.state === 'play' && !['map_chunk','light_update','update_light','keep_alive'].includes(m.name)) {
      c.packets.push({ name: m.name, data: p });
      if (c.packets.length>20000) c.packets.splice(0,10000);
    }
  });
  c.at = (x, y, z) => c.states.get(`${x},${y},${z}`) ?? c.initial.get(`${x >> 4},${z >> 4}`)?.chunk.getBlockStateId(new Vec3(x & 15, y, z & 15));
  return c;
}
async function main() {
  await waitFor(() => fetch(bridge + '/ready').then(r=>r.ok).catch(()=>false), 'server startup',120000);
  await command('forceload add -16 -16 32 16'); await sleep(1200);
  await command('gamerule minecraft:spawn_mobs false');
  await command('kill @e[tag=privacy]');
  await command('time set midnight');
  await command('gamerule minecraft:advance_time false');
  await command('fill -16 79 -16 32 79 16 stone');
  await command('fill -16 80 -16 32 90 16 air');
  await command('fill 4 80 -16 4 90 16 stone');
  await command('fill 8 80 2 10 82 4 stone');
  await command('setblock 9 81 3 diamond_ore');
  await command('fill 8 80 -4 10 82 -2 stone');
  await command('setblock 9 81 -3 oak_sign');
  await command('setblock 1 81 44 gold_block');
  await command('gamerule minecraft:spawn_radius 0');
  await command('setworldspawn 1 80 0');
  const a = bot('PrivacyViewer'), b = bot('PrivacyTarget');
  await waitFor(() => a.id !== undefined && b.id !== undefined, 'both logins');
  await command('gamemode creative PrivacyViewer'); await command('gamemode creative PrivacyTarget');
  await command('tp PrivacyViewer 1.5 80 0.5'); await command('tp PrivacyTarget 7.5 80 0.5');
  await waitFor(() => a.initial.has('0,0') && a.initial.has('0,-1'), 'real initial chunks');
  await sleep(1200);
  await waitFor(()=>a.initial.has('0,2'),'distant initial column');
  assert.equal(a.initial.get('0,2').chunk.getBlockStateId(new Vec3(1,81,12)),data.blocksByName.gold_block.defaultState);
  assert.equal(a.initial.get('0,2').chunk.getBlockStateId(new Vec3(2,82,12)),data.blocksByName.air.defaultState);
  console.log('PASS visible gold and air 44 blocks away correct in FIRST chunk without approaching');
  assert.equal(a.initial.get('0,0').chunk.getBlockStateId(new Vec3(9,81,3)), data.blocksByName.diamond_ore.defaultState);
  assert.equal(a.at(9,81,3), data.blocksByName.diamond_ore.defaultState);
  assert.equal(a.initial.get('0,0').chunk.getBlockStateId(new Vec3(7,81,5)),data.blocksByName.air.defaultState);
  assert(a.initial.get('0,-1').tiles.some(t => t.y === 81 && t.x === 9));
  assert(a.initial.get('0,0').heightmaps.length > 0);
  console.log('PASS FIRST chunk preserves real hidden ore, air, tile NBT and heightmaps without placeholders');
  a.packets = []; a.states.clear();
  await command('summon zombie 7.5 80 0.5 {NoAI:1b,Silent:1b,Invulnerable:1b,PersistenceRequired:1b,Tags:["privacy"]}');
  await command('summon item 7.5 81 2.5 {Item:{id:"minecraft:diamond",count:1},NoGravity:1b,PickupDelay:32767,Tags:["privacy"]}');
  await command('tp PrivacyTarget 8.5 80 0.5'); await sleep(700);
  assert(!a.present.has(b.id));
  assert(!a.packets.some(p => p.name === 'spawn_entity' && p.data.x > 4 && p.data.x < 11 && p.data.y >= 80 && p.data.y <= 82));
  assert(!a.packets.some(p => p.data?.entityId === b.id && !['player_info','player_info_remove','entity_destroy'].includes(p.name)));
  console.log('PASS hidden player, ordinary zombie and dropped item not sent');
  await command('setblock 7 81 5 diamond_block'); await command('setblock 7 81 5 gold_block'); await sleep(500);
  assert(!a.states.has('7,81,5'));
  console.log('PASS hidden latest block updates withheld');
  await command('fill 1 85 5 7 85 5 gold_block'); await sleep(500);
  assert.equal(a.at(2,85,5),data.blocksByName.gold_block.defaultState);
  assert(!a.states.has('7,85,5'));
  console.log('PASS mixed batch sends visible changes and withholds wall-hidden changes');
  await command('setblock 9 81 -3 oak_sign[rotation=1]'); await sleep(500);
  assert(!a.packets.some(p => p.name === 'tile_entity_data' && p.data.location.x === 9 && p.data.location.y === 81));
  console.log('PASS subsequent hidden tile NBT withheld despite real NBT in first chunk');
  await command('fill 4 80 -16 4 90 16 air');
  await waitFor(() => a.present.has(b.id), 'player reveal');
  await waitFor(() => a.packets.some(p => p.name === 'spawn_entity' && p.data.x === 7.5 && p.data.z === 2.5), 'dropped item reveal');
  await waitFor(() => a.packets.some(p => p.name === 'spawn_entity' && p.data.x === 7.5 && p.data.z === .5), 'zombie reveal');
  await waitFor(() => a.at(7,81,5) === data.blocksByName.gold_block.defaultState, 'latest block reveal');
  console.log('PASS entities and latest block state restored after exposure');
  await waitFor(()=>b.present.has(a.id),'reverse player reveal');
  for(let cycle=0;cycle<3;cycle++){
    await command('fill 4 80 -16 4 90 16 stone');
    await waitFor(()=>!a.present.has(b.id)&&!b.present.has(a.id),'bidirectional hide '+cycle);
    await command('fill 4 80 -16 4 90 16 air');
    await waitFor(()=>a.present.has(b.id)&&b.present.has(a.id),'bidirectional restore '+cycle);
  }
  console.log('PASS repeated bidirectional entity hide/restore (3 cycles)');
  await command('setblock 8 81 3 air');
  await waitFor(() => a.at(9,81,3) === data.blocksByName.diamond_ore.defaultState, 'initial ore recovery');
  await command('setblock 8 81 -3 air');
  await waitFor(() => a.packets.some(p => p.name === 'tile_entity_data' && p.data.location.x === 9 && p.data.location.y === 81), 'initial sign NBT recovery');
  console.log('PASS real initial ore retained and subsequent tile update recovered');
  await command('fill 4 80 -16 4 90 16 stone');
  await waitFor(() => !a.present.has(b.id), 'player hidden again');
  a.states.clear(); await command('setblock 7 81 5 emerald_block'); await sleep(500);
  assert(!a.states.has('7,81,5'));
  console.log('PASS previously visible terrain stops receiving hidden updates');
  const before = a.mapCounts.get('0,0');
  await command('tp PrivacyViewer 160.5 80 0.5'); await waitFor(()=>a.loaded.has('10,0')&&!a.loaded.has('0,0'),'far chunk loaded and home unloaded');
  await command('tp PrivacyViewer 1.5 80 0.5');
  await waitFor(()=>a.mapCounts.get('0,0')>before,'new real chunk on return');await sleep(1000);
  assert.equal(a.at(7,81,5),data.blocksByName.emerald_block.defaultState);
  console.log('PASS whole chunk reload sends latest real hidden terrain without placeholders');
  assert(!a.kicked && !b.kicked);
  await command('antiesp status');
  console.log('ALL PRIVACY PROTOCOL CHECKS PASSED');
}
main().catch(e => { console.error(e); for(const c of clients)console.error('SPAWN-DIAGNOSTIC',c.username,c.packets.filter(p=>p.name==='spawn_entity').map(p=>({id:p.data.entityId,x:p.data.x,y:p.data.y,z:p.data.z})));process.exitCode = 1; }).finally(async () => {
  clients.forEach(c => c.end()); await sleep(500);
});
