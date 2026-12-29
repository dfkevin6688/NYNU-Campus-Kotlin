# Windows 管理中心原生 API 契约（Go 后端）

> 版本：契约 v1.0 · Go 服务 `0.1.0-go.20261222i`
> 适用范围：Windows 管理中心 `HttpApiClient.Native*.cs`、`Native*Models.cs` 与 `NativeAdminService*.cs`
> 公网挂载：`https://<NYNU_ORIGIN host>/nynu/admin/api/...`；服务端内部路径统一为 `/admin/api/...`
> OpenAPI 权威文件：`docs/openapi-admin-api.yaml`；`server-go/docs/openapi-admin-api.yaml` 由 `python scripts/sync_openapi.py` 同步生成（禁止单独修改） · 联调清单：`Windows管理API-联调交接.md`

## 1. 通用约定

### 1.1 认证与写保护

| 项目 | 规则 |
|---|---|
| 认证 | HTTP Basic Auth，用户名 `admin`，密码为服务端 `NYNU_ADMIN_PASSWORD`（≥16 位）。失败返回 `401` + `WWW-Authenticate: Basic realm="NYNU"`。 |
| 读取 | 所有 `GET /admin/api/*` 仅需 Basic Auth。 |
| 写入 | 所有 `POST` / `PATCH` 必须同时满足：① `Origin` 等于 `NYNU_ORIGIN` 的 `scheme://host[:port]`；② 请求头 `X-NYNU-CSRF` 等于 CSRF 令牌。两者任一失败返回 `403`。 |
| CSRF 令牌获取 | `GET /admin/api/summary` 返回字段 `csrf_token`（Windows 端当前即从 summary 读取）；`GET /admin/api/session` 同时返回 `csrf`。令牌与现有管理后台表单共用同一 HMAC 派生值，服务重启不变化。 |
| 限流 | 默认每调用方每分钟 600 次/接口分组；超限 `429 {"error":"too many requests","code":"rate_limited"}`。`NYNU_RATE_LIMIT_DISABLED=1` 可在测试环境关闭。 |
| 审计 | 所有写操作与受控操作拒绝都会记录结构化日志 `admin_api_audit`（action、method、path、actor、关键 id/版本/摘要，不含正文与凭据）。 |

### 1.2 响应格式

- JSON：`Content-Type: application/json; charset=utf-8`，`Cache-Control: no-store`，`X-Content-Type-Options: nosniff`。
- 导出 CSV/ZIP：`Content-Type: text/csv` / `application/zip`，`Cache-Control: no-store`。
- 统一错误结构：`{"error":"中文可读信息","code":"machine_code"}`。成功响应的 `ok:true` 仅出现在写操作结果中，读接口直接返回资源对象。
- 分页参数：`page`（默认 1）、`page_size`（默认 20，上限 100）。列表响应统一为 `{total, page, page_size, items}`；**空列表返回 `[]`，不返回 `null`**。
- 页面公开前缀 `/nynu` 下的相对资源 URL（如 `admin/media/thumb/...`）与既有后台一致；Windows `GetRelativeBytesAsync` 会去掉该前缀。

### 1.3 不泄露字段

管理 API 永不返回 `device_hash`、设备 token、管理密码、Cookie、反馈原文中的敏感凭据；设备只返回 `device_code`（展示用编号），反馈/错误列表仅返回截断摘要（≤280 字符），完整反馈正文需单条详情且仍不含设备哈希。原始 `device_hash` 只在审计层内部使用。

## 2. A1 认证、能力与总览

