/** P0 可复现探测。默认不会执行外部写入；真实微盘上传必须显式 --execute。 */
import { randomBytes, randomUUID, createHash } from 'node:crypto';
import { createReadStream, constants } from 'node:fs';
import { copyFile, mkdir, open, readFile, realpath, rename, stat, writeFile } from 'node:fs/promises';
import { lookup } from 'node:dns/promises';
import { isIP } from 'node:net';
import * as nodeHttp from 'node:http';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { BLOCK_BYTES, fileManifest } from './sha1-state.mjs';

const API = 'https://qyapi.weixin.qq.com/cgi-bin/';
const ROOT = path.resolve(import.meta.dirname, '../..');
const RUNTIME = path.join(ROOT, '.runtime/p0');
const fingerprint = value => createHash('sha256').update(value).digest('hex').slice(0, 16);
const stamp = () => new Date().toISOString();

export class ProbeError extends Error {
  constructor(reason, details = {}) { super(reason); this.details = details; }
}

export function egressConfiguration(env = process.env) {
  const host = env.P0_EGRESS_PROXY_HOST;
  if (!host) return null;
  const port = Number(env.P0_EGRESS_PROXY_PORT);
  if ((!isIP(host) && !/^[a-z0-9.-]+$/i.test(host)) || !Number.isInteger(port) || port < 1 || port > 65535) throw new ProbeError('固定出口代理主机或端口无效');
  const address = isIP(host) === 6 ? `[${host}]` : host;
  return { HTTPS_PROXY: `http://${address}:${port}`, HTTP_PROXY: `http://${address}:${port}`, NO_PROXY: '' };
}

export function configureEgress(env = process.env) {
  const proxy = egressConfiguration(env);
  if (!proxy) return { kind: 'DEFAULT_NETWORK_UNVERIFIED' };
  if (typeof nodeHttp.setGlobalProxyFromEnv !== 'function') throw new ProbeError('运行时不支持内置代理；请使用已验证的 Node.js 24.14.1，禁止静默直连');
  // 只使用本项目受控代理，不继承其他 NO_PROXY 规则绕过出口。
  nodeHttp.setGlobalProxyFromEnv(proxy);
  return { kind: 'CONFIGURED_PROXY_UNVERIFIED', proxy_fingerprint: fingerprint(proxy.HTTPS_PROXY) };
}

export function parseArgs(argv) {
  const [command, ...rest] = argv;
  const options = {};
  const flags = new Set(['execute', 'check-egress']);
  const values = new Set(['file', 'output', 'size-mib', 'nas-root', 'expected-egress']);
  for (let i = 0; i < rest.length; i++) {
    const key = rest[i].slice(2);
    if (!rest[i].startsWith('--') || (!flags.has(key) && !values.has(key))) throw new ProbeError('未知命令参数');
    if (Object.hasOwn(options, key)) throw new ProbeError('参数重复');
    if (flags.has(key)) options[key] = true;
    else {
      if (!rest[i + 1] || rest[i + 1].startsWith('--')) throw new ProbeError('参数缺少值');
      options[key] = rest[++i];
    }
  }
  return { command, options };
}

export async function sha256File(file) {
  const hash = createHash('sha256'); let bytes = 0;
  for await (const chunk of createReadStream(file)) { hash.update(chunk); bytes += chunk.length; }
  return { bytes, sha256: hash.digest('hex') };
}

export async function generateFixture(file, sizeMiB = 50) {
  if (!Number.isInteger(sizeMiB) || sizeMiB < 1 || sizeMiB > 100) throw new ProbeError('size-mib 必须在 1 到 100 之间');
  await mkdir(path.dirname(file), { recursive: true });
  const handle = await open(file, 'wx');
  try {
    for (let i = 0; i < sizeMiB; i++) await handle.writeFile(randomBytes(1024 * 1024));
    await handle.sync();
  } finally { await handle.close(); }
  return { status: 'LOCAL_FIXTURE_CREATED', ...await sha256File(file), note: '真实随机测试文件；未验证微盘、网络或 NAS' };
}

