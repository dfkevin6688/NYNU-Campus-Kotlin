# 咪咪 Kotlin 原生 HTTP 契约（v2 · 现行）

## 范围与兼容

- 公网服务原有基址形如 **HTTPS origin + /nynu**；下表路径相对这个基址。例：`POST /nynu/v2/mimi/gallery`。测试只绑定 127.0.0.1。Kotlin 0.1.1 起 `/v2/mimi/*` 已在生产使用；本文与现行路由对齐（最后核对 2026-12-20）。
- 24 条 MIME/HTTP 契约都通过同一 Python 服务、SQLite 及现有业务方法；不新增第二套目录、账号、媒体存储或审核模型。旧版 `/v1/*` 请求、回包和认证维持；旧点赞仍是 toggle，只把同一数据库写操作放入事务。
- 本文的 HTTP v2 指接口版本，与本地 SQLite schema 版本不是同一概念。
- 旧 JS 中关注、已读、筛选分组和用户被观察到的浏览记录保持为本机数据；用现有 Kotlin 状态/持久层读取现有记录，不上传服务端。目录关键词、状态、关注/未读分组与排序由 Kotlin 对同一目录快照处理，避免重复请求。

## HTTP 与认证

所有路径只接受 **POST**，UTF‑8 JSON 对象，`Content-Type: application/json`，请求体都含本设备原有 `token`。使用客户端真实 `X-NYNU-Version: <versionCode>`；仍按服务端现有最低版本规则检查，不把版本头当认证。一般 JSON 请求最多 24,000 字节，照片投稿与封面上传最多 7 MiB（包含 base64 开销）；不要把 6 MiB 的旧服务函数原始图上限误认成可发送的 JSON 图大小。

设备 token 沿用现有 16–128 字符格式和现有匿名设备登记机制；不使用校园网密码，不把管理员 Basic 密码放在 App。设备禁用仍拒绝业务；管理员操作必须是服务端认定 active 且 admin。原 `/v1/device` 支持的旧 token 迁移参数仅供原有安装迁移，一般不传；成功登记中的 `role` 和 `status` 不是客户端授权凭证。公审投票限制、所有权、管理权限均由旧业务规则检查。服务器运维专用的 Basic 管理网页/批量导入/导入预览仍不下放到原生 App，旧 API 保持。

### 本机历史身份迁移（只在支持显式协议的 v2 服务上启用）

- 只有当前安装仍合法持有旧 `legacy_token`、且明确要切到不同的规范 `token` 时才发送：`{"token":"<本机新凭据>","legacy_token":"<本机旧凭据>","identity_migration":"preserve_history_v1","code":"ABC-234"}`。已可靠存有旧设备码则带 `code` 检查一致性；只有码、没有旧凭据，不可迁移。普通登记省略迁移字段，仍返回普通三字段；客户端必须看到 `data.identity_migrated: true`，且已知旧码时要求它与回包设备码一致，才封存本地旧凭据。旧版 v2 不支持新字段，按未知字段拒绝；不得为了绕过去掉协议或回退 v1 迁移。
- 服务器在同一 SQLite `BEGIN IMMEDIATE` 事务中保留设备码、角色、状态、首次登记时间，整体转移照片投稿、猫咪照片标签、照片点赞、每日投票、公审投票、档案笔记修订、纠错和应用建议（仍用原设备 token 所属记录）。不重写历史审计的 `cat_notes.updated_by` 与 `cat_change_log.actor`，也不改照片、票数、审核规则、聚合状态或其他账号。提交后回包；在事务任一步失败时迁移记录、设备与业务归属一起回滚。
- 目标已登记、目标已有孤立归属、码不符或尝试改变已消费的迁移配对，都返回统一 `409 identity_migration_conflict`，不泄露冲突方标识。找不到有效旧记录时不创建新身份；旧凭据禁用则不转移。收据只记凭据摘要、成功配对和设备码，两边摘要唯一；仅精确同对可重试，不再转移或叠加历史。对连接中断/回包未收到，客户端应保留原凭据并重试同一请求。不允许追加迁移、反向迁移或解锁旧凭据。
- 新服务的原 v1 与 v2 业务均不再把已迁移退役的旧凭据登记成新设备；v1 未迁移用户和兼容请求/响应仍沿旧接口。已获得初次授权但尚未写出的业务也会在写锁下复查旧凭据是否已退役。候选不推断或修复历史版本已产生的孤立旧记录，没有可信旧凭据、原设备记录及所有权证据就不自动归并。