| 方法与路径 | 说明 | 返回关键字段 |
|---|---|---|
| `GET /admin/api/summary` | 总览 + CSRF | `generated_at, csrf_token, service_version(0.1.0-go.20261225c), feedback_total, pending_feedback, handled_feedback, pending_reviews, pending_photo_reviews, pending_appeals, suggestions_total, devices_total, cats_total, photos:{pending,approved,rejected,cancelled}, public_version:{versionName,versionCode}|null, backup:{...}|null`；`pending_feedback` 为真正待处理数（管理中心“未处理反馈”取它；`suggestions_total` 仅为历史兼容的累计行数） |
| `GET /admin/api/session` | 会话探测 | `authenticated:true, username:"admin", csrf, api_version:"1.0", service_version, generated_at` |
| `GET /admin/api/capabilities` | 能力与限制（UI 据此决定按钮可用性） | `service_version, api_version, generated_at, features:{session,summary,cats_read,cats_write,photos_read,photos_upload,photos_review,photos_tags,feedback_read,feedback_write,devices_read,devices_manage,errors_read,reviews_read,appeals_read,changes_read,export,update_read,update_stage,update_publish,map_read,map_stage,map_publish,map_rollback,backups_read,ops_read,ops_health,ops_service_restart:false,ops_nginx_reload:false,ops_nginx_check:false}, limits:{page_size_default:20,page_size_max:100,upload_max_bytes:4194304}` |

`update_publish` / `map_publish` / `map_rollback` 默认 `false`，仅当服务端设置 `NYNU_ADMIN_RELEASE_WRITE=1` 时为 `true`；`ops_service_restart`、`ops_nginx_reload`、`ops_nginx_check` **始终 `false`**。

## 3. A2 结构化读取

| 方法与路径 | 查询参数 | 返回 |
|---|---|---|
| `GET /admin/api/cats` | `q,status,page,page_size` | `{total,page,page_size,items:[NativeCat]}`；`items[]`: `cat_id,name,status,status_label,aliases,note,created_at,photo_count,cover_url` |
| `GET /admin/api/cats/{cat_id}` | — | `{cat:NativeCat(+cover_revision), photos:[NativePhoto], changes:[NativeChange]}`；`photos[]` 含 `cat_name,thumb_url,thumb_revision,group_photo,unknown_cats,tag_cat_ids[],tag_cat_names[]` |
| `GET /admin/api/photos` | `status,cat_id,page,page_size` | `{total,page,page_size,items:[NativePhoto]}`；`original_sha256` 为 16 位摘要前缀；`thumb_url` 为 `admin/media/thumb/{id}?v={rev}` |
| `GET /admin/api/photos/{photo_id}` | — | `{photo:NativePhoto(+original_sha256 完整值), tags:[{cat_id,status,x,y}]}`；`photo_id` 必须 32 位 |
| `GET /admin/api/feedback` | `status,page,page_size`（`status` 可为 `pending/handled/dismissed/cancelled`；`handled` 同时包含 `dismissed`） | `{total,page,page_size,items:[{id,created_at,category,message_excerpt,images_count,device_label,device_code,client_model,client_version,os_version,handled,status}]}`；`device_label` 是可读的“机型 · 版本 · 系统”（如 `HUAWEI CLS-AL30 · 0.2.5 (9) · Android 12 (API 31)`），旧记录显示 `旧版本未上报` |
| `GET /admin/api/feedback/{id}` | — | `{feedback:{id,received,category,message,device_label,device_code,client_model,client_version,os_version,status,handled,images:[...]}}`（不含 device_hash） |
| `GET /admin/api/devices` | `q,status,page,page_size` | `{total,page,page_size,items:[{device_id,device_code,role,status,client_family:"android",client_version,client_package,first_seen,last_seen}]}` |
| `GET /admin/api/errors` | `client_version,page,page_size` | `{total,page,page_size,items:[{id,created_at,client_version,kind,route,status:"new",detail_excerpt,device_code}]}`；`route` 为 `phase/code` 组合，`detail_excerpt` ≤280 字符 |
| `GET /admin/api/reviews` | `status,page,page_size`（`status=history` 返回历史；`all` 或空为全部） | `{total,page,page_size,items:[{task_id,photo_id,target_type,target_id,cat_id,cat_name,caption,status,votes_for,votes_against,votes_skip,quorum,created_at,decided_at,thumb_revision,thumb_url,group_photo,unknown_cats,tag_cat_ids[],tag_cat_names[]}]}` |
| `GET /admin/api/reviews?status=history` | `page,page_size` | `{total,page,page_size,items:[{task_id,photo_id,cat_name,action:"approved"|"rejected",actor:"系统",decided_at,caption,status}]}` |
| `GET /admin/api/appeals` | `status,page,page_size` | `{total,page,page_size,items:[{appeal_id,target_type,target_id,reason_type,detail(≤280),suggest_name,suggest_status,status,created_at,resolved_at}]}` |
| `GET /admin/api/changes` | `cat_id,page,page_size` | `{total,page,page_size,items:[{id,cat_id,field,old_value,new_value,source,actor,created_at}]}` |
| `GET /admin/api/export/cats` | `format=json\|csv\|zip` | JSON：`{generated_at,cats:[...],photos:[...],photo_tags:[...]}`；CSV：UTF-8 表格；ZIP：`manifest.json`(同 JSON) + `cats.csv`（**不含原图二进制**，仅档案与关系）。未知 format → `400 invalid_format` |

