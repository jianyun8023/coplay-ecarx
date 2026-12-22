const themeKey = 'coplay-theme'
const buttons = document.querySelectorAll('[data-theme]')
function savedTheme() {
  try {
    return localStorage.getItem(themeKey) === 'dark' ? 'dark' : 'light'
  } catch {
    return document.body.classList.contains('dark') ? 'dark' : 'light'
  }
}
function applyTheme(theme) {
  document.body.classList.toggle('dark', theme === 'dark')
  for (const item of buttons) item.setAttribute('aria-pressed', item.dataset.theme === theme)
  for (const image of document.querySelectorAll('[data-screen]')) {
    const src = 'docs/screenshots/' + image.dataset.screen + '-' + theme + '-api28.webp'
    if (image.getAttribute('src') !== src) image.src = src
  }
}
for (const button of buttons) {
  button.onclick = () => {
    try {
      localStorage.setItem(themeKey, button.dataset.theme)
    } catch {}
    applyTheme(button.dataset.theme)
  }
}
applyTheme(savedTheme())
addEventListener('pageshow', event => {
  if (event.persisted) applyTheme(savedTheme())
})
addEventListener('storage', event => {
  if (event.key === themeKey) applyTheme(savedTheme())
})

const modes = document.querySelectorAll('.modes button')
for (const choice of modes) {
  choice.onclick = () => {
    for (const item of choice.parentElement.querySelectorAll('button')) {
      item.setAttribute('aria-pressed', item === choice)
      const panel = document.getElementById(item.getAttribute('aria-controls'))
      panel.hidden = item !== choice
      if (panel.hidden) panel.querySelector('video')?.pause()
    }
  }
}

for (const video of document.querySelectorAll('.clip video')) {
  const play = video.nextElementSibling
  video.controls = false
  play.onclick = () => {
    video.controls = true
    play.hidden = true
    video.play().catch(error => {
      if (error.name !== 'AbortError') {
        play.hidden = false
        play.querySelector('span').textContent = '播放失败，点击重试'
      }
    })
  }
  video.onended = () => {
    video.controls = false
    play.hidden = false
    play.querySelector('span').textContent = '↻  再看一次'
  }
}

const viewer = document.querySelector('dialog')
const preview = viewer.querySelector('img')
let slides = []
let current = 0
function showSlide(index) {
  current = (index + slides.length) % slides.length
  const image = slides[current]
  preview.src = image.src
  preview.alt = image.alt
  viewer.querySelector('output').textContent = image.alt + ' · ' + (current + 1) + ' / ' + slides.length
}
for (const image of document.querySelectorAll('.zoom img')) {
  image.parentElement.onclick = () => {
    const gallery = image.closest('#navigation, .gallery, .manual')
    slides = [...gallery.querySelectorAll('.zoom img')]
    showSlide(slides.indexOf(image))
    viewer.showModal()
  }
}
viewer.querySelector('.close').onclick = () => viewer.close()
viewer.onclick = event => {
  if (event.target === viewer) viewer.close()
}
viewer.querySelector('.pager button:first-child').onclick = () => showSlide(current - 1)
viewer.querySelector('.pager button:last-child').onclick = () => showSlide(current + 1)
viewer.onkeydown = event => {
  if (event.key === 'ArrowLeft') showSlide(current - 1)
  if (event.key === 'ArrowRight') showSlide(current + 1)
}

const search = document.querySelector('#search')
if (search) {
  const checks = document.querySelectorAll('.checklist input')
  const progress = document.querySelector('progress')
  function updateProgress() {
    const done = [...checks].filter(item => item.checked).length
    progress.value = done
    document.querySelector('#done').textContent = done === checks.length
      ? '准备就绪，享受无线 CarPlay' : '已完成 ' + done + ' / ' + checks.length
  }
  checks.forEach(item => item.onchange = updateProgress)
  document.querySelector('#reset').onclick = () => {
    checks.forEach(item => item.checked = false)
    updateProgress()
  }
  updateProgress()

  const chapters = [...document.querySelectorAll('.manual section')]
  const links = [...document.querySelectorAll('aside nav a')]
  const contents = document.querySelector('.contents')
  contents.open = innerWidth > 900
  const normalize = text => text.toLowerCase().replace(/[\s-]/g, '')
  const filters = [...document.querySelectorAll('.filters button')]
  const groups = [...document.querySelectorAll('.issues > div')]
  function filterIssues(category, query) {
    filters.forEach((button, i) => button.setAttribute('aria-pressed', category === i))
    groups.forEach((group, i) => {
      const matchGroup = normalize(group.querySelector('h3').textContent).includes(query)
      for (const issue of group.querySelectorAll('details')) {
        issue.hidden = !matchGroup && !normalize(issue.textContent).includes(query)
      }
      group.hidden = (category !== 0 && category !== i + 1) || !group.querySelector('details:not([hidden])')
    })
  }
  filters.forEach((button, i) => {
    button.onclick = () => {
      filterIssues(i, '')
    }
  })
  search.oninput = () => {
    const query = normalize(search.value)
    contents.open = true
    filterIssues(0, query)
    document.querySelector('.filters').hidden = !!query
    let count = 0
    chapters.forEach((chapter, i) => {
      const match = normalize(chapter.textContent).includes(query)
      links[i].hidden = chapter.hidden = !match
      if (match) count++
    })
    if (query && groups.every(group => group.hidden)) filterIssues(0, '')
    if (query) {
      const map = [...document.querySelectorAll('.map-info p')].find(item => normalize(item.textContent).includes(query))
      const button = [...modes].find(item => normalize(item.textContent).includes(query))
      if (button) button.click()
      else if (map) document.querySelector('[aria-controls="' + map.id + '"]').click()
    }
    document.querySelector('#matches').textContent = !query ? '' :
      count ? '找到 ' + count + ' 个章节' : '未找到，请换个关键词'
  }
  search.onkeydown = event => {
    if (event.key === 'Enter') links.find(link => !link.hidden)?.click()
  }
  function reveal(hash) {
    const heading = document.getElementById(hash.slice(1))
    if (heading?.closest('[hidden]')) {
      search.value = ''
      search.oninput()
    }
  }
  document.querySelectorAll('a[href^="#"]').forEach(link => {
    link.addEventListener('click', () => reveal(link.hash))
  })
  window.addEventListener('hashchange', () => {
    reveal(location.hash)
    document.getElementById(location.hash.slice(1))?.scrollIntoView()
  })
}