export async function classifyStorage(root) {
  const resolved = await realpath(root);
  if (process.platform === 'win32' && /^\\\\(?![?.]\\)/.test(resolved)) return { kind: 'NAS_SMB_UNC', mount_verified: true };
  if (process.platform === 'linux') {
    const mountInfo = await readFile('/proc/self/mountinfo', 'utf8');
    const mounts = mountInfo.trim().split('\n').map(line => {
      const [left, right] = line.split(' - ');
      const fields = left.split(' ');
      return { mount: fields[4].replace(/\\([0-7]{3})/g, (_, n) => String.fromCharCode(parseInt(n, 8))), type: right?.split(' ')[0] };
    }).filter(item => resolved === item.mount || resolved.startsWith(`${item.mount === '/' ? '' : item.mount}/`));
    mounts.sort((a, b) => b.mount.length - a.mount.length);
    if (/^(nfs|nfs4|cifs|smb3)$/.test(mounts[0]?.type || '')) return { kind: `NAS_${mounts[0].type.toUpperCase()}`, mount_verified: true };
  }
  return { kind: 'LOCAL_OR_UNVERIFIED_MOUNT', mount_verified: false };
}

export async function archiveReadback(file, targetRoot) {
  if (!targetRoot) return { status: 'BLOCKED', reason: '缺少明确配置的 BUILDCARE_P0_NAS_ROOT 或 --nas-root' };
  const root = await realpath(targetRoot);
  if (!(await stat(root)).isDirectory()) throw new ProbeError('归档目标必须为已经存在的目录');
  const sourceBefore = await stat(file);
  const source = await sha256File(file);
  const storage = await classifyStorage(root);
  const runId = randomUUID();
  const directory = path.join(root, '.buildcare-p0', runId);
  await mkdir(directory, { recursive: true });
  const resolvedDirectory = await realpath(directory);
  const relative = path.relative(root, resolvedDirectory);
  if (relative.startsWith('..') || path.isAbsolute(relative)) throw new ProbeError('归档目标不在指定根目录内');
  const destination = path.join(resolvedDirectory, 'payload.bin');
  const temporary = `${destination}.part`;
  await copyFile(file, temporary, constants.COPYFILE_EXCL);
  const target = await open(temporary, 'r+');
  try { await target.sync(); } finally { await target.close(); }
  const readback = await sha256File(temporary);
  const sourceAfter = await stat(file);
  const match = source.sha256 === readback.sha256 && source.bytes === readback.bytes && sourceBefore.size === sourceAfter.size && sourceBefore.mtimeMs === sourceAfter.mtimeMs;
  if (!match) throw new ProbeError('归档回读与源文件不一致', { run_id: runId });
  await rename(temporary, destination);
  const persisted = await sha256File(destination);
  if (persisted.sha256 !== source.sha256 || persisted.bytes !== source.bytes) throw new ProbeError('归档最终文件回读不一致', { run_id: runId });
  const manifestFile = await open(path.join(resolvedDirectory, 'manifest.json'), 'wx', 0o600);
  try { await manifestFile.writeFile(`${JSON.stringify({ run_id: runId, ...source, completed_at: stamp(), storage_kind: storage.kind }, null, 2)}\n`); await manifestFile.sync(); }
  finally { await manifestFile.close(); }
  return {
    status: storage.mount_verified ? 'PASS_NAS_ARCHIVE_READBACK' : 'LOCAL_PASS_NAS_UNVERIFIED',
    ...storage, run_id: runId, target_fingerprint: fingerprint(root), ...source,
    readback_sha256: readback.sha256, retained: true,
    note: '仅验证新建 P0 测试文件的写入、落盘及回读；文件保留，未删除任何数据。未验证快照、异机恢复或 NAS 备份策略。',
  };
}

const request = async (url, options = {}) => fetch(url, { redirect: 'manual', signal: AbortSignal.timeout(20_000), ...options });

