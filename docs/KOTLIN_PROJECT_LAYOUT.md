# Kotlin 0.7 工程入口

这是 `main`（**0.1.0 / 1，2026-12-18 定版**）的目录图：纯 Kotlin + Jetpack Compose 原生线，运行时无 `.java` 源码，源码目录统一为 `app/src/<sourceSet>/kotlin` 与 `native-shared/src/main/kotlin`（原 `java` 目录已全部改名）。0.7 不兼容 0.6.x / Legacy 旧版本，旧 Java 正式工程与旧 WebView 页面不在本树。先看 [技术文档索引](README.md)。包名、组件全名与 Android 资源名称不随目录整理而变。

|要改什么|从哪里开始|
|--|--|
|Android 入口、顶层导航|app/src/debug/kotlin/cn/nynu/campusdemo/ 的 CampusActivity、CampusShell、GlassNavigation；不要从旧 Java MainActivity 寻找。|
|首页、首页小组件及排序|app/src/debug/kotlin/cn/nynu/campusdemo/feature/home/|
|U净洗衣业务、收藏及设备列表|同一源码根目录的 feature/laundry/|
|咪咪、学习、图书馆、电量、喝水、二维码|分别从 feature/cats、learning、library、power、water、qr 进入；跨页共用的启动、会话与宿主不要在功能下另造一套。|
|课表网格、日期、样式与计划投影|debug 源码根目录的 feature/timetable/；跨课表/成绩/培养方案的 CourseCorrection 和同时托管登录、会话、首页状态的 ScheduleRepository 不按类名前缀搬到课表私有目录。|
|教务学习|debug 下 feature/academic/：成绩、培养方案、空教室及结果、共享教务查询页面与仓库。|
|校园轨迹|debug 下 feature/trajectory/：轨迹记录/页面、原生读取及官方页面读取边界。|
|跨业务 Android 宿主|main 源码根目录的 host/：Activity 启动/界面生命周期、外部跳转、选择器回调、小组件事件及既有作用域工具。仅摆放通用宿主，不按 Host 前缀吸入实际业务。|
|Kotlin 历史及数据库|同一源码根目录的 data/local/（CampusStore、CampusEncryptedStore、AccountHistory）；保留 Room 版本升级和既有表。|
|普通资源、官方读页与本地电量备用|app/src/main/assets/（静态数据、官方脚本、当前备用页）、app/src/debug/assets/（备用控制器）。普通 APK 未打包历史脚本。|
|包变体、设备专项|app/build.gradle（debug、perf 性能验证、developerOnly、nativeProof）、app/src/developerOnly、app/src/nativeProof；R8 规则 `app/proguard-rules.pro`、基线 `app/src/main/baseline-prof.txt`；本机路径在 local.properties，不属于技术文稿，勿搬动。|

历史结构第一批按职责移动 7 个首页、10 个洗衣、3 个本地存储文件。搬移前后逐文件核对 SHA-256；包名、源文件内容、Gradle 模块和数据库结构均未改变。历史报告中这些文件的旧根目录指编写当时的位置，同名文件可按本表查找。

第二批结构归位：课表 8、教务 9、轨迹 5、跨业务宿主 9，共 31 个文件保持原字节及 FQCN。两个结构批次合计 51 个。


## 目录第三批 · 文稿与历史对照


构建产物、Gradle/IDE 缓存、已知回退包以及本机配置不并入源码，也不做全盘清理。调试包的可取位置是 app/build/outputs/apk/debug/app-debug.apk；设备测试只在独立验证配置下运行。


本次仅清理 3 个已核实的临时产物（32,247,774 字节）：app/build/audit-power-proof/ 下两份对签名时拉取的独立测试 APK，以及 server/__pycache__/campus_service.cpython-313.pyc。后者可能随自检重新生成。未删除普通 Debug APK、B37 对比用回退包、草稿、工具、配置、缓存目录或旧 Kotlin 用户数据。

