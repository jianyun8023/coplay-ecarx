---
version: alpha
name: CoPlay
description: "领克 01 ECARX 753 横屏车机界面设计规范；大字、低密度、一眼可辨。"
colors:
  primary: "#E0BF8E"
  dark:
    background: "#0D0E11"
    header: "#101115"
    surface: "#17181C"
    surface-top: "#212226"
    panel: "#1C1D21"
    panel-top: "#2C2D31"
    secondary-action: "#292A2E"
    secondary-action-top: "#35363A"
    selected: "#3A3228"
    text: "#F8F9FA"
    secondary-text: "#A1A2A6"
    outline: "#303136"
    accent: "#E0BF8E"
    primary: "#D0B187"
    primary-end: "#C09F70"
    on-primary: "#100B06"
    focus: "#E0BF8E"
    success: "#8AF35A"
    warning: "#E8BE7A"
    danger: "#CE9290"
    danger-surface: "#352629"
  light:
    background: "#F0F5FB"
    surface: "#FFFFFF"
    surface-top: "#F7FAFE"
    panel: "#E8F0F9"
    panel-top: "#F7FAFE"
    selected: "#DCEBFA"
    text: "#14263B"
    secondary-text: "#536A82"
    outline: "#D3E0EE"
    primary: "#0069ED"
    primary-end: "#0073F0"
    on-primary: "#FFFFFF"
    focus: "#005FB8"
    success: "#007A4F"
    warning: "#8A4E00"
    danger: "#B82E43"
    danger-surface: "#FBE5E9"
typography:
  key-value: {fontFamily: "sans-serif", fontSize: 52px, fontWeight: 700, lineHeight: 1.15}
  page-title: {fontFamily: "sans-serif", fontSize: 36px, fontWeight: 700, lineHeight: 1.2}
  section-title: {fontFamily: "sans-serif", fontSize: 30px, fontWeight: 600, lineHeight: 1.25}
  action: {fontFamily: "sans-serif", fontSize: 28px, fontWeight: 600, lineHeight: 1.25}
  row-title: {fontFamily: "sans-serif", fontSize: 28px, fontWeight: 600, lineHeight: 1.25}
  category: {fontFamily: "sans-serif", fontSize: 26px, fontWeight: 600, lineHeight: 1.25}
  current-value: {fontFamily: "sans-serif", fontSize: 24px, fontWeight: 500, lineHeight: 1.25}
  body: {fontFamily: "sans-serif", fontSize: 22px, fontWeight: 400, lineHeight: 1.4}
  status: {fontFamily: "sans-serif", fontSize: 22px, fontWeight: 600, lineHeight: 1.25}
  detail: {fontFamily: "sans-serif", fontSize: 20px, fontWeight: 400, lineHeight: 1.4}
spacing:
  xs: 8px
  sm: 12px
  md: 16px
  lg: 24px
  xl: 32px
  page-edge: 40px
  hit-target: 64px
  row-min-height: 88px
  rail-width: 280px
  settings-max-width: 1360px
  quick-max-width: 1000px
  quick-tile-height: 144px
  icon-inline: 28px
  icon-action: 36px
rounded:
  control: 16px
  card: 28px
  dark-control: 20px
  dark-card: 23px
  dark-tile: 19px
  overlay: 28px
  pill: 999px
motion:
  press: {duration: 100ms, timingFunction: ease-out}
  panel: {duration: 160ms, timingFunction: ease-out}
