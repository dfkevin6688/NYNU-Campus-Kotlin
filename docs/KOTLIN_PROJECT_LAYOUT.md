# 工程目录与架构

[Android 构建与测试](从源码构建与验证.md) · [Go 服务端](../server-go/README.md) · [版本与兼容性](历史版本与兼容性.md)

## 模块与依赖

公开工程的 [settings.gradle](../settings.gradle) 注册了 23 个 Gradle 模块，包括主应用、两个共享库、五个核心模块和十五个业务模块。`server-go/` 单独用 Go 构建。正式应用 ID 为 `cn.nynu.campus`，主应用的 Kotlin 根包和 Android namespace 仍为 `cn.nynu.campusdemo`。

| 模块 | 路径 | 职责 |
| --- | --- | --- |
| 主应用 | `app/` | 页面与路由、平台权限、会话、网络实现、存储和系统组件 |
| 原生共享库 | `native-shared/` | 页面装配与恢复、更新文件提供器、旧数据兼容 |
| 地图核心 | `map-core/` | 地图解析、渲染、手势、定位和底图缓存 |
| 设计系统 | `core/designsystem/` | 主题、图标和公共界面组件 |
| 核心模型 | `core/model/` | 学期、课表、请求时序和共享值对象 |
| 网络 | `core/network/` | HTTP、请求头和失败分类 |
| 扫码 | `core/qr/` | 相机与选图解码、扫码入口和取景框 |
| 测试工具 | `core/testing/` | 测试时钟、调度器和模拟传输，仅用于测试 |
| 首页 | `feature/home/` | 布局、日程和服务摘要 |
| 课表 | `feature/timetable/` | 课表解析、学期日历、冲突和样式计算 |
| 教务 | `feature/academic/` | 成绩、体测、培养方案与空教室查询规则 |
| 学习 | `feature/learning/` | 作业合并、学习账号、刷新调度和学习日记 |
| 轨迹 | `feature/trajectory/` | 轨迹记录解析、历史聚合与缓存 |
| 图书馆检索 | `feature/catalogue/` | 查询、分页、缓存和馆藏分组 |
| 个人借阅 | `feature/library/` | 借阅状态、到期提示与续借控制 |
| 电费 | `feature/power/` | 寝室、电费账本、统计与读取状态 |
| 思政刷题 | `feature/quiz/` | 课程题库、练习/考试会话、判分、错题收藏与课程内搜题（不随公开仓库分发真实题库） |
| 饮水 | `feature/water/` | 设备、收藏、账单、轮询和回执 |
| 洗衣 | `feature/laundry/` | 附近与收藏、可用状态、订单和扫码规则 |
| 地图业务 | `feature/map/` | 搜索、导航、选点与高清包传输状态 |
| 校园猫 | `feature/cats/` | 图鉴、相册、分页、投稿队列与审核 |
| 热点 | `feature/hot/` | 热点列表、详情、缓存与界面 |
| 意见反馈 | `feature/feedback/` | 提交、撤销、历史、响应分类与防重 |

业务模块之间不直接依赖。跨业务流程由 `app` 组合，业务模块通过参数、接口或回调接收输入。地图模块可依赖 `:map-core` 和 `:core:model`。实际允许的依赖见 [架构策略](../scripts/architecture_policy.json)。

## 怎样定位代码

以馆藏检索为例，查询条件、分页规则和状态测试在 `feature/catalogue/`。检索页、偏好存储和网络适配留在 `app/`。因此两个目录可以拥有相同 Kotlin 包名。请根据职责和 Gradle 模块定位代码，避免把已迁出的规则复制回主应用。

## 图书馆检索模块（`feature/catalogue/`）

`:feature:catalogue` 保留原包名 `cn.nynu.campusdemo.feature.library`，源码在 `feature/catalogue/src/{main,test}/kotlin/cn/nynu/campusdemo/`：

