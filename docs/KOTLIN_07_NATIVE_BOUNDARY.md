# Kotlin 0.7 独立开发线（现行）

> **当前从 B41 看起（历史批次说明）：** 普通 APK 共 24 个 JS，16 个官方读页/授权文件与 B37 字节一致，8 个本地脚本维护同一个电量备用入口。旧 Java 页面不在当前 APK。B41 时的 U净旧收藏单次导出 HTML 与隐藏 WebView 迁移已在 0.1.0 最终清理中删除。下文的 39／34 个、旧读取路线等数字是各批历史快照，不是当前清单。


版本 `0.1.0 / 1` 是独立的 Kotlin + Compose 原生版本线，**不兼容 0.6.x / Legacy 旧版本**：不承诺导入旧 Java 客户端资料，不读取/迁移旧版本机 SharedPreferences、localStorage、凭据、Room 数据与咪咪旧设备身份；不保证覆盖旧包保留数据，按全新安装处理。保留 0.7 自身 Room 的版本升级、密钥封套、原生收藏和账号隔离。线上旧 Java 0.6.2/56 已停止维护并归档到旧仓库 NYNU-Campus；服务器与生产数据未由本仓库自动变更，OTA/上线仍需单独授权。

## 第一批分流清单
|层次|当前入口|处理原则|
|---|---|---|
|咪咪本机首次注册|MimiNativeSession、MimiNativeStorage、mimi-storage-export.html|以 Kotlin 自己的设备 binding 登记；不读 Java localStorage，不传旧 token 或候选号，不清原生缓存/回执。|
|咪咪旧壳与种子|cats.js、cats-actions/cache/catalog/data/detail/edit/ranking/review/viewer.js、index.html、render-page、actions、gestures|已改为原生 JSON 种子。先清理老壳仍执行的脚本依赖及手势/渲染/动作调用，再移出发布源集；不要让非猫页面引用未定义的 catsPage。|
|教务与校园登录、查询|academic-entry/reader、school-login-page、portal-reader、chaoxing 与 learning-inbox 系列、library-loan/renew/submit、trajectory-reader 等|与 Kotlin 入口的认证授权、官方页面读取逐项对照；未有可验证原生替代前不要删。不要弱化证书、官方登录确认或权限。|
|共用兼容壳|app.js、services.js、actions.js、render-page.js 等|一个文件可同时含在用和退役路径，不得按扩展名批删。重建后按最小调用闭环移除，保留校方业务测试。|

## 跟踪方式

### B01 · 已改普通咪咪入口

### B02 · 已移除十个旧咪咪页面脚本
从应用资产和旧壳 HTML 移除 cats*.js，原生目录直接读 cats-seed.json。保留下来的公共导航/手势不再调用已删除的猫咪页面；旧入口回到首页。删除只验证旧 DOM 的专用测试，保留并验证其他页面的测试和原生咪咪的注册、相册分页、原图、点赞、重开路径。

### B03 · 公共桥与真实服务（未宣称移除）
公共 native-services.js、services.js 内尚有混合业务的兼容分支；学校官方登录及记录读取、学业/图书馆等入口仍需逐项验证替代，勿整包清空。B01/B02 的测试未访问真实账号或生产接口，未安装或发布。

## 0.7 实际 APK：逐文件证据与处理顺序

基于 app/build/outputs/apk/debug/app-debug.apk 的 assets/ 条目。可用 python -m zipfile -l 加上述 APK 路径核对实际文件；然后查 index.html 的 script src 与 Kotlin 树中对应文件名字符串。下表覆盖基线实际每个脚本一次；B10 已下架行另外标注；“已加载”不等于“每条业务路径都可达”，也不等于“必须永久保留”。

