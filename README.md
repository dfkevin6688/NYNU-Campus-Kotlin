# 南师一览

> **本仓库是 0.1.2 Kotlin + Jetpack Compose 原生版（新仓库：NYNU-Campus-Kotlin）。** 旧仓库 [NYNU-Campus](https://github.com/dfkevin6688/NYNU-Campus)（Java/WebView 0.6.x 线）已停止维护并归档，仅作历史存档。

**当前版本：0.1.2（versionCode 3）· Kotlin 原生版。** [源码目录](docs/KOTLIN_PROJECT_LAYOUT.md) · [技术文档索引](docs/README.md) · [JS 去留及验证](docs/KOTLIN_07_NATIVE_BOUNDARY.md)

> **0.1.0 是 Kotlin + Jetpack Compose 原生版本线的首个公开版本（2026-12-18）。** 此前的 0.7.0（versionCode 57）仅为内部开发版本，从未上线或对外发布；对外版本号从 0.1.0 重新起算。运行时已无 Java 源码；旧 WebView 本地业务页基本退役，仅保留官方登录/读取适配与电费原生失败回退等最小旧壳资产。旧 0.6.x Java/WebView 正式版线不再合并。**当前 Kotlin 原生线不兼容 0.6.x 旧版**（含旧包数据、旧本机偏好/缓存、旧设备身份与旧模块行为），升级请按全新安装处理：不提供旧版数据迁移，不承诺覆盖安装保留数据。详见[版本与兼容性](#版本与兼容性)。

> 普通 Debug 包为 `cn.nynu.campus.dev`。咪咪默认仍使用 v1 HTTP 接口（v1/v2 是服务端接口版本，与 APK 版本无关）。真实账号和写入操作需单独验收。详见[文档索引](docs/README.md)和[构建说明](#从源码构建)。

南师一览是一款面向南阳师范学院学生的轻量 Android 校园工具。打开「今天」就能看到下一节课、近期作业、宿舍剩余电量和图书馆入口，不用在教务系统、学习通和几个校园站点之间来回切换。

这是一个用 Vibe Coding 方式做出来的个人项目，开发中使用 ChatGPT 6.2Astra,sol , DeepSeek V4.1(1017) 辅助实现、调试和迭代。本项目不是学校、学习通或图书馆的官方应用。课表、考试、成绩、作业要求、宿舍余额和图书到期日以官方平台为准。

本人才疏学浅，计算机基础很薄弱。0.6 重构过旧 WebView 线；内部 0.7 开发线起改为 Kotlin + Jetpack Compose 原生实现（0.7 从未上线），首个公开版本从 0.1.0 开始，界面、状态与业务逻辑均在原生层。服务端目前是阿里云双核1g轻量应用型服务器，曾在 600 人同时各看 6 张图片的场景中完成测试，P95 约 2.4 秒；持续访问时的容量还要结合实际负载评估。

## 主要功能

- **今天**：下一节课、开课倒计时、学习待办，以及喝水、洗衣、宿舍电量和图书馆入口。
- **课表**：左右滑动换周，支持回到本周，课表字号和课程卡片圆角可单独调整。
- **喝水**：接入慧生活扫码接水，查看今日消费、积分和签到记录。
- **U净洗衣**：收藏洗衣机并查看空闲/占用；支付时拉起支付宝小程序，已支付订单可返回支付宝启动，首页显示洗衣剩余时间。
- **吹风机**：打开支付宝扫一扫识别吹风机二维码，设备和费用由支付宝侧完成。
- **学习通待办**：从各课程作业页同步作业，不读取收件箱通知；可手动选择要同步的课程，课程名不一致可以手选补充，也可以手动全量查找。
- **教务查询**：查看考试安排、成绩、按学期划分的培养规划，并在「我的」里按需手动同步课表。
- **空教室**：按时间找空教室，或按校区、楼栋、教室查看某一周的空闲节次。本学期的教务筛选项已内置，点「查询」后读取学校最新结果。
- **行为轨迹**：从学校门户同步个人记录，按日期折叠查看。
- **宿舍电量**：按校区、楼栋、房间选择自己的宿舍，显示剩余电量（度）和变化趋势，并根据读数增加推算充值记录。
- **格力空调遥控**：支持温度、模式、风速、扫风和屏显设置。发送遥控指令需要手机支持红外发射。
- **图书馆**：默认是馆藏检索，可以查某本书有没有、有几本、在哪些馆藏地；「我的图书馆」单独进入、手动同步，查看在借、到期日和借阅历史。
- **咪咪档案**：校园猫公开档案，支持搜索、详情、照片墙、点赞、关注、上传公审、信息纠错和排行榜，不登录也能浏览。
- **进度反馈**：「我的 → 进度反馈」提交新增功能、改进建议或问题，最多 500 字。

开发先看[技术文档索引](docs/README.md)与[开发规范](开发规范.md)。JS ↔ 原生接口契约等 0.6.x 文档仅作历史参考；当前 Kotlin 原生线的现行边界见[Kotlin 原生独立线（原 0.7 内部线）](docs/KOTLIN_07_NATIVE_BOUNDARY.md)与[工程目录图](docs/KOTLIN_PROJECT_LAYOUT.md)。

## 项目结构

当前 Kotlin 原生线（原内部 0.7 开发线）是纯 Kotlin 原生实现，运行时没有 `.java` 源码，源码目录统一为 `src/<sourceSet>/kotlin`：

- **入口与导航**：`app/src/debug/kotlin/.../CampusActivity.kt → CampusShell.kt`；首页/课表/校园/待办/我的均为 Compose 原生页面。
- **功能模块**：`feature/home`、`feature/timetable`、`feature/laundry`、`feature/water`、`feature/power`、`feature/library`、`feature/cats`、`feature/academic`、`feature/trajectory`、`feature/qr` 等。
- **宿主与底座**：`NativeServiceHostActivity`（main）、`ServiceActivity`（Kotlin 校园模块宿主，旧名保留以兼容路由）、`AccountSync`、`LearningVault`、Room 数据库与通用 Android 宿主。
- **资源**：`app/src/main/assets/` 只保留官方登录/读取所需的页面脚本，以及电量备用/回退所需的最小旧壳（`index.html`、`power-page.js`、`power-fallback-*`）；其余旧本地业务页不进入普通 APK。
- **服务端**：`server/` 是咪咪后端唯一维护源；[后端交接](server/README.md)的线上记录是历史快照。
- **测试与自检**：JVM 单测在 `app/src/testDebug/kotlin`，仪器测试在 `app/src/androidTest/kotlin`，JS 回归在 `tests/`，工程自检为根目录 `verify.py`。

详细职责与本机数据库见[工程目录图](docs/KOTLIN_PROJECT_LAYOUT.md)。旧 0.6.1 的目录、Java 文件与页面结构只存在于历史文档/归档，不再作为当前 Kotlin 原生线的构建或运行入口。


## 咪咪档案

「咪咪」是独立的校园猫档案页，不需要登录校园账号。

**开发说明**　v1、v2 指客户端与服务器之间的 HTTP 接口版本，与 APK 版本无关。两者共用猫咪档案，Kotlin 界面可以使用任一版本。根据 12 月 18 日上线记录，服务器已同时提供两套接口，旧设备身份迁移仍关闭。详见协议选择、历史迁移与验收范围。

- 收录校园猫档案，按在校、已领养、失踪、待确认分类。
- 支持搜索猫名或别名，查看简介、照片数、上传照片和纠错。
- 照片墙首屏 6 张，滚动继续加载；网格使用 360px WebP，点开后加载 1080px WebP。
- 在校猫排行榜每台设备每天 5 票，可取消；同一只猫每天只能投一次，票必须投给不同猫。
- 公审按照片认猫、介绍修改和信息纠错分组。左右滑动浏览同类待审，滑过表示暂不表态。照片参考照首批最多 6 张，滚动到末尾自动加载。
- 信息纠错同样进入公审；通过后可自动应用正确名字、状态，错误照片会被移除并自动换下一张封面，变更写入后台记录。
- 管理员可在详情页右上角「管理」新增猫、修改状态和介绍；后台可查看公审、纠错和变更记录。
- 大图左右滑动，按滑动方向预取下一张；查看原图和保存原图分开。
- 照片可点赞。相册按审核时间从新到旧排列，支持稳定分页。
- 新增照片会在卡片上显示「新增 N 张」，详情里跨页标「新」。
- 猫名旁的星标可关注，列表有「关注」筛选；关注和已读记录保存在本机。
- 投稿可选择单只或多只猫。合照可以标记还有猫咪待确认，每只猫的关联分别公审。管理员可以直接编辑已有照片的猫咪关联。
- 设备码由本机 Android ID 和安装包派生；同一签名/包名的当前 Kotlin 原生线构建之间覆盖更新保持一致，卸载重装、清除数据、换签名或系统 Android ID 变化时可能重新生成。当前原生线不继承 0.6.x/Legacy 的旧设备码与旧本机记录。

## 自建服务端

`server/` 是咪咪后端唯一维护源；本地检查、打包与历史交接见 [server/README.md](server/README.md) 。**不要执行旧部署命令**：`server/deploy.sh` 固定拒绝执行，Nginx/systemd 样例只作参考；上线、迁移灰度、备份恢复、重启进程均需单独授权。自建环境参考 `server/` 内配置并自行确认部署后，构建时指定自己的地址：

```bash
./gradlew assembleDebug -PnynuServiceOrigin=https://cat.example.com/nynu
```

## 首次登录

首次打开会进入校园账号登录页，也可以从底栏「我的」进入，选择学校账号或学习通。填写账号和密码时可直接勾选「记住密码」。宿舍电量在进入首页后从「宿舍电量」卡片选择；学习通在「我的」里单独连接；馆藏检索不需要登录，「我的图书馆」按需手动同步。

## 界面截图

以下为 0.5.6 统计修订版的历史界面截图（仅示意早期版本外观，实际以当前原生界面为准）。课程、待办和猫咪档案均为演示数据。

<p>
  <img src="docs/images/today-demo.png" alt="今天：课程、待办和校园服务" width="235">
  <img src="docs/images/timetable-demo.png" alt="课表：按周查看课程" width="235">
  <img src="docs/images/tasks-demo.png" alt="待办：查看同步到的作业" width="235">
</p>

<p>
  <img src="docs/images/cats-list-demo.png" alt="咪咪：校园猫档案列表" width="235">
  <img src="docs/images/cats-detail-demo.png" alt="咪咪：猫咪详情、照片墙和关注" width="235">
  <img src="docs/images/cats-viewer-demo.png" alt="咪咪：大图浏览、点赞和查看原图" width="235">
</p>

## 版本与兼容性

当前版本为 **0.1.2**（`versionCode 3`，`versionName 0.1.2`），最低支持 Android 8.0（API 26），targetSdk 34。当前 Kotlin 原生线（原内部 0.7 开发线）自 0.1.0 起对外发布，0.7.0 从未上线：

- **运行时只含 Kotlin**：应用 main/debug 源码目录已无 `.java` 文件（仅 `app/src/testDebug/resources/historical-java/` 保留两份历史测试对照夹具）；源码目录已统一为 `app/src/<sourceSet>/kotlin` 与 `native-shared/src/main/kotlin`。
- **旧线退役**：旧 Java `MainActivity`、`src/compat`、Legacy/Release 旧构建变体已从本工作树退役；旧本地业务页面（`app.js`/`cats*.js`/`ujing.js`/`water.js` 等）已移出普通原生路径，普通路径不加载旧页。仅保留官方登录/读取所需脚本，以及电费原生初始化失败回退所需的 `index.html`/`power-page.js`/`power-fallback-*` 等最小旧壳资产。U净旧收藏的隐藏 WebView 迁移与 `LegacyDevPreferenceSchema` 旧 `.dev` 偏好扫描已删除；**Room 1→5 迁移保留**（仅用于原 0.7 内部开发线的旧库 schema 升级，如实机 dev 的 v4 库；不导入 0.6.x/Legacy 数据）。旧 0.6.x 发布记录仅保留在历史文档与旧维护工程中，不再随当前原生线提供。
- **不兼容旧版本**：当前 Kotlin 原生线不读取/迁移 0.6.x 或 Legacy 的本机 SharedPreferences、localStorage、凭据、Room 数据、咪咪设备身份与旧模块状态；不承诺从旧包覆盖安装保留数据。请把当前原生线当作全新安装（正式版包名为 `cn.nynu.campus`；旧 0.6.x 包名为 `cn.nynu.campusdemo`，已停止维护，二者数据互不复用）。Room 的 v1→v5 升级仅针对原 0.7 内部开发线旧库（例如 0.7-dev 的 v4 加密导入，未上线），不会读取 0.6 Java 正式版数据。
- **验证基线**：JVM 1451 项、JS 117 项、`verify.py` 全过、Debug/Perf 构建成功（详见[原生边界及验收](docs/KOTLIN_07_NATIVE_BOUNDARY.md)）。真实账号、支付、授权、借阅等设备验收需另行完成。

## 隐私与数据

- 「记住密码」可在登录页勾选或取消（取消会删除本机密文），也可以随时在「我的 → 登录设置」关掉。使用密码登录成功后，凭据用 Android Keystore 管理的密钥加密保存在本机；密码在学校侧被改掉时，App 只清除密文并要求重新输入，不会静默失败也不会清空账号。当前 Kotlin 原生线不会读取旧版 0.6.x/Legacy 保存的凭据。
- 使用统计默认关闭，可在「我的」里自愿开启。统计按设备码识别，不按学号统计学生人数；统计上报不包含账号密码、登录凭据、课表、成绩、作业内容、宿舍电量或借阅记录。
- 校园账号、学习通和图书馆的请求直接与对应官方站点通信，项目自建服务不是它们的登录代理。
- 进度反馈是你主动发送的文本，与统计开关无关，只有构建时配置了相应服务才能送达。请勿在反馈中填写个人信息。
- 本仓库的默认构建不连接统计、反馈和更新服务器。需要这些能力的构建可通过 `-PnynuServiceOrigin=https://your-domain.example` 配置兼容的 HTTPS 服务。服务端位于 `server/`。

## 从源码构建

当前 Kotlin 原生线使用 JDK 17、Android SDK Platform 37、Build Tools 36.0.0 和仓库内的 Gradle Wrapper；Kotlin 2.2.10 + Jetpack Compose，最低 Android 8.0，当前 targetSdk 34。旧 Legacy/Release Java 变体已退役，只保留 Kotlin 原生构建（Debug + release 级性能验证 `perf`）。

Windows：

```powershell
.\gradlew.bat assembleDebug
```

Linux / macOS：

```bash
./gradlew assembleDebug
```

调试 APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`，包名 `cn.nynu.campus.dev`。首次构建需下载 Gradle 和依赖。调试 APK 仅供本地测试，不作为正式更新包。

**性能验证构建（`perf`）**：release 级 R8（`minifyEnabled` + `shrinkResources`，规则在 `app/proguard-rules.pro`）+ `app/src/main/baseline-prof.txt` 基线 Profile + `profileinstaller`，非 debuggable、debug 签名、同 `.dev` 包名，可与 Debug 覆盖互装（数据保留）。`perf` 复用 `src/debug` 源码/资源与 debug 依赖/Room KSP，但使用独立 `app/src/perf/AndroidManifest.xml`（**不含** `NativePreviewActivity`/`AdbPreview` 开发预览页），不编译 `src/developerOnly`（由 `src/perf/kotlin/.../SimulatorServiceRouting.kt` 提供恒 false 的 stub）：

```powershell
.\gradlew.bat :app:assemblePerf -PnynuServiceOrigin=https://www.bananaandpotato.top/nynu
```

输出 `app/build/outputs/apk/perf/app-perf.apk`（`versionName 0.1.0-perf`，应用名“南师一览·性能验证”）。它是内部性能/发布级验证包，**不是正式发布包**；非 debuggable，因此不含 Debug 的离线演示/模拟服务路由。正式 release 签名与发布前另行确认。

> 性能口径：此前记录的冷启动 Perf 1.21–1.41s vs Debug 2.5–3.0s（约 -50%）是 **release 级构建（R8/非 debuggable/基线 Profile）与 Debug 的对比**，主要来自构建类型差异，不能单独证明启动拆分、玻璃底栏门控等代码优化的收益；这些改动未单独做 A/B 量化。需要可信归因时请在同一构建类型内做 A/B。

联网服务基址沿用 Gradle 属性 `nynuServiceOrigin`（构建命令可加 `-PnynuServiceOrigin=https://your-domain.example/nynu`）。当前 Kotlin 原生线的签名/发布与旧版兼容性无关，正式发布前需单独确认签名、分发和 OTA。

## 自检

本地验证使用 Python 3 和 Node.js 24。首次检出时，如果没有安装 jsdom，在项目根目录运行 `npm install --prefix tests --no-save --package-lock=false jsdom@29.1.1`。

改动后运行工程自检。它会检查 JS 语法、清单与版本、读者注入链路、基类覆盖、网络层出口和凭据语义，并执行 `tests/*.test.js`。

```bash
python verify.py
```

普通开发验收运行 Gradle 的 `:app:testDebugUnitTest`、`:app:assembleDebug`（需要编译测试 APK 时加入 `:app:assembleDebugAndroidTest`），并确认 `verify.py` 全过。当前最近基线：JVM 1451 项、JS 117 项（`verify.py` 输出 `all checks passed (23 js files)`）。已验证范围、保留的 JS 边界与未验证场景见[原生边界及验收](docs/KOTLIN_07_NATIVE_BOUNDARY.md)；旧阶段计数不是当前结果。

`tests/fixtures/` 里有 4 份真实教务样本（成绩/课表/培养方案/空教室），每份都带 `.encoding` 标记。


## 逆向接入说明

本项目不是学校、慧生活、U净、超星或运营商的官方应用。以下功能依赖对官方客户端/网页接口的逆向分析，仅用于个人学习和校园便利；接口随时可能变更，账号密码和校园数据只在本机与官方站点之间通信。

- **慧生活（接水、积分）**：参考 [nocookies111/life-798](https://github.com/nocookies111/life-798)、[tunecc/drink_798](https://github.com/tunecc/drink_798)、[esn-idiotzzz/WaterLite](https://github.com/esn-idiotzzz/WaterLite)、[ISUNCY/ilife798_score_get](https://github.com/ISUNCY/ilife798_score_get) 等公开实现，确认登录、扫码扣款和积分任务的结构。
- **U净洗衣**：参考 [baijuqi/ujing-mini](https://github.com/baijuqi/ujing-mini)（MIT）、[Alansmaolt/SchedR](https://github.com/Alansmaolt/SchedR)（MIT）、[jalenzz/liteU](https://github.com/jalenzz/liteU)、[funcfang/U-Clean-Reserve](https://github.com/funcfang/U-Clean-Reserve)、[Huoyuuu/ujing-laundry](https://github.com/Huoyuuu/ujing-laundry)，确认扫码、下单、支付宝拉起和订单状态。
- **随行校园电费**：参考 [WankkoRee/SchoolPowerCrawlerAndDisplayor](https://github.com/WankkoRee/SchoolPowerCrawlerAndDisplayor)（“电宝”），确认站点、学校编号和三个查询接口；本项目为独立实现，并在本校网络下重新实测。
- **超星图书馆、学校统一认证、学习通、教务**：按官方网页的实际请求实现，没有复制第三方客户端源码。

以上项目与本项目没有隶属或合作关系；如原项目有独立许可，以原项目为准。感谢这些作者把只能靠试出来的接口经验公开出来。

## 致谢与许可

图标是 AI 辅助制作的「月季书页」原创设计，背景纹理由程序生成。

本项目采用 [GNU GPL v3.0](LICENSE)。