export async function networkProbe(options) {
  const route = configureEgress();
  const hosts = ['qyapi.weixin.qq.com', 'api.weixin.qq.com', 'open.weixin.qq.com', 'developer.work.weixin.qq.com', 'developers.weixin.qq.com'];
  const checks = await Promise.all(hosts.map(async host => {
    try {
      const dns = await lookup(host, { all: true });
      const begin = performance.now();
      const response = await request(`https://${host}/`, { method: 'HEAD' });
      await response.body?.cancel();
      return { host, status: 'TLS_REACHABLE', dns_records: dns.length, http_status: response.status, milliseconds: Math.round(performance.now() - begin) };
    } catch { return { host, status: 'FAILED', reason: 'DNS、TLS 或连接超时；未输出可能包含敏感信息的原始异常' }; }
  }));
  let egress = { status: 'BLOCKED', reason: '尚未核验受控固定出口；单次连通性不代表固定出口' };
  if (options['check-egress']) {
    try {
      const response = await request('https://checkip.amazonaws.com/');
      const ip = (await response.text()).trim();
      if (!response.ok || !isIP(ip)) throw new ProbeError('出口探测返回值不合法');
      const expected = options['expected-egress'];
      if (expected && !isIP(expected)) throw new ProbeError('expected-egress 必须是 IP 地址');
      egress = { status: 'OBSERVED_ONCE_FIXEDNESS_UNPROVEN', ip, expected_matched: expected ? ip === expected : null, note: '仍需服务器或网关配置、白名单及多次实测确认出口固定' };
    } catch { egress = { status: 'FAILED', reason: '只读出口探测失败' }; }
  }
  return { status: checks.every(item => item.status === 'TLS_REACHABLE') ? 'PASS_TLS_ONLY' : 'PARTIAL_OR_FAILED', checks, route, egress, note: '不代表 OAuth、微盘权限、企业可信 IP 或真实业务链路通过' };
}

export function wedriveConfig(env = process.env) {
  return {
    corpid: env.WECOM_CORP_ID,
    secret: env.WECOM_WEDRIVE_SECRET || env.WECOM_SECRET || env.WECOM_APP_SECRET,
    spaceid: env.WEDRIVE_SPACE_ID || env.WECOM_WEDRIVE_SPACE_ID,
    fatherid: env.WEDRIVE_FOLDER_ID || env.WECOM_WEDRIVE_FOLDER_ID,
    downloadHosts: (env.WEDRIVE_DOWNLOAD_HOSTS || env.WECOM_WEDRIVE_DOWNLOAD_HOSTS || '').split(',').map(value => value.trim().toLowerCase()).filter(Boolean),
  };
}

export function validateDownloadUrl(rawUrl, hosts) {
  const url = new URL(rawUrl);
  if (url.protocol !== 'https:' || url.username || url.password || (url.port && url.port !== '443') || isIP(url.hostname) || !hosts.includes(url.hostname.toLowerCase())) {
    throw new ProbeError('下载主机未列入明确配置的 HTTPS 白名单；未发送 Cookie');
  }
  return url;
}

async function apiJson(endpoint, token, payload) {
  const url = new URL(endpoint, API);
  url.searchParams.set('access_token', token);
  const response = await request(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(payload) });
  if (!response.ok) throw new ProbeError('微盘接口 HTTP 请求失败', { endpoint, http_status: response.status });
  const result = await response.json();
  if (result.errcode !== 0) throw new ProbeError('微盘接口拒绝请求', { endpoint, errcode: Number(result.errcode) });
  return result;
}

