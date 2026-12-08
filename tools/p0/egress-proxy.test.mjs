/** 全部连接只到本机测试端口；不访问腾讯、不读取凭证。 */
import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import net from 'node:net';
import { once } from 'node:events';
import { setTimeout as delay } from 'node:timers/promises';
import { BASE_HOSTS, MANAGEMENT_HOST, DEFAULTS, Budget, TunnelMeter, createProxy, normalizeSource, parseTarget, publicAddress, resolvePublicHost, validateConfig, validateHeaders } from '../../infra/egress/connect-proxy.mjs';

const target = 'qyapi.weixin.qq.com:443';
const request = (authority = target, headers = `Host: ${authority}\r\n`, tail = '') => `CONNECT ${authority} HTTP/1.1\r\n${headers}\r\n${tail}`;

async function setup(t, overrides = {}, dependencies = {}) {
  const backendSockets = new Set();
  const backend = net.createServer(socket => {
    backendSockets.add(socket); socket.on('error', () => {});
    socket.once('close', () => backendSockets.delete(socket));
    socket.pipe(socket);
  });
  backend.listen(0, '127.0.0.1'); await once(backend, 'listening');
  const events = []; const destinations = []; let resolutions = 0;
  const config = { ...DEFAULTS, listenHost: '127.0.0.1', listenPort: 0, allowedSource: '127.0.0.1',
    headerTimeoutMs: 250, dnsTimeoutMs: 150, connectTimeoutMs: 200, idleTimeoutMs: 800, tunnelTimeoutMs: 2000, ...overrides };
  // 程序化注入只用于本地测试；生产CLI必须通过固定监听/来源的validateConfig。
  const proxy = createProxy(config, {
    audit: event => events.push(event),
    resolve: async (...args) => { resolutions++; return dependencies.resolve ? dependencies.resolve(...args) : [{ address: '8.8.8.8', family: 4 }]; },
    connect: options => {
      destinations.push(options);
      return dependencies.connect ? dependencies.connect(options) : net.connect({ host: '127.0.0.1', port: backend.address().port });
    },
  });
  proxy.server.listen(0, '127.0.0.1'); await once(proxy.server, 'listening');
  t.after(async () => { await proxy.close(); backendSockets.forEach(socket => socket.destroy()); await new Promise(resolve => backend.close(resolve)); });
  return { proxy, events, destinations, resolutions: () => resolutions, port: proxy.server.address().port };
}

async function client(t, port, payload) {
  const socket = net.connect({ host: '127.0.0.1', port });
  socket.on('error', () => {}); let data = Buffer.alloc(0);
  let resolveHeader;
  const header = new Promise(resolve => { resolveHeader = resolve; });
  socket.on('data', chunk => {
    data = Buffer.concat([data, chunk]);
    const boundary = data.indexOf('\r\n\r\n');
    if (boundary >= 0) resolveHeader(data.subarray(0, boundary + 4).toString());
  });
  const closed = new Promise(resolve => socket.once('close', () => { resolveHeader(null); resolve(); }));
  t.after(() => socket.destroy());
  await once(socket, 'connect');
  if (payload) socket.write(payload);
  return { socket, header, closed, data: () => data };
}

const until = async predicate => {
  const deadline = performance.now() + 1500;
  while (!predicate()) { if (performance.now() > deadline) throw new Error('本地状态未在期限内出现'); await delay(10); }
};

test('生产配置固定EasyTier监听与来源，域名精确且资源限制有界', () => {
  assert.deepEqual(validateConfig({}), DEFAULTS);
  for (const invalid of [{ listenHost: '0.0.0.0' }, { allowedSource: '0.0.0.0' }, { arbitrary: true }, { maxConnections: 33 },
    { maxHeaderBytes: 100000 }, { tunnelTimeoutMs: 0 }, { enableManagementEcho: 'true' },
    { additionalDownloadHosts: ['*.weixin.qq.com'] }, { additionalDownloadHosts: ['127.0.0.1'] },
    { additionalDownloadHosts: ['download.example.com:443'] }, { additionalDownloadHosts: ['Down.example.com'] },
    { additionalDownloadHosts: [MANAGEMENT_HOST] }]) assert.throws(() => validateConfig(invalid));
  assert.equal(validateConfig({ additionalDownloadHosts: ['download.example.com'] }).additionalDownloadHosts[0], 'download.example.com');
  assert.equal(normalizeSource('::ffff:10.126.126.3'), '10.126.126.3');
});