- `feature/library/BookQuery.kt`：检索条件与馆藏接口请求体映射（字段校验在 `request(page, year)` 内，`request` 仅模块内可见）。
- `feature/library/CatalogueController.kt`：`CatalogueController`（检索、翻页、馆藏状态机与晚到回包丢弃）、`CatalogueState`、`CatalogueAccess`、`LibraryLocation`。
- `feature/library/CataloguePage.kt`、`CatalogueEmptyPage.kt`：分页合并、明确空结果判定与缓存页校验。
- `feature/library/ShelfGroup.kt`：馆藏按馆藏地/索书号分组与可借优先排序。
- `feature/catalogue/src/test/kotlin/cn/nynu/campusdemo/`：`BookQueryTest`、`CatalogueControllerTest`、`CataloguePageTest`、`CatalogueCachePageTest`、`CatalogueHoldingsPagingTest`、`ShelfGroupTest`（6 类 34 项）。

宿主 `app/.../feature/library/` 保留 `CatalogueScreen`（Compose 界面）、`CatalogueViewModel`（`viewModelScope` 与缓存/HTTP 回调接线）、`CatalogueClient` / `LibraryApi`（路由与客户端）、封面缓存、个人借阅与登录。

### 新增检索筛选条件应改哪里

1. **规则与请求映射（`:feature:catalogue`）**：在 `feature/catalogue/.../feature/library/BookQuery.kt` 为 `BookQuery` 增加带默认值的字段（既有构造调用无需改动），在 `request(page, year)` 内校验合法值并写入对应请求字段；现有映射为 `sort` → `sortField`、`years` → `publishBegin`（`0` 表示不限年份）、`location` → `locationId`。
2. **缓存与状态（`:feature:catalogue`）**：在 `CatalogueController.kt` 的 `restore()` / `rememberPage()` 同步新字段（缓存键现为 `q`、`sort`、`years`、`location`、`locationName`，总长上限 256,000 字符）；若新条件影响馆藏总数确认（参照 `copies()` 中 `query.location.isBlank()` 的判断）或翻页/同条件判断，一并复核 `search()` / `copies()`。
3. **界面（`:app`）**：在 `app/.../feature/library/CatalogueScreen.kt` 增加控件状态（`rememberSaveable`），构造 `BookQuery(...)` 后调用 `controller.search(...)`；`CatalogueViewModel` 只负责接线，不写检索规则。
4. **测试**：模块内补 `BookQueryTest`（请求映射与非法值拒绝）与 `CatalogueControllerTest`（缓存恢复、同条件判断、乱序回包）；宿主 UI 补 `LibraryCatalogueUiTest`。检索规则不要写回 app：`:feature:catalogue` 只允许依赖 `:core:model`，且模块生产源码禁止导入 app、Compose 与网络实现（由模块依赖与源码边界检查校验）。

## 图书馆个人借阅模块（`feature/library/`）

`:feature:library` 与 `:feature:catalogue` 共享原 Kotlin 包名 `cn.nynu.campusdemo.feature.library`，但 `internal` 按 Gradle 模块隔离，两库互不依赖。模块源码在 `feature/library/src/{main,test}/kotlin/cn/nynu/campusdemo/`，Android namespace 为 `cn.nynu.campusdemo.feature.library.personal`，依赖仅 `api 'org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1'`：

- `feature/library/LibraryLoanContract.kt`：官方读取结果的白名单归一化（模块内使用）。
- `feature/library/LibraryLoanReadLoop.kt`：只读轮询 `LibraryLoanReadLoop` 与端口 `LibraryLoanReadPort`；宿主 `LibrarySync` 通过内部适配器转发 `navigating/ready/step`。
- `feature/library/LibraryPersonalMachine.kt`：个人借阅状态机（刷新、选择、确认、提交、回填、提示、重置），`StateFlow<LibraryPersonalState>`；公开 `LibraryPersonalMachine`、`LibraryPersonalResult`、`LibraryPersonalRejection`。
- `feature/library/LibraryPersonalState.kt`：`LibraryPersonalState`、`LibrarySnapshot`、`LibraryLoan`、`LibraryHistoryEntry`、`LibraryIssue`（含 `fromHostCode`）、`LibraryAccess`、`LibraryRenewStatus`、`LibraryRenewOutcome`、`LibraryRenewItem`、`LibraryConfirmation`、`LibraryRenewJob`、`LibraryNotice`/`LibraryNoticeTone`、`LibraryFailure`、`LibraryPersonalStatus` 及公开常量 `LIBRARY_MAX_RENEW_BATCH`/`LIBRARY_LOAN_ID_MAX`/`LIBRARY_DATE_MAX`。
- `feature/library/LibraryPersonalGateway.kt`：宿主端口 `LibraryPersonalGateway`（`read`/`renew`/`cancel`）与回填 DTO `LibraryReadRequest`、`LibraryRenewRequest`、`LibraryReadReply`、`LibraryRenewReply`、`OfficialLoanRow`、`OfficialHistoryRow`；官方 CAS/SSO、会话、WebView 由宿主实现。
- `feature/library/LibraryPersonalContract.kt`：读取校验与续借判定（模块内使用）；`LibraryPersonalText` 为公开文案对象，供宿主侧适配器测试比较原生文案。
- `feature/library/LibraryRenewAttempt.kt`：续借脚本一次性注入守卫。
- `feature/library/LibraryDue.kt`：`LibraryDue` 与 `libraryDue(raw, today)` 到期提示。
- `feature/library/src/test/kotlin/cn/nynu/campusdemo/`：`LibraryLoanContractTest`、`LibraryLoanReadLoopTest`、`LibraryRenewAttemptTest`；`feature/library/` 子包：`LibraryDueTest`、`LibraryPersonalContractTest`、`LibraryPersonalMachineTest`、`LibraryPersonalConcurrencyTest`、`LibraryPersonalRenewTest`（8 类 68 项）与夹具 `LibraryPersonalTestSupport.kt`。

