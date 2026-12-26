# TideDL 第三轮导航修复补丁（已备好，未应用）

日期：2026-12-11
补丁：`~/workspace/tidedl/R3_NAV_FIX.patch`（对当前 HEAD `e6f15855` 已验证 `git apply --check` 通过；仓库工作区保持干净，未提交、未推送、未触发云构建）

## 修什么
用户 2026-12-10 21:15 CST 反馈：刚装好点击正常，下载一次后侧边栏有动画但不跳转。
诊断（`DIAGNOSIS_PLAN_R3.md` §1.3）定位：预设下载后 `hideDialog()` 只藏弹窗，`sheetState` 粘在 `Configure`；`AppEntry` 在组合期间的守卫只要状态是 `Configure` 就把导航弹回 HOME，于是抽屉点击被立刻弹回。

## 补丁内容（2 文件，+15/-2）
1. `DownloadDialogViewModel.hideDialog()`：状态为 `Configure` 时重置为 `InputUrl`（下次 `showDialog()` 会重新设置状态，不影响再次打开）。
2. `AppEntry.kt`：把组合期守卫移入 `LaunchedEffect(sheetState)`，只在进入 `Configure` 时回 HOME 一次（保留分享入口从其他页面进来时回首页的原意），不再每次重组都弹回。

两处互为保险：即使将来又有路径把状态留在 `Configure`，守卫也不会持续拦截导航。

## 为什么建议和固定 debug 签名同批做
固定 debug 签名方案（A 进仓库 / B 放 GitHub Secret）仍等用户点头。若只打这个补丁就云构建发包，新包又是随机 debug 签名，用户还得卸载重装；之后再做固定签名又要卸载一次。建议：补丁 + 固定签名（A 或 B）+ versionCode 1000112→1000122 同批一次云构建，用户只需再卸载重装最后一次，之后测试包可直接覆盖。

## 验收（真机，装上新包后）
1. 设置里确认 yt-dlp 显示 2026.12.06（证明装的是新包）。
2. 用 Meta 链接 https://x.com/Meta/status/2104418965586116707?s=20 走预设下载一次（电脑端同款 yt-dlp 无 Cookie 已完整下下，48.9 秒 / 3.7 MB）。
3. 下载中和下载后分别点侧边栏各页面，应正常跳转、不被弹回首页。
4. 再粘贴一条链接打开配置弹窗，确认弹窗照常出现；取消/关闭后再点侧边栏，仍应正常跳转。
5. 第一条敏感 X 链接仍预期下不了（游客身份拿不到敏感视频），那是登录态/Cookie 路径，与本补丁无关，不要据此判定补丁失败。

## 未验证
- 补丁未编译（本地 Gradle 结构性阻塞，靠云构建）；`LaunchedEffect` 在 AppEntry 已有导入与现成用法。
- 用户手机当前装的是哪个包、Meta 链接手机端结果、电脑端 yt-dlp 命令/Cookie 仍待用户回复（2026-12-10 21:24 CST 已问）。
