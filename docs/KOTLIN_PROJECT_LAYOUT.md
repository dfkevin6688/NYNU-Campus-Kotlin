# 工程目录与架构

> 本仓库为南师一览 Android 主应用源码，仅包含主应用正常构建与运行的模块、构建文件及精选参考文档；不包含采集助手、服务端源码、部署工具或开发过程记录。

## 模块与依赖

| 模块 | 路径 | 作用 |
| --- | --- | --- |
| 主应用 | `app/` | Android 应用（Kotlin + Jetpack Compose），页面、业务逻辑、网络/登录适配、本地数据库与资源 |
| 共享原生逻辑 | `native-shared/` | 宿主通用逻辑、页面装配/恢复、更新文件 Provider、历史兼容辅助等，被主应用依赖 |
| 地图核心 | `map-core/` | 校园地图解析/渲染/相机/手势/定位/导航/静态底图缓存等，被主应用依赖；依赖 `core:designsystem` |
| 设计系统 | `core:designsystem/` | 主题、Mark/图标、服务界面公共组件，被主应用、`map-core` 与 `feature/hot` 依赖 |
| 核心模型与请求治理 | `core/model/` | 纯 Kotlin/JVM：校区时区与学期/周次、考核元数据、`RequestRevision`/`OperationEpoch`/`LatestRequestGate`/`SubmissionGuard` 等请求生命周期原语；不依赖 Android 组件 |
| 核心网络 | `core/network/` | `Http`、`ClientHeaders`、`RequestFailure`/`HttpStatusFailure` 失败分类；传输无关，不依赖 app 私有类型 |
| 测试夹具 | `core/testing/` | 仅测试配置使用的 `FakeClock`、`TestDispatchers`、`ScriptedHttpTransport`；只被各模块 `testImplementation` 引用，不进入 APK |
| 热点功能模块 | `feature/hot/` | 今日热点榜单、详情、历史快照、离线缓存与示例预览；独立 Gradle 模块 `:feature:hot`，依赖 `core:model`、`core:network`、`core:designsystem` |

依赖方向：`app -> feature:hot -> {core:model, core:network, core:designsystem}`；`app -> {core:model, core:network, map-core, native-shared, core:designsystem}`；`map-core -> core:designsystem`；`core:testing -> core:model`（仅测试夹具传递）。模块图无环，由本地 `scripts/check_module_deps.py` 校验。

`settings.gradle` 包含 `:app`、`:native-shared`、`:map-core`、`:core:designsystem`、`:core:model`、`:core:network`、`:core:testing`、`:feature:hot`。主应用包名 `cn.nynu.campus`，当前版本 `0.3.0`（`versionCode 11`）。

## 主应用源码结构（`app/src/main/kotlin/cn/nynu/campusdemo/`）

- `CampusActivity.kt`、`host/`：启动、宿主生命周期、页面切换与外部入口。
- `data/local/`：Room/SQLCipher 本地数据库（`CampusStore` 等）、加密存储与迁移。
- `common/`：公共工具与本地适配（HTTP、请求头与请求生命周期原语已迁入 `core:network` / `core:model`，此处保留兼容引用）。
- `designsystem/`：应用内主题与部分界面适配（模块级组件在 `core/designsystem`）。
- `feature/`：按功能划分的业务模块：
  - `home/`：首页卡片、布局与快捷入口
  - `timetable/`、`academic/`：课表、成绩、考试、培养方案、空教室与教务读取
  - `cats/`：校园猫档案、照片墙、点赞/关注、公审与排行榜
  - `library/`：图书馆检索、馆藏分布、个人借阅与 CAS/SSO 边界
  - `map/`：校园地图界面、图层、定位、离线步行路线、室内平面与全景/航拍入口（底图/渲染核心在 `map-core`）
  - `laundry/`、`water/`、`power/`、`learning/`、`trajectory/`、`qr/`：洗衣机、饮水、电费、学习通、行为轨迹与扫码
  - `feedback/`：意见/课程反馈、建议与错误上报
  - `hot/` 已迁出为独立 Gradle 模块 `feature/hot/`（见上表），主应用通过模块依赖引用。
- `host/` 中的 `AppDependencies`：应用级依赖图（时钟、调度器、仓库与数据源工厂），Activity/ViewModel 通过构造器注入；由 `CampusApplication` 懒加载持有，不持有 Activity/View/WebView 或页面作用域。
- `update/`、`widget/`：应用内更新与桌面小组件。

主应用资源在 `app/src/main/res` 与 `app/src/main/assets`；`app/src/main/assets/campus-map-sample/` 是合成样例地图（`demo=true`，仅用于演示与默认构建），真实地图不会进入本仓库。

## 构建与资源边界

- 正式/调试包默认使用合成样例地图；本机真实地图通过 `-PnynuCampusMapDir=<目录>` 显式注入，真实地图目录被 `.gitignore` 忽略。
- 正式版默认隐藏暂不可用的在线高清实景下载入口；Debug 内部测试注入实现不包含在公开仓库中，公开构建产物不包含任何测试身份或模拟下载实现。
- 公开仓库不包含服务端实现；应用通过可选的 `-PnynuServiceOrigin` 连接自有的兼容 HTTPS 服务，接口语义见[服务端接口总览](服务端接口总览.md)与[咪咪原生HTTP接口契约](咪咪原生HTTP接口契约.md)。
- 本地数据：Room/SQLCipher 保存课表、缓存与匿名设备会话；账号密码由 Android Keystore 管理密钥加密保存于本机；退出登录/切换账号清除对应会话与凭据。

## 验证入口

- 静态/资源/文档检查：`python3 scripts/verify_public.py`（可选 `--apk <debug-apk>` 检查构建产物隔离）。
- JVM 单测：`./gradlew :app:testDebugUnitTest :feature:hot:testDebugUnitTest :core:model:testDebugUnitTest :core:network:testDebugUnitTest`（全部使用 JUnit + Robolectric/Compose UI Test，JVM 运行，不需要模拟器或真机）。
- 静态检查：`./gradlew :app:lintDebug`。
- 公开 CI 在 push/PR 上执行上述单测、lint 与 Debug 样例构建；手动触发时额外构建 Perf / 未签名 Release，并上传测试与 lint 报告。
- 构建说明见[从源码构建与验证](从源码构建与验证.md)。
