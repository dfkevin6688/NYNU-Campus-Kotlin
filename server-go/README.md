# 南师一览 Go 服务端

这是南师一览的 Go HTTP 服务端：使用 Go、SQLite 与内嵌的管理后台静态资源，提供更新清单、校园猫相册及相关业务接口、管理后台和可选的校园地图基础包/高清资源受控分发。旧 Python 服务端不在本仓库。当前版本号 `0.1.0-dev` 是服务端代码版本，Android 开发版本与 CI 版本号不随之修改。

## 环境要求

- **Go 1.26.3**（以 [go.mod](go.mod) 为准；Go 命令可按 `GOTOOLCHAIN=auto` 获取所需工具链）。
- **SQLite**：使用纯 Go 驱动 `modernc.org/sqlite`，无需安装 `sqlite3` 命令行工具、数据库服务或 C 编译器；数据库是单个本地文件。
- **WebP**：使用 `github.com/gen2brain/webp`。推荐 `CGO_ENABLED=0` 并加 `-tags nodynamic`，走内置纯 Go 编码器，无需系统 libwebp、头文件或 gcc。见下文 [WebP 与 libwebp](#webp-与-libwebp)。
- 首次下载依赖需要可访问 Go 模块代理；运行时不需要 Redis、PostgreSQL、Docker 或外部网络。

## 快速开始（本地）

在 `server-go` 目录执行。以下 Bash 命令适用于 Linux、macOS 和 Git Bash：

```bash
go mod download
go mod verify

# 管理员没有默认密码。生成随机本地管理密码，并自行记下“admin:密码”用于登录。
export NYNU_ADMIN_PASSWORD="$(openssl rand -base64 24)"
printf 'admin:%s\n' "$NYNU_ADMIN_PASSWORD"

# 初始化 SQLite（默认 data/service.sqlite3）；再次执行是幂等的。
go run ./cmd/migrate -db data/service.sqlite3

# 启动服务：-migrate 会先幂等执行迁移，再监听 127.0.0.1:8790。
go run ./cmd/campus -migrate
```

Windows PowerShell 设置密码并运行：

```powershell
cd server-go
go mod download
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 24
$rng.GetBytes($bytes)
$env:NYNU_ADMIN_PASSWORD = [Convert]::ToBase64String($bytes)
Write-Host "admin:$env:NYNU_ADMIN_PASSWORD"   # 仅显示在本机终端，请勿提交或粘贴到公开渠道
go run .\cmd\migrate -db data\service.sqlite3
go run .\cmd\campus -migrate
```

服务启动后，另开一个终端检查：

```bash
curl -fsS http://127.0.0.1:8790/healthz
curl -fsS http://127.0.0.1:8790/readyz
```

浏览器打开 `http://127.0.0.1:8790/admin`，用户名固定为 `admin`，密码就是本机的 `NYNU_ADMIN_PASSWORD`。未认证的管理请求返回 401；密码为空或少于 16 位时认证不通过，`production` 环境会直接拒绝启动。新注册设备默认是普通用户，可由已经登录的管理后台调整角色。**仓库和示例配置均不提供默认管理员密码。**

默认本地配置来自 [internal/config/config.go](internal/config/config.go)：`NYNU_ENV=development`、`NYNU_LISTEN_ADDR=127.0.0.1:8790`、`NYNU_DB=data/service.sqlite3`、`NYNU_CAT_DIR=data/cats`。相对路径相对于启动命令的工作目录；`data/` 已由 `.gitignore` 忽略，仍不要强制提交其中的数据库、照片或备份。管理后台密码只通过环境变量提供，不写入数据库。

## 配置示例

[deploy/nynu-campus-go.env.example](deploy/nynu-campus-go.env.example) 是本地开发参考。Go 程序不会自动读取 `.env` 文件：可在 Bash 中先把示例复制为未跟踪的本地文件、填写自己的随机密码，再用 `set -a; . ./.env.local; set +a` 导入，或直接在终端设置环境变量。不要把带有真实密码或数据的本地环境文件提交。

常用变量：

| 变量 | 默认值 / 说明 |
| --- | --- |
| `NYNU_ENV` | `development`；还支持 `test`、`production` |
| `NYNU_LISTEN_ADDR` | `127.0.0.1:8790`；生产必须只绑定回环地址，由反向代理对外提供 HTTPS |
| `NYNU_DB` | `data/service.sqlite3`；SQLite 路径，父目录会自动创建 |
| `NYNU_CAT_DIR` | `data/cats`；媒体目录，原始图、派生 WebP、待审文件均在此目录下 |
| `NYNU_QUIZ_DIR` | `data/quiz`；独立的版本化题库目录，公开仓库不含真实题库 |
| `NYNU_ADMIN_QUIZ_WRITE` | 默认 `0`；设为 `1` 独立开启经认证的题库管理写操作 |
| `NYNU_ORIGIN` | 可选；部署时的公网 HTTPS Origin，例如 `https://campus.example.edu/nynu`，用于管理后台同源校验、Cookie 路径与媒体 URL |
| `NYNU_ADMIN_PASSWORD` | 管理员 `admin` 的密码；无默认值，建议至少 24 位随机串，勿复用其他密码 |
| `NYNU_MEDIA_PREFIX` | `/nynu/media`；对外媒体 URL 前缀 |
| `NYNU_RATE_LIMIT_DISABLED` | 默认 `0`（启用限流）；生产禁止设为 `1` |
| `NYNU_HD_ENABLED` | 默认 `0`；高清资源分发默认关闭，公共源码不包含真实高清包 |
| `NYNU_HD_DIR` / `NYNU_HD_ACCEL_PREFIX` | 高清包私有目录与 Nginx 内部发送前缀（默认留空；启用 `NYNU_HD_ENABLED=1` 时需配置私有资源目录） |
| `NYNU_MAP_BASE_ENABLED` | 默认 `0`；校园地图基础包分发默认关闭，公共源码不包含真实地图包 |
| `NYNU_MAP_BASE_DIR` / `NYNU_MAP_BASE_ACCEL_PREFIX` | 基础包私有目录与 Nginx 内部发送前缀（默认留空；启用 `NYNU_MAP_BASE_ENABLED=1` 时需配置私有资源目录） |
| `NYNU_MONITOR_ENABLED` | 默认开启进程内业务监控；设 `0` 可关闭 |
| `NYNU_MEDIA_WORKERS` / `NYNU_MAX_DECODE_PIXELS` / `NYNU_MEMORY_LIMIT_MB` | 默认 `1` / `3000000` / `0`；控制媒体并发、解码像素上限与 Go 内存软限制 |
| `NYNU_LOG_LEVEL` | `info`；可设 `debug`、`warn`、`error` |

`production` 模式还会校验：`NYNU_ORIGIN` 必须是 HTTPS，必须设置长度至少 16 的管理员密码，禁止测试身份提供方和关闭限流，媒体并发必须为 `1`，解码上限不超过 `3000000`，内存限制在 `128`–`512` MiB（默认 `256`）。这些是源码中的真实启动约束，不是面向公网的最低加固清单。

## 数据库初始化与媒体目录

- `go run ./cmd/migrate -db data/service.sqlite3` 创建数据库和所有内嵌迁移；`-status` 只读显示 schema 版本，不执行迁移。服务启动时若带 `-migrate` 会先幂等迁移，再校验 schema。
- 迁移 SQL 在 [migrations](migrations)，通过 `go:embed` 编入二进制；不要只复制数据库主文件而漏掉活动 WAL。
- 客户端上传的图片会生成不同尺寸的派生文件。Go 进程**不直接静态托管** `/nynu/media`；生产环境由反向代理仅对外提供 `view/`、`browse/`、`covers/` 中符合严格命名规则的派生 WebP。`original/`、`thumb/`、`pending/`、`cover-sources/` 含私有原图或待审内容，不得公开暴露。
- 基础地图与高清分发包均依赖外部提供的私有资源目录（`latest.json`、`manifests/`、`versions/`），公共仓库不带真实数据；不准备分发真实资源时保持 `NYNU_HD_ENABLED=0` 与 `NYNU_MAP_BASE_ENABLED=0`。资源目录必须位于私有路径，由反向代理 `internal` location 配合 `X-Accel-Redirect` 发送，禁止放入公开静态目录。
- `cmd/seed` 用于在空库中导入自定义猫咪档案种子；公开仓库与公开部署包不包含任何真实种子数据。

## 构建、测试与 Linux 产物

```bash
# 格式、静态检查和测试（全部使用临时目录中的合成数据）
gofmt -l .
go vet -tags nodynamic ./...
go test -count=1 -tags nodynamic ./...

# 本机构建三个常用命令
mkdir -p bin
go build -trimpath -tags nodynamic -o bin/nynu-campus ./cmd/campus
go build -trimpath -tags nodynamic -o bin/nynu-campus-migrate ./cmd/migrate
go build -trimpath -tags nodynamic -o bin/nynu-campus-backup ./cmd/backup
go build -trimpath -tags nodynamic -o bin/nynu-campus-seed ./cmd/seed
go build -trimpath -tags nodynamic -o bin/nynu-campus-quizpublish ./cmd/quizpublish

# 交叉编译 Linux amd64 纯 Go 产物（Windows Git Bash / Linux / macOS 均可）
bash deploy/build-linux.sh 0.1.0-local
```

构建脚本输出 `dist/linux-amd64/nynu-campus`、`nynu-campus-migrate`、`nynu-campus-backup` 以及 `SHA256SUMS`、`build-info.txt`。`bin/`、`dist/` 均为本地构建产物，不入库。CI 在 `ubuntu-latest` 上独立执行 `gofmt`、`go vet`、`go test` 与 Linux 构建，不连接真实服务或数据库。

## WebP 与 libwebp

- **推荐（静态纯 Go）**：`CGO_ENABLED=0 go build -tags nodynamic ...`。`deploy/build-linux.sh` 使用的就是此模式，不依赖系统 libwebp，也不需要 C 编译器；编码速度可能低于系统 libwebp，但可移植且可复现。
- **默认源码构建**：不带 `nodynamic` 时，`gen2brain/webp` 会在受支持的平台尝试通过 purego 加载系统 `libwebp` / `libwebpdemux`，失败时可回退到内置 Go 编码器。非生产环境允许回退；生产环境若构建为动态后端但库不可用，会拒绝启动。可运行 `nynu-campus -webp-info` 查看实际后端。
- 若自行启用动态加载，Debian/Ubuntu 可安装运行时库 `libwebp7`（新版可能为 `libwebp7`/`libwebpdemux2`，以发行版为准）或开发包；本仓库的推荐构建不要求它们。SQLite 与 EXIF/JPEG/PNG/GIF 处理同样不需要外部命令行工具。

## 连接自建服务端

1. 用上述方式在本机启动 Go 后端；浏览器访问 `/admin` 使用 Basic 凭据 `admin` 与 `NYNU_ADMIN_PASSWORD` 管理数据。
2. 为让 Android 真机访问，使用 HTTPS 反向代理对外提供 `/nynu/`，并把 `NYNU_ORIGIN` 设为同一公网 HTTPS Origin（例如 `https://campus.example.edu/nynu`）。自建地址应放进你自己的配置，不要写入公共示例之外的真实域名。
3. 构建 Android 调试包时显式注入服务地址（Linux/macOS；Windows 将 `./gradlew` 改为 `.\gradlew.bat`）：

```bash
cd ..
./gradlew :app:assembleDebug -PnynuServiceOrigin=https://campus.example.edu/nynu
```

只接受 HTTPS 源，允许一个路径前缀如 `/nynu`；不带该参数的默认构建不连接任何自建服务器。Android 经 `/nynu/` 访问的 API 与管理后台由反向代理转发到 Go 的 `127.0.0.1:8790`。

### 可选：Nginx HTTPS 反向代理示例

下面是占位示例，证书和域名须替换为你自己的有效 HTTPS 配置；只代理 `/nynu/`，并在转发时去掉此前缀（`proxy_pass` 末尾的 `/`）。媒体文件需按上文另行配置只读静态分发，本示例不暴露原图目录。

```nginx
server {
    listen 443 ssl http2;
    server_name campus.example.edu;

    ssl_certificate     /path/to/your/fullchain.pem;
    ssl_certificate_key /path/to/your/privkey.pem;

    client_max_body_size 10m;

    location /nynu/ {
        proxy_pass http://127.0.0.1:8790/;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_connect_timeout 10s;
        proxy_read_timeout 120s;
    }
}
```

对应后端环境变量示例：`NYNU_ENV=production`、`NYNU_LISTEN_ADDR=127.0.0.1:8790`、`NYNU_ORIGIN=https://campus.example.edu/nynu`、`NYNU_TRUSTED_PROXIES=127.0.0.1/32,::1/128`，以及自行生成的管理员密码。`deploy/healthcheck.sh http://127.0.0.1:8790` 可检查本机 `/healthz` 与 `/readyz`。

## 数据备份与恢复

`cmd/backup` 仅处理 Go 服务端自己的 SQLite schema。它先复制不可变媒体，再从只读连接对 SQLite 执行 `VACUUM INTO` 一致性快照，校验数据库完整性、必需表、关联关系、原图大小与 SHA-256 后原子发布。备份包含私有原图、账号/设备数据，请按敏感数据保护，且不要提交到 Git。

```bash
# 1) 在线备份（输出 data/backups/backup-<时间戳>；时间戳以实际报告为准）
go run ./cmd/backup backup --db data/service.sqlite3 --cat-dir data/cats --out data/backups

# 2) 独立校验备份目录，integrity_check 必须为 ok
go run ./cmd/backup verify --dir data/backups/backup-YYYYMMDD-HHMMSS

# 3) 恢复只允许写入全新的目标路径，不覆盖活动数据库或已有目录
go run ./cmd/backup restore --dir data/backups/backup-YYYYMMDD-HHMMSS --to-db data/restored/service.sqlite3 --to-cat-dir data/restored/cats
```

恢复前先停止向原服务写入，核对恢复报告后再把服务的 `NYNU_DB`、`NYNU_CAT_DIR` 切换到新路径并启动验证。备份/恢复的实现对暂存目录做严格归属校验，只清理自己通过系统临时目录 API 新建的暂存目录；不执行通配删除，不覆盖已存在的目标。Linux 构建后也可用包装脚本，设置 `NYNU_BACKUP_BIN` 或使用 `dist/linux-amd64/nynu-campus-backup`：

```bash
./deploy/backup.sh data/service.sqlite3 data/cats data/backups
./deploy/verify-backup.sh data/backups/backup-YYYYMMDD-HHMMSS
./deploy/restore.sh data/backups/backup-YYYYMMDD-HHMMSS data/restored/service.sqlite3 data/restored/cats
```

不要用只复制活动 `service.sqlite3` 的方式代替一致性备份；WAL 中可能有未合并事务。公共仓库不含旧 Python 库迁移或回滚导出工具，也不含任何真实数据库或媒体数据。

## 安全披露边界

本仓库只包含源码、迁移、合成测试和脱敏示例。真实服务器地址、SSH/运维路径、生产凭据、证书、数据库、照片、反馈、真实高清资源和内部报告不入库。请自行生成密钥/密码并妥善保护；发现公开仓库中的敏感信息时，请通过仓库 Issue 仅说明文件位置与类型，不要粘贴秘密值。

## 许可证

Android 客户端与本 Go 服务端统一适用仓库根目录的 [GNU GPL v3.0](../LICENSE)。Go 第三方模块保留各自许可证（MIT、BSD-3-Clause、Apache-2.0，均与 GPLv3 兼容），版本和版权信息见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
