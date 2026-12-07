import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtemp, writeFile, readFile, mkdir, rm } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { createServer } from 'node:http';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { fileManifest, Sha1State, BLOCK_BYTES } from './sha1-state.mjs';
import { archiveReadback, egressConfiguration, generateFixture, parseArgs, validateDownloadUrl, wedriveProbe } from './p0-probe.mjs';

const sandbox = async fn => {
  const directory = await mkdtemp(path.join(os.tmpdir(), 'buildcare-p0-test-'));
  try { await fn(directory); }
  finally {
    const target = path.resolve(directory);
    const relative = path.relative(path.resolve(os.tmpdir()), target);
    assert.ok(!relative.startsWith('..') && !path.isAbsolute(relative) && relative.startsWith('buildcare-p0-test-'));
    await rm(target, { recursive: true, force: true });
  }
};

test('微盘公开示例的三块 SHA1 与官方向量完全一致', async () => sandbox(async directory => {
  // 官方 demo/sha_calc_demo.txt：500000 行 1234567890，CRLF 分隔，末行无换行。
  // https://github.com/wecomopen/file_block_digest/blob/main/demo/README.md
  const bytes = Buffer.from('1234567890\r\n'.repeat(500000).slice(0, -2));
  assert.equal(bytes.length, 5999998);
  const file = path.join(directory, 'official-vector.txt');
  await writeFile(file, bytes);
  const manifest = await fileManifest(file);
  assert.deepEqual(manifest.block_sha, [
    '5186fee37e9f7e77a1f6bea8d4e32638d5186d44',
    'cf540965f3190bc0c6367147ab0ac64dc9eff6a0',
    'bda1e884e1cb23a5cbdea73d2e00e23baa72d2f5',
  ]);
  assert.equal(manifest.sha256, createHash('sha256').update(bytes).digest('hex'));
  assert.notEqual(manifest.block_sha[0], createHash('sha1').update(bytes.subarray(0, BLOCK_BYTES)).digest('hex'));
}));

test('单块与恰好 2 MiB 的最后块必须为标准 SHA1，不输出内部 state', async () => sandbox(async directory => {
  for (const bytes of [Buffer.from('abc'), Buffer.alloc(BLOCK_BYTES, 0x61)]) {
    const file = path.join(directory, `input-${bytes.length}.bin`);
    await writeFile(file, bytes);
    const manifest = await fileManifest(file);
    assert.deepEqual(manifest.block_sha, [createHash('sha1').update(bytes).digest('hex')]);
  }
  assert.throws(() => new Sha1State().updateAligned(Buffer.from('abc')));
}));

test('随机文件生成保持真实大小且拒绝覆盖既有文件', async () => sandbox(async directory => {
  const file = path.join(directory, 'fixture.bin');
  const result = await generateFixture(file, 1);
  assert.equal(result.bytes, 1024 * 1024);
  assert.equal(result.sha256, createHash('sha256').update(await readFile(file)).digest('hex'));
  await assert.rejects(generateFixture(file, 1), { code: 'EEXIST' });
}));

test('本地目录回读成功只能标记 LOCAL，不能标记真实 NAS 验证通过', async () => sandbox(async directory => {
  const file = path.join(directory, 'source.bin');
  const target = path.join(directory, 'archive');
  await writeFile(file, '归档验证内容'); await mkdir(target);
  const result = await archiveReadback(file, target);
  assert.equal(result.status, 'LOCAL_PASS_NAS_UNVERIFIED');
  assert.equal(result.mount_verified, false);
  assert.equal(result.sha256, result.readback_sha256);
  assert.equal(result.retained, true);
  const retained = path.join(target, '.buildcare-p0', result.run_id, 'payload.bin');
  assert.deepEqual(await readFile(retained), await readFile(file));
  const manifest = JSON.parse(await readFile(path.join(path.dirname(retained), 'manifest.json'), 'utf8'));
  assert.equal(manifest.sha256, result.sha256);
}));