宿主 `app/.../feature/library/` 保留 `LibrarySync`（根包）、`LibraryPersonalAdapter`、`LibraryPersonalOfficialSession`、`LibraryPersonalHost`、`LibraryPersonalScreen`、`LibraryServiceHost`、`LibraryLaunchRoute`、`LibraryLoginActivity`、`LibraryBrowserRules` 等装配、官方会话、Compose 与登录；宿主测试 `LibraryPersonalAdapterTest` 等仍在 `app/src/testDebug`。`:feature:library` 生产源码禁止导入 app、检索/热点等其他业务模块、Compose 或网络实现。

## 扫码共用模块（`core/qr/`）

`:core:qr` 的 Android namespace 与 Kotlin 包均为 `cn.nynu.campusdemo.feature.qr`，源码在 `core/qr/src/{main,test}/kotlin/cn/nynu/campusdemo/feature/qr/`，资源只含 `core/qr/src/main/res/layout/qr_capture.xml` 与 `qr_scanner_view.xml`，清单只登记竖屏 `QrCaptureActivity`（`exported=false`），`CAMERA` 权限仍由 `app/src/main/AndroidManifest.xml` 声明：

- `QrPixels.kt`：ARGB 像素多策略二维码解码（整图/中心裁剪/绿色通道/放大，模块内使用）。
- `QrImage.kt`：`QrImage.decode(context, uri)` 读取系统选图并解码，坏图或无效 URI 返回 `null`。
- `QrScanner.kt`：Compose 入口 `rememberQrScanLauncher(onScan, onMessage, onStart, onEnd)`，处理相机权限与扫码结果回调顺序；取消、权限拒绝、启动失败不触发 `onScan`。
- `QrCaptureActivity.kt`、`QrViewfinderView.kt`：扫码页与取景框动画，由两套布局与清单按全限定类名实例化。
- 模块源码禁止导入 app、业务模块与网络实现；仅允许 Compose（扫码入口）与本模块生成的 `R`。喝水 `feature/water/WaterNativeScreen.kt` 与洗衣 `feature/laundry/...` 页面、URI 选择与会话/订单动作留在 `:app`。
- `core/qr/src/test/kotlin/cn/nynu/campusdemo/feature/qr/`：`QrPixelsTest`、`QrViewfinderViewTest`、`QrImageTest`、`QrScannerTest`（4 类 19 项）。

## 反馈模块（`feature/feedback/`）

`:feature:feedback` 的 Android namespace 与 Kotlin 包均为 `cn.nynu.campusdemo.feature.feedback`，源码在 `feature/feedback/src/{main,test}/kotlin/cn/nynu/campusdemo/feature/feedback/`，清单为无组件空清单、无资源，依赖仅 `api 'org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1'`（测试使用 JUnit 与 org.json）：