- **保留：官方登录及导航**：AccountSync / TrajectorySync / LibrarySync 依当前 HTTPS 官方页面的状态、表单和正常交互。保留最小桥；不可通过自造登录协议替代。
- **可迁纯解析，当前仍接真实页**：AccountSync、LearningInbox、TrajectorySync、LibrarySync 分别调用。数据提取、官方域名及登录状态检查仍需页面；分批用离线响应迁纯投影/格式化，续借不改执行或幂等。
- **混合：共享解析和日期**：AccountSync 为教务/门户读页显式带 parsers，门户还用 calendar；图书馆借阅/续借与轨迹已单独回归，不再带 parsers；后者亦由旧 index 加载。只能逐函数拆。
- **可改 JSON，不是 JS 业务**：B11 已改：AcademicRepository / DormDirectory 各读一份 JSON；classroom.js / power-page.js 只复用原有受限 boot 数据。
- **混合：共用服务桥**：ServiceActivity.openMainPage → index.html → services；ServiceActivity.onPageFinished 将 native-services 注入同一页面。退役咪咪分支已移除；其他校园服务仍依赖，不能整文件删。
- **有替代方向：二维码**：旧 device-qr 仅自行定义 readDeviceQr、无消费者，B10 已移除；B12 追到该调用其实是图书馆资源文件里的孤立吹风机函数；现已移除。原生 feature/qr 独立。
- **待退役：旧壳渲染和导航**：HostViewActivity/ServiceActivity 打开本地 index，HTML 直接载入这些脚本。候选：逐条排除回退入口，再拆事件绑定/弹层，不能仅凭文件名删除。
- **待退役：旧壳各页面**：当地旧壳启动时经 index → app/render/actions/sheets 分发。业务普通入口多已原生，但有回退或交叉调用；HTML 引用不是直接证明每个画面都仍可达，须单路验收。
- **待退役：旧壳独有计算及底层工具**：index 显式先加载，旧页面/导航引用相应共享符号。逐一核对旧课表/作业/设置与小组件；先以相同输入做 Kotlin 对照，再解除引用。

|文件|本地入口证据|处理|
|--|--|--|
|account-submit.js|AccountSync.kt；TrajectorySync.kt|保留：官方登录及导航|
|library-submit.js|LibrarySync.kt|保留：官方登录及导航|
|chaoxing-login-state.js|AccountSync.kt|保留：官方登录及导航|
|school-portal-notice.js|AccountSync.kt|保留：官方登录及导航|
|academic-entry.js|AccountSync.kt|保留：官方登录及导航|
|academic-reader.js|AccountSync.kt|可迁纯解析，当前仍接真实页|
|portal-reader.js|AccountSync.kt|可迁纯解析，当前仍接真实页|
|chaoxing-reader.js|AccountSync.kt|可迁纯解析，当前仍接真实页|
|power-reader.js|AccountSync.kt|可迁纯解析，当前仍接真实页|
|trajectory-reader.js|TrajectorySync.kt|可迁纯解析，当前仍接真实页|
|learning-inbox-reader.js|LearningInbox.kt|可迁纯解析，当前仍接真实页|
|learning-inbox-detail-reader.js|LearningInbox.kt|可迁纯解析，当前仍接真实页|
|library-loan-reader.js|LibrarySync.kt|可迁纯解析，当前仍接真实页|
|library-renew-reader.js|LibrarySync.kt|可迁纯解析，当前仍接真实页|
|parsers.js|AccountSync.kt|混合：共享解析和日期|
|calendar.js|index.html→script；AccountSync.kt|混合：共享解析和日期|
|classroom-catalog.js|旧 index.html / AcademicRepository.kt|B11 改为单源 JSON|
|power-dorms.js|index.html→script；PowerNativePage.kt；ServiceActivity.kt|可改 JSON，不是 JS 业务|
|services.js|index.html→script|混合：共用服务桥|
|native-services.js|ServiceActivity.kt|混合：共用服务桥|
|device-qr.js|旧 index.html→script，无函数调用者|B10 已下架|
|jsqr.js|旧 index.html 只由无调用的吹风机画布路径消费|B12 已下架|
|actions.js|index.html→script|待退役：旧壳渲染和导航|
|app.js|index.html→script|待退役：旧壳渲染和导航|
|gestures.js|index.html→script|待退役：旧壳渲染和导航|
|render-page.js|index.html→script|待退役：旧壳渲染和导航|
|sheets-page.js|index.html→script|待退役：旧壳渲染和导航|
|ui-kit.js|index.html→script|待退役：旧壳渲染和导航|
|optics.js|index.html→script|待退役：旧壳渲染和导航|
|home-page.js|index.html→script|待退役：旧壳各页面|
|schedule-page.js|原课堂网格与旧底栏入口|B20 已下架；官方校历与授权读页分开保留|
|tasks-page.js|index.html→script|待退役：旧壳各页面|
|profile-page.js|index.html→script|待退役：旧壳各页面|
|curriculum-page.js|index.html→script|待退役：旧壳各页面|
|classroom.js|index.html→script|待退役：旧壳各页面|
|power-page.js|index.html→script|待退役：旧壳各页面|
|library-page.js|原 index.html 旧检索、详情与快捷|B17 已下架，现固定原生入口|
|library-personal-page.js|index.html→script|待退役：旧壳各页面|
|trajectory-page.js|index.html→script|待退役：旧壳各页面|
|school-login-page.js|index.html→script|待退役：旧壳各页面|
|ac.js|原首页空调卡、旧快捷及红外回调|B19 已下架，统一原生遥控|
|academics.js|index.html→script|待退役：旧壳独有计算及底层工具|
|account-flow.js|index.html→script|待退役：旧壳独有计算及底层工具|
|courses.js|index.html→script|待退役：旧壳独有计算及底层工具|
|diagnostics.js|index.html→script|待退役：旧壳独有计算及底层工具|
|sync-status.js|index.html→script|待退役：旧壳独有计算及底层工具|
|widget-cache.js|旧 HTML 与 8 个旧保存触发|B18 已下架；Kotlin 唯一写入|

