# 南师一览

南师一览（NYNU Campus）是为南阳师范学院（南阳师范 / NYNU）学生开发的**非官方** Android 校园助手，使用 **Kotlin、Jetpack Compose、Go、SQLite** 构建。打开首页就能看到下一节课，还可以查空教室、看洗衣机是否空闲，或翻翻校园猫的相册。仓库同时提供 Android 客户端与自建服务端 Go 源码。

**[下载 0.2.4 APK](https://github.com/dfkevin6688/NYNU-Campus-Kotlin/releases/download/v0.2.4/nynu-campus-0.2.4-8.apk)** · [全部版本](https://github.com/dfkevin6688/NYNU-Campus-Kotlin/releases) · [Android 构建指南](docs/从源码构建与验证.md) · [Go 服务端说明](server-go/README.md) · Android 8.0 及以上

## 0.2.4 更新亮点

| 首页 | 周课表 | 洗衣服务 |
| :---: | :---: | :---: |
| <img src="docs/images/home-preview.png" alt="首页展示正在上的课和今日安排" width="230"> | <img src="docs/images/timetable-preview.png" alt="按周查看课程、时间和上课地点" width="230"> | <img src="docs/images/laundry-preview.png" alt="查看收藏的洗衣机是否空闲" width="230"> |

截图中的课程与设备状态均为模拟数据。南师一览 0.2.4（8）适用于 Android 8.0 及以上。已安装 0.2.3 正式版的用户可直接覆盖安装。本次应用内更新可自行选择安装时间。

- 首页显示正在上课或即将开始的课程、地点和开课时间。今日课程卡片接着显示当天的安排。
- 「我的 → 桌面小组件」可以添加和配置九种组件：下一节课、今日课程、本周课表、学习待办、宿舍电量、今日饮水、常用洗衣机、校园快捷服务和校园风景课程。常用尺寸可显示不同详略，待办详情和房间号支持隐藏。
- 减少桌面组件刷新时的重复读取。退出校园账号时，桌面上的私人信息会被清除或替换为登录提示。
- 修复学习通同学期换号时沿用旧作业、U净旧订单状态串到新会话，以及慧生活退出失败时提示不准确或保留旧摘要的问题。
- 图书馆馆藏查询失败时可以重试。未查到馆藏时显示空状态，避免把查询失败误当成零库存。

公开源码仍只附带三栋虚拟楼的合成样例地图，用于 Debug/Perf 构建与测试；真实校园底图和路网不进入仓库。正式版通过自建服务端受控下载基础地图与高清扩展包，下载需要客户端已登录并携带有效设备凭据。

## 核心功能

- **今天 / 课表**：下一节课与开课倒计时、学习待办、按周查看课表，支持回到本周、字号与卡片圆角调整。
- **教务**：考试安排、成绩、培养规划、空教室查询，以及按需手动同步课表。
- **学习待办**：从学习通各课程作业页同步作业，可按课程选择同步范围。
- **校园生活**：慧生活扫码接水与消费记录；U净洗衣机收藏与空闲状态；吹风机扫码；宿舍电量与趋势；格力空调红外遥控（需手机支持红外）。
- **图书馆**：馆藏检索（馆藏地、可借数量、到期日）、我的图书馆借阅与借阅历史。
- **咪咪档案**：校园猫公开档案、搜索、照片墙、点赞、关注、上传公审、纠错与排行榜；不登录也可浏览。
- **自建服务端**：统一的 Go HTTP 服务，提供更新清单、业务接口、校园猫相册、管理后台与可选的高清资源受控分发，数据保存在本机 SQLite 和媒体目录。

## 快速开始

### Android 客户端

需要 **JDK 17+**、**Android SDK Platform 37**（包 `platforms;android-37.0`）、**Android SDK Build-Tools 36.0.0** 和 Python 3（仅公开自检）。也可用 Android Studio 打开仓库根目录，等待 Gradle Sync 后运行 `app`。

```powershell
# Windows：在仓库根目录构建公开样例 Debug APK
.\gradlew.bat :app:assembleDebug

# 可选：指定自建的 HTTPS 服务端地址
.\gradlew.bat :app:assembleDebug -PnynuServiceOrigin=https://campus.example.edu/nynu
```

```bash
# Linux / macOS：在仓库根目录
./gradlew :app:assembleDebug
./gradlew :app:assembleDebug -PnynuServiceOrigin=https://campus.example.edu/nynu
python3 scripts/verify_public.py
```

调试包输出在 `app/build/outputs/apk/debug/app-debug.apk`。不传 `-PnynuServiceOrigin` 时不连接自建服务；公共仓库只带 `demo=true` 的**合成样例地图**（三栋虚拟楼），真实地图不入库，二者不要混用。更多构建、测试和隐私说明见 [Android 构建指南](docs/从源码构建与验证.md)。

### Go 服务端

需要 **Go 1.26.3**；SQLite 驱动和 WebP 编码器均可用纯 Go 构建，基础运行不需要单独安装 SQLite、libwebp 或 C 编译器。以下命令在仓库的 `server-go` 目录执行（Bash / Linux / macOS / Git Bash）：

```bash
cd server-go
go mod download
export NYNU_ADMIN_PASSWORD="$(openssl rand -base64 24)"   # 记下生成的本地密码，不要提交
go run ./cmd/migrate -db data/service.sqlite3
go run ./cmd/campus -migrate
# 另一个终端检查：curl -fsS http://127.0.0.1:8790/healthz
```

默认监听 `127.0.0.1:8790`，数据库在 `data/service.sqlite3`，媒体目录在 `data/cats`。管理员凭据没有默认密码：使用环境变量 `NYNU_ADMIN_PASSWORD`（至少 16 位），用户名固定为 `admin`，登录入口是 `http://127.0.0.1:8790/admin`。Windows PowerShell 的环境变量写法、自检测试、WebP 说明、Nginx HTTPS 示例及备份恢复见 [Go 服务端说明](server-go/README.md)。

## 公开范围与隐私

- **Android**：仅公开主应用所需源码、共享模块、Gradle Wrapper、Room DDL 历史、公开测试、CI、精简文档与三张模拟数据预览图。不包含真实地图、高清瓦片、真实路网、独立采集工具、签名材料、APK、数据库、真实照片或反馈。
- **Go 服务端**：仅公开可构建的 Go 源码、数据库迁移、管理后台静态资源、合成数据测试、安全的通用配置示例与构建/备份脚本。旧 Python 服务端及其部署、内部验收记录、个人服务器配置、真实数据与二进制均不公开。
- 服务端及 Android 默认构建不连接生产服务器。请勿在 Issue、日志或截图中提交管理员密码、设备令牌、数据库、备份或未脱敏照片。

## 文档

- [文档索引](docs/README.md)：Android 参考文档与公开范围
- [Go 服务端说明](server-go/README.md)：本地运行、管理后台、WebP、自建 HTTPS、备份恢复
- [工程目录与架构](docs/KOTLIN_PROJECT_LAYOUT.md) · [从源码构建与验证](docs/从源码构建与验证.md)
- [服务端接口总览](docs/服务端接口总览.md) · [咪咪原生HTTP接口契约](docs/咪咪原生HTTP接口契约.md)
- [历史版本与兼容性](docs/历史版本与兼容性.md) · [接口逆向与致谢](docs/接口逆向与致谢.md)
- [变更记录](CHANGELOG.md)（公开版条目与开发中记录）

## 致谢与许可

图标为 AI 辅助制作的「月季书页」原创设计，背景纹理由程序生成。感谢社区公开的接口经验与开源实现（见[接口逆向与致谢](docs/接口逆向与致谢.md)）。Android 客户端与 Go 服务端源码统一适用仓库根目录的 [GNU GPL v3.0](LICENSE)；Go 第三方依赖保留各自许可证，详见 [第三方依赖许可](server-go/THIRD_PARTY_NOTICES.md)。