- `FeedbackFlow.kt`：公开 `FeedbackFlow`、`FeedbackState`、`FeedbackReply`、`FeedbackFailure`、`MAX_FEEDBACK_IMAGES`、`feedbackCancelConfirmedId` 与 `classifyFeedbackResponse`；失败文案、草稿、互斥与图片校验实现保持模块内可见。
- `FeedbackHistory.kt`：公开 `FeedbackRecord`、`FeedbackHistoryState`、`FeedbackHistoryStore`、`parseFeedbackHistory`、`findDuplicateFeedback`、`feedbackCategoryLabel`、`feedbackStatusLabel` 与 `formatFeedbackTime`；`normalizeFeedbackText` 保持模块内可见。
- `feature/feedback/src/test/kotlin/cn/nynu/campusdemo/feature/feedback/`：`FeedbackFlowTest`、`FeedbackHistoryTest`、`FeedbackCancelHistoryTest`（3 类 23 项）。
- 宿主 `app/.../feature/feedback/` 保留 `FeedbackViewModel.kt`（HTTP、客户端元数据、origin/owner token、图片任务与可观察状态）、`NativeFeedback.kt`（Compose 页面、选图器、预览、隐私提示）与 `FeedbackUploadImage.kt`（1280px / 240 KiB 四轮策略）；通用 JPEG 压缩与服务地址校验在 `common/UploadImage.kt`、`common/CampusServiceBase.kt`。模块源码禁止导入 app、其他业务模块、Compose 与网络实现。
- 宿主回归：`FeedbackHostTest`（8 项）、`FeedbackUploadImageTest`（5 项，合成 ContentProvider 驱动系统 URI 读取）、`MimiUploadImagePolicyTest`（10 项）、`AssessmentRulesTest`（5 项）在 `app/src/testDebug`。

## 课表模块（`feature/timetable/`）

`:feature:timetable` 的 Android namespace 与 Kotlin 包均为 `cn.nynu.campusdemo.feature.timetable`，源码在 `feature/timetable/src/{main,test}/kotlin/cn/nynu/campusdemo/`，清单为无组件空清单、无资源，依赖仅 `implementation project(':core:model')`（JUnit 与 org.json 仅测试）：

- `Timetable.kt`：公开 `agenda`、`conflicts` 与 `ScheduleDecoder.decode`（v2 课表解码、考核方式与提示徽标、周次覆盖校验）。
- `SchedulePlan.kt`：公开 `Schedule.withPlanCourses`（培养方案投影，仅当前学期、按代码/名称键匹配）与 `Schedule.withRules`（审核校正的考核方式）。
- `SchoolScheduleParser.kt`、`SchoolScheduleCalendar.kt`：教务官网格解析、上课时间与周次规则、学期日历与 v2 元数据补全；公开 `SchoolScheduleParser.assessmentInput`/`attachAssessment`、`SchoolScheduleCalendar.at`/`readerConfig`/`parseTimetable`/`complete`/`slotCount` 与 `SchoolScheduleParseException`。
- `NativeScheduleAssessment.kt`：公开 `TimetableAssessment` 与 `matchNativeTimetableAssessment`（同 Term 培养方案原生匹配）。
- `ScheduleStyle.kt`、`TermSummary.kt`：公开 `ScheduleStyle`（缩放/圆角编解码）与 `termSummary`/`weekRanges`/`weekBadge`。
- `TimetableGridMath.kt`、`TimetableGroups.kt`：公开 `timetableWeek`/`timetableDays`/`timetableMaxDayColumns`/`timetablePeriods`/`timetableEdges`/`timetablePosition`/`TIMETABLE_MAX_PERIODS`/`TimetableRevealStage`/`timetableRevealCount` 与 `gridGroups`。
- `feature/timetable/src/test/kotlin/cn/nynu/campusdemo/`：`SchoolScheduleParserTest`、`NativeScheduleAssessmentTest`、`ScheduleStyleTest`、`TermSummaryTest`、`ScheduleCoverageTest`、`TimetableRevealTest`（6 类 26 项）。
- 宿主 `app/.../feature/timetable/` 保留 `ScheduleRepository.kt`（登录/会话/`CampusState`/回包校验/plan 适配）、`CorrectionViewModel.kt`、`CourseCorrection.kt`、`CompatibilityTimetableActivity.kt`、`ScheduleStyleDialog.kt`、`TimetablePage.kt`、`FittedTimetableGrid.kt`（Compose 与 `timetableHeaderFonts`/`inProgress`/`roomLabel`）与兼容类型别名 `TimetableHostTypes.kt`。模块源码禁止导入 app、其他业务模块、Compose 与网络实现。