**已删（不在表内）：** 十个 cats*.js、一次性 Java 导出器。普通喝水、洗衣、咪咪在构造旧壳载荷前返回，已删除其后不可达的咪咪媒体 URL/能力标志；不推断整个共用桥均可删。

**B04 可验证迁移：** 学习通知详情的 ID 别名、第一项优先级与已有值不覆盖由 Kotlin InboxDetailFields 唯一负责。官方桥仅在受限域内从页面取短课程名和白名单参数，已去掉不消费的标题和千字正文回传。官方登录、授权、打开页面的域名检查均未改。以虚构页面/URL、去重及过期回调离线验证，未触碰真实账号。

**JS 批次收尾：** B05 从 native-services.js 删除仅退役页面消费的旧猫页工厂和其私有关注助手（全 app/src 无调用，234 行、UTF-8/LF 14,528 字节）。B06 三个独立官方页面读桥不再注入从未调用的 16,347 字节教务 parser；借阅模拟响应、续借空输入、轨迹账号不匹配/等待三组离线对照通过。真实登录、续借和操作均未尝试。本段为第一次暂停前的边界。以下为用户要求恢复后的增量。


### B07 · 图书馆借阅回包归一化下沉
真实入口为「我的图书馆」→ LibrarySync → LibraryLoanReadLoop → LibraryLoanContract → 图书馆个人快照。请求发起、官方登录、域名验证、同源 XHR、状态码、超时均保持原样，不更改续借。旧 JS 负责标题/备选字段、字符串格式、总数和续借资格投影；现在 只读桥只把有限且白名单化的字段送到 Kotlin，Kotlin 同时承接共用回退路径。畸形回包仍是读取失败，不报空列表。超过数据上限的回包安全失败。合成响应测试覆盖空/非空、字段优先级、401、分页上限、过期读取回调和公共字段；不以模拟等同真实登录。

### B08 · 两份共用桥清除无调用的旧咪咪分发

### B09 · 轨迹的官方页面回退只采两列
主流程保持校园门户原有已授权 API 先读，失败或空结果沿用特定 HTTPS 页面和相同账号确认。桥只回传账号一致判定以及时间/地点文本；不转出账号、整页文本或 URL。在 Kotlin 过滤时间和地点、剥离校方图标字符、保留前 200 条合格记录；共用 API 的日期、地点校验。API 确认无数据且页面也验证同一账号，才允许正常空结果；账号冲突优先，超限或畸形不静默成功。离线页面与 Kotlin 回退入口验证，未连真实学校账号。

后续仍留的边界：教务/VPN/学习通和图书馆的官方登录、授权及官方页读取，不是可直接删除的业务副本；空教室、宿舍目录同时有原生及旧壳消费者；部分旧壳仍承接电量回退、设置弹窗和原生入口外的兼容跳转。按原页面入口逐个验收后再继续。以上为当时批次记录，不代表当前发布状态。


### B10 · 移除无调用的旧设备二维码适配器
全 app/src 查过 readDeviceQr 只存在于其定义，唯一加载处为 index.html。两个引用同时下架。当时只看到图书馆资源文件里有 jsQR 调用，后来 B12 确认归属为未使用的吹风机代码，而非图书馆功能。原生喝水/洗衣摄像头及相册入口不变。



