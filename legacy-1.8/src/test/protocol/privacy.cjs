// Run only against the disposable localhost Spigot 1.8.8 server.
const mc=require('minecraft-protocol'), Chunk=require('prismarine-chunk')('1.8.8');
const {Vec3}=require('vec3'), assert=require('node:assert/strict');
const clients=[], sleep=ms=>new Promise(r=>setTimeout(r,ms));
const bridge='http://127.0.0.1:25588';
async function cmd(body){assert((await fetch(bridge+'/command',{method:'POST',body})).ok);await sleep(250);}
async function wait(check,label,timeout=45000){const end=Date.now()+timeout;while(Date.now()<end){if(await check())return;await sleep(50);}throw Error('Timeout: '+label);}
function bot(username){
 const c=mc.createClient({host:'127.0.0.1',port:25587,username,auth:'offline',version:'1.8.8'});clients.push(c);
 c.chunks=new Map();c.initial=new Map();c.present=new Set();c.packets=[];c.counts=new Map();
 c.on('error',e=>{console.error(username,e);c.failed=true;});c.on('kick_disconnect',p=>{console.error(username,p);c.failed=true;});
 c.on('login',p=>{c.id=p.entityId;c.write('settings',{locale:'en_US',viewDistance:2,chatFlags:0,chatColors:true,skinParts:127});});
 c.on('position',p=>c.write('position_look',{x:p.x,y:p.y,z:p.z,yaw:p.yaw,pitch:p.pitch,onGround:true}));
 function receiveColumn(p,sky=true){const k=`${p.x},${p.z}`;if(p.groundUp&&p.bitMap===0){c.chunks.delete(k);return;}let chunk=c.chunks.get(k);if(p.groundUp||!chunk)chunk=new Chunk();chunk.load(p.chunkData,p.bitMap,sky,p.groundUp);c.chunks.set(k,chunk);if(p.groundUp){const first=new Chunk();first.load(p.chunkData,p.bitMap,sky,true);c.initial.set(k,first);c.counts.set(k,(c.counts.get(k)||0)+1);}}
 c.on('map_chunk',receiveColumn);
 c.on('map_chunk_bulk',p=>{let offset=0;for(const meta of p.meta){let count=0;for(let i=0;i<16;i++)if(meta.bitMap&(1<<i))count++;const size=count*(8192+2048+(p.skyLightSent?2048:0))+256;receiveColumn({...meta,groundUp:true,chunkData:p.data.subarray(offset,offset+size)},p.skyLightSent);offset+=size;}assert.equal(offset,p.data.length);});
 c.on('block_change',p=>c.chunks.get(`${p.location.x>>4},${p.location.z>>4}`)?.setBlockStateId(new Vec3(p.location.x&15,p.location.y,p.location.z&15),p.type));
 c.on('multi_block_change',p=>{for(const r of p.records)c.chunks.get(`${p.chunkX},${p.chunkZ}`)?.setBlockStateId(new Vec3(r.horizontalPos>>4,r.y,r.horizontalPos&15),r.blockId);});

 for(const event of ['named_entity_spawn','spawn_entity','spawn_entity_living','spawn_entity_experience_orb','spawn_entity_painting'])c.on(event,p=>c.present.add(p.entityId));
 c.on('entity_destroy',p=>p.entityIds.forEach(id=>c.present.delete(id)));
 c.on('packet',(p,m)=>{if(m.state==='play'&&!['map_chunk','keep_alive'].includes(m.name)){c.packets.push({name:m.name,data:p});if(c.packets.length>10000)c.packets.splice(0,5000);}});
 c.at=(x,y,z)=>c.chunks.get(`${x>>4},${z>>4}`)?.getBlockStateId(new Vec3(x&15,y,z&15));return c;
}
async function main(){
 await wait(()=>fetch(bridge+'/ready').then(r=>r.ok).catch(()=>false),'startup',120000);
 await cmd('gamerule doMobSpawning false');await cmd('kill @e[type=!Player]');
 await cmd('fill -16 79 -16 32 79 16 stone');await cmd('fill -16 80 -16 32 90 16 air');
 await cmd('fill 4 80 -16 4 90 16 stone');await cmd('fill 8 80 2 10 82 4 stone');await cmd('setblock 9 81 3 diamond_ore');
 await cmd('fill 8 80 6 10 82 8 stone');await cmd('setblock 9 81 7 air');
 await cmd('fill 8 80 -4 10 82 -2 stone');await cmd('setblock 9 81 -3 standing_sign');await cmd('setblock 1 81 28 air');await cmd('setblock 1 81 44 gold_block');await cmd('setworldspawn 1 80 0');
 const a=bot('LegacyViewer'),b=bot('LegacyTarget');await wait(()=>a.id!==undefined&&b.id!==undefined,'logins');
 await cmd('gamemode 1 LegacyViewer');await cmd('gamemode 1 LegacyTarget');await cmd('tp LegacyViewer 1.5 80 0.5');await cmd('tp LegacyTarget 7.5 80 0.5');
 await wait(()=>a.initial.has('0,0'),'initial chunk');await sleep(1000);
 await wait(()=>a.initial.has('0,2'),'distant initial chunk');
 assert.equal(a.initial.get('0,2').getBlockStateId(new Vec3(1,81,12)),41<<4);
 assert.equal(a.initial.get('0,2').getBlockStateId(new Vec3(2,82,12)),0);
 console.log('PASS visible block and air 44 blocks away (no 24/32 cutoff) correct in FIRST chunk, without moving');
 assert.equal(a.initial.get('0,0').getBlockStateId(new Vec3(9,81,3)),56<<4);assert.equal(a.at(9,81,3),56<<4);assert.equal(a.at(9,81,7),0);
 assert(!a.packets.some(p=>p.name==='update_sign'&&p.data.location?.x===9&&p.data.location?.y===81));assert(a.packets.some(p=>p.name==='map_chunk_bulk'));
 console.log('PASS real initial ore, enclosed air and bulk packets preserved without placeholders; separate hidden sign packet withheld');
 a.packets=[];await cmd('summon Zombie 7.5 80 0.5 {NoAI:1b,Silent:1b,PersistenceRequired:1b}');await cmd('summon Item 7.5 81 2.5 {Item:{id:"minecraft:diamond",Count:1b},PickupDelay:32767}');await sleep(500);
 assert(!a.present.has(b.id));assert(!a.packets.some(p=>['spawn_entity','spawn_entity_living'].includes(p.name)&&p.data.x===240));
 console.log('PASS wall-hidden player, zombie and item not sent');
 await cmd('setblock 7 81 5 diamond_block');await cmd('setblock 7 81 5 gold_block');await sleep(500);assert.notEqual(a.at(7,81,5),41<<4);console.log('PASS hidden latest updates withheld');
 await cmd('fill 1 85 5 7 85 5 gold_block');await sleep(500);assert.equal(a.at(2,85,5),41<<4);assert.notEqual(a.at(7,85,5),41<<4);console.log('PASS mixed batch sends visible changes and withholds hidden changes');
 await cmd('fill 4 80 -16 4 90 16 air');await wait(()=>a.present.has(b.id),'player restored');
 await wait(()=>a.packets.some(p=>p.name==='spawn_entity_living'&&p.data.x===240),'zombie restored');await wait(()=>a.packets.some(p=>p.name==='spawn_entity'&&p.data.x===240),'item restored');await wait(()=>a.at(7,81,5)===(41<<4),'gold restored');
 console.log('PASS entities and latest block restored');
 await wait(()=>b.present.has(a.id),'reverse player restored');
 for(let cycle=0;cycle<3;cycle++){await cmd('fill 4 80 -16 4 90 16 stone');await wait(()=>!a.present.has(b.id)&&!b.present.has(a.id),'both players hidden '+cycle);await cmd('fill 4 80 -16 4 90 16 air');await wait(()=>a.present.has(b.id)&&b.present.has(a.id),'both players restored '+cycle);}
 console.log('PASS repeated bidirectional entity hide/restore (3 cycles)');
 await cmd('setblock 8 81 3 air');await wait(()=>a.at(9,81,3)===(56<<4),'ore restored');await cmd('setblock 8 81 -3 air');await wait(()=>a.packets.some(p=>p.name==='update_sign'&&p.data.location?.x===9&&p.data.location?.y===81),'sign restored');console.log('PASS initial ore and sign recovered');
 await cmd('fill 4 80 -16 4 90 16 stone');await wait(()=>!a.present.has(b.id),'hidden again');await cmd('setblock 7 81 5 emerald_block');await sleep(800);assert.notEqual(a.at(7,81,5),133<<4);console.log('PASS previously visible terrain stops receiving hidden updates');
 const before=a.counts.get('0,0');await cmd('tp LegacyViewer 160.5 80 0.5');await wait(()=>a.chunks.has('10,0')&&!a.chunks.has('0,0'),'far chunks loaded and home unloaded');await cmd('tp LegacyViewer 1.5 80 0.5');await wait(()=>a.counts.get('0,0')>before,'full reload');assert.equal(a.at(7,81,5),133<<4);assert(!a.failed&&!b.failed);console.log('PASS full reload sends latest real hidden terrain without placeholders');
 console.log('ALL LEGACY PRIVACY CHECKS PASSED');
}
main().catch(async e=>{console.error(e);process.exitCode=1;}).finally(async()=>{clients.forEach(c=>c.end());await sleep(500);});