## 教务模块（`feature/academic/`）

`:feature:academic` 的 Android namespace 为 `cn.nynu.campusdemo.feature.academic`，Kotlin 包保留 `cn.nynu.campusdemo`（4 个根包文件）与 `cn.nynu.campusdemo.feature.academic`（10 个业务文件），源码在 `feature/academic/src/{main,test}/kotlin/cn/nynu/campusdemo/`，清单为无组件空清单、无资源，依赖仅 `implementation project(':core:model')`（JUnit 与 org.json 仅测试）：

- 根包：`AcademicResultEnvelope.kt`（`AcademicResultEnvelope.parse`/`expectedField`）、`SchoolAcademicDocument.kt`（`SchoolDocument`、`SchoolAcademicDocument`、`SchoolResultPoll`）、`SchoolLoginPolicy.kt`（路由/探测/续登/CAS 提交判定）、`SchoolPortalFallback.kt`（门户回退定时器）。
- `feature/academic/`：`FitnessBrowserRules.kt`（体育/统一认证 HTTPS 地址判定；只放行 `java.net.URI`/`URISyntaxException` 值类型）、`RoomLogic.kt`（`RoomFilter`、`RoomAnswer`、`roomQuery`、`parseAnswer`）、`RoomTimeResult.kt`（空教室时段结果归一化）、`SchoolTiming.kt`/`combinedTimings`、`SchoolTransportFailure.kt`/`schoolSyncMessage`、`FitnessCacheFormat.kt`（`encodeFitnessCache`/`decodeFitnessCache` v2）、`FitnessResult.kt`（`FitnessItem`、`FitnessResult`、`parseFitnessScores`、`FitnessRequestFence`）、`GradeRows.kt`（`GradeRow`、`parseGrades`、`encodeGrades`、`gradeMean`）、`StudyPlan.kt`（`PlanRow`、`StudyPlan`、`parsePlan`、`referenceTerms`、`termValid`、`studyYearOf`、`planNumber`、`planTermMetrics`；`reference`/`senior` 为参考课，不进本班课表）、`RoomBands.kt`（`RoomWeekBand`、`roomWeekBands`、`roomPeriodNumber`）。
- `feature/academic/src/test/kotlin/cn/nynu/campusdemo/`：`AcademicParsingTest`、`AcademicPlanMetricsTest`、`AcademicResultEnvelopeTest`、`FitnessGradesCacheTest`、`RoomTimeResultTest`、`RoomWeekBandsTest`、`SchoolAcademicDocumentTest`、`SchoolLoginPolicyTest`、`SchoolPortalFallbackTest`、`SchoolSavedRenewalPolicyTest`、`SchoolTimingTest`、`SchoolTransportFailureTest`（12 类 55 项）。
- 宿主 `app/.../feature/academic/` 保留 `AcademicRepository`（Room 事务、聚合 `AcademicPage`）、`AcademicDataSource`、`AcademicScreen`/`AcademicServiceScreen`、`FitnessGrades`（Compose 窗口与指标）、`FitnessOfficialBrowser`（WebView/Cookie）、`FitnessGradesCache`（Room 缓存）、`FitnessGradesResult`（仅 `fitnessCampusReadBlock`）、`GradePage`/`PlanPage`/`RoomWeekSchedule`（Compose 视觉）、`RoomPage`、`SchoolGateway`；根包保留 `SchoolSyncFlow`、`AcademicReadScripts`、`SchoolCampusProbe`。模块源码禁止导入 app、其他业务模块、Compose 与网络实现（`java.net.URI`/`URISyntaxException` 值类型除外）。

## 学习模块（`feature/learning/`）

`:feature:learning` 的 Android namespace 与 Kotlin 包均为 `cn.nynu.campusdemo.feature.learning`，源码在 `feature/learning/src/{main,test}/kotlin/cn/nynu/campusdemo/feature/learning/`，清单为无组件空清单、无资源，依赖 `implementation project(':core:model')` 与 `api 'org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1'`（JUnit、org.json 与 kotlinx-coroutines-test 仅测试）：