### Native 模型字段对照

- `NativeCat`：`cat_id,name,status,status_label,aliases,note,created_at,photo_count,cover_url,cover_revision?`
- `NativePhoto`：`photo_id,cat_id,cat_name,caption,status,created_at,thumb_revision,thumb_url,original_sha256,group_photo,unknown_cats,tag_cat_ids[],tag_cat_names[]`
- `NativeChange`：`id?,cat_id,field,old_value,new_value,source,actor,created_at`

## 4. A3 咪咪管理

| 方法与路径 | 请求体 | 成功响应 | 说明 |
|---|---|---|---|
| `POST /admin/api/cats` | JSON `{name,status?,aliases?,note?}` | `201 {cat_id,name,status,note}` | `name` 必填 ≤60 字；`status` 省略默认 `campus`，允许 `campus/adopted/missing/pending/deceased`；写 `cat_change_log`（source=`windows-desktop`），触发器自动 bump `catalog_state.revision` |
| `PATCH /admin/api/cats/{cat_id}` | 同字段，可部分提交 | `200 {ok:true,cat_id,changed:[field...]}` | 仅记录真正变化的字段；`cat_notes` upsert；触发器自动 bump 目录修订 |
| `POST /admin/api/cats/{cat_id}/cover` | JSON `{photo_id}` | `200 {ok:true,cat_id,photo_id,cover_revision,cover_url}` | 仅允许该猫名下（主归属或已通过多猫标签）的 `approved` 照片；服务端从原图生成版本化 WebP 封面，更新 `cover_path/cover_revision`（触发目录修订）并写 `cat_change_log(field=cover)` |
| `POST /admin/api/photos/{photo_id}/action` | JSON `{action:"approve"\|"reject"\|"restore"\|"delete", confirm?}` | `200 {ok:true,photo_id,status}` | 语义复用现有后台 `approve/reject/restore/delete`；`delete` 必须 `confirm:"PERMANENT_DELETE"`，否则 `400 confirm_required`；状态不符（如对非 pending 审核）返回 `409 action_failed` |
| `POST /admin/api/photos/{photo_id}/tags` | JSON `{cat_ids:[1..8个cat_id], group_photo?:bool}` | `200 {ok:true,photo_id,cat_ids,group_photo}` | 多猫身份人工确认：替换为指定猫咪的 `approved` 标签（1..8 只，`cat_ids` 去重且存在），多猫或 `group_photo=true` 置 `group_photo=1`；相关 `gallery_revision` 与 `catalog_state.revision` 由触发器/显式更新保证递增 |
| `POST /admin/api/photos/upload` | `multipart/form-data`：`cat_ids`（可重复，1..8）、`group_photo`、`caption`(≤120)、`image`(JPEG ≤4MiB)、可选 `client_sha256` | `201 {photo_id,status:"approved",deduplicated:false,cat_ids}`；重复图片返回 `200 {photo_id,status:"approved",deduplicated:true}` | 单请求单图，流式读取受在途上传闸门与 `mediaQueue` 限制（忙时 `503 busy`）；按服务端计算 SHA-256 去重；多猫时写入 `cat_photo_tags`。注意：`client_sha256` 当前仅作为可选提示，去重以服务端计算为准 |
| `GET /admin/api/export/cats?format=zip` | — | 同上导出 | 档案与关系导出 |