统一 JSON 成功：`{"ok":true,"data":{...}}`。错误示例：`{"ok":false,"error":{"code":"revision_conflict","message":"数据已更新，请重新读取"}}`。按 HTTP 状态和 `error.code` 分支，不匹配中文。v2 成功的远程时间字段 `updated_at/created_at/reviewed_at` 是 ISO 8601（保留源偏移；历史无偏移则按北京时间解释）或 `null`，排行榜 `day` 是北京时间日期。JSON 默认 `Cache-Control: no-store`，不跨账号分享带设备状态的数据。成功的 `photo/original` 与 `photo/preview` 是直接图片字节而非 JSON；它们的错误仍为 JSON。

| HTTP | error.code | Kotlin 处理 |
| --- | --- | --- |
| 400 | invalid_request | 字段类型、格式、值或目标参数不合法；不要原样自动重试 |
| 401 | device_token_required | 确认本机设备凭据；不要为绕过错误生成新身份 |
| 403 | forbidden | 设备禁用、本人公审、缺管理员权；保留禁止状态 |
| 404 | route_not_found | 当前服务未提供该版本或路径无效；仅对已知 v1 同义只读接口可显式回退 |
| 404 | legacy_identity_not_found | 无可迁移的旧设备记录；保留现有本地状态，不按显示设备编号推断身份 |
| 404 | resource_not_found | 资源未找到或不向当前设备公开；不要据此推断所有权 |
| 405 | method_not_allowed | 检查方法；已识别路径返回 Allow: POST |
| 409 | identity_migration_conflict | 无法安全迁移；不改身份、不创建新身份、不合并任何历史 |
| 503 | identity_migration_paused | 新 v2 历史迁移未获许可（含未审批、已过期或不匹配）；保留原凭据与本地数据，不回退旧写入；已完成的精确回执重试仍可确认 |
| 409 | revision_conflict | 重读合照身份再提示用户确认，不静默覆写 |
| 409 | state_conflict / vote_limit | 刷新投稿/审核/点赞以外动作当前状态、限制或剩余票数 |
| 413 / 415 | payload_too_large / unsupported_media_type | 缩图/压缩或更正 Content-Type |
| 426 | upgrade_required | 现有版本门槛，error.minVersionCode 为整数 |
| 429 | rate_limited | 退避；v1/v2 同类动作共用既有限流窗口（同一进程） |
| 500 / 503 | internal_error / temporarily_unavailable | 保持缓存和未确认状态，只对读取与明确安全的动作重试 |

## 完整路线及 JS/Kotlin 替换矩阵

下表每个路由以 `/v2/mimi/` 开头，token 不重复列出。参数名为请求 JSON 中的实际字段；「必」为必填。表中响应内容均位于 data 内（图片字节例外）。字段稳定性：未写出来的既有兼容可选字段可忽略。