- `feature/learning/`：`AssessmentRules.kt`（`assessmentRules`、`assessmentProposal`）、`HomeworkCourseScope.kt`、`HomeworkCourseSelection.kt`（`HomeworkCourseSelection`、`Selection`、`normalizeCourseName`、`buildCourseCatalog`、`selectHomeworkCourses`）、`HomeworkMerge.kt`（`mergeHomework`）、`HomeworkPortalAssignments.kt`（`HomeworkPortalAssignments.normalize`）、`HomeworkPortalCourses.kt`（`HomeworkPortalCourses.normalize`）、`HomeworkReadState.kt`（读回游标/暂存与提交）、`LearningAccountPorts.kt`（`LearningCredentialStore`、`LearningAuthGateway`、`LearningAuthSink`、`LearningLoginRequest`、`LearningAuthOutcome`、`LearningAccountRejection`、`LearningAccountResult`）、`LearningAccountMachine.kt`（`LearningAccountMachine`）、`LearningAccountState.kt`、`LearningAccountUiModel.kt`、`LearningCredentialOwnership.kt`（`learningPrincipal`、`learningSavedOwnerAllowed`、`learningCachePrincipalMatches`、`LearningLoginCredentialGate`、`settleLearningLoginCredential`、`learningLoginPending`）、`LearningLocalResume.kt`、`LearningProjection.kt`（`projectLearningTasks`）、`LearningReadArbiter.kt`（`LearningReadArbiter`、`appLearningReads`）、`LearningRefresh.kt`（`LEARNING_CACHE`、`LearningPlan`、`acceptLearningHandoff`、`learningPlan`、`LearningWindow`、`LearningReader`、`runLearningRefresh`）、`LearningRefreshLaunch.kt`（`launchLearningRefresh`）、`LearningScope.kt`（`LEARNING_ID`、`learningScope`、`learningChoices`）、`LearningTaskModule.kt`（`LearningManualMode`、`LearningTerm`、`activeLearningTerm`、`scopedLearningState`、`manualLearningResult`、`nativeLearningDashboard` 等）、`LessonWeeks.kt`（`lessonWeeks`）、`StudyJournal.kt`（`JournalGroup`、`JournalFilter`、`JournalAssignment`、`StudyJournal`、`studyJournal`）。
- `feature/learning/src/test/kotlin/cn/nynu/campusdemo/`：`AssessmentRulesTest`、`HomeworkMergeTest`、`HomeworkPortalCoursesTest`、`LearningIdentityOwnershipTest`、`LearningLocalResumeTest`、`LearningProjectionTest`、`LearningReadArbiterTest`、`LearningScopeTest`、`LearningTaskModuleTest`、`LessonWeeksTest`；`.../feature/learning/`：`LearningAccountTest`、`LearningAccountUiModelTest`（12 类 68 项）。
- 宿主 `app/.../feature/learning/` 保留 `CampusLearningAccount`、`LearningAccountHost`、`LearningAccountScreen`、`AssessmentClient`、`LearningCacheWrite`、`LearningForeground`、`LearningLinks`、`LearningLocalDashboard`、`LearningPicker`、`LearningSessionCheck`、`LearningTaskActivity`、`LearningVault`（Keystore/所有权/退出闸门）、`LessonDialogs`、`StudyJournalCover`，根包保留 `HomeworkSyncReadback`、`LearningSyncFlow`。模块源码禁止导入 app、其他业务模块、Compose 与网络实现；不持有 Keystore、WebView、Activity 或缓存写入。

## 轨迹模块（`feature/trajectory/`）

`:feature:trajectory` 位于 `feature/trajectory/`，Android namespace 与 Kotlin 包均为
`cn.nynu.campusdemo.feature.trajectory`。依赖方向为 `:app → :feature:trajectory`，轨迹模块无生产项目依赖。

- `TracePage` 和 `TraceHistory` 校验、合并和分组记录。`TrajectoryPayload`、`TrajectoryDomFields` 和 `TrajectoryDecision` 处理 JSON、账号检查结果以及空列表、失效和重试状态。
- `:app` 保留 `TraceServiceScreen`、`HostTrajectoryRead`、`TrajectoryHostAdapters`、`TrajectoryApi` 和 `HostTrajectoryPageReader`，负责教务页面拼装、会话、请求取消和过期回包。`trajectory-reader.js` 与 `account-submit.js` 继续由宿主读取。
- `TraceHistoryTest`、`TrajectoryApiTest` 和 `TrajectorySyncTest` 随纯规则迁移。宿主用例覆盖构造器兼容、取消与晚到回包、教务仓库和轨迹解析联动。

