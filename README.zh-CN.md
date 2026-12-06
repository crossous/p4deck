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
- 图标与 P4V 一致：自己的 CL 有文件为红色、空的为蓝色，其他 workspace 为黑色，已提交为灰色；
  有 shelve 时带文件夹角标。
- 熟悉的右键菜单：新建 CL、编辑描述、移动文件、shelve / unshelve / 删除 shelf、revert unchanged、revert、
  提交、删除、文件历史、详情。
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

<img src="docs/images/swarm-menu.png" alt="正在 review 的 CL 上的 Swarm 子菜单" width="480">

**给工具和 agent 的接口**，在 IDE 内置 web 服务上（默认端口 63342）：

| 请求 | 作用 |
| --- | --- |
| `GET /api/p4deck/open?path=<depot 或本地路径>&line=<行号>` | 打开文件并定位到行 |
| `GET /api/p4deck/diff?cl=<编号>&path=<文件>&line=<行号>` | 打开 CL diff 并定位到文件 |
| `GET /api/p4deck/change?cl=<编号>` | 在工具窗口中显示 CL |
| `GET /api/p4deck/swarm?cl=<编号>` | 以 JSON 返回 CL 的 Swarm review |
| `POST /api/p4deck/swarm?cl=<编号>&action=update` | 重新 shelve 并更新 review |
| `POST /api/p4deck/swarm?cl=<编号>&action=request` | shelve 并发起 review |

来自网页的请求会经过 IDE 的来源校验。路径通过 Perforce 解析，只能打开当前 workspace 映射内的文件。

P4Deck 与自带的 Perforce 插件并存；编辑时自动 checkout 仍交给自带插件。

## 安装

1. 从 [Releases](../../releases) 下载 `p4deck-rider-<版本>.zip`。
2. 在 Rider 中：**Settings | Plugins | ⚙ | Install Plugin from Disk…**，选择 zip，重启。
3. 确认 `p4` 命令行客户端在 `PATH` 中，工程有 Perforce 连接配置（`P4CONFIG`、`p4 set` 或环境变量），
   然后打开 **P4Deck** 工具窗口。

## 构建

需要本地安装的 Rider（2026.3 或更高；自带的 JBR 可作为 JDK）。

```shell
cd rider-plugin
./gradlew buildPlugin -PriderPath=<Rider 安装目录>
```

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
