# TideDL v0.1.0-alpha.13 Release 报告

- 发布日期：2026-12-16（用户确认真机没问题后按 `RELEASE_ALPHA13_DRAFT.md` 发布）
- Release：https://github.com/Muse-TideDL/TideDL/releases/tag/v0.1.0-alpha.13
- 标题：拾潮 TideDL v0.1.0-alpha.13
- tag `v0.1.0-alpha.13` 指向提交 `35ed9b26912614e6ef4dbbc91b21affedf1cbdf3`（alpha.13 UI polish 2）
- prerelease：否（与 alpha.11 一致，alpha.11 经核查 isPrerelease=false）

## 资产（仅 arm64，universal 未推）

- `TideDL-0.1.0-alpha.13-generic-arm64-v8a-debug.apk`
- 大小：69,273,900 字节（本地与远端资产一致）
- SHA-256：`0d4f635e44f4c36421b31ff1826b947a9f2e4aba2e89bf9c5c310f8435fe03b9`（本地复核与 GitHub 资产 digest 一致）

## 内容（合并 alpha.12 瘦身 + alpha.13 升级）

- 单帧导出（新）：选时间点预览，JPG/PNG 原始分辨率导出到相册 `Pictures/TideDL`
- 安装包瘦身：arm64 89.3 MB → 69.3 MB
- yt-dlp 内置更新到官方 2026.12.12
- UI 打磨：间距圆角统一、任务卡百分比、空状态、图标语义与触控目标

## README 同步

- 提交 `5bed2e03`（Update README for alpha.13）已推送 main，远端核对一致
- 功能列表「裁剪」后加「单帧导出」一行；下载段更新为当前 v0.1.0-alpha.13、仅 arm64
- CONTRIBUTING 草稿未批准，未推送

## 发布前核对

- 本地 arm64 包大小与 SHA-256 与稿一致后才发布
- 远端 main 发布前为 `35ed9b26`，`v0.1.0-alpha.13` tag/Release 发布前不存在，无重复发布
- 未推上游，未恢复上游 README/CONTRIBUTING
