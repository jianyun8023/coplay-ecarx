const RANGE = /^bytes=(\d*)-(\d*)$/

export default {
  async fetch(request, env) {
    const asset = await env.ASSETS.fetch(request)
    const match = RANGE.exec(request.headers.get('Range') ?? '')
    if (request.method !== 'GET' || asset.status !== 200 || !match || (!match[1] && !match[2])) {
      const response = new Response(asset.body, asset)
      if (asset.ok) response.headers.set('Accept-Ranges', 'bytes')
      return response
    }

    const body = await asset.arrayBuffer()
    const size = body.byteLength
    const start = match[1] ? Number(match[1]) : Math.max(size - Number(match[2]), 0)
    const end = match[1] && match[2] ? Math.min(Number(match[2]), size - 1) : size - 1
    const headers = new Headers(asset.headers)
    headers.set('Accept-Ranges', 'bytes')
    headers.delete('Content-Encoding')
    if (start > end) {
      headers.delete('Content-Length')
      headers.set('Content-Range', `bytes */${size}`)
      return new Response(null, { status: 416, headers })
    }
    headers.set('Content-Range', `bytes ${start}-${end}/${size}`)
    headers.set('Content-Length', String(end - start + 1))
    return new Response(body.slice(start, end + 1), { status: 206, headers })
  },
}