### B11 · 教室与宿舍各有一份 JSON，双端共用
仅提取原 JS 包装内的完整目录正文：空教室 62,589 UTF-8 字节（正文 SHA-256 前缀 6fe423937eff），宿舍 9,723 字节（3b30a1178184）；逐字符与原版校验，分布和历史字段没有改写。空教室原有 10 个学期选项，主校区 19 栋 770 间、公教旧快照另一校区 4 栋 86 间；宿舍原有限定楼栋/房间覆盖和额外 floor 资产独立保留。原生在 IO 读 JSON，兼容 HTML 只通过已有带来源/账号/生命周期限制的 boot 接口收到同一份数据，不新加 WebView 接口、不使用网络更新目录，官方实时查询逻辑不变。合成兼容页和 Kotlin 宿舍选择用例均需成功。

### B12 · 移除 JS 二维码库
之前看到 jsQR 从 library-personal-page.js 使用，进一步追踪实际是早已无调用者的吹风机 canvas 解码，不是借阅或续借。原本实际按钮使用既有支付宝扫码跳转；保留并测试真实点击分发，移除孤立函数及 266,986 字节第三方 JS 源。原生扫码、图书馆账号/页面不改。

### B13 · 官方电量读数的全部字段投影归 Kotlin
原有官方 iframe/HTTPS 域、会话、授权、楼栋/房间/读数请求和顺序保持。WebView 负责网络、登录重定向及找指定房间，只回传校区/楼栋/可见房号的受限字段；单房间读数只回传匹配条目，不把同楼其他房间余额送回。Kotlin 做字段解析、数值校验，按待处理原生请求再次核对房号。房间缺失、未登录与失败保留清楚区别。

### B14 · 读通知时由 Kotlin 判定是否为作业
已有学习通官方启用页面只回传受限标题、时间、经过 HTTPS 校验的链接与数字提示字段；Kotlin 负责从标题取课程、规则筛选与截止分类，继续按原先真票据对尚未有提示的待办最多读取两个详情，不回传整段正文或 onclick。保留账户、登录、来源及票据过期保护；超限不伪装已无作业。



明确剩余边界：
- 旧馆藏页的搜索表单/结果/详情、导航与回调仍有旧壳消费者。普通原生馆藏已走 CatalogueScreen，但不能据此删旧路径。要整页退役先确定原生跳转或取消该兼容入口，并从「个人馆/旧壳→检索」验收。
- 校方统一认证、VPN 资源选择、教务/学习通/图书馆页面取值与轨迹 fallback 仍需真实浏览器环境，不能凭合成回包改接口、权限或登录策略。已有迁移只动纯数据投影与离线验证。
- 旧壳仍承担租借会话回退、设置和少量交接；小组件 JS 仍有旧壳同步/设置调用，空调和其他原生设备控制不从多模块共用脚本直接掐断。下一步应逐个改路由，而非批量删除。


### B15 · 课程作业待办列表的解释迁 Kotlin
学习通正式课程页继续由旧脚本观察 DOM 地址、可见空列表、页码及下一页按钮，只提供字段和值，不自己过滤状态。Kotlin HomeworkPortalAssignments 将中英文/全半角待提交统一，排除已结束或已截止，维持原课程游标、已知空结果和全量/定向同步语义。有效作业所需字段不合格时保留显式失败；合成页面覆盖当前页与上一页、异常布局、登录提示。测试没有读取真实同学作业或发送任何作业操作。


### B16 · 删除教务解析器的两项无调用输出
全 app/src 查无 gradeStats 和 identityFields 的运行时消费者。删掉旧 JS 的重复成绩统计/身份展示助手；没有改教务返回行、成绩页面 Kotlin gradeMean、绩点公式或校方账号认证。保留原始合成成绩单并测试其每门学分/成绩/绩点输出，新增原生成绩均值回归。官方身份读取仍沿 academic-reader.js → fieldValue / 校方页面 → Kotlin 校验；不是删权限核验。


### 补充对照 · 教务考核、周界与小组件不通删
- 教务考核：同一组五门合成课程/方案在测试 JS 与 Kotlin 入口确认，优先课程号、无号才用约定的中英序号别名，三条命中，明确不做模糊匹配。旧兼容产出考试/待定及匹配列表，原生则以实际课程索引提供映射，不能假定 wire 合同相同。保留两条原调用路线。
- 周范围：无学校课表时两端的预置日期样本相同：2026-09-07 起第 1 周，周一进第 2 周；2027-01-24 为第 20 周下一日超界，2027-02-22 重启第 1 周。原生有实际同期课表时优先实测学期起点；旧官方页面日历同时影响请求周，不以合成覆盖冒称真实校历等价。
- 小组件：相同三周课程的合成输入，在指定周第一天显示同一节次、时间、地点且均不回传账号。旧 JS 快照会剔除当前周星期一之前的课程，原生保存所有覆盖周、交组件窗口筛选。静态数据及窗口不是逐字节等价；旧同步和偏好页仍调用它，不能删整个旧分支。
- 独立项到此先收口。旧兼容馆藏是否改接原生，等待用户确认；当前保持原样。登录读页和权限入口不继续改写。



