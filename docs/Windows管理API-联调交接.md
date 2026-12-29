# Windows 管理中心 × Go 原生 API 联调交接

> 对应服务端版本：`0.1.0-go.20261225a`（已部署生产）
> 契约全文：`docs/Windows管理API.md` · OpenAPI 权威文件：`docs/openapi-admin-api.yaml`（`server-go/docs/openapi-admin-api.yaml` 为同步镜像）
> 服务端已完成的回归：`go test ./...` 全通过；新增 `tests/adminapi_test.go` 7 组场景全部通过（含真实签名 APK 的服务端校验、暂存、发布、回滚）。

## 1. Windows 端已对齐、无需修改

- `HttpApiClient.Native.cs`
  - `GET admin/api/summary` 读取 `csrf_token` 缓存为 `_nativeCsrf`（服务端本次补齐该字段）。
  - 写请求自动附带 `Origin` 与 `X-NYNU-CSRF`（由 `SendAsync(..., withOrigin)` + 字典头完成）。
  - `GetCatsAsync / GetCatDetailAsync / CreateCatAsync / UpdateCatAsync / SetCatCoverAsync / GetPhotosAsync / GetReviewsAsync / GetReviewHistoryAsync / PhotoActionAsync / SetPhotoTagsAsync / UploadPhotoNativeAsync` 与服务端路径、字段一致。
- `NativeContentModels / NativeReviewModels / NativeActionModels`：
  - `NativeSummary` 字段全部命中；`NativeCat/NativeCatList/NativeCatDetail/NativePhoto/NativeReviewItem/NativeReviewHistoryItem` 字段均由服务端返回。
  - 注意：`NativePhoto.OriginalSha256` 在列表预览中为 16 位摘要前缀，照片详情返回完整 64 位值；与需求文档“摘要”一致。
- `HttpApiClient.NativeRelease.cs`
  - `GetOtaHistoryAsync("kotlin")` → `{channel,current,items,total}` 可直接反序列化为 `NativeOtaHistory`。
  - `GetMapPacksAsync()` → `{generated_at,write_enabled,packs[]}`；`NativeMapPackState` 对应 `kind/download_switch/current/history/note`；`MapPackInfo` 使用 Pascal 属性但 `JsonOpts.PropertyNameCaseInsensitive=true`，服务端下驼峰字段可正常匹配（含 `sha256→Sha256`、`bytes→Bytes`、`schemaVersion→SchemaVersion` 字符串）。
  - `GetDeploymentAsync()` / `GetServerBackupsAsync()` 字段与服务端一致；证书状态 `GET admin/api/ops/cert` 已就绪（Windows 当前模型 `NativeCertInfo` 已定义，后续接入页面时可直接调用）。
  - 受控动作 `RestartServiceAsync / ReloadNginxAsync / CheckNginxConfigAsync` 会收到 `403 {"error":"...","code":"feature_disabled"}`，桌面端应按 `NativeAdminService` 的异常路径展示“未开放/已锁定”，不要假装成功。

## 2. Windows 端需要补的适配（契约已就绪）

### 2.1 OTA 上传必须改为“先 stage 再 publish”

当前 `NativePublishOtaRequest` 只有 `apk_base64`，`PublishOtaAsync` 直接把 JSON 发给 `admin/api/update/publish`。服务端按低内存与安全要求**拒绝 Base64 内联上传**（`413 apk_base64_not_allowed`）。请协作窗口改为：

1. **暂存（流式 multipart）**：`POST admin/api/update/stage`
   - 字段：`channel`、`versionCode`、`versionName`、`minVersionCode`、`notes`、`sha256`、`expected_signing_cert_sha256`（可选）、文件字段 `apk`（`StreamContent`/`MultipartFormDataContent`，不要再 `ReadAsByteArrayAsync` 整包驻留）。
   - 成功 `201` 返回 `{staged_id, signing_cert_sha256, trusted, publish_locked, ...}`；若 `publish_locked=true`，表示服务端未开启发布，只能作为本地校验/暂存结果展示。
