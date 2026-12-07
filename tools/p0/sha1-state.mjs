/** 微盘中间块要求 SHA-1 内部 state 的小端序，最后块使用标准 SHA-1 摘要。
 * 协议与公开测试向量：https://github.com/wecomopen/file_block_digest
 * 本实现独立实现 SHA-1 压缩函数，仅用于官方微盘协议，不用于安全签名。
 */
import { createHash } from 'node:crypto';
import { open } from 'node:fs/promises';

export const BLOCK_BYTES = 2 * 1024 * 1024;
const INITIAL = [0x67452301, 0xefcdab89, 0x98badcfe, 0x10325476, 0xc3d2e1f0];
const rotate = (x, n) => (x << n) | (x >>> (32 - n));

export class Sha1State {
  constructor() { this.state = INITIAL.slice(); }

  updateAligned(input) {
    if (input.length % 64 !== 0) throw new Error('中间 SHA-1 state 的输入必须按 64 字节对齐');
    const w = new Int32Array(80);
    const h = this.state;
    for (let offset = 0; offset < input.length; offset += 64) {
      for (let i = 0; i < 16; i++) w[i] = input.readInt32BE(offset + i * 4);
      for (let i = 16; i < 80; i++) w[i] = rotate(w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16], 1);
      let [a, b, c, d, e] = h;
      for (let i = 0; i < 80; i++) {
        let f, k;
        if (i < 20) { f = (b & c) | (~b & d); k = 0x5a827999; }
        else if (i < 40) { f = b ^ c ^ d; k = 0x6ed9eba1; }
        else if (i < 60) { f = (b & c) | (b & d) | (c & d); k = 0x8f1bbcdc; }
        else { f = b ^ c ^ d; k = 0xca62c1d6; }
        const next = (rotate(a, 5) + f + e + k + w[i]) | 0;
        e = d; d = c; c = rotate(b, 30); b = a; a = next;
      }
      h[0] = (h[0] + a) | 0; h[1] = (h[1] + b) | 0;
      h[2] = (h[2] + c) | 0; h[3] = (h[3] + d) | 0; h[4] = (h[4] + e) | 0;
    }
  }

  littleEndianHex() {
    const output = Buffer.alloc(20);
    this.state.forEach((word, i) => output.writeUInt32LE(word >>> 0, i * 4));
    return output.toString('hex');
  }
}

/** 流式读取；原始文件不变；任何大小的文件最多占用约一个 2 MiB 块。 */
export async function fileManifest(file) {
  const handle = await open(file, 'r');
  try {
    const before = await handle.stat();
    if (!before.isFile() || before.size < 1) throw new Error('必须提供非空普通文件');
    const standardSha1 = createHash('sha1');
    const sha256 = createHash('sha256');
    const intermediate = new Sha1State();
    const blockSha = [];
    const buffer = Buffer.alloc(BLOCK_BYTES);
    let position = 0;
    while (position < before.size) {
      const wanted = Math.min(BLOCK_BYTES, before.size - position);
      let read = 0;
      while (read < wanted) {
        const { bytesRead } = await handle.read(buffer, read, wanted - read, position + read);
        if (bytesRead === 0) throw new Error('文件在读取期间被截断');
        read += bytesRead;
      }
      const chunk = buffer.subarray(0, read);
      sha256.update(chunk); standardSha1.update(chunk); position += read;
      if (position === before.size) blockSha.push(standardSha1.digest('hex'));
      else { intermediate.updateAligned(chunk); blockSha.push(intermediate.littleEndianHex()); }
    }
    const after = await handle.stat();
    if (before.size !== after.size || before.mtimeMs !== after.mtimeMs) throw new Error('文件在读取期间发生变化');
    return { bytes: before.size, sha256: sha256.digest('hex'), sha1: blockSha.at(-1), block_bytes: BLOCK_BYTES, block_sha: blockSha };
  } finally { await handle.close(); }
}