async function downloadDigest(result, allowedHosts, maximumBytes) {
  if (!result.download_url || !result.cookie_name || !result.cookie_value || /[\r\n;=]/.test(result.cookie_name) || /[\r\n;]/.test(result.cookie_value)) throw new ProbeError('下载响应缺少有效 URL 或 Cookie');
  const url = validateDownloadUrl(result.download_url, allowedHosts);
  const response = await request(url, { headers: { Cookie: `${result.cookie_name}=${result.cookie_value}` }, signal: AbortSignal.timeout(180_000) });
  // 禁止自动携带 Cookie 跟随重定向，防止 Cookie 泄漏到其他域名。
  if (!response.ok) { await response.body?.cancel(); throw new ProbeError('下载请求失败或要求重定向', { http_status: response.status }); }
  const hash = createHash('sha256'); let bytes = 0;
  for await (const chunk of response.body) {
    bytes += chunk.length;
    if (bytes > maximumBytes) { await response.body.cancel().catch(() => {}); throw new ProbeError('下载数据超过原始文件大小'); }
    hash.update(chunk);
  }
  return { bytes, sha256: hash.digest('hex') };
}

export async function wedriveProbe(file, execute = false, env = process.env) {
  const config = wedriveConfig(env);
  const required = { WECOM_CORP_ID: config.corpid, 'WECOM_WEDRIVE_SECRET（或 WECOM_SECRET）': config.secret, WEDRIVE_SPACE_ID: config.spaceid, WEDRIVE_FOLDER_ID: config.fatherid, WEDRIVE_DOWNLOAD_HOSTS: config.downloadHosts.length > 0 };
  const missing = Object.entries(required).filter(([, value]) => !value).map(([key]) => key);
  if (missing.length) return { status: 'BLOCKED', missing, external_write_performed: false };
  if (!execute) return { status: 'READY_NOT_EXECUTED', external_write_performed: false, note: '配置已存在，但未核验正确性；显式 --execute 才会上传到配置的专用测试目录' };
  const sourceInfo = await stat(file);
  if (!sourceInfo.isFile() || sourceInfo.size < 1 || sourceInfo.size > 50 * 1024 * 1024) throw new ProbeError('P0 需要非空普通文件，单图上限为 50 MiB');
  const manifest = await fileManifest(file);
  const route = configureEgress(env);
  const tokenUrl = new URL('gettoken', API);
  tokenUrl.searchParams.set('corpid', config.corpid); tokenUrl.searchParams.set('corpsecret', config.secret);
  const tokenResponse = await request(tokenUrl);
  if (!tokenResponse.ok) throw new ProbeError('获取微盘调用凭证失败', { http_status: tokenResponse.status });
  const tokenResult = await tokenResponse.json();
  if (tokenResult.errcode !== 0 || !tokenResult.access_token) throw new ProbeError('微盘凭证或可信 IP 配置无效', { errcode: Number(tokenResult.errcode) });
  const token = tokenResult.access_token;
  const fileName = `buildcare-p0-${randomUUID()}.bin`;
  const journal = { external_write_started: true, test_file_name: fileName, started_at: stamp(), bytes: manifest.bytes, sha256: manifest.sha256 };
  const journalPath = path.join(RUNTIME, `${fileName}.journal.json`);
  await mkdir(RUNTIME, { recursive: true });
  // 仅本地私有运行目录记录恢复所需 fileid，不记录 token、secret、upload_key、下载 URL 或 Cookie。
  await writeFile(journalPath, `${JSON.stringify(journal, null, 2)}\n`, { mode: 0o600, flag: 'wx' });
  const initialized = await apiJson('wedrive/file_upload_init', token, { spaceid: config.spaceid, fatherid: config.fatherid, file_name: fileName, size: manifest.bytes, block_sha: manifest.block_sha, skip_push_card: true });
  let fileid = initialized.fileid;
  if (!initialized.hit_exist) {
    if (!initialized.upload_key) throw new ProbeError('初始化未返回上传凭证');
    const source = await open(file, 'r');
    try {
      for (let index = 0; index < manifest.block_sha.length; index++) {
        const size = Math.min(BLOCK_BYTES, manifest.bytes - index * BLOCK_BYTES);
        const buffer = Buffer.alloc(size); let offset = 0;
        while (offset < size) {
          const { bytesRead } = await source.read(buffer, offset, size - offset, index * BLOCK_BYTES + offset);
          if (!bytesRead) throw new ProbeError('上传期间源文件被截断');
          offset += bytesRead;
        }
        await apiJson('wedrive/file_upload_part', token, { upload_key: initialized.upload_key, index: index + 1, file_base64_content: buffer.toString('base64') });
      }
    } finally { await source.close(); }
    fileid = (await apiJson('wedrive/file_upload_finish', token, { upload_key: initialized.upload_key })).fileid;
  }
  if (!fileid) throw new ProbeError('上传结束未返回 fileid');
  await writeFile(journalPath, `${JSON.stringify({ ...journal, fileid, upload_complete: true }, null, 2)}\n`, { mode: 0o600 });
  const sourceAfter = await sha256File(file);
  if (sourceAfter.bytes !== manifest.bytes || sourceAfter.sha256 !== manifest.sha256) throw new ProbeError('上传期间源文件发生变化；远端测试文件保留');
  const download = await apiJson('wedrive/file_download', token, { fileid });
  const readback = await downloadDigest(download, config.downloadHosts, manifest.bytes);
  if (readback.bytes !== manifest.bytes || readback.sha256 !== manifest.sha256) throw new ProbeError('真实微盘回读 SHA256 不一致；远端测试文件保留');
  return {
    status: 'PASS_REAL_WEDRIVE_UPLOAD_DOWNLOAD', route, bytes: manifest.bytes, sha256: manifest.sha256,
    readback_sha256: readback.sha256, block_count: manifest.block_sha.length,
    remote_file_fingerprint: fingerprint(fileid), external_write_performed: true, retained: true,
    note: '已实际上传并回读核验；未删除测试文件，未验证删除、回收站、容量释放或归档。恢复信息保存在 .runtime/p0 私有日志。',
  };
}