### B17 · 旧馆藏统一跳到原生
选择：旧壳馆藏按钮及桌面快捷统一进入已经存在的 ToolsActivity → CatalogueScreen。普通原生和访客入口保持自己的原样，不开放网页传 URL、模块、关键字、认证凭据或续借参数。新增 NativeCampus.openPublicCatalogue() 是固定无参入口，只认可当前 ServiceActivity 的本地页、有效原会话、可见前台，每次停留只开一次。仍用已有 Kotlin 启动方法，无清栈标志；系统返回先收原生详情，再从检索页回到原调用 Activity。




### B18 · 小组件快照以 Kotlin 为唯一来源


### B19 · 空调统一接既有原生遥控

旧首页卡片和旧桌面快捷改走当前本地前台页的无参 openClimateRemote，固定打开 ToolsActivity 的空调目的地，不接收 URL、控制方式、温度或编码。兼容馆藏与空调共享一次打开的防重门，但暴露为两个各自固定的无参方法。Android 原生首页/校园/桌面快捷仍沿原有路径；ToolsActivity 在两份相应 Manifest 中仍非导出。没有导入或清除旧网页参数，原生服务设置中的 climate 存储、红外协议和成功后保存规则不变。

退役 ac.js 及旧页面渲染/回退/动作分支、acIrSupported/acIrSendAsync WebView 接口、旧发送线程和 adapter。旧 JS/adapter 仅作历史素材，旧纯线程模拟只存在测试源码。原生遥控无发射器时仍只提示并且不入队；假发射器验证正常点击先发后保存，失败不改已确认设置。未给设备发码、未安装、未访问真实账户或生产。


下一个明显边界是教务/课表的兼容页和官方读取共用脚本。要继续整页移除，需要先决定是否仅保留原生课表＋校方读页，把旧网页课表入口指向原生；若仍要旧网页课表/回退入口，须保留其日期与同步合同。此前同周合成结果一致，但原生实际学期范围与旧日期回退不是同一来源，不能删除后反推官方等价。其他官方登录、续借、外部服务不在本批改造范围。

### B20 · 旧课表入口统一到原生课表
旧页底栏、今日卡、已有考核返回链接、显式同步入口以及兼容 JS 快捷/小组件只请求当前本地可见的无参 NativeCampus.openTimetable。真实桌面 Widget 仍用原有 CampusWidget.OPEN → launcher GRID 入口；原生普通启动、课表标签、启动首屏配置保持。陈旧网页启动值归回旧页首页，不自动弹 Activity；没有接收任意目的地、账号、网页地址或查询字段。

不经 singleTask 入口（避免清掉旧壳），而用不导出的 CompatibilityTimetableActivity，上层显示同一 Kotlin CampusShell/TimetablePage，底部返回保留原页，内部账号页可回课表；不启用重复的前台学习通自动检查。入口验证来源/前台/原会话并限每次停留打开一次；原生宿主再次校验原账号和范围，退出或更新范围即关。没有读取/导入老 JS 课表和字号配置；Room 课表、Kotlin 现有外观和登录凭据不变。检查周次、日/周、课程/考试以及显示设置，保留同步使用 SchoolGateway；旧冬夏时段表由 Kotlin 现有 CampusClock 时段数据生成，和课表数字共用一份定义。



### B21 · 收回已退役咪咪网页的桥方法
APK 现行 JS/HTML 无调用：queueCatThumbnails、claimCatAlbumPage、catCatalogCache、catNotes、catAlbumCache、catDraftAvailable、catReviewCursorAvailable、catModel。移除 ServiceActivity.DisplayBridge 上原来对网页的这八个方法和仅其使用的旧模型分发器；历史供测试/追溯材料不是应用资源。没有移除现在仍经 Kotlin 的图库原图/相册分页/投稿/权限/收藏与缩略图下载，也没有重命名数据库或开启迁移。剩余旧宿主内部观察器、测试模型及官方校园 WebView 另行分流，不能把未暴露等同于已删除全部宿主。