| 旧操作/入口 | 相对路径 | 请求参数 | 成功 |
| --- | --- | --- | --- |
| device，设备登记 | device | 普通登记可选 code；迁移传独立 legacy_token 及 identity_migration，并建议带已存 code | 200：code、role、status；确认迁移时额外 identity_migrated:true |
| catCatalog，目录/封面 | catalog | cover_ids（可选，1–24 个唯一 cat_id；省略为全量） | 200：version、cats、removed（全量读为 []） |
| catUpdates，目录新旧对比 | updates | known（可选，默认 {}，cat_id → [条目 revision, 旧照片数]）、version（可选，目录 version） | 200：version、变更 cats（含 photo_delta）、removed |
| cats-detail，档案资料 | detail | cat_id（必） | 200：version、cat；无该条目时 404 |
| catGallery，相册页面 | gallery | cat_id（必）、limit（1–24，默认 6）、before、revision（有 before 必带上一页 photo_revision） | 200：photos、note、total、append、next_cursor、photo_revision、reset |
| catRanking | ranking | 无 | 200：day、scope、remaining、voted、cats[{id,name,votes}] |
| catVote，每日投票/取消 | vote | cat_id（必）、cat_name（兼容可选）、votes（只能为整数 1）、cancel（布尔，默认 false） | 200：accepted、remaining、可选 cancelled |
| catPhoto，查看原图 | photo/original | photo_id（必） | 200：受认证的字节流和 Content-Type |
| catPreview，旧大图兼容 | photo/preview | photo_id（必） | 200：受认证的大图派生字节，优先用 gallery.browse URL 避免此额外请求 |
| catLike | photo/like | photo_id、liked（均必，目标布尔状态） | 200：photo_id、liked、likes；相同目标重复提交不会反转 |
| catUpload，投稿 | photos | image（必，data:image/...;base64,...），至少 cat_id 或 cat_name 其一；caption、raw、direct、marks、unknown_cats 可选。marks 是最多 8 条 {cat_id,x,y}，坐标为 0–1 或两项都空。direct 仅管理员可提交 | 202：photo_id、cat_id、status、thumb，待审会给 task_id；直发可有 direct=true |
| catSubmissions，我的投稿 | submissions | 无 | 200：photos（沿用旧版最近 30 条） |
| catCancelSubmission | photo/cancel | photo_id（必） | 200：accepted、cancelled；只允许本人 pending |
| catTag，补认已公开照片 | photo/tag | photo_id、cat_id（必），mark（可选，含 x、y） | 202：status、task_id |
| catNote，建议修改介绍 | note | cat_id、text（必），cat_name 可选；text 最多 1200 字符 | 202：status、revision_id、task_id |
| catAppeal，信息纠错 | appeals | target_type（cat/photo/note）、target_id、reason_type（name/photo/status/duplicate/copyright/other）必填；detail、contact、suggest_name、suggest_status、cat_id 可选 | 202：ticket、task_id、status |
| catAppealCancel | appeals/cancel | ticket（必） | 200：accepted、cancelled；只允许本人 pending |
| reviewNext，公审 | review/next | kind（必，overview/photo/note/appeal）、viewed（可选，≤100 个唯一 task_id） | 200：overview 为 groups；其他为 task 或 null、pending |
| reviewReferences，公审参考照 | review/references | task_id（必）、offset（非负整数，默认 0） | 200：references、total、offset（下一偏移；等于本次传入时停止） |
| reviewVote | review/vote | task_id、vote（必，yes/no/skip） | 200：decision、votes_for、votes_against、votes_skip、quorum、kind |
| catAdmin，档案编辑/创建 | admin/cat | action（必，create/update）、cat_id（更新必需）、name（创建必需）、status、note（省略不修改；空字符串清空） | 200：cat_id、name、status、note |
| catManageIdentities，合照身份分类 | admin/photo/identities | photo_id（必）；读取省略 cat_ids；写入必带 1–8 个 cat_ids 和原 version、unknown_cats 可选（若需要保留当前值请显式发送） | 200：cat_ids、unknown_cats、version；旧 version 返回 409 |
| catDelete，整张或指定相册移除 | admin/photo/delete | photo_id（必），cat_id 选填；传 cat_id 只移除该相册关联，省略才是整张删除 | 200：removed 或 deleted 布尔值、photo_id |
| catCover，管理员封面 | admin/cover | cat_id、image（必，data URL） | 200：cat_id、cover |

`cat_id` 最长 64（英数、下划线、短横线）；`photo_id/task_id` 是 32 位小写 hex，`ticket` 是 16 位大写 hex。状态语义沿用 campus/adopted/missing/pending/deceased。返回中的猫条目包含 cat_id/name/status/photo_count/description/updated_at/photo_revision/revision/cover_revision/cover；目录版本、条目修订、照片修订和媒体修订用途不同，原样按字符串存取，不互换。投稿行另有 cat_name/caption/status/created_at/reviewed_at/thumb。公审 groups 以 photo/note/appeal 为键，每组 count/names；task 共用 kind/task_id/cat_id/cat_name/own/votes_for/votes_against/votes_skip/quorum，按 kind 还可能包含 photo_id/thumb/mark/references/reference_total、revision_id/text/old_text，或 appeal_id/target_type/target_id/reason_type/detail/suggest_name/suggest_status/old_status。注意 SDK 必须接收可选/null 字段并保留旧返回兼容。

示例（合成设备/数据，仅用于说明）：

```json
{"token":"synthetic_device_01","cat_id":"demo-cat","limit":6}
```

```json
{"ok":true,"data":{"photos":[],"note":"","total":0,"append":false,"next_cursor":null,"photo_revision":"17","reset":false}}
```