test('拒绝私网、回环、链路本地、保留、文档和IPv6过渡地址', () => {
  for (const address of ['0.1.2.3', '10.1.2.3', '100.64.0.1', '127.1.2.3', '169.254.169.254', '172.16.0.1', '192.168.1.1',
    '192.0.0.9', '192.0.2.3', '192.88.99.1', '192.31.196.1', '192.52.193.1', '192.175.48.1', '198.18.1.1', '198.51.100.1', '203.0.113.1', '224.0.0.1', '255.255.255.255',
    '::', '::1', '::ffff:8.8.8.8', '64:ff9b::808:808', '100::1', 'fc00::1', 'fe80::1', 'ff02::1', '2001::1',
    '2001:2::1', '2001:db8::1', '2002:808:808::1', '2620:4f:8000::1', '3ffe::1', '3fff:fff::1', '5f00::1', 'bad']) {
    assert.equal(publicAddress(address), false, address);
  }
  for (const address of ['8.8.8.8', '1.1.1.1', '100.128.0.1', '172.32.0.1', '2001:4860:4860::8888', '2606:4700:4700::1111']) assert.equal(publicAddress(address), true, address);
});

test('CONNECT仅接受精确白名单主机的443，不接受路径、userinfo、IP或通配', () => {
  const allowed = new Set(BASE_HOSTS);
  assert.equal(parseTarget(target, allowed), 'qyapi.weixin.qq.com');
  for (const authority of ['api.weixin.qq.com:80', 'api.weixin.qq.com:0443', 'api.weixin.qq.com.:443', 'API.weixin.qq.com:443', 'api.weixin.qq.com:443/private',
    'api.weixin.qq.com:443?token=secret', 'user@api.weixin.qq.com:443', '127.0.0.1:443', '[::1]:443', 'evil.weixin.qq.com:443', `${MANAGEMENT_HOST}:443`]) assert.throws(() => parseTarget(authority, allowed));
});

test('源地址不匹配时在解析DNS前关闭，不信任转发头', async t => {
  const server = await setup(t, { allowedSource: '127.0.0.2' });
  const peer = await client(t, server.port, request(target, `Host: ${target}\r\nX-Forwarded-For: 10.126.126.3\r\n`));
  await peer.closed; assert.equal(server.resolutions(), 0); assert.equal(server.destinations.length, 0);
  assert.ok(server.events.some(event => event.outcome === 'SOURCE_DENIED'));
});

test('拒绝普通HTTP方法并关闭连接', async t => {
  const server = await setup(t);
  const peer = await client(t, server.port, 'GET https://api.weixin.qq.com/ HTTP/1.1\r\nHost: api.weixin.qq.com\r\n\r\n');
  assert.match(await peer.header, /^HTTP\/1.1 405 /); await peer.closed;
  assert.equal(server.resolutions(), 0);
});

test('拒绝未批准目标且审计日志不含URL、头或凭据', async t => {
  const server = await setup(t);
  const peer = await client(t, server.port, request('evil.invalid:443?token=NEVER_LOG_ME', 'Host: evil.invalid:443\r\nCookie: NEVER_LOG_ME\r\n'));
  assert.match(await peer.header, /^HTTP\/1.1 403 /); await peer.closed;
  assert.equal(server.resolutions(), 0);
  assert.equal(JSON.stringify(server.events).includes('NEVER_LOG_ME'), false);
  assert.deepEqual(Object.keys(server.events[0]).sort(), ['bytes', 'outcome']);
});

test('拒绝敏感头、重复Host、头体走私及CONNECT提前数据', async t => {
  const server = await setup(t);
  const cases = [request(target, `Host: ${target}\r\nCookie: secret\r\n`), request(target, `Host: ${target}\r\nAuthorization: secret\r\n`),
    request(target, `Host: ${target}\r\nHost: ${target}\r\n`), request(target, `Host: ${target}\r\nContent-Length: 1\r\n`),
    request(target, `Host: qyapi.weixin.qq.com\r\nHost: ${target}\r\n`), request(target, 'Host: api.weixin.qq.com\r\n'),
    request(target, 'Host: qyapi.weixin.qq.com:80\r\n'), request(target, 'Host: qyapi.weixin.qq.com:0443\r\n'),
    request(target, `Host: ${target}\r\nTransfer-Encoding: chunked\r\n`), request(target, `Host: ${target}\r\n`, 'early-data')];
  for (const payload of cases) {
    const peer = await client(t, server.port, payload); await peer.closed;
    assert.equal(peer.data().toString().startsWith('HTTP/1.1 200 '), false);
  }
  assert.equal(server.resolutions(), 0); assert.equal(server.destinations.length, 0);
});