## 宿舍电费模块（`feature/power/`）

`:feature:power` 的 namespace 与 Kotlin 包均为 `cn.nynu.campusdemo.feature.power`。依赖为 `:app → :feature:power → :core:model`。

- 模块负责账本、分日统计、刷新规则、房间值对象与排序、官方请求和回包校验。`PowerNativeFlow` 仍按一个实例监视器管理授权、房间读取、取消和回包代际。目录步骤在 `PowerDirectorySelection.kt`。
- `:app` 负责学校登录复用、资产加载、浏览器、偏好、定时、页面和组件。`DormDirectory` 与 `NativeDormPicker` 在电费宿主包，向纯模型传递原先的目录和读数。
- `:core:testing` 提供电费合成读数、房间和错误回包夹具，只用于测试。模块与宿主 JVM 用例分别验证计算规则和真实装配契约。

## 饮水模块（`feature/water/`）

`:feature:water` 的 namespace 与 Kotlin 包均为 `cn.nynu.campusdemo.feature.water`。模块通过 `:core:model` 使用校区时间规则，负责设备状态、账单、历史收藏、DID 和计量回执的纯投影与校验。

- iLife 传输、会话、缓存存储和退出复位在 `:app`。宿主 `IlifeReadResponses` 接入模块的 `WaterReadSnapshot`，新旧入口使用同一套状态投影。
- `WaterNativeScreen` 使用现有 `:core:qr` 的扫码入口。验证码下载、系统时钟、Compose 页面与回调生命周期由宿主掌握，模块的时间规则以显式时间处理。

## 洗衣模块（`feature/laundry/`）

`:feature:laundry` 的 namespace 和主 Kotlin 包为 `cn.nynu.campusdemo.feature.laundry`，依赖 `:core:model`。扫码状态和可操作规则在 `scan` 子包。

- `LaundrySliceMachine` 管理状态、请求代际和取消；附近、收藏、洗衣房的读取处理分别实现，入口和回包锁同一实例。网关和宿主端口使用原有只读类型。
- `:app` 装配 U 净会话、UjingApi、扫码共用入口、外部跳转、持久化和订单操作。`LaundryAvailability` 把现有只读请求和成功判定交给纯投影，`LaundryReadReplies` 保留原来由宿主完成的上游错误映射。
- 旧收藏、首页和扫码入口继续使用同一投影、所有权校验与订单历史格式。状态机和规则有独立 JVM 测试，扫码控制器与宿主接线走 app 测试。

## 主应用源码结构（`app/src/main/kotlin/cn/nynu/campusdemo/`）

- `host/CampusActivity.kt`、`host/`：启动、宿主生命周期、页面切换与外部入口。
- `data/local/`：Room/SQLCipher 本地数据库（`CampusStore` 等）、加密存储与迁移。
- `common/`：公共工具与本地适配（HTTP、请求头与请求生命周期原语已迁入 `core:network` / `core:model`，此处保留兼容引用）。
- `designsystem/`：应用内主题与部分界面适配（模块级组件在 `core/designsystem`）。
- `feature/`：按功能组织的宿主页面与适配代码。
  - `home/`：首页卡片、布局与快捷入口
  - `timetable/`：课表页面、网格 Compose、修正与样式弹窗、兼容入口与 `ScheduleRepository` 宿主接线；课表规则由 `:feature:timetable` 提供
  - `academic/`：成绩、体测、培养方案、空教室与教务读取的 Compose 页面、Room 仓库/缓存、WebView 官方浏览与宿主同步；纯规则由 `:feature:academic` 提供
  - `cats/`：校园猫档案、照片墙、点赞/关注、公审与排行榜
  - `library/`：检索与馆藏界面、ViewModel、HTTP 与缓存存储适配、个人借阅页面/宿主适配与 CAS/SSO；检索规则由 `:feature:catalogue` 提供，个人借阅与续借规则由 `:feature:library` 提供
  - `map/`：校园地图界面、图层、定位、离线步行路线、室内平面与全景/航拍入口（底图/渲染核心在 `map-core`）
  - `laundry/`、`water/`、`power/`、`learning/`、`trajectory/`：洗衣机、饮水、电费、学习通与行为轨迹（扫码共用入口在 `core/qr/`；学习纯规则由 `:feature:learning` 提供，轨迹纯规则由 `:feature:trajectory` 提供，此处保留页面、凭据库与宿主接线）
  - `feedback/`：意见反馈页面（`NativeFeedback.kt`）、ViewModel/HTTP 接线（`FeedbackViewModel.kt`）与图片读取策略（`FeedbackUploadImage.kt`）；提交/撤销/历史规则由 `:feature:feedback` 提供
  - `hot/` 已迁出为独立 Gradle 模块 `feature/hot/`（见上表），主应用通过模块依赖引用。