### B22 · 删除无法进入的咪咪旧冷启动
现行咪咪正常与失败路径都由 NativeMimiPanel 给出；没有调用旧状态机的 enter。移除曾可协调旧页面启动/待执行回调的桥接器、已没有写入方的旧冷目录展示与旧重开标记。早期历史状态机继续由测试源维护当时的契约，不属于 APK。现行 MimiNativeSession 仍使用同一冷目录投影、seed、持久化、相册和原生权限。其他确有业务的学校官方页未改。

B22 全量门禁、Debug/测试 APK 通过，前述测试源迁移没有减少现行断言。

### B23 · 去掉旧猫页并行缓存镜像

### B24 · 兼容首页服务请求缩到七项
现行 services.js 当前只调用 stats、rules、feedback、suggestion、suggestionCancel、update、install 七项。WebView 仅接受这七个确切值，在 UI 线程核对仍为同一当前本地文档及有效范围，再使用已有网络入口。未知项保持不派发，无权限绕过；安装与更新的原始下载及签名限制不改变，未实际执行。旧咪咪回执观察钩子与转发器不再出现在应用，历史测试保留。Mimi 原生 HTTP 与该入口完全分开。静态门禁把实际 JS 命令集合与 Kotlin 白名单比对；正反例、全量、Debug/测试 APK 已过。未尝试真实网络和越权请求。

### B25 · 官方教务读取按需装载脚本
实际仍有独立官方 WebView 的路径：AccountSync 的学校统一认证、教务、课表与学习通读页；PowerOfficialReadHost 的学校电量；TrajectoryReader 的学校轨迹；LearningInbox 的通知与详情；LibrarySync/LibraryLoginActivity 的读者账号、借阅/续借。官方域名、认证、页面校验、日期与请求周都仍在，不以删除本地业务页为由改写。U净单次收藏导出器是本机历史兼容，不是官方 WebView；旧 Kotlin 可能尚未把收藏转入现行存储，因此不直接删它。

纯本地优化：同一次教务同步共享一次 parsers.js 的读取；只有实际要读取课表时才构造及读取 calendar.js/portal-reader.js。保留原来注入的字符串拼装顺序和逻辑，成绩、培养方案、空教室与仅更新登录会话不再加载用不到的课表脚本。学习通脚本也到真正读取时才加载。测试对比返回的完整课表脚本文本和四种非课表模式的零调用，未访问真实学校。

B25 静态门禁、普通 JVM 和 Debug/测试 APK 已通过；脚本数组未改。

### B26–B27 · 退出旧图像缓存链
共享本地桥移除三个已无脚本调用的方法：catCachePath、catCachePrefetch、savePhoto。反馈继续通过原 bindingToken 获取同一个安装身份；轨迹仍检查当前桥和同一源。没有保留只为旧猫页服务的合成图片 URL 拦截器及空线程。现行 Kotlin 咪咪仍使用自身照片权限、原图保存和原来的 cat-cache 文件；此次不读、清空或迁移任何实际缓存。文件选择、官方数据读取、域名与登录继续走原路径。旧缓存写入及保存转换只保留在本地合成测试源码与历史材料中。


### 最新 APK 实际 JavaScript 归类
共 39 个（38 主资产、1 个兼容宿主注入）。归类按实际生产消费者，非逐文件判断“必须永不移除”。其中 calendar.js 两侧共用，在下表只计一次。剩余 23 个兼容资产仍有 HTML 引用不等于每个页面都可达。

|分组|数目|文件与现行入口|
|--|--:|--|
|学校统一认证、教务与课表|7|account-submit.js、school-portal-notice.js、academic-entry.js、academic-reader.js、portal-reader.js、calendar.js、parsers.js；AccountSync 校方登录、教务页、真实请求周|
|学习通授权、课程、通知|4|chaoxing-login-state.js、chaoxing-reader.js、learning-inbox-reader.js、learning-inbox-detail-reader.js；AccountSync、LearningInbox|
|图书馆官方个人数据|3|library-submit.js、library-loan-reader.js、library-renew-reader.js；LibrarySync / LibraryLoginActivity，借阅和续借|
|宿舍电量、轨迹的官方读取|2|power-reader.js、trajectory-reader.js；PowerOfficialReadHost / AccountSync、TrajectoryReader|
|本地兼容宿主及共用导航渲染|8|native-services.js、actions.js、app.js、render-page.js、sheets-page.js、gestures.js、ui-kit.js、optics.js；ServiceActivity 的本地壳，主要是电量兼容和学习通账号子页|
|随兼容壳绑定的旧页面模板|9|classroom.js、curriculum-page.js、home-page.js、library-personal-page.js、power-page.js、profile-page.js、school-login-page.js、tasks-page.js、trajectory-page.js；普通原生入口不因此变回网页，逐页核查备用入口与页面内导航再退役|
|兼容壳日历之外的共享业务|6|academics.js、account-flow.js、courses.js、diagnostics.js、services.js、sync-status.js；仍给兼容壳账号、学习通交接、电量和七项本地请求等使用|

