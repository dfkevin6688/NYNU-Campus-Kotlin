# Kotlin 原生工程入口（原 0.7 内部线）

这是 `main`（当前公开版本 `0.1.1 / 2`；首个公开版本 `0.1.0 / 1`，2026-12-18；`0.7.0 / 57` 仅为未上线内部开发版本）的目录图：纯 Kotlin + Jetpack Compose 原生线，运行时无 `.java` 源码，源码目录统一为 `app/src/<sourceSet>/kotlin` 与 `native-shared/src/main/kotlin`（原 `java` 目录已全部改名）。当前 Kotlin 原生线不兼容 0.6.x / Legacy 旧版本，旧 Java 正式工程与旧 WebView 页面不在本树。先看 [技术文档索引](README.md)。包名、组件全名与 Android 资源名称不随目录整理而变。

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
|后端与工具|server/ 是后端唯一维护源；工程总自检仍从根目录 verify.py；零散验证不应加到产品入口。|
|当前测试与历史对照|tests/*.test.js 为日常 JS 回归，tests/fixtures/ 为有用样本，tests/compat-shell-archive/ 为历史模板和电量对照。Android 单测在 app/src/testDebug，隔离仪表测试在 app/src/androidTest。|
|规范与接手|根目录 `README.md`、`开发规范.md`、`CHANGELOG.md`；[后端交接](../server/README.md)、[JS 分流及验证](KOTLIN_07_NATIVE_BOUNDARY.md)、[文档索引](README.md)。|

历史结构第一批按职责移动 7 个首页、10 个洗衣、3 个本地存储文件。搬移前后逐文件核对 SHA-256；包名、源文件内容、Gradle 模块和数据库结构均未改变。历史报告中这些文件的旧根目录指编写当时的位置，同名文件可按本表查找。

第二批结构归位：课表 8、教务 9、轨迹 5、跨业务宿主 9，共 31 个文件保持原字节及 FQCN。两个结构批次合计 51 个。


## 目录第三批 · 文稿与历史对照

馆藏、空调、课表和小组件的旧壳材料归入 [历史归档](../tests/compat-shell-archive/README.md) 下的四个子目录，9 个文件内容和原字节不变；运行业务、包名和 Gradle 模块不变。以前的目录名只作为旧提交路径，不再作为运行入口；历史记录见 CHANGELOG，现行文档见 [技术文档索引](README.md)。

构建产物、Gradle/IDE 缓存、已知回退包以及本机配置不并入源码，也不做全盘清理。调试包的可取位置是 app/build/outputs/apk/debug/app-debug.apk；设备测试只在独立验证配置下运行。


本次仅清理 3 个已核实的临时产物（32,247,774 字节）：app/build/audit-power-proof/ 下两份对签名时拉取的独立测试 APK，以及 server/__pycache__/campus_service.cpython-313.pyc。后者可能随自检重新生成。未删除普通 Debug APK、B37 对比用回退包、草稿、工具、配置、缓存目录或旧 Kotlin 用户数据。

验收：移动前后 9 个文件 SHA-256 一致；9 项定向、117 项 JS 和 1431 项 JVM 全过，verify.py 与普通 Debug/测试 APK 编译通过，47 个相对文档链接有效。普通 APK SHA-256 与整理前一致，仍是 24 个 JS（16 个官方文件原字节、8 个本地）；无历史测试归档入包。未安装、发布或访问生产。