- `host/` 中的 `AppDependencies`：应用级依赖图（时钟、调度器、仓库与数据源工厂），Activity/ViewModel 通过构造器注入；由 `CampusApplication` 懒加载持有，不持有 Activity/View/WebView 或页面作用域。
- `update/`、`widget/`：应用内更新与桌面小组件。

主应用资源在 `app/src/main/res` 与 `app/src/main/assets`；`app/src/main/assets/campus-map-sample/` 是合成样例地图（`demo=true`，仅用于演示与默认构建），真实地图不会进入本仓库。

## 构建与资源边界

- 正式/调试包默认使用合成样例地图；本机真实地图通过 `-PnynuCampusMapDir=<目录>` 显式注入，真实地图目录被 `.gitignore` 忽略。
- 正式版默认隐藏暂不可用的在线高清实景下载入口；Debug 内部测试注入实现不包含在公开仓库中，公开构建产物不包含任何测试身份或模拟下载实现。
- Go 服务端位于 [server-go](../server-go/README.md)。应用通过可选的 `-PnynuServiceOrigin` 连接自有的兼容 HTTPS 服务，接口语义见[服务端接口总览](服务端接口总览.md)与[咪咪原生HTTP接口契约](咪咪原生HTTP接口契约.md)。
- 本地数据：Room/SQLCipher 保存课表、缓存与匿名设备会话；账号密码由 Android Keystore 管理密钥加密保存于本机；退出登录/切换账号清除对应会话与凭据。

## 开发与验证

1. 在对应的业务模块修改规则，并在同一模块补行为测试。需要系统资源时，由主应用实现所需接口。
2. 改动模块、依赖或源集后，运行架构检查。检查会核对项目依赖、源集归属与 Kotlin 包边界。
3. 同时验证业务模块与宿主。例如修改地图选点后执行 `./gradlew :feature:map:testDebugUnitTest :app:testDebugUnitTest`。
4. 按 [构建指南](从源码构建与验证.md) 验证公开样例包和资源隔离。[Public CI](../.github/workflows/public-ci.yml) 定义完整任务和报告路径。

```bash
python3 -B scripts/verify_public.py
./gradlew --no-configuration-cache --no-configure-on-demand -I scripts/check_architecture.init.gradle :checkArchitecture
```

## 思政刷题模块（`feature/quiz/`）

`:feature:quiz` 的 namespace 为 `cn.nynu.campusdemo.feature.quiz`，业务代码位于子包 `cn.nynu.campusdemo.feature.quiz.core`，无工程依赖（仅协程与 `org.json`）。模块负责题包解析（`QuizBankCodec`）、判分（`QuizGrader`）、课程内搜索与高亮映射（`QuizSearchIndex`）、会话/考试状态机与持久化编解码（`QuizStudyCore` 及其扩展）。宿主 `app/.../feature/quiz/` 保留既有 Compose 页面、`QuizController` 与正式页面 `QuizServiceScreen`，以及按账号隔离的文件存储 `QuizFileStorage`、HTTP 题包来源 `QuizHttpSource`（目录/单课题包、ETag/304、gzip、SHA-256 版本缓存）与资产题包来源 `QuizAssetSource`。真实题库不进入公开仓库，也不内置进正式发行包：Release/Perf 统一从服务端 `/v1/quiz/*` 按课程分发；仅 Debug 可用 `scripts/quiz/import_quiz_bank.py` 生成题包后以 `-PnynuQuizBankDir=<目录>` 注入资产做离线开发验证。