```json
{"token":"synthetic_device_01","photo_id":"00112233445566778899aabbccddeeff","liked":true}
```

```json
{"ok":true,"data":{"photo_id":"00112233445566778899aabbccddeeff","liked":true,"likes":3}}
```

## Kotlin 接法及缓存

1. **设备与错误**：使用现有设备 token 安全存储和版本头，由现有学校账号与咪咪匿名设备身份各自负责，不把两者互换。建议 kotlinx.serialization/Moshi DTO 按 `ok`/HTTP 响应分支，允许未知字段，错误以稳定 code 驱动。首次原生接入可先按设备成功、目录读取、分页、写入/确认的顺序迁移，不通过 DOM 触发。
2. **单一目录所有者**：首次 catalog；把每只猫 revision/照片数和目录 version 同一事务保存。updates 与列表增量按 cat_id 合并并移除 removed，只有成功响应才推进 version。没有完整缓存时不要仅凭 version 投增量。cover_ids 只更新返回的封面，不用它覆盖整目录。
3. **相册**：首屏不传 before；后续传前一页 next_cursor 和 photo_revision；`append=false` 时替换，`reset=true` 表示旧页修订已失效、本次是新首屏。不要解析游标或跨猫重用；换档案或切换身份丢弃迟到响应。照片记录 photo_id/thumb/browse/caption/likes/liked/identities/unknown_cats，身份点可能为 null。仅把公开派生地址和公开元数据作为共享缓存，需实时隔离的点赞态按当前设备重读。
4. **图片**：相册格按需加载 thumb；查看器优先 browse；只有「看原图」明确触发 photo/original，按响应 MIME/Content-Length 读取并关闭流，不保留原图、不写共享缓存。公开 WebP 使用带版本的不可变 URL，使用同站 HTTPS 解析相对路径。私有投稿、公审缩略图可能是已有内联 data URL；不将待审图发布到静态目录。
5. **重试**：读取、设置同一照片的同一 liked 状态可通常重试（先保证当前档案和设备仍相同）；快速相反操作在客户端串行合并。普通发帖、投稿、纠错、管理员新增、审核投票不是通用幂等接口，遇断线先刷新已知状态/列表，不自动重放；永远不要把 v2 like 自动回退成 v1 toggle。
6. **兼容切换**：正式客户端继续 v1；只有确认后端已提供 v2 才启用 Kotlin 新接口。适配层不复制本机关注/缓存账本。新客户端对旧服务的只读回退应显式且按已知安全路径，不能掩盖权限问题。

## 2026-12-25 新增：目击与批量投稿幂等（服务端 `0.1.0-go.20261225a`）

- **device**：成功回包 `data` 增加 `photo_upload_idempotency: true`；客户端只有看到该字段才启用批量投稿队列，否则保持暂停并提示原因。
- **photos（批量/单张上传）**：请求头可带 `Idempotency-Key`（16–128 位 `[A-Za-z0-9._-]`）；同设备同键同内容重复提交返回首次结果（`ok:true` 或 202 原回执），同键不同内容按冲突错误返回（`409` 系列），格式非法 `400 invalid_request`（`idempotency_key`）。不带该头时保持原语义，不做通用幂等。
- **写入目击证据**：`photos` 请求体新增可选 `sighting` 对象：
  - `area`: `"east" | "central" | "west" | null`；`area_source`: `"batch" | "photo" | "legacy_caption" | "manual"`
  - `captured_at`: ISO 8601 时间或 null；`latitude`/`longitude`/`accuracy_m` 需成对且有限；`location_source`: `"exif" | "manual"`；`location_consent`: bool
  - 校验失败返回 `400`（`invalid_sighting` 等），不落库。
- **公开目击分页 `POST /v2/mimi/sightings`**：请求 `cat_id`（必填）、`limit`（默认 20，范围 1–100）、`cursor`、`sightings_version`；回包 `data` 为 `{cat_id, sightings_version, items[], next_cursor, reset}`。`items` 只含公开日期与区域（`area`、日期/计数等粗粒度字段），不含精确时间、坐标与原图 GPS；版本/游标不匹配时 `reset=true`，客户端应丢弃旧页并从第一页重读。
- **版本随读接口返回**：`detail` / `gallery` / `updates` 请求带 `sightings_cat_id` 时，回包附带 `sightings_version`（64 位十六进制），用于判断是否需要刷新目击列表。