test('缺少微盘凭证返回 BLOCKED；dry-run 不打开文件也不访问外部接口', async () => {
  const blocked = await wedriveProbe('does-not-exist.bin', true, {});
  assert.equal(blocked.status, 'BLOCKED');
  assert.equal(blocked.external_write_performed, false);
  const ready = await wedriveProbe('does-not-exist.bin', false, {
    WECOM_CORP_ID: 'test', WECOM_SECRET: 'must-not-appear',
    WEDRIVE_SPACE_ID: 'space', WEDRIVE_FOLDER_ID: 'folder',
    WEDRIVE_DOWNLOAD_HOSTS: 'download.example.com',
  });
  assert.equal(ready.status, 'READY_NOT_EXECUTED');
  assert.ok(!JSON.stringify(ready).includes('must-not-appear'));
});

test('下载 Cookie 仅允许发往显式授权的 HTTPS 主机', () => {
  const hosts = ['download.example.com'];
  assert.equal(validateDownloadUrl('https://download.example.com/path', hosts).hostname, hosts[0]);
  for (const url of ['http://download.example.com/', 'https://download.example.com.evil.test/', 'https://other.test/', 'https://a:b@download.example.com/', 'https://127.0.0.1/', 'https://download.example.com:444/']) {
    assert.throws(() => validateDownloadUrl(url, hosts));
  }
});

test('CLI 拒绝错拼参数、重复参数和缺少值，防止误执行', () => {
  assert.deepEqual(parseArgs(['wedrive', '--execute']), { command: 'wedrive', options: { execute: true } });
  assert.throws(() => parseArgs(['wedrive', '--execut']));
  assert.throws(() => parseArgs(['fixture', '--file']));
  assert.throws(() => parseArgs(['wedrive', '--execute', '--execute']));
});

test('出口代理沿用项目配置，禁止 NO_PROXY 绕过与畸形代理地址', () => {
  assert.equal(egressConfiguration({}), null);
  assert.deepEqual(egressConfiguration({ P0_EGRESS_PROXY_HOST: 'proxy.example.test', P0_EGRESS_PROXY_PORT: '3128', NO_PROXY: '*' }), {
    HTTPS_PROXY: 'http://proxy.example.test:3128', HTTP_PROXY: 'http://proxy.example.test:3128', NO_PROXY: '',
  });
  assert.equal(egressConfiguration({ P0_EGRESS_PROXY_HOST: '::1', P0_EGRESS_PROXY_PORT: '3128' }).HTTPS_PROXY, 'http://[::1]:3128');
  assert.throws(() => egressConfiguration({ P0_EGRESS_PROXY_HOST: 'user:pass@proxy.test', P0_EGRESS_PROXY_PORT: '3128' }));
  assert.throws(() => egressConfiguration({ P0_EGRESS_PROXY_HOST: 'proxy.test', P0_EGRESS_PROXY_PORT: '99999' }));
});

test('实际 fetch 经本地 CONNECT 故障注入代理，不受 NO_PROXY=* 绕过', async () => {
  const destinations = [];
  const proxy = createServer();
  proxy.on('connect', (request, socket) => {
    destinations.push(request.url);
    socket.end('HTTP/1.1 502 Injected Test Failure\r\nConnection: close\r\n\r\n');
  });
  await new Promise(resolve => proxy.listen(0, '127.0.0.1', resolve));
  try {
    const moduleUrl = new URL('./p0-probe.mjs', import.meta.url).href;
    const code = `import { configureEgress } from ${JSON.stringify(moduleUrl)}; configureEgress(); try { await fetch('https://buildcare-proxy-test.invalid/', { signal: AbortSignal.timeout(3000) }); process.exitCode = 1; } catch { console.log('EXPECTED_PROXY_FAILURE'); }`;
    const result = await promisify(execFile)(process.execPath, ['--input-type=module', '-e', code], {
      env: { ...process.env, P0_EGRESS_PROXY_HOST: '127.0.0.1', P0_EGRESS_PROXY_PORT: String(proxy.address().port), NO_PROXY: '*', no_proxy: '*' },
      timeout: 5000,
    });
    assert.match(result.stdout, /EXPECTED_PROXY_FAILURE/);
    assert.ok(destinations.includes('buildcare-proxy-test.invalid:443'));
  } finally { await new Promise(resolve => proxy.close(resolve)); }
});
