/** 专用管理回显：只有固定目标，无任意URL参数；默认不发网络请求。 */
import net from 'node:net';
import tls from 'node:tls';
import https from 'node:https';
import { createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';
import path from 'node:path';
import { MANAGEMENT_HOST } from '../../infra/egress/connect-proxy.mjs';

export function parseArgs(argv) {
  const options = { execute: false };
  for (let index = 0; index < argv.length; index++) {
    if (argv[index] === '--execute' && !options.execute) options.execute = true;
    else if (argv[index] === '--expected-ip' && !options.expectedIp && net.isIP(argv[index + 1] || '')) options.expectedIp = argv[++index];
    else throw new Error('只支持 --execute 与 --expected-ip 合法IP');
  }
  return options;
}

export function configuration(env) {
  if (!env.P0_EGRESS_PROXY_HOST && !env.P0_EGRESS_PROXY_PORT) return null;
  if (env.P0_EGRESS_PROXY_HOST !== '10.126.126.1' || env.P0_EGRESS_PROXY_PORT !== '18443') throw new Error('探测只接受专用EasyTier出口10.126.126.1:18443');
  return { host: '10.126.126.1', port: 18443 };
}

export function connectTunnel(proxy, track) {
  return new Promise((resolve, reject) => {
    const socket = net.connect(proxy); track(socket);
    let response = Buffer.alloc(0);
    const timer = setTimeout(() => { socket.destroy(); reject(new Error('PROXY_TIMEOUT')); }, 5000);
    const fail = () => { clearTimeout(timer); socket.destroy(); reject(new Error('PROXY_FAILED')); };
    socket.once('error', fail);
    socket.once('close', fail);
    socket.once('connect', () => socket.write(`CONNECT ${MANAGEMENT_HOST}:443 HTTP/1.1\r\nHost: ${MANAGEMENT_HOST}:443\r\nConnection: close\r\n\r\n`));
    const receive = chunk => {
      response = Buffer.concat([response, chunk]);
      if (response.length > 8192) { fail(); return; }
      const boundary = response.indexOf('\r\n\r\n');
      if (boundary < 0) return;
      if (!/^HTTP\/1\.[01] 200(?: |\r\n)/.test(response.toString('ascii')) || response.length !== boundary + 4) { fail(); return; }
      clearTimeout(timer); socket.removeListener('data', receive); socket.removeListener('error', fail); socket.removeListener('close', fail); socket.pause();
      resolve(socket);
    };
    socket.on('data', receive);
  });
}

async function echo(proxy) {
  const sockets = new Set(); const track = socket => { sockets.add(socket); socket.on('error', () => {}); socket.once('close', () => sockets.delete(socket)); };
  const agent = new https.Agent({ keepAlive: false, maxSockets: 1 });
  agent.createConnection = (_options, callback) => {
    void connectTunnel(proxy, track).then(socket => {
      const secure = tls.connect({ socket, servername: MANAGEMENT_HOST, rejectUnauthorized: true, ALPNProtocols: ['http/1.1'], minVersion: 'TLSv1.2' }); track(secure);
      let done = false;
      const finish = (error, connection) => { if (done) return; done = true; clearTimeout(timer); callback(error, connection); };
      const timer = setTimeout(() => { secure.destroy(); finish(new Error('TLS_TIMEOUT')); }, 5000);
      secure.once('error', () => finish(new Error('TLS_FAILED')));
      secure.once('secureConnect', () => finish(null, secure));
    }, () => callback(new Error('PROXY_FAILED')));
  };
  try {
    return await new Promise((resolve, reject) => {
      const request = https.request({ hostname: MANAGEMENT_HOST, port: 443, path: '/', method: 'GET', agent, maxHeaderSize: 4096,
        headers: { Accept: 'text/plain', Connection: 'close' } }, response => {
        if (response.statusCode !== 200) { response.destroy(); reject(new Error('ECHO_HTTP_FAILED')); return; }
        let content = Buffer.alloc(0);
        response.on('data', chunk => {
          if (content.length + chunk.length > 128) { response.destroy(); reject(new Error('ECHO_TOO_LARGE')); return; }
          content = Buffer.concat([content, chunk]);
        });
        response.once('error', () => reject(new Error('ECHO_FAILED')));
        response.once('end', () => {
          const value = content.toString('utf8').trim();
          net.isIP(value) ? resolve(value) : reject(new Error('ECHO_INVALID'));
        });
      });
      const timer = setTimeout(() => { request.destroy(); reject(new Error('ECHO_TIMEOUT')); }, 15000);
      request.once('close', () => clearTimeout(timer)); request.once('error', () => { clearTimeout(timer); reject(new Error('ECHO_FAILED')); }); request.end();
    });
  } finally { agent.destroy(); sockets.forEach(socket => socket.destroy()); }
}

export async function probe(options = {}, env = process.env) {
  let proxy;
  try { proxy = configuration(env); } catch { return { status: 'BLOCKED', reason: '专用代理配置无效；未发起网络连接' }; }
  if (!proxy) return { status: 'BLOCKED', reason: '缺少专用出口配置；未发起网络连接' };
  if (!options.execute) return { status: 'DRY_RUN', reason: '专用配置有效；显式 --execute 才进行管理回显，服务器须临时开启固定管理目标' };
  if (options.expectedIp && !net.isIP(options.expectedIp)) return { status: 'BLOCKED', reason: 'expected-ip无效；未发起网络连接' };
  try {
    const address = await echo(proxy);
    return { status: 'OBSERVED_ONCE_FIXEDNESS_UNPROVEN', observed_ip_fingerprint: createHash('sha256').update(address).digest('hex').slice(0, 16),
      expected_matched: options.expectedIp ? address === options.expectedIp : null,
      note: '仅一次经专用代理的TLS回显；仍须ECS固定公网IP配置证据、受控腾讯API调用及重连多次验收。' };
  } catch { return { status: 'FAILED', reason: '专用代理、管理白名单、TLS或回显失败；无直连回退，原始异常未输出' }; }
}

export async function main(argv = process.argv.slice(2)) {
  const result = await probe(parseArgs(argv));
  console.log(JSON.stringify({ checked_at: new Date().toISOString(), ...result }, null, 2));
  if (['FAILED', 'BLOCKED'].includes(result.status) || result.expected_matched === false) process.exitCode = 1;
}

if (process.argv[1] && pathToFileURL(path.resolve(process.argv[1])).href === import.meta.url) {
  try { await main(); } catch { console.error('出口管理探测参数无效；未输出原始异常'); process.exitCode = 1; }
}
