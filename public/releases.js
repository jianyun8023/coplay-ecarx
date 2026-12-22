const repository = 'https://github.com/jianyun8023/coplay-ecarx'
const api = 'https://api.github.com/repos/jianyun8023/coplay-ecarx/releases?per_page=30'
const cacheKey = 'coplay-releases'

async function loadReleases() {
  const cached = JSON.parse(sessionStorage.getItem(cacheKey) || 'null')
  if (cached && Date.now() - cached.time < 600000) return cached.releases
  const response = await fetch(api, { headers: { Accept: 'application/vnd.github.html+json' } })
  if (!response.ok) throw new Error('GitHub ' + response.status)
  const releases = []
  for (const release of await response.json()) {
    const apk = release.assets.find(asset => /^CoPlay-.*\.apk$/.test(asset.name))
    if (release.draft || release.prerelease || !apk) continue
    releases.push({
      name: release.name || release.tag_name,
      date: release.published_at,
      url: release.html_url,
      notes: release.body_html || '',
      apk: { name: apk.name, url: apk.browser_download_url, size: apk.size },
    })
  }
  sessionStorage.setItem(cacheKey, JSON.stringify({ time: Date.now(), releases }))
  return releases
}

const formatDate = value => new Date(value).toLocaleDateString('zh-CN', { year: 'numeric', month: 'long', day: 'numeric', timeZone: 'Asia/Shanghai' })
const formatSize = bytes => (bytes / 1048576).toFixed(1) + ' MB'

function link(href, text, className) {
  const anchor = document.createElement('a')
  anchor.href = href
  anchor.textContent = text
  if (className) anchor.className = className
  return anchor
}

function showLatest(latest) {
  for (const anchor of document.querySelectorAll('[data-download]')) {
    anchor.href = latest.apk.url
    anchor.title = latest.apk.name + ' · ' + formatSize(latest.apk.size)
  }
  for (const label of document.querySelectorAll('[data-latest]')) {
    label.textContent = '最新版本 ' + latest.name + ' · ' + formatDate(latest.date) + ' 发布'
    label.hidden = false
  }
}

function showChangelog(list, releases) {
  list.replaceChildren(...releases.map((release, index) => {
    const article = document.createElement('article')
    article.className = 'release'
    const title = document.createElement('h2')
    title.textContent = release.name
    if (index === 0) {
      const badge = document.createElement('span')
      badge.textContent = '最新'
      title.append(badge)
    }
    const time = document.createElement('time')
    time.dateTime = release.date
    time.textContent = formatDate(release.date)
    const notes = document.createElement('div')
    notes.className = 'notes'
    notes.innerHTML = release.notes
    const links = document.createElement('p')
    links.className = 'shortcuts'
    links.append(
      link(release.apk.url, '下载 ' + release.apk.name + '（' + formatSize(release.apk.size) + '）'),
      link(release.url, '在 GitHub 查看 ↗'),
    )
    article.append(title, time, notes, links)
    return article
  }))
}

const changelog = document.querySelector('#releases')
loadReleases().then(releases => {
  if (releases.length) showLatest(releases[0])
  if (changelog) showChangelog(changelog, releases)
}).catch(() => {
  if (!changelog) return
  const message = document.createElement('p')
  message.className = 'warning'
  message.append('暂时无法读取 GitHub 上的更新日志，请直接前往 ', link(repository + '/releases', 'GitHub Releases'), ' 查看与下载。')
  changelog.replaceChildren(message)
})