下一阶段可保留 16 个官方读页/授权脚本，优先用合成测试逐个替代或收掉带有真实备用入口的本地兼容页；涉及学校/图书馆/学习通正式认证的更大替换，只有在存在可用的同等授权通道、能证明 Cookie/登录、错误和业务语义不变时再做。不能为了数字把有效的官方回跳、真实周次或续借流程砍掉。U净的 storage-export.html 是旧 Kotlin 收藏保护，另行保留，不在 39 个 JS 资产统计中；没有触碰未转移数据。

### B28 · 兼容今日摘要和课表设置的逐入口核对
普通「今日安排」由 CampusShell 的 Agenda 接原生课表；兼容旧壳的「今日课程」是另一处读缓存摘要：旧的校历覆盖、单行日期/地点、课程索引与原生课表按实际学期范围的语义并不完全相同，不把其详情整页悄悄换成另一个页面。兼容卡片去课表走 B20 已验的固定目的地，旧课表网格字号/圆角已经由原生 scheduleStyle 提供，兼容设置里的「启动首屏」是另一项，保留原语义。兼容今日摘要用同一份课表快照一次生成时段上下文，各课程/详情的节次、地点、当天判定和顺序保持，不做联网或自动同步。合成旧壳 DOM 检查本周/当天、多个课程、课程详情、只传空参数跳原生课表，以及没有触发同步。

删除已无现行调用的 campusServiceCall、nynuOpenSheet、nynuUtilityCard 三个转接别名，不动真正在用的 callService、openSheet、todayUtilityCard；保留规则、反馈、更新、图书馆/账号等实际能力。旧咪咪无用测试夹具仅作历史归档。本批没有更改个人借阅、续借、学校会话或者当前任何原生官方读法。

### B29 · 兼容壳不在后台、无可绘制层时请求玻璃帧
optics.js 仅在当前文档可见且有英雄卡/已打开弹层时安排一帧，返回前台补画，打开及显示时维持原有四层绘制、参数和几何检查。合成 DOM/画布验证空白、后台跳过、恢复、去重和正常关闭，不冒称真实手机 GPU 或帧率数据。


### B30–B34 · 原生路由收口，兼容壳仅保留实际电量备用入口

主导航 CampusServiceSurface 明确区分原生功能、学习通 Activity 与常用工具。普通「空教室」「培养方案」「行为轨迹」「学习通待办」「我的 → 学习通账号」及馆藏中的「我的借阅」走原生有效入口，不挂载本地 index。私有 ServiceActivity 入口再次校验目的地；电量原生初始化失败后才准备 index 启动状态。学校登录与官方读页、当前 Room 数据、旧 Kotlin U净收藏单次导出均原样保留。

下架空教室、培养方案、校园轨迹、私人借阅、待办五个 JS 页面模板，历史回归夹具不打包。原生目录、按钮、查询、授权、借阅与续借没有改变；旧账号清除仍覆盖原来有作用域的旧缓存键，没有接触用户存量。电量备用仍提供官方/内置楼栋房间、账本和读数、故障回退、返回及作用域边界；它不是已经退役的 Java 模拟页面。

