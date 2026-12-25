<p align="center"><img src="rider-plugin/src/main/resources/icons/toolWindow.svg" width="64" alt="P4Deck"></p>

<h1 align="center">P4Deck</h1>

<p align="center">JetBrains Rider 里的 P4V 风格 Perforce 工作台。</p>

<p align="center"><a href="README.md">English</a> · <b>简体中文</b></p>

![P4Deck：changelist 列表与 changelist diff](docs/images/overview.png)

JetBrains IDE 自带的 Perforce 集成围绕 IDE 自己的变更追踪：在 IDE 外（脚本、P4V、AI agent）打开的文件很久才出现，
不能按编号跳到 changelist，看 diff 也要点好几下。P4Deck 像 P4V 一样直接向 Perforce 服务器查询，
changelist 和它的 diff 一键可达。

> 状态：早期版本。在 Windows 上的 Rider 2026.3 开发和测试。插件只依赖 IntelliJ 平台，其他 JetBrains IDE
> 也许可用，但未经测试。

## 功能

**Changelist**
- Pending 和 Submitted 两个页签，直接查询服务器，不扫描本地磁盘。当前 workspace 的 pending 列表每隔几秒刷新，
  命令行里 `p4 edit` 的文件马上就能看到。
- 和 P4V 一样的范围：当前 workspace、我的所有 workspace、所有人；下拉框切换 workspace。
- 按描述、作者、workspace、路径或分支、CL 号、日期、是否 shelve 过滤，条件可用 AND / OR 组合。
- Submitted 显示的是最新的匹配结果，而不只是在最近若干条里筛：服务器无法执行的条件（描述、"包含"、OR 组合）
  会逐页往前读历史，直到凑够数量。时间范围（不限、24 小时内……一年内）可以限定搜索；状态栏显示进度，
  点 **Stop** 会停下并保留已找到的结果。
- 图标与 P4V 一致：自己的 CL 有文件为红色、空的为蓝色，其他 workspace 为黑色，已提交为灰色；
  有 shelve 时带文件夹角标。
- 熟悉的右键菜单：新建 CL、编辑描述、移动文件、shelve / unshelve / 删除 shelf、revert unchanged、revert、
  提交、删除、文件历史、详情。
- **Open In**：在 P4V 的 Workspace / Depot 树或系统文件管理器中定位文件。
- **Go to Changelist** 按编号直达；Lookup 页签可以随手放任意 CL。

**Diff**
- 整个 CL 在一个 diff 标签页里逐文件浏览。pending CL 的右侧就是真实的本地文件，Go to Declaration、
  Find Usages 和 Rider 的语义高亮都能用。
- 跳到 CL 里另一个文件时会打开那个文件的 diff；**Back / Forward** 回到跳转前的位置。
- 外层作用域固定显示在顶部；**Changed Symbols** 列出改动涉及的函数和类型。
- **Compare with Revision…** 可以和文件历史中的任意版本对比，入口在 CL 右键菜单、编辑器、文件标签页和项目视图；
  也有 Compare with Have / Head。

<img src="docs/images/diff.png" alt="CL diff：左侧为基准版本，右侧为本地文件" width="900">

**Swarm review**
- 服务器设置了 `P4.Swarm.URL`（P4V 也读这个）时，正在 review 的 CL 带角标：待 review、需修改、已通过、已关闭。
- 浏览器中打开 review、**Update Review**（重新 shelve 并追加一个版本，和 P4V 一样）、Request Review。
  请求使用当前登录的 Perforce 用户和 ticket，无需其他配置。
- 和 P4V 一样，Update Review 只做重新 shelve，由 Swarm 的服务器 trigger 生成新版本。shelve 时使用
  P4V 的程序名（`-zprog=P4V`），因为有些服务器只处理来自 P4V 的 shelve。

<img src="docs/images/swarm-menu.png" alt="正在 review 的 CL 上的 Swarm 子菜单" width="480">

