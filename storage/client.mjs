import { request } from "node:https"
import { buffer } from "node:stream/consumers"
import { httpStore } from "../examples/workers/http.mjs"

export function poolStore(endpoints, { ca, cert, key }, timeout = 10000) {
  const members = endpoints.map(endpoint => {
    const url = new URL(endpoint)
    if (url.protocol !== "https:" || url.pathname !== "/" || url.username || url.password || url.search || url.hash) {
      throw new TypeError("Use an HTTPS origin for each member")
    }
    return url
  })
  if (!members.length || !ca || !cert || !key) throw new TypeError("Missing members or TLS credentials")

  async function send(url, { method, headers, body }) {
    const response = await new Promise((resolve, reject) => {
      request(url, {
        method, headers, ca, cert, key, rejectUnauthorized: true, minVersion: "TLSv1.3",
        signal: AbortSignal.timeout(timeout),
      }, resolve).on("error", reject).end(body)
    })
    const data = await buffer(response)
    return new Response(data.length ? data : null, { status: response.statusCode, headers: response.headers })
  }

  return httpStore("/pool", async (path, options) => {
    const leader = await Promise.any(members.map(async member => {
      const probe = await send(new URL("/ready", member), { method: "GET" })
      if (probe.status !== 204) throw new Error("Member is not leader")
      return member
    }))
    return send(new URL(path, leader), options)
  })
}