**修订号保证**：`cats`、`cat_notes`、`cat_photos`、`cat_photo_tags` 上的既有 SQLite 触发器会更新 `catalog_state.revision` 与相应 `cats.gallery_revision`；`adminPhotoTags` / `adminUploadPhoto` 对多猫关系额外执行幂等递增。Android 客户端按目录 revision 拉取刷新。

**错误码**：`invalid_json` `invalid_name` `invalid_status` `invalid_cat_id` `invalid_photo_id` `invalid_cat_ids` `invalid_action` `confirm_required` `not_found` `unknown_cat` `photo_not_in_cat` `photo_not_approved` `action_failed` `media_unavailable` `cover_generation_failed` `internal_error`。

## 5. A4 反馈与设备管理

- `POST /admin/api/feedback/{id}/resolve`：JSON `{action:"handled"|"dismiss"|"cancel"|"restore"}`。`handled`→`handled`（已处理），`dismiss`→`dismissed`（已忽略），`cancel`→`cancelled` 并清空 `message`/`image`（等同用户撤销）；`cancelled` 为终态，不可恢复或重新标记。`restore` 仅允许把仍有正文的 `handled/dismissed` 记录置回 `pending`，否则返回 `409 state_conflict`。返回 `200 {ok:true,id,status}`；不存在 `404`；其他 action `400`；对已 `cancelled` 记录再次 `cancel` 幂等返回 200。
- `POST /admin/api/devices/{device_code}/action`：JSON `{action:"ban"|"unban"|"admin"|"reviewer"|"user"}`。复用后台 `ChangeDevice`（含最后一名管理员保护，返回 `last_admin`）。返回 `200 {ok:true,device_code,action}`。
- 课程反馈/规则纠错、错误报告：现有只读接口覆盖（错误报告 `GET /admin/api/errors`）；课程反馈与规则管理目前仍走现有内嵌后台 `/admin/courses` 接口，未新增 JSON 写入端点（未伪造成功）。`GET /admin/api/errors` 的 `status` 查询参数可接受但数据表无状态列，统一为 `"new"`。

## 6. A5 OTA 管理

### 6.1 读取

| 方法与路径 | 查询 | 返回 |
|---|---|---|
| `GET /admin/api/update/current` | `channel=kotlin\|legacy`（默认 kotlin） | `{channel,published:bool,current:NativeOtaItem\|null,manifest:object\|null}` |
| `GET /admin/api/update/history` | `channel=kotlin\|legacy` | `{channel,current:NativeOtaItem\|null,items:[NativeOtaItem],total}` |

`NativeOtaItem`：`versionCode,versionName,minVersionCode,notes,apk,sha256,published_at,published_by,is_current,release_url,channel`。`release_url` 在配置 `NYNU_ORIGIN` 时为绝对 URL（`https://host/nynu/releases/<file>.apk`）。历史清单保存在清单同目录的 `<manifest>.history.json`（最多 20 条，含完整历史清单副本以支持回滚），旧 APK 文件保留不删。

### 6.2 暂存上传（始终可用，权限=Basic+CSRF）

`POST /admin/api/update/stage`，`multipart/form-data`：

| 字段 | 必填 | 说明 |
|---|---|---|
| `apk`（或 `file`） | 是 | APK 二进制，**流式落盘**到 `<NYNU_ADMIN_STAGING_DIR>/ota-<id>/app.apk`，上限 128 MiB；禁止 JSON/Base64 内联上传 |
| `channel` | 否 | `kotlin`（默认）或 `legacy` |
| `versionCode` | 是 | 正整数且必须 **大于** 当前已发布版本 |
| `versionName` | 是 | `^[A-Za-z0-9.\-]{1,40}$`，且与 APK 内 `AndroidManifest.xml` 解析值一致 |
| `minVersionCode` | 否 | 0..versionCode，默认 0 |
| `notes` | 否 | ≤4000 字符 |
| `sha256` | 否 | 若提供须 64 位 hex 且等于服务端流式计算值 |
| `expected_signing_cert_sha256` | 否 | 若提供须等于服务端从 APK 签名块提取的证书 SHA-256 |