**AI 辅助 review**（见下文 [Review 变更](#review-变更)）
- **Review** 页签显示 agent 写好的 review：按严重度排列的问题、分章节的导读，以及可以略过的机械改动。
  双击条目即打开 CL diff 并定位到对应行；读过的条目可以勾掉。

**给工具和 agent 的接口**，在 IDE 内置 web 服务上（默认端口 63342）：

| 请求 | 作用 |
| --- | --- |
| `GET /api/p4deck/open?path=<depot 或本地路径>&line=<行号>` | 打开文件并定位到行 |
| `GET /api/p4deck/diff?cl=<编号>&path=<文件>&line=<行号>&side=old\|new` | 打开 CL diff 并定位到文件和行 |
| `GET /api/p4deck/change?cl=<编号>` | 在工具窗口中显示 CL |
| `GET /api/p4deck/swarm?cl=<编号>` | 以 JSON 返回 CL 的 Swarm review |
| `POST /api/p4deck/swarm?cl=<编号>&action=update` | 重新 shelve 并更新 review |
| `POST /api/p4deck/swarm?cl=<编号>&action=request` | shelve 并发起 review |
| `POST /api/p4deck/review` | 在 Review 页签显示一份 review（`{review, diff}`，由 `p4review open` 发送） |

来自网页的请求会经过 IDE 的来源校验。路径通过 Perforce 解析，只能打开当前 workspace 映射内的文件。

P4Deck 与自带的 Perforce 插件并存；编辑时自动 checkout 仍交给自带插件。

## Review 变更

[`review/`](review) 目录是命令行工具 `p4review`（Node 22+，无依赖），[`skills/p4-review`](skills/p4-review/SKILL.md)
是使用它的 agent skill。对 agent 说“review 一下 CL 1234”，它会：

1. 从 Perforce 取出该 CL 的 diff（`p4review collect 1234`），每个 hunk 有一个 id；
2. 写一份 review：改动意图、按阅读顺序组织的章节导读、带严重度和证据等级的问题清单，以及可以略过的机械改动；
3. 校验（`p4review validate`）：每条引用都必须指向改动过的行，每个 hunk 都必须有归属，不会悄悄漏掉；
4. 在 Review 页签中显示（`p4review open`），或生成单文件 HTML（`p4review render --html`），
   或生成可以贴到聊天、review 评论里的 Markdown（`p4review render --md`）。

Review 里可以附带与代码挂钩的**示意图**。结构和流程用 2D 表达：Mermaid（Markdown 里也能显示）和 SVG。
图形特性或算法可以附一个实时运行的**演示（demo）**：内置几何体，配上 GLSL 材质（多 pass、深度测试、混合、
剔除）和参数滑杆，读者能直接看到 X-ray pass、dither 渐隐或剔除半径的实际效果，并动手调参数。另外还支持
3D 结构图（节点、分层、带流动动画的数据流）和沙箱内运行的交互式 HTML。这些都由页面内置的小型 WebGL 运行时
绘制，不依赖任何库，也不联网。Review 页签按 CL 列出 review，每个 CL 一个节点（也可以在 CL 右键菜单里用
**Show Review Walkthrough** 打开），每个条目单独勾选已读。在 Rider 里，带示意图的条目和章节会有一个小标记，示意图显示在正文下方，点 **Open in editor** 可以在编辑器标签页里放大查看；
不属于任何条目的示意图统一放在一个 Figures 节点下。review 没有示意图时，界面和原来完全一样。

文件写在 `~/.p4deck/reviews/<编号>/`，不会写进 workspace。

```shell
npm install -g ./review          # 或直接 node review/bin/p4review.mjs
cp -r skills/p4-review ~/.claude/skills/   # 或你的 agent 读取 skill 的目录
```

这个 skill 刻意不包含任何项目相关的规则。针对自己代码库的规则，请写在私有的 skill 里并在其中引用它。
数据格式见 [`review/schema`](review/schema)。

## 安装

1. 从 [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/37133-p4deck) 安装：在插件页点
   **Install to IDE**，或在 Rider 的 **Settings | Plugins | Marketplace** 中搜索 P4Deck。之后会像其他插件一样自动收到更新。
   - 无法访问 Marketplace 时：从 [Releases](../../releases) 下载 `p4deck-rider-<版本>.zip`，用
     **Settings | Plugins | ⚙ | Install Plugin from Disk…** 安装。从磁盘安装的插件不会自动更新。
2. 重启 Rider。
3. 确认 `p4` 命令行客户端在 `PATH` 中，工程有 Perforce 连接配置（`P4CONFIG`、`p4 set` 或环境变量），
   然后打开 **P4Deck** 工具窗口。

## 构建

需要本地安装的 Rider（2026.3 或更高；自带的 JBR 可作为 JDK）。

```shell
cd rider-plugin
./gradlew buildPlugin -PriderPath=<Rider 安装目录>
```

`p4review` 的测试：`cd review && npm test`。

插件 zip 输出到 `rider-plugin/build/distributions/`。`./gradlew runIde -PriderPath=...` 启动加载了插件的沙盒 Rider，
`-PrunIdeProject=<目录>` 在其中打开工程。`riderPath` 也可以写在 `~/.gradle/gradle.properties` 里。

## 参与贡献

欢迎 issue 和 pull request。先启用仓库里的 git hook：

```shell
git config core.hooksPath .githooks
```

hook 会运行 `scripts/check-leaks.mjs`，拦截本地绝对路径、内网地址、邮箱地址和非 noreply 的提交邮箱，
以及你写在 `~/.p4deck/leakwords.txt`（不在仓库里）中的词。测试数据必须是虚构的，例如 `//depot/main/...`。

## 许可证

[Apache License 2.0](LICENSE)
