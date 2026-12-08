/** 专用 CONNECT 出口。只转发 TCP/TLS，不解密 TLS，无法限制加密内的路径或 SNI。 */
import http from 'node:http';
import net from 'node:net';
import { lookup } from 'node:dns/promises';
import { Transform, pipeline } from 'node:stream';
import { readFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';
import path from 'node:path';

export const BASE_HOSTS = Object.freeze(['qyapi.weixin.qq.com', 'api.weixin.qq.com']);
export const MANAGEMENT_HOST = 'checkip.amazonaws.com';
export const DEFAULTS = Object.freeze({
  listenHost: '10.126.126.1', listenPort: 18443, allowedSource: '10.126.126.3',
  additionalDownloadHosts: [], enableManagementEcho: false,
  maxConnections: 8, maxRequestsPerMinute: 60, maxHeaderBytes: 8192,
  headerTimeoutMs: 5000, dnsTimeoutMs: 3000, connectTimeoutMs: 5000,
  idleTimeoutMs: 30000, tunnelTimeoutMs: 180000,
  maxBytesPerTunnel: 256 * 1024 * 1024, bytesPerSecondPerTunnel: 8 * 1024 * 1024,
});

const hostname = value => typeof value === 'string' && value.length <= 253 && value === value.toLowerCase()
  && !net.isIP(value) && value.includes('.') && value.split('.').every(label => /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(label));
export function validateConfig(raw) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) throw new Error('出口配置必须为 JSON 对象');
  if (Object.keys(raw).some(key => !Object.hasOwn(DEFAULTS, key))) throw new Error('出口配置存在未知字段');
  const config = { ...DEFAULTS, ...raw };
  if (config.listenHost !== '10.126.126.1' || config.allowedSource !== '10.126.126.3') throw new Error('必须监听专用 EasyTier 地址并仅接受指定工作站');
  if (!Array.isArray(config.additionalDownloadHosts) || config.additionalDownloadHosts.length > 16
      || new Set(config.additionalDownloadHosts).size !== config.additionalDownloadHosts.length
      || config.additionalDownloadHosts.some(host => !hostname(host) || host === MANAGEMENT_HOST || BASE_HOSTS.includes(host))) throw new Error('下载域名必须为最多16个显式精确DNS主机');
  if (typeof config.enableManagementEcho !== 'boolean') throw new Error('管理探测开关必须为布尔值');
  const bounds = {
    listenPort: [1024, 65535], maxConnections: [1, 32], maxRequestsPerMinute: [1, 600], maxHeaderBytes: [1024, 16384],
    headerTimeoutMs: [1000, 10000], dnsTimeoutMs: [500, 10000], connectTimeoutMs: [1000, 15000],
    idleTimeoutMs: [1000, 60000], tunnelTimeoutMs: [1000, 300000],
    maxBytesPerTunnel: [1048576, 536870912], bytesPerSecondPerTunnel: [65536, 16777216],
  };
  for (const [key, [minimum, maximum]] of Object.entries(bounds)) {
    if (!Number.isSafeInteger(config[key]) || config[key] < minimum || config[key] > maximum) throw new Error('出口数值配置不在允许范围内');
  }
  return config;
}

export const normalizeSource = address => address?.startsWith('::ffff:') ? address.slice(7) : address;

export function publicAddress(address) {
  const family = net.isIP(address);
  if (family === 4) {
    const n = address.split('.').reduce((value, item) => value * 256 + Number(item), 0);
    const ranges = [
      ['0.0.0.0', 8], ['10.0.0.0', 8], ['100.64.0.0', 10], ['127.0.0.0', 8], ['169.254.0.0', 16],
      ['172.16.0.0', 12], ['192.0.0.0', 24], ['192.0.2.0', 24], ['192.88.99.0', 24], ['192.168.0.0', 16],
      ['192.31.196.0', 24], ['192.52.193.0', 24], ['192.175.48.0', 24],
      ['198.18.0.0', 15], ['198.51.100.0', 24], ['203.0.113.0', 24], ['224.0.0.0', 3],
    ];
    return !ranges.some(([base, bits]) => {
      const first = base.split('.').reduce((value, item) => value * 256 + Number(item), 0);
      return Math.floor(n / 2 ** (32 - bits)) === Math.floor(first / 2 ** (32 - bits));
    });
  }
  if (family === 6) {
    const value = address.toLowerCase();
    // 仅允许当前全球单播2000::/3；拒绝隧道、文档、基准、ORCHID等特殊用途。
    if (!/^[23][0-9a-f]{3}:/.test(value) || value.includes('.')) return false;
    const parts = value.split(':');
    const first = parseInt(parts[0], 16); const second = parseInt(parts[1] || '0', 16);
    if (first === 0x2002 || first === 0x3ffe || (first === 0x2001 && (second <= 0x1ff || second === 0xdb8))
        || (first === 0x2620 && second === 0x4f && parseInt(parts[2] || '0', 16) === 0x8000)
        || (first === 0x3fff && second <= 0xfff)) return false;
    return true;
  }
  return false;
}

