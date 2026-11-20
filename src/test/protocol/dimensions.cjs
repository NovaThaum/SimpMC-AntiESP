// Run only against the disposable localhost Paper 1.21.11 server.
const mc=require('minecraft-protocol'),assert=require('node:assert/strict');
const Chunk=require('prismarine-chunk')('1.21.11');
const bridge=process.env.PRIVACY_BRIDGE||'http://127.0.0.1:25588';
const probeName='DimProbe'+Date.now().toString(36).slice(-6);
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
async function wait(check,label){const end=Date.now()+60000;while(Date.now()<end){if(check())return;await sleep(50);}throw Error('Timeout: '+label);}
async function cmd(body){assert((await fetch(bridge+'/command',{method:'POST',body:body.replaceAll('DimensionProbe',probeName)})).ok);await sleep(200);}
const c=mc.createClient({host:'127.0.0.1',port:Number(process.env.PRIVACY_PORT||25587),username:probeName,auth:'offline',version:'1.21.11'});
let login=false,changes=0,chunks=0,world='minecraft:overworld',worldChunks=0,kicked=false,errors=[];
c.on('error',e=>errors.push(e.message));c.on('kick_disconnect',p=>{kicked=true;console.error('KICK',p);});
c.on('login',()=>login=true);
c.on('position',p=>{c.write('teleport_confirm',{teleportId:p.teleportId});c.write('position',{x:p.x,y:p.y,z:p.z,flags:{onGround:true,hasHorizontalCollision:false}});});
c.on('chunk_batch_finished',()=>c.write('chunk_batch_received',{chunksPerTick:4}));
c.on('map_chunk',p=>{try{const nether=world==='minecraft:the_nether';const column=new Chunk({minY:nether?0:-64,worldHeight:nether?256:384});column.load(p.chunkData);chunks++;worldChunks++;}catch(e){errors.push(e.message);}});
c.on('respawn',p=>{changes++;world=p.worldState.name;worldChunks=0;});
(async()=>{
 await wait(()=>login&&chunks>0,'login and first chunks');
 await cmd('gamemode creative DimensionProbe');
 for(let cycle=0;cycle<2;cycle++){
   let previous=changes;
   await cmd('execute in minecraft:the_nether run tp DimensionProbe 1.5 80 0.5');
   await wait(()=>changes>previous&&world==='minecraft:the_nether'&&worldChunks>0,'nether chunks '+cycle);
   previous=changes;
   await cmd('execute in minecraft:overworld run tp DimensionProbe 1.5 80 0.5');
   await wait(()=>changes>previous&&world==='minecraft:overworld'&&worldChunks>0,'overworld chunks '+cycle);
 }
 await sleep(1500);assert(!kicked);assert.deepEqual(errors,[]);
 console.log('PASS two overworld/nether round trips: dimension respawns and protected chunks received without disconnect or codec errors');
})().catch(e=>{console.error(e);process.exitCode=1;}).finally(async()=>{c.end();await sleep(500);});
