function version(tag) {
  if (typeof tag !== "string" || !/^"[!#-~\x80-\xff]*"$/.test(tag)) {
    throw new Error("Expected one strong ETag for the pool")
  }
  return tag
}

export function httpStore(url, request = fetch) {
  const options = { cache: "no-store", redirect: "error" }
  return {
    async read() {
      const response = await request(url, { ...options, method: "GET" })
      try {
        if (response.status === 404) return undefined
        if (response.status !== 200) throw new Error(`Pool read failed (${response.status})`)
        const tag = version(response.headers.get("etag"))
        return { version: tag, bytes: Buffer.from(await response.arrayBuffer()) }
      } finally {
        if (!response.bodyUsed) await response.body?.cancel()
      }
    },
    async compareAndSwap(expected, bytes) {
      const condition = expected === undefined
        ? { "If-None-Match": "*" }
        : { "If-Match": version(expected) }
      const result = await request(url, {
        ...options,
        method: "PUT",
        headers: { ...condition, "Content-Type": "application/octet-stream" },
        body: bytes,
      })
      await result.body?.cancel()
      if (result.status === 412) return false
      if ([200, 201, 204].includes(result.status)) return true
      throw new Error(`Unconfirmed pool write (${result.status}). Reload before retrying`)
    },
  }
}