components:
  button-primary-dark: {backgroundColor: "{colors.dark.primary}", textColor: "{colors.dark.on-primary}", typography: "{typography.action}", rounded: "{rounded.dark-control}", padding: "{spacing.sm}", height: "{spacing.hit-target}"}
  button-primary-light: {backgroundColor: "{colors.light.primary}", textColor: "{colors.light.on-primary}", typography: "{typography.action}", rounded: "{rounded.control}", padding: "{spacing.sm}", height: "{spacing.hit-target}"}
  button-secondary-dark: {backgroundColor: "{colors.dark.secondary-action}", textColor: "{colors.dark.text}", typography: "{typography.action}", rounded: "{rounded.dark-control}", padding: "{spacing.sm}", height: "{spacing.hit-target}"}
  button-secondary-light: {backgroundColor: "{colors.light.panel}", textColor: "{colors.light.text}", typography: "{typography.action}", rounded: "{rounded.control}", padding: "{spacing.sm}", height: "{spacing.hit-target}"}
  button-danger-dark: {backgroundColor: "{colors.dark.panel}", textColor: "{colors.dark.danger}", typography: "{typography.action}", rounded: "{rounded.dark-control}", padding: "{spacing.sm}", height: "{spacing.hit-target}"}
  button-danger-light: {backgroundColor: "{colors.light.danger-surface}", textColor: "{colors.light.danger}", typography: "{typography.action}", rounded: "{rounded.control}", padding: "{spacing.sm}", height: "{spacing.hit-target}"}
  settings-row-dark: {backgroundColor: "{colors.dark.surface}", textColor: "{colors.dark.text}", typography: "{typography.row-title}", padding: "{spacing.lg}", height: "{spacing.row-min-height}"}
  settings-row-light: {backgroundColor: "{colors.light.surface}", textColor: "{colors.light.text}", typography: "{typography.row-title}", padding: "{spacing.lg}", height: "{spacing.row-min-height}"}
  quick-tile-dark: {backgroundColor: "{colors.dark.panel}", textColor: "{colors.dark.text}", typography: "{typography.action}", rounded: "{rounded.dark-card}", padding: "{spacing.lg}", height: "{spacing.quick-tile-height}"}
  quick-tile-light: {backgroundColor: "{colors.light.panel}", textColor: "{colors.light.text}", typography: "{typography.action}", rounded: "{rounded.card}", padding: "{spacing.lg}", height: "{spacing.quick-tile-height}"}
---

# CoPlay 车机界面设计规范

## Overview

CoPlay 是 Android 9 / API 28、ECARX 753 / 高通 820A 上的 CarPlay 连接与控制应用。本规范覆盖 CoPlay 自绘的首页、设置、快捷控制、画面调节、连接引导、对话框和 App 标识；不改投屏内容、仪表屏安全区、原车按键语义或连接协议。保持原生 Android Views / XML / ViewBinding，不为设计迁移 UI 框架。

**首要目标：坐在正常驾驶位置，第一眼知道当前状态、下一步怎么操作。** 暗色主题采用低反光炭灰表面、香槟金主动作和清晰的状态图标。

实拍暴露出三个问题：快捷弹层和六张卡挤在地图中央；首页连接卡的大面积装饰压缩了导航、媒体和车辆数据字号；设置页留白多，但小卡、开关和长说明堆叠。本文件保留全应用的大字与低密度目标，并在「设置页与设备弹窗 v2」中记录本次已落地的规范。**实现、自动化布局检查和一加 3 模拟环境验证均不代表已通过 ECARX 753 实车验收。**

## Colors

暗色主页、设置、引导、通用弹窗、快捷控制和画面调节使用同一套炭灰材质。卡片、二级面板和按钮采用低对比度的垂直渐变。日间继续使用冷白表面和蓝色主动作。

- 背景、卡片、交互填充分三层。亮色不靠纯白大面积炫光，暗色不把说明文字压到低对比；照片上的反光不当作颜色取样。
- 正常文字与背景目标至少 **4.5:1**，控件状态、焦点等必要边界至少 **3:1**；车上仍以可读性实测为准，渐变和叠加层须检查最差位置。
- 主题强调色用于主动作、选中与连接相关强调；已连接、警告、错误分别带文字和形状提示，绝不只靠颜色。危险色只用于会中断会话的动作和需要处理的失败。
- 通用对话框使用实色面板与遮罩，不让底图纹理穿透文字；快捷控制使用半透明渐变面板，保留投屏画面作为背景。遮罩不改变投屏内容。
- YAML 的 `outline` 表示装饰性表面边界，不作为焦点或选中态的唯一信号。交互状态使用主题强调描边、勾选、文字与 3dp 焦点环；对比度目标仍需在实际渐变背景上核查。

## Typography

YAML 中的 `px` 是规范格式认可的设计标尺：在 **160 dpi、字体缩放 1.0** 的 753 基准上，标注数字与 Android `sp`（文字）或 `dp`（布局）同值。**实现不用硬编码物理 px**；字体跟随系统缩放，不覆盖用户的 `fontScale`。高度标值按最小值使用，大字允许增高或滚动。

- 使用 Android 系统无衬线：拉丁数字/英文用系统 Roboto 系列，简繁中文用系统 CJK 回退。正文 400，动作/分类 600，标题/关键数字 700；API 28 无实际 600 时用系统 medium，避免伪粗体。不要压缩 CJK 字距或换用装饰字体。
- 52sp 给下一转向距离及主要车辆数值；数值与单位相邻，单位不小于 22sp。同列数值尽量等宽数字，系统不支持时保持稳定对齐。
- 页面标题 36sp、卡片标题 30sp；按钮和设置行 28sp，分类 26sp，右侧当前值 24sp，说明和状态 22sp。20sp 仅用于次要详情，不能承载首屏必须读到的动作、状态或警告。
- 动作优先一行，说明最多两行后进入详情；中文、繁中和较长英文均试排。不缩字、不裁切关键字；歌名等允许省略，但不能省略动作或失败原因。