export async function main(argv = process.argv.slice(2)) {
  const started = stamp();
  let command = 'unknown'; let options = {}; let result;
  try {
    ({ command, options } = parseArgs(argv));
    const file = options.file ? path.resolve(options.file) : path.join(RUNTIME, 'fixture-50mib.bin');
    if (command === 'fixture') result = await generateFixture(file, Number(options['size-mib'] || 50));
    else if (command === 'manifest') result = { status: 'LOCAL_MANIFEST_ONLY', ...await fileManifest(file) };
    else if (command === 'network') result = await networkProbe(options);
    else if (command === 'archive') result = await archiveReadback(file, options['nas-root'] || process.env.BUILDCARE_P0_NAS_ROOT);
    else if (command === 'wedrive') result = await wedriveProbe(file, Boolean(options.execute));
    else throw new ProbeError('命令为 fixture、manifest、network、archive 或 wedrive');
  } catch (error) {
    result = { status: 'FAILED', reason: error instanceof ProbeError ? error.message : '本地文件操作或网络操作失败；请检查配置与访问权限', ...(error instanceof ProbeError ? error.details : {}) };
    if (command === 'wedrive' && options.execute) {
      result.external_write_state = 'UNKNOWN_CHECK_PRIVATE_JOURNAL';
      result.note = '请复核 .runtime/p0 私有日志及远端测试目录；未自动重试写入或删除文件';
    }
  }
  const report = { schema_version: 1, command, started_at: started, completed_at: stamp(), ...result };
  const output = options.output ? path.resolve(options.output) : path.join(RUNTIME, `${command}-${Date.now()}.json`);
  await mkdir(path.dirname(output), { recursive: true });
  await writeFile(output, `${JSON.stringify(report, null, 2)}\n`, { mode: 0o600 });
  console.log(JSON.stringify(report, null, 2));
  if (['FAILED', 'PARTIAL_OR_FAILED'].includes(report.status)) process.exitCode = 1;
  else if (['BLOCKED', 'READY_NOT_EXECUTED', 'LOCAL_PASS_NAS_UNVERIFIED'].includes(report.status)) process.exitCode = 2;
  return report;
}

if (process.argv[1] && pathToFileURL(path.resolve(process.argv[1])).href === import.meta.url) await main();