|B29 的 23 个本地资产|去向及现行消费者|
|--|--|
|classroom.js、curriculum-page.js、trajectory-page.js、library-personal-page.js、tasks-page.js|已移出 APK；桌面服务路径、原生首页入口或原生馆藏「我的借阅」实为 Kotlin；退役交互仅放测试归档。|
|native-services.js、power-page.js、sync-status.js、services.js|实际备用 index 的 NativeCampus 同步范围、宿舍选择/读数/本机账本、会话状态及现有授权的七项请求；未用脚本名推断为死代码。|
|app.js、actions.js、render-page.js、ui-kit.js、sheets-page.js、optics.js、gestures.js|现行 index 按顺序载入；共享种子、交互、渲染、房间对话框与按钮、通知、画面和事件；去除整个文件需先补上真正使用的部分。|
|academics.js、account-flow.js、courses.js、diagnostics.js、home-page.js、profile-page.js、school-login-page.js|仍由 index 载入；旧壳会定义数据投影、会话、课程规则、旧页面模板/返回等。各模板不再等同于原生业务实际消费者；若剥离需用最小宿主保留现有消费，不可简单批删。|

B34 正常开发包 JavaScript 实数为 34：16 个官方读页/授权脚本，18 个本地兼容脚本；和 B29 比较 16 个官方文件的 APK 对应字节全部相同，calendar.js 只计一次。私人馆藏入口额外以原生 Activity 离线验证明确组件、personal 目标、后退，不连接学校。测试归档不进 APK。未安装、部署、推送、发版或访问实体设备。

### B35 · 备用页刷新缺陷及最小壳对照

现行备用页：修复余额局部变量遮蔽同名在途请求，导致有电量读数时「刷新电量」误为禁用的问题。现在刷新按钮只按原有在途、忙碌条件禁用。没有变更读数请求、持久化、学校重新认证或原生电量页面。


### B36–B37 · 清除废弃轨迹桥和电量启动里的教室目录

撤下原轨迹本地网页的开始/取消桥接；在实际应用源码与两套资产源中均无调用。原生 SchoolGateway 仍使用官方 TrajectoryReader 及同一个读页脚本，保留账号、授权、返回和数据。旧宿主生命周期清理无行为变化。原生教室仍读原内置 JSON；电量备用发挥现作用的仅是宿舍目录，所以不再读取/注入无消费者的教室目录。宿舍目录缺失时保留原官方查询，Kotlin 实际保护双次检查与 seed 作用域不变。没有新增网页桥能力。


### B38 · 验证模拟器真实 WebView 对照（不改变交付入口）


### B39–B41 · 两阶段切换并归档旧本地壳

先在独立 5584 以测试覆盖故意让宿舍静态目录不可读，分别让原壳、最小壳从真实 Kotlin ServiceActivity 的同一失败分支、同一受限文件地址和同一 DisplayBridge 开启。两套均通过：有效身份范围交接，未绑定的读数在发送前拒绝、旧页面写入拒绝、返回退出、重开后失效范围不再交付引导数据或受理写入。未借此改变真实官方认证。

B40 只替换生产用途的本地 index 加载表，保留原 Kotlin 入口、原 HTML 结构及范围前缀、两个必需的宿舍目录分支和现有 power 读取/账本逻辑。现行 index 只加载 calendar.js、power-fallback-shell.js、sync-status.js、services.js、power-page.js、ui-kit.js、power-fallback-modal.js、optics.js；native-services.js 仍由实际宿主按既有入口注入。calendar.js 同时供官方课表使用，统计只计入官方组。这个实际产物也通过同一 5584 隔离真实入口验证。

B41 在加载切换并验证后，把确认无运行消费者的 academics.js、account-flow.js、actions.js、app.js、courses.js、diagnostics.js、gestures.js、home-page.js、profile-page.js、render-page.js、school-login-page.js、sheets-page.js 移出应用资源。十二份原始源码（140,355 B）、原 index 与逐项 SHA-256 保留在测试归档，老课表/扫码/登录页/课程等历史对照仍可重放，不算当前业务。校方原生认证、16 个官方脚本、旧 Kotlin U净收藏保护和现有用户数据不动。实现中没有引入产品开关或绕过原认证的代码。尚未验实际学校账号、真实 renderer 进程被系统回收或生产/真机，日用应用没有安装。

B41 最终普通 APK 为 24 个 JS：16 官方（与 B37 对应条目逐字节一致），8 本地。后者是电量面板与 Kotlin 回调（power-page.js、native-services.js），本地页面支撑（power-fallback-shell.js、power-fallback-modal.js、ui-kit.js、optics.js），共享请求与状态（services.js、sync-status.js）。calendar.js 兼供本地使用，但只计官方一次。storage-export.html 是仅为保留旧 Kotlin U净收藏的一次性导出，字节不变、不计为独立 JS；不需要它来显示电量。



### 目录第三批 · 测试归档归位