**服务端校验（不信任上传方自报）**：

1. ZIP 可解析且含 `AndroidManifest.xml` 与 `classes*.dex`；
2. 解析 APK Signing Block（v3 优先，其次 v2），校验签名算法（RSA PKCS#1 v1.5 / RSA-PSS / ECDSA + SHA-256/512）、证书公钥匹配，并按 v2/v3 分节 1 MiB 分块摘要规则重算整包摘要（按签名算法选择 SHA-256 或 SHA-512，例如 Kotlin RSA-4096 证书对应 SHA-512）与签名数据摘要比对；
3. 从二进制 AXML 解析 `package`、`versionCode`、`versionName`，与请求字段不一致返回 `400 apk_version_mismatch`；
4. 证书 SHA-256 由服务端证书 DER 计算；若服务端配置 `NYNU_ADMIN_SIGNING_CERT_SHA256`，必须与之相等，否则 `400 cert_not_trusted`；`expected_signing_cert_sha256` 不符返回 `400 cert_mismatch`；
5. 篡改 APK 返回 `400 apk_verification_failed`（`APK_DIGEST: content digest mismatch` 等）。

成功 `201`：`{ok:true,staged:true,publish_locked,staged_id,channel,versionCode,versionName,minVersionCode,bytes,sha256,signing_cert_sha256,trusted,signature_scheme,validated:true,message}`。**只暂存，不改线上清单/目录。**

### 6.3 发布（默认锁定）

`POST /admin/api/update/publish`，JSON：`{channel, versionCode?, staged_id, confirm, ...}`。

- 默认（未设 `NYNU_ADMIN_RELEASE_WRITE=1`）→ `403 feature_disabled`，不写入任何文件。
- 请求若携带非空 `apk_base64` → `413 apk_base64_not_allowed`（即使已解锁也拒绝 Base64 全量上传）。
- 解锁且 `NYNU_ADMIN_SIGNING_CERT_SHA256` 为合法 64 位 hex 时：
  - `confirm` 必须为 `PUBLISH OTA <channel> <versionCode>`，否则 `400 confirm_required`；
  - 从暂存区重新执行完整 APK 签名校验并要求证书指纹等于服务端 pin，否则 `409 cert_not_trusted` 或 `409 apk_verification_failed`；
  - `versionCode` 必须大于当前线上版本（`409 version_not_newer`）；
  - 流式复制暂存 APK 到 `NYNU_RELEASE_APK_DIR`（默认 `/var/www/nynu-releases`）文件名 `nynu-campus-<versionName>-<versionCode>.apk`（临时文件→fsync→原子 rename；同名不同内容 `409 release_exists`）；
  - 生成并校验新清单（`versionCode,minVersionCode,versionName,notes,apk:"/releases/<file>",sha256,published_at,published_by:"admin-api"`），归档旧清单，原子替换 `NYNU_KOTLIN_UPDATE_MANIFEST` / `NYNU_UPDATE_MANIFEST`（同目录临时文件+fsync+rename）；
  - 返回 `200 {ok:true,channel,versionCode,manifest_sha256,release_url,previous_version,message}`。

### 6.4 回滚（默认锁定）

`POST /admin/api/update/rollback`，JSON：`{channel, to_versionCode, confirm:"ROLLBACK OTA <channel> <to_versionCode>"}`。

- 未解锁 → `403 feature_disabled`；未配置 pin/写权限导致失败时分别返回 `400/404/409/503`；
- 目标版本必须存在于历史清单（`404 version_not_found`）且其引用的 APK 仍在发布目录（`409 release_missing`）；历史清单损坏 `409 invalid_history`；
- 成功 `200 {ok:true,channel,versionCode,message}`，当前清单被原子替换为目标版本，同时把回滚前清单归档进历史，仍可再回滚。

