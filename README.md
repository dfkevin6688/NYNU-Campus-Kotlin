# 南师一览

南师一览（NYNU Campus）是为南阳师范学院（南阳师范 / NYNU）学生开发的**非官方** Android 校园助手，使用 **Kotlin、Jetpack Compose、Go、SQLite** 构建。打开首页就能看到下一节课，还可以查空教室、看洗衣机是否空闲，或翻翻校园猫的相册。仓库同时提供 Android 客户端与自建服务端 Go 源码。

**[下载 0.2.5 APK](https://github.com/dfkevin6688/NYNU-Campus-Kotlin/releases/download/v0.2.5/nynu-campus-0.2.5-9.apk)** · [全部版本](https://github.com/dfkevin6688/NYNU-Campus-Kotlin/releases) · [Android 构建指南](docs/从源码构建与验证.md) · [Go 服务端说明](server-go/README.md) · Android 8.0 及以上

## 0.2.5 更新亮点

| 首页 | 周课表 | 洗衣服务 |
| :---: | :---: | :---: |
| <img src="docs/images/home-preview.png" alt="首页展示正在上的课和今日安排" width="230"> | <img src="docs/images/timetable-preview.png" alt="按周查看课程、时间和上课地点" width="230"> | <img src="docs/images/laundry-preview.png" alt="查看收藏的洗衣机是否空闲" width="230"> |

截图中的课程与设备状态均为模拟数据。南师一览 0.2.5（9）适用于 Android 8.0 及以上。已安装 0.2.4 正式版的用户可直接覆盖安装。本次应用内更新可自行选择安装时间。

- **体测成绩**：成绩查询新增体测，按学年查看总分、等级与单项成绩；沿用历史成绩页的排版和展开动画，结果本地缓存，进入先看缓存、手动刷新才重新拉取。
- **咪咪批量投稿**：一次可选 1–9 张并提交；选照片直接拉起系统图库；图片定位支持自动（当前定位或照片 EXIF）与手动精确到区；拍摄时间支持自动读取照片或手动统一填写；上传队列按批次显示进度与逐张状态，支持原提交重试、取消和待核对。
- **咪咪目击轨迹**：猫咪详情页目击记录改为按日时间线，最近公开目击与最新照片区域并列展示；历史记录超过 20 条自动分页续加载并支持失败重试。
- **宿舍电量**：每天后台自动刷新并更新账本与桌面小组件（结算时段 22:40–次日 02:30 不查、失败 30 分钟后补查、当天已有读数不重复）；已有缓存时直接显示读数、余额趋势与预计天数，不再显示授权占位提示；自动读取优先复用登录状态。
- **学习通作业**：逾期未完成作业不再被丢弃，保留在待办并归入「已逾期」分组；截止时间支持更多格式，相对时间按采集时刻固定不再逐日漂移。
- **桌面小组件**：周课表小组件节次固定成对显示 1–2 至 9–10（字体放大不截断），第 11 节及以后课程进入可选的「11+」行；逾期作业在首页卡片、学习待办和小组件展示一致。
- **意见反馈**：新增本人提交历史与重复正文提醒；反馈可附带手机型号、应用版本与系统版本；管理端区分待处理/已处理/已忽略/已撤销。
- **细节修复**：地图选中标签不再遮挡圆点、取消选中保持当前视角、点位分类多选并记忆；周表表头两位日期稳定显示；照片投稿压缩脱敏修复（不再误删 JPEG 必需编码段）；U净进行中订单可从订单面板继续处理。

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
