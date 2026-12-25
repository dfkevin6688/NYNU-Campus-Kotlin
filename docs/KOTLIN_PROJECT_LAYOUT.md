# 工程目录与架构

> 本仓库包含南师一览 Android 主应用源码与 Go 服务端源码；Android 侧仅包含主应用正常构建与运行的模块、构建文件及精选参考文档，Go 服务端说明见 [server-go/README.md](../server-go/README.md)。不含采集助手、私有部署工具或开发过程记录。

## 模块与依赖

| 模块 | 路径 | 作用 |
| --- | --- | --- |
| 主应用 | `app/` | Android 应用（Kotlin + Jetpack Compose），页面、业务逻辑、网络/登录适配、本地数据库与资源 |
| 共享原生逻辑 | `native-shared/` | 宿主通用逻辑、页面装配/恢复、更新文件 Provider、历史兼容辅助等，被主应用依赖 |
| 地图核心 | `map-core/` | 校园地图解析/渲染/相机/手势/定位/导航/静态底图缓存等，被主应用依赖；依赖 `core:designsystem` |
| 设计系统 | `core/designsystem/` | 主题、Mark/图标、服务界面公共组件，被主应用与 `map-core` 依赖 |

`settings.gradle` 仅包含 `:app`、`:native-shared`、`:map-core`、`:core:designsystem`。主应用包名 `cn.nynu.campus`，当前版本 `0.2.5`（`versionCode 9`）。

## 主应用源码结构（`app/src/main/kotlin/cn/nynu/campusdemo/`）

- `CampusActivity.kt`、`host/`：启动、宿主生命周期、页面切换与外部入口。
- `data/local/`：Room/SQLCipher 本地数据库（`CampusStore` 等）、加密存储与迁移。
- `common/`：HTTP、请求头、请求生命周期与公共工具。
- `designsystem/`：应用内主题与部分界面适配（模块级组件在 `core/designsystem`）。
- `feature/`：按功能划分的业务模块：
  - `home/`：首页卡片、布局与快捷入口
  - `timetable/`、`academic/`：课表、成绩、考试、培养方案、空教室与教务读取
  - `cats/`：校园猫档案、照片墙、点赞/关注、公审与排行榜
  - `library/`：图书馆检索、馆藏分布、个人借阅与 CAS/SSO 边界
  - `map/`：校园地图界面、图层、定位、离线步行路线、室内平面与全景/航拍入口（底图/渲染核心在 `map-core`）
  - `laundry/`、`water/`、`power/`、`learning/`、`trajectory/`、`qr/`：洗衣机、饮水、电费、学习通、行为轨迹与扫码
  - `feedback/`：意见/课程反馈、建议与错误上报
- `update/`、`widget/`：应用内更新与桌面小组件。

主应用资源在 `app/src/main/res` 与 `app/src/main/assets`；`app/src/main/assets/campus-map-sample/` 是合成样例地图（`demo=true`，仅用于演示与默认构建），真实地图不会进入本仓库。

## 构建与资源边界

- 正式/调试包默认使用合成样例地图；本机真实地图通过 `-PnynuCampusMapDir=<目录>` 显式注入，真实地图目录被 `.gitignore` 忽略。
- 正式版默认隐藏暂不可用的在线高清实景下载入口；Debug 内部测试注入实现不包含在公开仓库中，公开构建产物不包含任何测试身份或模拟下载实现。
- 公开仓库不包含服务端实现；应用通过可选的 `-PnynuServiceOrigin` 连接自有的兼容 HTTPS 服务，接口语义见[服务端接口总览](服务端接口总览.md)与[咪咪原生HTTP接口契约](咪咪原生HTTP接口契约.md)。
- 本地数据：Room/SQLCipher 保存课表、缓存与匿名设备会话；账号密码由 Android Keystore 管理密钥加密保存于本机；退出登录/切换账号清除对应会话与凭据。

## 验证入口

- 静态/资源/文档检查：`python3 scripts/verify_public.py`（可选 `--apk <debug-apk>` 检查构建产物隔离）。
- JVM 单测：`./gradlew :app:testDebugUnitTest`。
- 构建说明见[从源码构建与验证](从源码构建与验证.md)。
