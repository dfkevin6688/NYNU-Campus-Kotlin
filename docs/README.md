# 南师一览文档索引

> 当前源码版本为 **0.3.0（版本号 11）**，下载与更新说明以 [GitHub Releases](https://github.com/dfkevin6688/NYNU-Campus-Kotlin/releases/latest) 为准。

源码按功能拆为 14 个业务模块，公开 Android 工程共 22 个模块。定位代码先读 [模块表](KOTLIN_PROJECT_LAYOUT.md)，提交改动前按 [构建指南](从源码构建与验证.md) 运行架构检查和受影响模块的测试。服务端单独在 `server-go/` 下构建。

## 用户

| 内容 | 入口 |
| --- | --- |
| 产品定位、主要功能、公开版下载 | [README](../README.md) |
| 公开样例、真实资源与实验功能 | [README · 公开样例、真实资源与实验功能](../README.md#公开样例真实资源与实验功能) |
| 隐私、记住密码、统计与反馈 | [隐私与数据](从源码构建与验证.md#隐私与数据) |
| 版本历史与兼容性 | [历史版本与兼容性](历史版本与兼容性.md)、[CHANGELOG](../CHANGELOG.md) |

## 开发

| 内容 | 入口 |
| --- | --- |
| 工程模块、源码目录与数据存储 | [工程目录与架构](KOTLIN_PROJECT_LAYOUT.md) |
| 构建、真实地图注入、正式候选、Perf 与自检 | [从源码构建与验证](从源码构建与验证.md) |
| Go 服务端运行、管理后台、WebP、备份恢复与自建 HTTPS | [Go 服务端说明](../server-go/README.md) |
| 自有服务 HTTP 接口参考 | [服务端接口总览](服务端接口总览.md) |
| 服务端管理中心 HTTP API 与 OpenAPI | [Windows 管理 API](Windows管理API.md)、[OpenAPI](openapi-admin-api.yaml)、[历史联调记录](Windows管理API-联调交接.md) |
| 咪咪原生 HTTP（v2）契约 | [咪咪原生HTTP接口契约](咪咪原生HTTP接口契约.md) |
| 接口逆向来源与致谢 | [接口逆向与致谢](接口逆向与致谢.md) |