export function parseTarget(authority, allowedHosts) {
  const match = /^([a-z0-9.-]+):443$/.exec(authority || '');
  if (!match || !hostname(match[1]) || !allowedHosts.has(match[1])) throw new Error('TARGET_DENIED');
  return match[1];
}

export function validateHeaders(request, target) {
  const allowed = new Set(['host', 'user-agent', 'proxy-connection', 'connection']);
  if (Object.keys(request.headers).some(key => !allowed.has(key))) throw new Error('HEADERS_DENIED');
  const hostHeaders = request.rawHeaders.filter((_, index) => index % 2 === 0).filter(name => name.toLowerCase() === 'host');
  // Node 内置代理会省略 Host 的默认 HTTPS 端口；CONNECT authority 仍由 parseTarget 严格限定为 target:443。
  if (hostHeaders.length !== 1 || (request.headers.host !== target && request.headers.host !== `${target}:443`)) throw new Error('HEADERS_DENIED');
}

export class Budget {
  constructor(maximum) { this.maximum = maximum; this.bytes = 0; this.available = performance.now(); }
  add(count) { this.bytes += count; if (this.bytes > this.maximum) throw new Error('BYTE_LIMIT'); }
  reserve(count, rate) {
    this.add(count);
    const now = performance.now();
    // 两个方向共用时隙；空闲不积攒突发额度，双向总速率受同一个配额限制。
    this.available = Math.max(now, this.available) + count / rate * 1000;
    return Math.max(0, Math.ceil(this.available - now));
  }
}

export class TunnelMeter extends Transform {
  constructor(budget, bytesPerSecond) {
    super({ highWaterMark: 32768 }); this.budget = budget; this.rate = bytesPerSecond; this.timer = null;
  }
  _transform(chunk, encoding, callback) {
    let wait;
    try { wait = this.budget.reserve(chunk.length, this.rate); } catch (error) { callback(error); return; }
    if (wait > 0) this.timer = setTimeout(() => { this.timer = null; callback(null, chunk); }, wait);
    else callback(null, chunk);
  }
  _destroy(error, callback) { if (this.timer) clearTimeout(this.timer); callback(error); }
}

const bounded = (promise, duration, code) => new Promise((resolve, reject) => {
  const timer = setTimeout(() => reject(new Error(code)), duration);
  promise.then(value => { clearTimeout(timer); resolve(value); }, error => { clearTimeout(timer); reject(error); });
});

export async function resolvePublicHost(host, resolver, timeoutMs) {
  const records = await bounded(resolver(host, { all: true, verbatim: true }), timeoutMs, 'DNS_TIMEOUT');
  if (!Array.isArray(records) || records.length === 0 || records.length > 32 || records.some(record => !publicAddress(record.address) || net.isIP(record.address) !== record.family)) throw new Error('DNS_ADDRESS_DENIED');
  // 连接数值IP，不将hostname交给第二次DNS解析，阻止解析与连接之间的DNS rebinding。
  return records.find(record => record.family === 4) || records[0];
}

