// 镜像的文件名和大小可能完全相同。按内容判断秒传，避免导出另一版本的权重。
// 分片摘要限制内存占用。在不支持 Web Crypto 的内网 HTTP 环境中正常上传。
export async function calculateFileHash(
  file: File
): Promise<string | undefined> {
  if (!globalThis.crypto?.subtle) return undefined;
  const chunk = 16 * 1024 * 1024;
  const digests = new Uint8Array(Math.ceil(file.size / chunk) * 32);
  for (let offset = 0; offset < file.size; offset += chunk) {
    const data = await file.slice(offset, offset + chunk).arrayBuffer();
    const digest = await crypto.subtle.digest("SHA-256", data);
    digests.set(new Uint8Array(digest), (offset / chunk) * 32);
  }
  const combined = await crypto.subtle.digest("SHA-256", digests);
  return (
    "chunks-v1-" +
    Array.from(new Uint8Array(combined), b =>
      b.toString(16).padStart(2, "0")
    ).join("")
  );
}