## Layout

**基准 1920 × 1080 横屏。** 以实际窗口和系统栏 insets 计算可用内容区，保留原车状态/空调栏占用；同时覆盖约 1920 × 944 的内容视口，不能假设总能全屏。以 8dp 为主间距节奏，通常 40dp 页边距、24dp 区块间距。采用大块对齐和留白，不用小间距硬塞内容。

| 页面 | 布局原则 |
|---|---|
| 首页 | 深浅主题共用按实际视口伸缩的布局，保留各自的卡片材质、插画和内部样式。宽屏连接卡宽约 39%，右侧导航／媒体与车况按约 60∶40 分配高度，两列底边对齐；紧凑窗口纵向滚动。首屏一条状态和一个主动作；已连接强调「打开 CarPlay」，未连接显示明确下一步。最多 4 个车况指标，每项一标签、一数值、一单位；不挤字，必要时从 4 减到 2。 |
| 设置 | 左栏目标 280dp，图标+文字；右侧靠前对齐，目标宽度上限 1360dp，按可用空间流式布局。设置行至少 88dp；标签左、值/开关右，分组而非卡片套卡片。首屏优先高频项目，详细解释展开或进独立页。 |
| 快捷控制 | 四张卡片按 2×2 排列，面板最大宽度 1000dp，卡片至少 144dp 高、间距至少 16dp。暗色卡片沿用主页车况卡片的哑光渐变。窄屏可排成单列，高度不足可滚动。右上角 × 的触区为 64dp，读屏名称为「关闭」。右下角的「断开并退出」随文字宽度伸缩，左右各留 28dp，与卡片共用 20dp 圆角。 |
| 引导、画面调节、诊断 | 逐步或逐组呈现；一屏一个主任务，底部动作不被系统栏与键盘盖住。诊断的原始日志和技术参数只放详情，保留复制/导出能力。 |

交互目标最小 **64 × 64dp**，设置整行可点，控件的视觉尺寸不等于触区。相邻动作间隔至少 12dp；不能放大的场景减少同屏动作或换行。保留真实触摸、键盘和方向键的焦点顺序，不以长按作为唯一入口。4 项车况是布局上限；快捷控制为四个入口和独立的「断开并退出」动作，不补占位格。

## Elevation & Depth

优先靠不透明表面、边界、留白和分组建立层次。常规设置行无阴影；只有浮在地图上的弹层、菜单和对话框可以用轻阴影。夜间禁止大面积强光晕、动态模糊、低对比透明卡；连接标识的光效可以省略，不得占用信息面积。

## Shapes

暗色一级卡片圆角 23dp，二级卡片 19dp，主按钮 20dp。亮色设置行与分段选项圆角 16dp，设置卡片、通用弹窗和底部按钮圆角 28dp。页头返回、搜索等短动作可用药丸，整行设置保留矩形轮廓。开关与焦点环保留清楚外轮廓；推荐 **3dp 焦点描边**，同时用背景/形状变化区别「获得焦点」与「已选中」。

## Motion & Micro-interaction

按下约 100ms、弹层开合约 160ms；动画不是状态成立的条件，关闭系统动画后所有结果仍清楚。不要用无限发光或循环动画填满首页，不做依赖 820A 高帧率的模糊变形。连接中可用小型活动提示，但必须一直有明确文字；失败或超时要停止动画并给可恢复动作。按下、焦点、选中、禁用、忙碌分别可辨；处理期间防重复提交，不把 App 冻结当作反馈。

## Voice & Content Strategy

默认随系统，维护简体、繁体和英文。先写状态，再写下一步；首屏尽量不出现协议名、日志字段、长因果解释。别把「默认」「自动」写成无法区分的灰色标签，没有传感器数据显示「暂无数据」，不显示成 0。

| 场景 | 建议文案与表达 |
|---|---|
| 未连接 / 准备中 | 「未连接」+「连接 iPhone」；连接时显示「正在连接 iPhone…」，只有明确知道卡在哪步，再补「正在等待车机热点」。 |
| 已连接 | 「CarPlay 已连接」；可用一行次要信息说明 USB 或无线。主按钮「打开 CarPlay」。 |
| 暂不可用 / 失败 | 「车机热点未开启」+「打开热点设置」；「连接超时」+「重试」。不以短暂 Toast 作为失败的唯一解释。 |
| 返回与退出 | 「回 CoPlay 主页」「回车机桌面」保持会话；「断开并退出」结束会话。危险路径明确后果，不复用相同图标或含混的「退出」。 |
| 设置变更 | 立即生效、下次连接生效、需要权限三者用明确文字区分。保存失败保留可修改内容，不只变更颜色。 |