## 7. A6 地图资源

| 方法与路径 | 说明 |
|---|---|
| `GET /admin/api/map/packs` | `{generated_at, write_enabled, packs:[{kind:"base"\|"oblique-hd", download_switch:bool, current:MapPackInfo\|null, history:[MapPackInfo], note}]}` |
| `GET /admin/api/map/packs/{kind}` | 单个 kind 状态（`base` 或 `oblique-hd`，兼容别名 `hd`/`map-base`） |
| `GET /admin/api/map/packs/{kind}/history` | `{generated_at,kind,items:[MapPackInfo]}` |
| `POST /admin/api/map/packs/{kind}/stage` | `multipart/form-data`：`pack`(ZIP≤64MiB 流式落盘)、`version`(必填)、`file`、`sha256`(可选校验)、`notes`、`built_at`、`published_at`、`min_app_version_code`、`requires`(base 默认 none)、`base_version`+`min_zoom`/`max_zoom`/`tile_count`(oblique-hd 必填)。服务端生成清单并用既有 `BaseManifest.Validate` / `Manifest.Validate` 校验；成功 `201 {ok:true,staged:true,staged_id,kind,version,bytes,sha256,manifest,message}` |
| `POST /admin/api/map/packs/{kind}/publish` | JSON `{staged_id, confirm:"PUBLISH MAP <kind> <version>"}`；默认锁定 `403 feature_disabled`；解锁后复验暂存包摘要与清单，写入 `<root>/versions/<version>/<file>`、`<root>/manifests/<version>.json` 并原子重指向 `latest.json` |
| `POST /admin/api/map/packs/{kind}/rollback` | JSON `{kind?, version, confirm:"ROLLBACK MAP <kind> <version>"}`；**默认锁定** `403 feature_disabled`；解锁后校验目标版本清单与包文件存在/大小匹配，原子重指向 `latest.json`（复用 `campusmap.RepointLatest`） |

`MapPackInfo` JSON 字段（服务端输出下驼峰；Windows `JsonOpts.PropertyNameCaseInsensitive=true` 可正常反序列化到 `MapPackInfo` 的 Pascal 属性）：`kind,version,schemaVersion(string),requires,baseVersion,minAppVersionCode,file,bytes,sha256,builtAt,publishedAt,notes,distribution,downloadUrl,live,source`，高清包额外 `minZoom,maxZoom,tileCount`。

说明：`download_switch` 仅反映现有分发开关（`NYNU_MAP_BASE_ENABLED` / `NYNU_HD_ENABLED`），管理 API 不改变它；分发仍走既有 `/v1/campus-map/*` 受控接口。

## 8. A7 服务器、备份与健康状态

| 方法与路径 | 返回 |
|---|---|
| `GET /admin/api/backups` | `{keep:int, items:[{name,created_at,bytes,integrity_ok,is_latest,photos?,files?}]}`；扫描 `NYNU_BACKUP_DIR`（默认 `/var/backups/nynu-campus-go`）下 `backup-*` 目录与 `latest.txt`；`keep` 取 `NYNU_BACKUP_KEEP`（默认 14）。`integrity_ok` 为清单可解析、`db_sha256` 合法且目录内 `service.sqlite3` 大小与清单一致（**不逐文件重哈希**，完整校验使用 `nynu-campus-backup verify`）。 |
| `GET /admin/api/ops/deployment` | `{current_version, service_active:true, nginx_active:null, nginx_version:null, releases:[{version,deployed_at,current,notes}], backup_timer:{active,next:null,last}, certificate:{...}, updated_at}`；`current_version` 读取 `NYNU_APP_ROOT/current` 符号链接；`releases` 来自 `releases/*` 目录（按时间倒序）；`backup_timer.active` 仅检查只读 unit 链接是否存在，不调用 systemctl，`next` 暂不提供（`null`）。 |
| `GET /admin/api/ops/cert` | `{not_after, days_left, renew_timer, subject_cn?}`；读取 `NYNU_TLS_CERT_PATH`，未设置时按 `NYNU_ORIGIN` 主机名推导 `/etc/letsencrypt/live/<host>/fullchain.pem`；文件不存在时字段为 `null`，不报错。 |
| `GET /admin/api/ops/health` | `{generated_at, go:{version,goos,goarch,num_cpu,num_goroutine,heap_alloc_bytes,heap_sys_bytes,alloc_bytes,sys_bytes,stack_inuse_bytes,num_gc,gomaxprocs,service_uptime_seconds}, uptime_seconds, memory:{total_bytes,available_bytes,used_bytes}, swap:{total_bytes,free_bytes,used_bytes}|null, load:{load1,load5,load15}, network:{rx_bytes,tx_bytes,interfaces}, disk:{path,total_bytes,free_bytes,used_bytes}|null, backup:object|nil, certificate:object, service?:{enabled,started_at,uptime_seconds,total_requests,requests_5m,requests_1h,requests_24h}}`；均来自 Go 进程内数据与 Linux `/proc`、`/proc/net/dev`、`statfs` 只读读取，不执行外部命令。 |