test('Node24内置代理CONNECT省略Host默认443，仍通过唯一Host与精确目标校验', async t => {
  assert.equal(typeof http.setGlobalProxyFromEnv, 'function');
  const sockets = new Set(); const captured = [];
  const server = http.createServer();
  server.on('connection', socket => {
    sockets.add(socket); socket.on('error', () => {}); socket.once('close', () => sockets.delete(socket));
  });
  server.on('connect', (incoming, socket) => {
    let validationError;
    try { validateHeaders(incoming, parseTarget(incoming.url, new Set(BASE_HOSTS))); }
    catch (error) { validationError = error; }
    captured.push({ authority: incoming.url, host: incoming.headers.host, validationError });
    // 只捕获本机CONNECT，不建立TLS或任何真实上游连接。
    socket.end('HTTP/1.1 200 Connection Established\r\n\r\n');
  });
  server.listen(0, '127.0.0.1'); await once(server, 'listening');
  const restore = http.setGlobalProxyFromEnv({ HTTPS_PROXY: `http://127.0.0.1:${server.address().port}`, NO_PROXY: '' });
  t.after(async () => { restore(); sockets.forEach(socket => socket.destroy()); await new Promise(resolve => server.close(resolve)); });
  await assert.rejects(fetch('https://qyapi.weixin.qq.com/cgi-bin/gettoken', { signal: AbortSignal.timeout(3000) }));
  assert.equal(captured.length, 1);
  assert.equal(captured[0].authority, target);
  assert.equal(captured[0].host, 'qyapi.weixin.qq.com');
  assert.equal(captured[0].validationError, undefined);
});

test('省略Host默认端口的真实本地CONNECT正常透传，不放开非443目标', async t => {
  const server = await setup(t);
  const peer = await client(t, server.port, request(target, 'Host: qyapi.weixin.qq.com\r\n'));
  assert.match(await peer.header, /^HTTP\/1.1 200 /);
  peer.socket.write('bare-host-echo'); await until(() => peer.data().includes('bare-host-echo'));
  peer.socket.destroy(); await peer.closed;
  for (const authority of ['qyapi.weixin.qq.com:80', 'qyapi.weixin.qq.com:0443']) {
    const denied = await client(t, server.port, request(authority, 'Host: qyapi.weixin.qq.com\r\n'));
    assert.match(await denied.header, /^HTTP\/1.1 403 /); await denied.closed;
  }
  assert.equal(server.resolutions(), 1);
});

test('DNS任一私有地址、无地址或家族不一致都失败关闭', async () => {
  for (const records of [[], [{ address: '127.0.0.1', family: 4 }], [{ address: '8.8.8.8', family: 4 }, { address: '10.0.0.1', family: 4 }], [{ address: '8.8.8.8', family: 6 }]]) {
    await assert.rejects(resolvePublicHost('api.weixin.qq.com', async () => records, 100), /DNS_ADDRESS_DENIED/);
  }
  await assert.rejects(resolvePublicHost('api.weixin.qq.com', () => new Promise(() => {}), 30), /DNS_TIMEOUT/);
});

test('真实本地透传并将已校验数值IP传给connector，禁止二次DNS', async t => {
  const server = await setup(t);
  const peer = await client(t, server.port, request()); assert.match(await peer.header, /^HTTP\/1.1 200 /);
  peer.socket.write('local-echo-payload');
  await until(() => peer.data().includes('local-echo-payload'));
  assert.deepEqual(server.destinations, [{ host: '8.8.8.8', port: 443, family: 4 }]);
  assert.equal(server.resolutions(), 1); peer.socket.destroy(); await peer.closed;
});

test('显式下载host可连接，管理回显默认关闭且仅显式开启固定host', async t => {
  const server = await setup(t, { additionalDownloadHosts: ['download.example.com'], enableManagementEcho: true });
  for (const authority of ['download.example.com:443', `${MANAGEMENT_HOST}:443`]) {
    const peer = await client(t, server.port, request(authority)); assert.match(await peer.header, /^HTTP\/1.1 200 /); peer.socket.destroy(); await peer.closed;
  }
  const forbidden = await client(t, server.port, request('another.example.com:443')); assert.match(await forbidden.header, /^HTTP\/1.1 403 /); await forbidden.closed;
});

