# 南师一览

南师一览（NYNU Campus）是为南阳师范学院（南阳师范 / NYNU）学生开发的**非官方** Android 校园助手，使用 **Kotlin、Jetpack Compose、Go、SQLite** 构建。打开首页就能看到下一节课，还可以查空教室、看洗衣机是否空闲，或翻翻校园猫的相册。仓库同时提供 Android 客户端与自建服务端 Go 源码。

**[下载最新公开版](https://github.com/dfkevin6688/NYNU-Campus-Kotlin/releases/latest)** · [全部版本](https://github.com/dfkevin6688/NYNU-Campus-Kotlin/releases) · [Android 构建指南](docs/从源码构建与验证.md) · [Go 服务端说明](server-go/README.md) · Android 8.0 及以上

**[产品官网](https://nynu.one)**

### [💜 爱发电 · 支持南师一览](https://afdian.net/a/nynucampus)

## 0.3.1 更新亮点

| 首页 | 周课表 | 洗衣服务 |
| :---: | :---: | :---: |
| <img src="docs/images/home-preview.png" alt="首页展示正在上的课和今日安排" width="230"> | <img src="docs/images/timetable-preview.png" alt="按周查看课程、时间和上课地点" width="230"> | <img src="docs/images/laundry-preview.png" alt="查看收藏的洗衣机是否空闲" width="230"> |

截图中的课程与设备状态均为模拟数据。

- **思政刷题**：课程按需下载题包、离线练习、自选模拟考试、错题收藏和搜索；正式安装包不自带题库。
- **校园目录**：模块返回保留原滚动位置；完善热点自动刷新、洗衣订单状态、校园寻路。
- **今日热点**：校园页新增「今日热点」入口，展示校园集市 24 小时热榜（每天上午场、下午场各一期，含 TOP 10 榜单、正文、图片、评论与楼中楼）；支持查看历史期次与当期快照，本地缓存 3 天、可手动刷新。
- **去微信查看**：详情页「去微信查看」弹窗提供三步引导（自动复制原帖链接并打开微信，粘贴到聊天框发送后点击链接进入小程序看原帖）。
- **真实头像**：修复协议相对头像地址未补全 https 导致只显示首字底色的问题，作者、评论与楼中楼均显示真实头像。
- **Go 服务端**：新增校园集市热点抓取、定时场次、快照入库与公开/管理接口（`/v1/hot/*`、`/admin/api/hot/*`），数据库迁移至 schema 8。

公开源码仍只附带三栋虚拟楼的合成样例地图，用于 Debug/Perf 构建与测试；真实校园底图和路网不进入仓库。正式版通过自建服务端受控下载基础地图与高清扩展包，下载需要客户端已登录并携带有效设备凭据。

## 核心功能

- **今天 / 课表**：下一节课与开课倒计时、学习待办、按周查看课表，支持回到本周、字号与卡片圆角调整。
- **教务**：考试安排、成绩、培养规划、空教室查询，以及按需手动同步课表。
- **学习待办**：从学习通各课程作业页同步作业，可按课程选择同步范围。
- **校园生活**：慧生活扫码接水与消费记录；U净洗衣机收藏与空闲状态；吹风机扫码；宿舍电量与趋势；格力空调红外遥控（需手机支持红外）。
- **图书馆**：馆藏检索（馆藏地、可借数量、到期日）、我的图书馆借阅与借阅历史。
- **咪咪档案**：校园猫公开档案、搜索、照片墙、点赞、关注、上传公审、纠错与排行榜；不登录也可浏览。
- **自建服务端**：统一的 Go HTTP 服务，提供更新清单、业务接口、校园猫相册、管理后台与可选的高清资源受控分发，数据保存在本机 SQLite 和媒体目录。

## 源码导航

Android 工程有 **22 个 Gradle 模块**。查找业务规则可从 [模块表](docs/KOTLIN_PROJECT_LAYOUT.md) 中的 14 个功能模块入手。页面入口、系统权限、账号和存储适配集中在 `app/`，共享模型、网络、扫码、设计组件和测试工具在 `core/`。Go 服务端独立构建，见 [运行指南](server-go/README.md)。

主分支包含 [0.3.0 标签](https://github.com/dfkevin6688/NYNU-Campus-Kotlin/tree/v0.3.0) 之后的源码整理。要复现该版本，请检出标签。安装包和升级说明见 [历史版本与兼容性](docs/历史版本与兼容性.md)。

## 快速开始

### Android 客户端

建议与 CI 一致，使用 **JDK 21**、**Android SDK Platform 37**（包 `platforms;android-37.0`）、**Android SDK Build-Tools 36.0.0** 和 Python 3（仅公开自检）。也可用 Android Studio 打开仓库根目录，等待 Gradle Sync 后运行 `app`。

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