## Components

### App 标识与图标

- 名称使用 **CoPlay**；沿用现有 C / 播放符号品牌，不冒用 Apple、CarPlay 或领克标志。车机桌面图标、App 启动图和 App 内品牌标识保持同一轮廓，保留明暗可辨的背景与安全留边；系统桌面图标与 CarPlay 内可自定义车标不是同一资源。
- 优先同系列 Android 矢量图标：行内 28dp、主要动作 36dp，导航箭头/关键标记可更大。基准 24 单位网格线宽约 2；保持视觉重量统一。图标背板不代替热区；陌生、危险或易混淆动作必须配文字。装饰图标从读屏树隐藏，纯图标按钮有明确的无障碍名称。

### 按钮、设置行、开关

- 首屏仅一个主动作，普通返回/关闭为次动作。测试默认、聚焦、按下、禁用、忙碌；危险按钮不只用红色，还用明确动词和独立图标。保留现有退出保护行为，改动确认逻辑需单独评审。
- 设置行可点击区域包括标签和值；开关区与整行点击应只触发一次状态变化，读屏公布名称与开/关。分段选项显示选中形状与文字，不只上色。选项过长改用列表，不缩放文字。
- 状态条、空状态、错误卡、权限警告、处理中和需要重连提示必须有文本，并配合图标或边界；只在状态真正变化时读屏播报，不按轮询频率重复播报。

### 卡片与弹层

- 导航卡：箭头、距离、道路/方向构成第一视觉层；未导航时不显示占位的 0 米。媒体卡：曲名高于歌手和进度，播放/暂停优先；车辆卡只取必要读数，避免装饰仪表盘抢走数值。
- 车辆指标的小图标使用主题强调色，有告警时使用对应的状态色。
- 快捷卡第一行放「日夜切换」和「CoPlay 设置」，第二行放「返回 CoPlay 主页」和「返回车机桌面」。每张卡使用一个图标和一个标题，日夜卡额外显示当前模式。「断开并退出」单列为底部按钮。画面调节位于显示设置。
- 对话框标题说明任务，底部按钮保持稳定；车机长文可滚动，确认按钮与取消不挤成手机式小按钮。与底层页面视觉隔离；关闭后把焦点还给触发控件。

### 首页素材与状态

连接卡使用领克 01、05 的完整车身图，浅色主题搭配柔光，深色主题降低饱和度并添加投影。车型未知时隐藏车图。设备名称只出现在可点击的设备行。待机显示「等待连接」，认证缺失时保留导入入口。

导航与媒体空态采用低对比度的路线和唱片插图。连接后没有路线或曲目时，保留居中插画，底部显示等高的返回入口和播放控制。播放与暂停共用封面、曲目和单行进度布局，暂停状态仅在卡片标题旁显示一次。车辆读数缺失时只显示「—」，有读数时数字大于单位。

### 设置页与设备弹窗 v2（2026-11-24）

素材来源为用户提供的 `CoPlay_设置页与弹窗_独立素材包_v2`。素材包的表面、状态、图标及示例内容供设计参考。当前使用由 `smartphone`、`hotspot`、`network` 和 `plus` 转换的 `ic_settings_*` VectorDrawable。图标保留 24 单位网格和 1.8 单位圆角描边，由主题着色。所有文案保持原生可本地化文本。

**设置页：**页头固定；左栏保留六个分类与底部连接状态，右侧分类内容独立滚动。左栏基准宽 280dp，随字体缩放扩宽；右侧最大 1360dp、靠起始边对齐，避免栏间额外留白。沿用共享页头与卡片材质，设置行使用无独立阴影的轻渐变。实际外边距与栏间距来自 `CoPlayTokens.Space`（横向 38dp、栏间 28dp），常规行至少 88dp。

- 连接方式显示图标、标题及选中勾选与描边；文字放不下时改为纵向列表，不省略选项。
- 热点信息与读取入口在同一行，窄屏时读取入口下移；自动热点开关保留短说明，完整说明放入「更多热点设置」。保存热点信息为本区主动作，权限缺失等真实提示仍保留在操作附近。
- 开关整行作为一个触控与读屏入口，白色滑块配主题色轨道；点击行或开关位置只切换一次。