test('DNS超时和不安全DNS不建立上游，错误响应无原始异常', async t => {
  const server = await setup(t, { dnsTimeoutMs: 35 }, { resolve: () => new Promise(() => {}) });
  const peer = await client(t, server.port, request()); assert.match(await peer.header, /^HTTP\/1.1 504 /); await peer.closed;
  assert.equal(server.destinations.length, 0); assert.ok(server.events.some(event => event.outcome === 'DNS_TIMEOUT'));
});

test('连接超时释放并发槽位', async t => {
  const server = await setup(t, { connectTimeoutMs: 40 }, { connect: () => new net.Socket() });
  const peer = await client(t, server.port, request()); assert.match(await peer.header, /^HTTP\/1.1 504 /); await peer.closed;
  assert.equal(server.proxy.active(), 0); assert.ok(server.events.some(event => event.outcome === 'CONNECT_TIMEOUT'));
});

test('并发和每分钟请求配额失败关闭', async t => {
  const server = await setup(t, { maxConnections: 1, maxRequestsPerMinute: 2 });
  const first = await client(t, server.port, request()); assert.match(await first.header, /^HTTP\/1.1 200 /);
  const second = await client(t, server.port, request()); assert.match(await second.header, /^HTTP\/1.1 429 /); await second.closed;
  assert.ok(server.events.some(event => event.outcome === 'CONNECTION_LIMIT'));
  first.socket.destroy(); await first.closed; await until(() => server.proxy.active() === 0);
  const third = await client(t, server.port, request()); assert.match(await third.header, /^HTTP\/1.1 429 /); await third.closed;
  assert.ok(server.events.some(event => event.outcome === 'REQUEST_LIMIT'));
});

test('空闲超时、绝对隧道时限各自关闭连接', async t => {
  const idle = await setup(t, { idleTimeoutMs: 45 });
  const peer = await client(t, idle.port, request()); assert.match(await peer.header, /^HTTP\/1.1 200 /); await peer.closed;
  assert.ok(idle.events.some(event => event.outcome === 'IDLE_TIMEOUT'));
  const lifetime = await setup(t, { idleTimeoutMs: 500, tunnelTimeoutMs: 80 });
  const second = await client(t, lifetime.port, request()); assert.match(await second.header, /^HTTP\/1.1 200 /); await second.closed;
  assert.ok(lifetime.events.some(event => event.outcome === 'TUNNEL_TIMEOUT'));
});

test('绝对头期限不被逐字节保活绕过，过大头被拒绝', async t => {
  const server = await setup(t, { headerTimeoutMs: 80, maxHeaderBytes: 1024 });
  const peer = await client(t, server.port, `CONNECT ${target} HTTP/1.1\r\nHost: ${target}\r\nUser-Agent: `);
  const interval = setInterval(() => { if (!peer.socket.destroyed) peer.socket.write('O'); }, 15);
  t.after(() => clearInterval(interval)); await peer.closed; clearInterval(interval);
  assert.ok(server.events.some(event => event.outcome === 'HEADER_TIMEOUT'));
  const oversized = await client(t, server.port, request(target, `Host: ${target}\r\nUser-Agent: ${'x'.repeat(1500)}\r\n`)); await oversized.closed;
  assert.equal(server.resolutions(), 0); assert.ok(server.events.some(event => event.outcome === 'MALFORMED_HTTP'));
});

test('双向共享字节预算，超限终止真实本地隧道', async t => {
  const server = await setup(t, { maxBytesPerTunnel: 100 });
  const peer = await client(t, server.port, request()); assert.match(await peer.header, /^HTTP\/1.1 200 /);
  peer.socket.write(Buffer.alloc(60, 65)); await peer.closed;
  assert.ok(server.events.some(event => event.outcome === 'BYTE_LIMIT'));
  assert.equal(peer.data().includes(Buffer.alloc(60, 65)), false);
  assert.equal(server.proxy.active(), 0);
});

test('双向共享速率时隙并产生背压，空闲不积攒突发额度', async () => {
  const budget = new Budget(10000); const first = new TunnelMeter(budget, 1000); const second = new TunnelMeter(budget, 1000);
  first.resume(); second.resume();
  const begin = performance.now();
  await Promise.all([new Promise((resolve, reject) => first.end(Buffer.alloc(60), error => error ? reject(error) : resolve())),
    new Promise((resolve, reject) => second.end(Buffer.alloc(60), error => error ? reject(error) : resolve()))]);
  assert.ok(performance.now() - begin >= 100);
  assert.equal(budget.bytes, 120);
  await delay(50);
  assert.ok(budget.reserve(60, 1000) >= 59);
  first.destroy(); second.destroy();
});