2. **发布**：`POST admin/api/update/publish` JSON：
   ```json
   { "channel": "kotlin", "versionCode": 6, "staged_id": "ota-xxxxxxxx", "confirm": "PUBLISH OTA kotlin 6" }
   ```
   - 服务端未配置 `NYNU_ADMIN_RELEASE_WRITE=1` 或未配置 `NYNU_ADMIN_SIGNING_CERT_SHA256` → `403 feature_disabled` / `publish_misconfigured`。
3. **回滚**：`POST admin/api/update/rollback` JSON `{channel,to_versionCode,confirm:"ROLLBACK OTA <channel> <n>"}`；默认锁定。
4. 对应模型建议补充：`NativeOtaStageResult`、`NativePublishOtaRequest` 增加 `StagedId` 并移除/忽略 `ApkBase64`；`NativeOtaItem` 已含 `release_url`（绝对地址）。

### 2.2 地图接口

- `RollbackMapPackAsync(kind, version, confirm)` 须传 `confirm = "ROLLBACK MAP <kind> <version>"`（kind 为 `base` 或 `oblique-hd`）；服务端默认锁定，返回 `403 feature_disabled` 属预期。
- 地图上传/发布如需原生接入：
  - `POST admin/api/map/packs/{kind}/stage`（multipart：`pack` 文件 + `version`/`file`/`notes`/`requires` 或 `base_version`+`min_zoom`/`max_zoom`/`tile_count`）→ `201` 返回 `staged_id` 与 `manifest`；
  - `POST admin/api/map/packs/{kind}/publish` JSON `{staged_id, confirm:"PUBLISH MAP <kind> <version>"}`（默认锁定）。
- `GET admin/api/map/packs/{kind}/history` 可获取单类历史；`GET admin/api/map/packs` 已同时包含两类状态与历史，无需额外调用。

### 2.3 能力标志联动

调用 `GET admin/api/capabilities` 后按 `features` 控制按钮：
- `ops_service_restart/ops_nginx_reload/ops_nginx_check` 恒 `false`；
- `update_publish/map_publish/map_rollback` 由服务端配置决定，`false` 时应展示“已锁定”而不是向接口发写请求；
- `update_stage/map_stage` 恒 `true`（仅需管理员认证+CSRF，且服务写权限允许暂存到数据目录）。

## 3. 服务端联调验证命令（本地隔离）

```bash
cd server-go
go test ./...                                        # 全量（含既有 Android 契约/监控/备份等）
NYNU_APK_TEST_FILE=../dist/nynu-campus-0.2.2-6.apk go test ./tests -run TestAdminAPI -v
```

Windows 端用本地 MockServer 已覆盖的相同契约路径；真实 Go 候选包（`server-go/dist/nynu-campus-go-prod-0.1.0-go.20261225a.tar.gz`）部署到隔离实例后可把 `BaseUrl` 指向隔离地址，依次验证：
1. `summary` 返回 `csrf_token`，写接口带 `Origin`+CSRF 成功；不带时 403；
2. 新增/编辑猫咪、设置封面、多猫标签、审核动作、上传单图；检查 Android 端目录 revision 刷新；
3. OTA：`stage` 真实 APK（或本地候选）→ `publish_locked=true`；在隔离实例设 `NYNU_ADMIN_RELEASE_WRITE=1`、`NYNU_ADMIN_SIGNING_CERT_SHA256=27ee0941ac6fa72d382868e1adb6c9160a00aacaac196d96356f9fcbecf67d32`、可写 `NYNU_RELEASE_APK_DIR` 后 publish/rollback；
4. 地图：`GET map/packs` 展示隔离区地图包；rollback 锁定/解锁行为；
5. ops：确认 3 个受控动作返回 403 且桌面端提示不可用；`health/deployment/cert/backups` 正常展示。

## 4. 明确未做/保持锁定

- 未实现任意 Shell / root / 通用文件操作接口；`ops/service/restart`、`ops/nginx/reload`、`ops/nginx/check` 恒关闭。
- 未实现课程反馈/规则的 JSON 写接口，Windows 仍使用内嵌后台 `/admin/courses` 入口。
- 未修改 Windows 管理中心任何源码，本文件仅提供契约与联调说明。
