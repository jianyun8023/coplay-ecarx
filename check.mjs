import { access, readdir, readFile } from 'node:fs/promises'
import { join } from 'node:path'

const root = join(import.meta.dirname, 'public')
const site = new URL('https://site.invalid/')
const pages = (await readdir(root)).filter(name => name.endsWith('.html'))

const paths = new Set()
for (const page of pages) {
  const html = await readFile(join(root, page), 'utf8')
  for (const [, ref] of html.matchAll(/\b(?:src|href|poster)="([^"]+)"/g)) {
    const url = new URL(ref, new URL(page, site))
    if (url.origin === site.origin) paths.add(decodeURIComponent(url.pathname))
  }
  for (const [, screen] of html.matchAll(/\bdata-screen="([^"]+)"/g)) {
    for (const theme of ['light', 'dark']) paths.add(`/docs/screenshots/${screen}-${theme}-api28.webp`)
  }
}

const missing = []
for (const path of [...paths].sort()) {
  await access(join(root, path)).catch(() => missing.push(path))
}
if (missing.length) {
  console.error(`site: missing ${missing.length} referenced file(s) in public/:\n  ${missing.join('\n  ')}`)
  process.exit(1)
}
console.log(`site: ${pages.length} pages, ${paths.size} local references found in public/`)
