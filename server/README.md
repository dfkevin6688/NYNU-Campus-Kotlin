# 南师一览 · 后端交接

本目录是 Kotlin 工程唯一维护的后端源码。2026-12-18 从已验收的 `mimi-native-api-canary-20261218` 候选导入五个运行文件；桌面候选是历史快照，不再并行编辑。旧客户端 v1 路由与 SQLite 主版本 2 保留。新迁移的全局门禁默认关闭且无批准配对。

## 本地检查与打包

在工程根目录运行：
```text
python -B server/verify_bundle.py
python -B -m unittest discover -s tests -p test_mimi_native_http.py -v
python -B server/verify_bundle.py --output NEW-mimi-runtime.zip
```
测试仅使用临时 SQLite、合成媒体和回环 HTTP/WSGI。打包是源码打包，不执行迁移、安装依赖、部署或改 OTA。ZIP 仅含五个运行模块；不含库、真实媒体、密钥、环境配置或凭据。运行依赖另见 `requirements.txt`。清单记录引入版及当前版 SHA-256；改代码时须同步当前清单并复跑离线回归，不能为了消除校验错误而忽略差异。

## 不要执行旧部署命令

本工作树的 `deploy.sh` 固定拒绝执行，不能用旧三件套覆盖已升级实例。Nginx、systemd 与配置样例只作参考，不能假定与任一生产环境相同。上线、迁移灰度、备份恢复、重启进程均需单独授权。历史上线、交接、灰度与回退记录已清理；当前运行版本与门禁状态以实际部署为准。

- [原生 HTTP 契约](../docs/咪咪原生HTTP接口契约.md)

历史上线/交接/灰度文档已移除；任何上线、迁移、备份恢复、重启进程仍需单独授权。

## Kotlin OTA 配置（0.1.0 起）

Kotlin 线与旧 Java 线使用**独立 manifest**：
- Kotlin：NYNU_KOTLIN_UPDATE_MANIFEST（默认 update-kotlin.json）→ 端点 GET /v1/kotlin/update
- 旧 Java：NYNU_UPDATE_MANIFEST（默认 update.json）→ 端点 GET /v1/update，保持冻结（0.6.2/56 或设为不发布）；不要指向 Kotlin APK

仓库内 update-kotlin.json 已按 0.1.0 正式签名 APK 生成（sha256 见文件）。

### 部署步骤（需单独授权，仓库内 deploy.sh 固定拒绝执行）
1. 上传 APK 到 Nginx releases 目录（nginx.conf 的 /nynu/releases/ → /var/www/nynu-campus-beta/）：
   nynu-campus-0.1.0-1.apk（sha256 与 manifest 一致）
2. 上传 update-kotlin.json 到 /var/lib/nynu-campus/update-kotlin.json
3. /etc/nynu-campus.conf 增加：
   `NYNU_KOTLIN_UPDATE_MANIFEST=/var/lib/nynu-campus/update-kotlin.json`
   旧 NYNU_UPDATE_MANIFEST 保留冻结的旧 Java manifest。
4. 先运行 python -B migrate.py（SQLite schema v3：devices.client_package/client_channel、suggestions.image 新列），再按授权流程重启服务。
5. 验证：curl -s https://<origin>/nynu/v1/kotlin/update 返回 0.1.0；旧 /nynu/v1/update 不变；APK URL 可下载且 sha256 与 manifest 相同。