/** deps 只用于本地故障注入测试；CLI 不允许变更来源或注入连接函数。 */
export function createProxy(config, deps = {}) {
  const resolver = deps.resolve || lookup;
  const connector = deps.connect || (options => net.connect(options));
  const audit = deps.audit || (event => console.log(JSON.stringify({ time: new Date().toISOString(), ...event })));
  const allowedHosts = new Set([...BASE_HOSTS, ...config.additionalDownloadHosts, ...(config.enableManagementEcho ? [MANAGEMENT_HOST] : [])]);
  const sockets = new Set();
  const headerTimers = new WeakMap();
  let active = 0; let period = Date.now(); let requests = 0;
  const server = http.createServer({ maxHeaderSize: config.maxHeaderBytes, headersTimeout: config.headerTimeoutMs, requestTimeout: config.headerTimeoutMs }, (request, response) => {
    clearTimeout(headerTimers.get(request.socket));
    response.writeHead(405, { Connection: 'close', 'Content-Length': '0' }); response.end();
  });
  server.maxConnections = config.maxConnections + 1;
  server.keepAliveTimeout = 1000;
  server.on('connection', socket => {
    sockets.add(socket); socket.on('error', () => {}); socket.once('close', () => { sockets.delete(socket); clearTimeout(headerTimers.get(socket)); });
    // 不信任Forwarded/X-Forwarded-For，来源只能取实际TCP连接。
    if (normalizeSource(socket.remoteAddress) !== config.allowedSource) { audit({ outcome: 'SOURCE_DENIED' }); socket.destroy(); return; }
    headerTimers.set(socket, setTimeout(() => { audit({ outcome: 'HEADER_TIMEOUT' }); socket.destroy(); }, config.headerTimeoutMs));
    socket.setTimeout(config.headerTimeoutMs, () => socket.destroy());
  });
  server.on('clientError', (_error, socket) => { audit({ outcome: 'MALFORMED_HTTP' }); socket.destroy(); });
  server.on('connect', async (request, client, head) => {
    clearTimeout(headerTimers.get(client));
    let remote; let admitted = false; let closed = false; let established = false; let idleTimer; let lifetime;
    const budget = new Budget(config.maxBytesPerTunnel);
    const meters = [];
    const finish = (outcome, status = 502) => {
      if (closed) return; closed = true;
      clearTimeout(idleTimer); clearTimeout(lifetime);
      if (admitted) active--;
      remote?.destroy(); meters.forEach(meter => meter.destroy());
      audit({ outcome, bytes: budget.bytes });
      if (!established && !client.destroyed && client.writable) client.end(`HTTP/1.1 ${status} Rejected\r\nConnection: close\r\nContent-Length: 0\r\n\r\n`);
      else client.destroy();
    };
    const touch = () => { clearTimeout(idleTimer); idleTimer = setTimeout(() => finish('IDLE_TIMEOUT', 504), config.idleTimeoutMs); };
    client.on('error', () => finish('CLIENT_ERROR'));
    client.once('close', () => finish('CLOSED'));
    client.pause(); client.setTimeout(0);
    try {
      if (normalizeSource(client.remoteAddress) !== config.allowedSource) { finish('SOURCE_DENIED', 403); return; }
      if (Date.now() - period >= 60000) { period = Date.now(); requests = 0; }
      if (++requests > config.maxRequestsPerMinute) { finish('REQUEST_LIMIT', 429); return; }
      if (active >= config.maxConnections) { finish('CONNECTION_LIMIT', 429); return; }
      const target = parseTarget(request.url, allowedHosts);
      validateHeaders(request, target);
      if (head.length !== 0) { finish('EARLY_DATA_DENIED', 400); return; }
      active++; admitted = true;
      lifetime = setTimeout(() => finish('TUNNEL_TIMEOUT', 504), config.tunnelTimeoutMs);
      const address = await resolvePublicHost(target, resolver, config.dnsTimeoutMs);
      if (closed) return;
      remote = connector({ host: address.address, port: 443, family: address.family });
      remote.on('error', () => finish('CONNECT_ERROR'));
      remote.once('close', () => finish('CLOSED'));
      await bounded(new Promise((resolve, reject) => { remote.once('connect', resolve); remote.once('error', reject); }), config.connectTimeoutMs, 'CONNECT_TIMEOUT');
      if (closed) { remote.destroy(); return; }
      established = true;
      client.write('HTTP/1.1 200 Connection Established\r\n\r\n');
      touch(); remote.on('data', touch); client.on('data', touch);
      const outgoing = new TunnelMeter(budget, config.bytesPerSecondPerTunnel);
      const incoming = new TunnelMeter(budget, config.bytesPerSecondPerTunnel);
      meters.push(outgoing, incoming);
      // 在pipeline销毁socket之前记录配额根因，避免被派生的socket错误覆盖。
      meters.forEach(meter => meter.once('error', error => finish(error.message === 'BYTE_LIMIT' ? 'BYTE_LIMIT' : 'STREAM_ERROR')));
      const complete = error => { if (error) finish(error.message === 'BYTE_LIMIT' ? 'BYTE_LIMIT' : 'STREAM_ERROR'); };
      pipeline(client, outgoing, remote, complete);
      pipeline(remote, incoming, client, complete);
      client.resume();
    } catch (error) {
      const codes = new Set(['TARGET_DENIED', 'HEADERS_DENIED', 'DNS_ADDRESS_DENIED', 'DNS_TIMEOUT', 'CONNECT_TIMEOUT']);
      const code = typeof error?.message === 'string' ? error.message : '';
      finish(codes.has(code) ? code : 'UPSTREAM_UNAVAILABLE', code.endsWith('TIMEOUT') ? 504 : 403);
    }
  });
  return { server, close: async () => { sockets.forEach(socket => socket.destroy()); await new Promise(resolve => server.close(resolve)); }, active: () => active };
}

export async function main(argv = process.argv.slice(2)) {
  if (argv.length !== 2 || argv[0] !== '--config') throw new Error('用法：node connect-proxy.mjs --config 专用配置.json');
  const config = validateConfig(JSON.parse(await readFile(argv[1], 'utf8')));
  const proxy = createProxy(config);
  proxy.server.on('error', () => { console.error('专用出口监听失败；未改用其他地址'); process.exitCode = 1; });
  proxy.server.listen(config.listenPort, config.listenHost, () => console.log(JSON.stringify({ outcome: 'LISTENING', scope: 'HOST_CONNECT_ONLY', real_fixed_egress: 'NOT_VERIFIED' })));
  const stop = () => { void proxy.close().then(() => { process.exitCode = 0; }); };
  process.once('SIGTERM', stop); process.once('SIGINT', stop);
}

if (process.argv[1] && pathToFileURL(path.resolve(process.argv[1])).href === import.meta.url) {
  try { await main(); } catch { console.error('专用出口配置无效；服务未启动'); process.exitCode = 1; }
}
