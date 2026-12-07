import test from 'node:test';
import assert from 'node:assert/strict';
import net from 'node:net';
import { once } from 'node:events';
import { configuration, connectTunnel, parseArgs, probe } from './egress-check.mjs';

test('管理工具无任意URL入口，仅接受固定专用代理且默认不执行', async () => {
  assert.deepEqual(parseArgs([]), { execute: false });
  assert.deepEqual(parseArgs(['--execute', '--expected-ip', '8.8.8.8']), { execute: true, expectedIp: '8.8.8.8' });
  for (const argv of [['--url', 'https://evil.invalid'], ['--execute', '--execute'], ['--expected-ip', 'invalid']]) assert.throws(() => parseArgs(argv));
  assert.equal(configuration({}), null);
  assert.throws(() => configuration({ P0_EGRESS_PROXY_HOST: '127.0.0.1', P0_EGRESS_PROXY_PORT: '18443' }));
  assert.throws(() => configuration({ P0_EGRESS_PROXY_HOST: '10.126.126.1', P0_EGRESS_PROXY_PORT: '3128' }));
  const env = { P0_EGRESS_PROXY_HOST: '10.126.126.1', P0_EGRESS_PROXY_PORT: '18443', NO_PROXY: '*', WECOM_SECRET: 'never-print-this' };
  assert.equal((await probe({}, {})).status, 'BLOCKED');
  const dry = await probe({}, env); assert.equal(dry.status, 'DRY_RUN'); assert.equal(JSON.stringify(dry).includes('never-print-this'), false);
  assert.equal((await probe({ execute: true, expectedIp: 'invalid' }, env)).status, 'BLOCKED');
});

test('管理工具真实本地CONNECT仅请求固定回显host，拒绝错误响应无直连回退', async t => {
  const sockets = new Set(); const captured = [];
  const server = net.createServer(socket => {
    sockets.add(socket); socket.on('error', () => {}); socket.once('close', () => sockets.delete(socket));
    socket.once('data', data => { captured.push(data.toString()); socket.end('HTTP/1.1 403 Rejected\r\nContent-Length: 0\r\n\r\n'); });
  });
  server.listen(0, '127.0.0.1'); await once(server, 'listening');
  t.after(async () => { sockets.forEach(socket => socket.destroy()); await new Promise(resolve => server.close(resolve)); });
  await assert.rejects(connectTunnel({ host: '127.0.0.1', port: server.address().port }, () => {}), /PROXY_FAILED/);
  assert.equal(captured.length, 1);
  assert.equal(captured[0], 'CONNECT checkip.amazonaws.com:443 HTTP/1.1\r\nHost: checkip.amazonaws.com:443\r\nConnection: close\r\n\r\n');
});

test('管理工具仅在完整200头后交出本地隧道，额外早期数据失败关闭', async t => {
  const sockets = new Set(); let mode = 'success';
  const server = net.createServer(socket => {
    sockets.add(socket); socket.on('error', () => {}); socket.once('close', () => sockets.delete(socket));
    socket.once('data', () => socket.write(`HTTP/1.1 200 Connection Established\r\n\r\n${mode === 'success' ? '' : 'unexpected'}`));
  });
  server.listen(0, '127.0.0.1'); await once(server, 'listening');
  t.after(async () => { sockets.forEach(socket => socket.destroy()); await new Promise(resolve => server.close(resolve)); });
  const proxy = { host: '127.0.0.1', port: server.address().port };
  const connected = await connectTunnel(proxy, () => {}); assert.equal(connected.remoteAddress, '127.0.0.1'); connected.destroy();
  mode = 'early-data'; await assert.rejects(connectTunnel(proxy, () => {}), /PROXY_FAILED/);
});
