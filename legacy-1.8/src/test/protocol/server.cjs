// Local command bridge for the disposable server used by privacy.cjs.
const { spawn } = require('node:child_process');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const cwd = path.resolve(process.argv[2] || 'target/legacy-server');
const java = process.env.JAVA_HOME
  ? path.join(process.env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'java.exe' : 'java') : 'java';
const log = fs.createWriteStream(path.join(cwd, 'console.log'));
const child = spawn(java, ['-Xms256M', '-Xmx768M', '-jar', 'paper.jar', '--nojline'], {
  cwd, windowsHide: true, stdio: ['pipe', 'pipe', 'pipe']
});
child.stdout.pipe(log); child.stderr.pipe(log);
let ready = false;
child.stdout.on('data', data => {
  if (data.toString().includes('For help, type')) { ready = true; console.log('READY privacy test server'); }
});
const server = http.createServer((req, res) => {
  if (req.method === 'GET' && req.url === '/ready') { res.writeHead(ready ? 200 : 503).end(); return; }
  if (req.method !== 'POST' || req.url !== '/command') { res.writeHead(404).end(); return; }
  if (!ready) { res.writeHead(503).end(); return; }
  let body = '';
  req.on('data', data => body += data);
  req.on('end', () => { child.stdin.write(body + '\n'); res.end('queued'); });
}).listen(Number(process.env.PRIVACY_BRIDGE_PORT || 25588), '127.0.0.1');
child.on('error', error => { console.error(error); server.close(); process.exitCode = 1; });
child.on('exit', code => { server.close(); log.end(); process.exitCode = code || 0; console.log('SERVER EXIT', code); });
process.on('SIGINT', () => child.stdin.write('stop\n'));
