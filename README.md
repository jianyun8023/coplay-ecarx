# CoPlay 官网

[coplay.jianyun.run](https://coplay.jianyun.run) 的源码，包括介绍页、车机安装指南、网页版用户手册和更新日志。这个分支只放网站，和 `dev` 上的应用代码没有共同历史。手册正文以 `dev` 上的[车主使用说明](https://github.com/jianyun8023/coplay-ecarx/blob/dev/docs/USER-GUIDE.zh-CN.md)为准，改动后同步网页版。

## 目录

| 路径 | 内容 |
| --- | --- |
| `public/` | 原样上传的静态文件：`index.html`、`install.html`、`guide.html`、`changelog.html`、脚本、样式、图片和视频 |
| `public/images/` | 网站专用的截图、示意图和视频封面。`setup-guide` 与 `settings-*` 是在 OP3car 台架上截取的 CoPlay 1.0.1（v20）界面 |
| `public/docs/screenshots/` | 从 `dev` 的 `docs/screenshots/` 复制的截图 |
| `worker.js` | 只处理 `/media/*`，按 `Range` 返回 206 |
| `check.mjs` | 检查页面引用的本地文件是否都在 `public/` 里，缺文件时部署失败 |

更新日志和下载地址不随页面发布。`releases.js` 在访客浏览器里读取 GitHub Releases API，只列出附带 `CoPlay-*.apk` 的正式版本，结果在当前标签页缓存 10 分钟。应用发布新版本后无需改动这个分支。下载按钮会换成最新 APK 的 GitHub 直链，读取失败时仍指向 GitHub 的最新版本页。

## 本地预览

工具由 `mise.toml` 固定，首次使用先执行 `mise trust`。

```sh
mise exec -- npm ci
mise exec -- npm run dev      # 先运行 check.mjs，再在 http://localhost:8787 预览
```

`public/` 下的页面也可以直接用浏览器打开，但视频的 Range 处理只在 `npm run dev` 下生效。

## 发布

推送到 `pages` 分支后，[部署工作流](.github/workflows/deploy.yml)运行 `wrangler deploy`，把 `public/` 发布到 Worker `coplay-site`，绑定域名 `coplay.jianyun.run`。`workers.dev` 与预览地址已关闭。

工作流读取两个仓库密钥：

| 密钥 | 内容 |
| --- | --- |
| `CLOUDFLARE_API_TOKEN` | Cloudflare API 令牌，按「编辑 Cloudflare Workers」模板创建，限定到网站所在账号和 `jianyun.run` 区域 |
| `CLOUDFLARE_ACCOUNT_ID` | 该账号的 ID |

令牌失效或被撤销后，在 Cloudflare 重新创建，再用 `gh secret set CLOUDFLARE_API_TOKEN` 更新。部署失败时在 Actions 里重新运行最近一次的部署。

Workers 静态资源不支持 Range 请求，Safari 播放视频需要 206 响应，所以 `/media/*` 先经过 `worker.js`，其余路径直接由静态资源处理。

## 同步截图

`dev` 更新了截图后，在本分支的检出里执行：

```sh
git fetch origin dev
for f in public/docs/screenshots/*; do git show "origin/dev:docs/screenshots/${f##*/}" > "$f"; done
```

页面新引用了截图时，先把文件从 `dev` 复制到 `public/docs/screenshots/`，再运行 `npm run check`。

## 车机安装指南

`public/install.html` 与 `public/images/install/` 对应工作区《领克 820A 车机积木下载器 U 盘安装图解》的八步流程。示意图转为 WebP，二维码保留 PNG。下载入口指向[积木项目](https://jimu.uestcit.com/#/download)，工具变更时对照[安装说明](https://jimu.uestcit.com/#/guide)和[下载器首页原图](https://github.com/a437936609/jimu-download/blob/main/docs/screenshots/01-main.webp)检查菜单名称。已有安装能力的用户应跳过整个流程，直接安装 CoPlay。

[车主整理的年款](https://www.yoojia.com/dongtai/1851636002)仅用于初筛。[2023 款 01](https://info.xcar.com.cn/202208/news_2067726_1.html) 和 [2023 款 05](https://www.ithome.com/0/681/295.htm) 已换用 8155。实测范围以项目记录为准，见 [753 平台笔记](https://github.com/jianyun8023/coplay-ecarx/blob/dev/docs/ECARX_753_PLATFORM_NOTES.zh-CN.md)。