**设备弹窗：**使用原生单选列表，内容高度不足时列表滚动，底部取消和确认按钮保持可见。面板最大宽 860dp，且不超过显示宽度的 88%；标题区内边距 24dp、列表与按钮区 20dp。设备行至少 88dp，双按钮等宽、间距 12dp、最小高 72dp；关闭按钮触区为 64dp。窗口遮罩强度 0.6，配对入口关闭系统 elevation 与状态动画，避免列表边缘出现被裁切的阴影。

| 状态或动作 | 实现约定 |
|---|---|
| 打开 | 从真实已配对设备加载；仅当已保存地址仍在列表时预选，不默认选择第一项。重名设备保留地址尾部区分。 |
| 选中 | 只更新本次草稿；背景、边框和勾选同时变化，弹窗保持打开。 |
| 确认 | 设置入口显示「使用此设备」并保存；已有待连接流程显示「连接设备」，保存后继续原流程，不在设置中静默重连。 |
| 未选择 / 空列表 | 确认按钮禁用且使用次级表面；空列表显示配对说明，仍提供「配对新设备」。 |
| 配对 | 作为列表中的独立入口打开现有蓝牙配对流程，不提交当前选择草稿。 |
| 取消 / 关闭 | 丢弃草稿、清除待连接请求，已保存设备不变。 |

弹窗标题 28sp、设备名 24sp、设备数量或空态说明 22sp；主动作 28sp，次动作沿用共享按钮的 26sp（字体缩放 >=1.25 时基础值为 20sp）。这些是当前实现值；是否满足正常驾驶坐姿下的可读性仍以实车验收为准。连接进度与失败处理继续由已有连接流程呈现，弹窗不伪造「连接中」或「已连接」状态。

**验证记录：**本次完成 ARM64 构建、相关 UI/热点/共享弹窗回归及 Android lint（沿用现有 baseline，仍有 warnings）。一加 3 车机模拟环境为 Android 9/API 28、1920×1080、160 dpi，已检查深浅主题、选择不自动提交、取消后不保存。自动截图覆盖简中、繁中、英文，以及 1920×944 / 1280×720（1.3 字体缩放）；侧栏测试另覆盖 1920×1080。截图为布局检查，未建立 golden 基准；753 实车触摸、焦点顺序、反光与驾驶坐姿可读性、真实连接流程仍待验收。

### Android 落点

- [CoPlayTokens.kt](app/src/main/kotlin/run/jianyun/coplay/ui/tokens/CoPlayTokens.kt) 管理配色、材质与弹窗尺寸；[CoPlayUiTokens.kt](app/src/main/kotlin/run/jianyun/coplay/ui/tokens/CoPlayUiTokens.kt) 和 [CoPlayAutomotiveText.kt](app/src/main/kotlin/run/jianyun/coplay/ui/components/CoPlayAutomotiveText.kt) 管理既有车机尺寸与字号角色。共享语义引用同一 token，不在页面内散落魔法值。
- [SettingsShell.kt](app/src/main/kotlin/run/jianyun/coplay/ui/settings/SettingsShell.kt) 负责固定栏与独立滚动；`CoPlayArtwork.settingsRowSurface` 统一设置行、选项和弹窗列表的材质。`SettingsPageController` / `ConnectionSetupController` 组合页面，`AppDialogs.showDevicePicker` 负责草稿选择，`SessionController.choosePhone` 保留设备读取、保存与继续连接的边界。
- 回归入口为 `ChooseIphoneBluetoothDialogTest`、`DevicePickerScreenshotsTest`、`SettingsRailFitScreenshotTest` 以及既有热点、日夜模式和分辨率弹窗测试。截图生成于 `app/build/reports/device-picker-ui`、`app/build/reports/settings-rail-ui`。UI 变更与协议、连接架构改动分开提交。

## Do's and Don'ts

- **做：**先卡住字号、对比、触区和信息层级，再决定卡片数量；用正常驾驶坐姿验证，停车操作。明暗主题、简繁英、系统栏可见/隐藏、默认与加大字体都要测。
- **做：**对同一提交构建的 APK，在 753 上检查首页未连接/已连接、快捷四入口与断开动作、设置行与开关、连接中/失败/恢复。从正常坐姿不探身、不再看第二遍就能辨认主要信息；再检查文本没有裁切、右侧动作没越界、触区和焦点正确。没有实车证据就标「待验收」。
- **做：**保留明暗和关键状态的前后截图；自动检查字号/热区/可见性，有基准图比较才称 golden。记录实际可用视口、字体缩放、主题和构建提交。
- **不做：**整页统一乘字号、让 Gradle 或 UI 截图绿灯替代实车、堆叠装饰卡片、把手机式紧凑布局直接放大、借 redesign 改连接行为、在驾驶中测试。
