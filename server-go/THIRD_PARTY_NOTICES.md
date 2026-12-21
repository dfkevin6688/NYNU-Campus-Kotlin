# Go 服务端第三方依赖许可

南师一览 Android 与 Go 服务端作为整体适用仓库根目录的 [GNU GPL v3.0](../LICENSE)。Go 服务端使用的第三方模块不改变其原始许可证；下表按 [go.mod](go.mod) 锁定版本列出来源与许可。MIT、BSD-3-Clause 与 Apache-2.0 均属 GPLv3 兼容的宽松许可证，本项目不更改这些依赖的许可，也不对其作额外担保。

| 模块 | 版本 | 许可证 | 上游许可中的版权/归属信息 |
| --- | --- | --- | --- |
| `github.com/gen2brain/webp` | v0.6.4 | MIT | Copyright (c) 2024 gen2brain |
| `github.com/go-chi/chi/v5` | v5.5.0 | MIT | Copyright (c) 2015-present Peter Kieltyka, Google Inc. |
| `golang.org/x/image` | v0.49.0 | BSD-3-Clause | Copyright 2009 The Go Authors |
| `modernc.org/sqlite` | v1.64.0 | BSD-3-Clause | Copyright (c) 2017 The Sqlite Authors |
| `github.com/dustin/go-humanize` | v1.1.0 | MIT | Copyright (c) 2005-2008 Dustin Sallings |
| `github.com/ebitengine/purego` | v0.10.1 | Apache-2.0 | Apache License 2.0 标准文本 |
| `github.com/google/uuid` | v1.6.0 | BSD-3-Clause | Copyright (c) 2009,2014 Google Inc. |
| `github.com/mattn/go-isatty` | v0.0.24 | MIT | Copyright (c) Yasuhiro MATSUMOTO |
| `github.com/ncruces/go-strftime` | v1.1.0 | MIT | Copyright (c) 2022 Nuno Cruces |
| `github.com/remyoudompheng/bigfft` | v0.0.0-20230129092748-24d4a6f8daec | BSD-3-Clause | Copyright (c) 2012 The Go Authors |
| `golang.org/x/sys` | v0.51.0 | BSD-3-Clause | Copyright 2009 The Go Authors |
| `modernc.org/libc` | v1.80.1 | BSD-3-Clause | Copyright (c) 2017 The Libc Authors |
| `modernc.org/mathutil` | v1.7.1 | BSD-3-Clause | Copyright (c) 2014 The mathutil Authors |
| `modernc.org/memory` | v1.12.1 | BSD-3-Clause | Copyright (c) 2017 The Memory Authors |

说明：

- 上表覆盖 `go.mod` 声明的 4 个直接依赖与 10 个间接依赖；未将模块源码或二进制复制进本仓库，`go.sum` 记录的是公开模块校验值。
- 完整 MIT、BSD-3-Clause、Apache-2.0 条款以上游模块随附的 `LICENSE` 文件为准；例如 `modernc.org/sqlite`、`modernc.org/libc` 还内含 `LICENSE-3RD-PARTY.md` 等附加声明，`modernc.org/sqlite` 包含的 SQLite 为 Public Domain。若对外分发编译后的二进制，请从对应版本的 Go 模块缓存或上游仓库一并保留这些许可证与声明文本。
- `github.com/gen2brain/webp` 的纯 Go 后端源自 libwebp 的 WebAssembly 转译；其上游许可与声明亦应随二进制分发保留。仓库根 [LICENSE](../LICENSE) 未修改。
