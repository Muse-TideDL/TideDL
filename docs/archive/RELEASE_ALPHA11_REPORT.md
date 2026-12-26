# TideDL Release alpha.11 报告

日期：2026-12-12 CST
状态：已发布，用户 2026-12-12 18:05 CST 确认「可以上传了」。

## Release

- 链接：https://github.com/Muse-TideDL/TideDL/releases/tag/v0.1.0-alpha.11
- Tag：`v0.1.0-alpha.11`，指向提交 `66b3b3be757b006d73b6f86e858f494f5403f5c4`（alpha.11 HEAD，与远端 main 一致）
- 标题：拾潮 TideDL v0.1.0-alpha.11 — 预览版
- draft=false，prerelease=false（与 v0.1.0-alpha.1 发布口径一致，说明文已写明预览性质）
- 说明文（中文）：预览版定位、基于 Seal（GPL-3.0，上游出处链接）、主要功能清单、已知边界（Pixiv 等图集延期、PO Token/curl-cffi 未内置、敏感帖需登录 Cookie、省电延迟）、安装说明（arm64 适合绝大多数手机、universal 通用但大、debug 签名与旧随机签名包不兼容需先卸载、alpha.2 后可覆盖）、资产 SHA-256 校验值。

## 资产（只传 arm64 + universal）

选择理由：arm64 覆盖绝大多数手机，universal 兜底未知架构；armeabi-v7a/x86/x86_64 为小众架构，未上传以控制 Release 体积，需要时可从云构建制品取或补传。

| 资产 | 大小（字节） | SHA-256 | 核对 |
|---|---|---|---|
| TideDL-0.1.0-alpha.11-generic-arm64-v8a-debug.apk | 89,284,686 | 3f22406c31b73a59d0553d09a6667dac07b6a9196287a2c82bd063823bbc0b00 | Release 资产 size 与本地一致，state=uploaded |
| TideDL-0.1.0-alpha.11-generic-universal-debug.apk | 250,950,022 | 51acbd7f49ff3731272fcb68d9a57849961f84152b4d95a5bc515e7db304efd2 | Release 资产 size 与本地一致，state=uploaded |

- 包名 `com.tidedl.app.debug`，versionCode 1000212（arm64），证书 SHA-256 `1C2990D3…BC981B`（固定 debug keystore，与 alpha.2–alpha.10 同指纹）
- 本地文件：`~/workspace/tidedl/build-check/debug-apk-fix-round12/`

## 操作记录

- 用已登录的 gh CLI（账号 Muse-TideDL）创建 Release 并上传资产；首次 `--target` 用短哈希被 API 拒（422 target_commitish invalid），改用完整 SHA 成功。无代码改动，未推送上游，未恢复上游 README/CONTRIBUTING。
- 发布后用 `gh release view --json` 复核：tag、标题、draft/prerelease、资产名/大小/state 均正确，Release URL 可访问。