备份状态文件 `backup-status.json` 沿用 `NYNU_BACKUP_STATUS_FILE` 或数据目录默认位置。

## 9. A8 受控服务操作（保持关闭）

| 方法与路径 | 默认/当前返回 |
|---|---|
| `POST /admin/api/ops/service/restart` | `403 {"error":"受控服务操作未启用：当前版本未配置受限执行器，请在服务器上人工执行","code":"feature_disabled"}` |
| `POST /admin/api/ops/nginx/reload` | 同上 |
| `POST /admin/api/ops/nginx/check` | 同上 |

本版本**没有任何** Shell 执行、root helper、任意命令/路径参数接口；上述端点仅保留路径与审计拒绝记录，桌面端应据 `capabilities.features.ops_service_restart=false` 等保持按钮禁用/提示不可用。禁止通过新增接口绕过此限制。

## 10. 服务端配置项（新增）

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `NYNU_ADMIN_STAGING_DIR` | `<数据目录>/admin-staging` | OTA/地图暂存目录（位于现有可写数据目录下，符合 systemd `ReadWritePaths`） |
| `NYNU_ADMIN_RELEASE_WRITE` | `0` | `1` 才解锁 OTA 发布/回滚、地图发布/回滚；默认保持锁定 |
| `NYNU_ADMIN_SIGNING_CERT_SHA256` | 空（生产模板预置 `27ee0941ac6fa72d382868e1adb6c9160a00aacaac196d96356f9fcbecf67d32`） | 可信 APK 签名证书 SHA-256（64 位 hex，Kotlin 正式证书 `CN=NYNU Campus Kotlin`）；发布必需。**禁止为兼容错误签名 APK 修改** |
| `NYNU_RELEASE_APK_DIR` | `/var/www/nynu-releases` | 发布 APK 写入目录（需进程可写才会成功） |
| `NYNU_APP_ROOT` | `/opt/nynu-campus-go` | 部署状态读取（`current`/`releases`） |
| `NYNU_BACKUP_DIR` | `/var/backups/nynu-campus-go` | 备份列表（只读扫描） |
| `NYNU_BACKUP_KEEP` | `14` | 备份保留数展示 |
| `NYNU_TLS_CERT_PATH` | 按 `NYNU_ORIGIN` 推导 | 证书状态读取（只读） |

生产 `nynu-go` 账号当前仅对 ``NYNU_DATA_DIR`` 有写权限；因此默认状态下暂存到数据目录可用，而发布/回滚在未放开权限和开关前不会写入 `/etc` 或 `/var/www`。内存与媒体限制（GOMEMLIMIT=192MiB、GOGC=25、media worker=1、队列=1、MemoryHigh=320M、MemoryMax=448M、原生 libwebp）完全保留，所有上传均为流式落盘，不整包读入内存。

## 11. 错误码汇总

| HTTP | code | 场景 |
|---|---|---|
| 400 | `invalid_json` `invalid_multipart` `invalid_name` `invalid_status` `invalid_cat_id` `invalid_photo_id` `invalid_cat_ids` `invalid_photo_id` `invalid_action` `invalid_version_code` `invalid_version_name` `invalid_min_version_code` `invalid_sha256` `invalid_channel` `invalid_manifest` `invalid_format` `invalid_file` `invalid_staged_id` `confirm_required` `apk_required` `invalid_apk` `apk_verification_failed` `apk_version_mismatch` `cert_mismatch` `cert_not_trusted` `sha256_mismatch` `invalid_expected_cert` `staged_not_found`(404) | 参数/格式/校验失败 |
| 401 | （Basic challenge） | 未认证 |
| 403 | `origin_not_allowed` `csrf_invalid` `feature_disabled` `publish_misconfigured` | 写保护、锁定功能 |
| 404 | `not_found` `unknown_cat` 等 | 资源/路由不存在 |
| 405 | `method_not_allowed` | 方法不支持 |
| 409 | `action_failed` `photo_not_in_cat` `photo_not_approved` `version_not_newer` `version_not_found`(404) `version_mismatch` `channel_mismatch` `release_exists` `release_missing` `invalid_history` `staged_pack_changed` `pack_file_invalid` `apk_verification_failed` | 状态/并发冲突 |
| 413 | `payload_too_large` `apk_base64_not_allowed` | 超出上限或禁止内联上传 |
| 429 | `rate_limited` | 限流 |
| 503 | `staging_unavailable` `release_dir_unavailable` `manifest_unwritable` `map_store_unavailable` `map_store_unwritable` `busy` `cover_generation_failed` `media_unavailable` | 资源/存储暂不可用 |
| 500 | `internal_error` | 服务端错误 |

## 12. 与当前 Windows 源码的契约差异 / 待联调项

1. `HttpApiClient.Native.cs` 已按本契约读取 `summary.csrf_token`、写请求附带 `Origin` + `X-NYNU-CSRF`；服务端已对齐。
2. **OTA 上传方式**：`HttpApiClient.NativeRelease.PublishOtaAsync` 目前将 `NativePublishOtaRequest` 整体 JSON POST 到 `admin/api/update/publish`，模型只含 `apk_base64` 字段，无 `staged_id`。本服务端**拒绝 Base64 APK（413）**，要求先 multipart `POST admin/api/update/stage` 流式暂存，再 JSON `POST admin/api/update/publish {channel,versionCode,staged_id,confirm:"PUBLISH OTA <channel> <code>"}`。Windows 窗口需在 `NativeReleaseModels`/`HttpApiClient.NativeRelease.cs` 补 Stage 方法（服务端不支持修改 Windows 源码）。
3. `NativeRollbackOtaRequest` 的 confirm 文案须为 `ROLLBACK OTA <channel> <to_versionCode>`；`NativeMapRollbackRequest` 须为 `ROLLBACK MAP <kind> <version>`（与需求文档示例的 `RESTART nynu-campus-go`/`RELOAD nginx` 仅用于始终锁定的 ops 接口）。
4. 地图 `GET admin/api/map/packs`：Windows 模型 `NativeMapPacks.Packs` 为 `NativeMapPackState`，内部 `MapPackInfo` 使用 Pascal 属性；服务端 JSON 键为下驼峰，已由 `JsonOpts.PropertyNameCaseInsensitive=true` + `Native*Models` 的 `JsonPropertyName` 对齐，联调时以真实响应再跑一次反序列化确认。
5. `NativeAdminService` 对 404 判定为“服务端未提供原生接口”；本服务端对已实现接口不会返回 404，未知路径返回统一 JSON 404。
6. 课程反馈/规则纠错的 JSON 写接口尚未实现（保持内嵌后台入口），不在本契约“可用”范围。
7. 所有发布/回滚/受控 ops 默认锁定：Windows 端需根据 `capabilities.features` 与 403 `feature_disabled` 明确提示“已锁定/需服务器配置”，不得伪造成功。
