# TideDL 第十四轮报告（alpha.14 体验打磨）

日期：2026-12-16。用户在 M2 图集 / 体验打磨 / 砍 aria2c+推 CONTRIBUTING 三选一中选了体验打磨。本轮先三路只读审计（速度/稳定性/UI），逐项核实后修复；不发 Release，等真机确认。aria2c 保留，CONTRIBUTING 草稿未推。

## 审计发现的确定性 bug（本轮主修）

1. **播放列表批量只下第一条**：入队去重只按 (URL, 引擎)，播放列表每条同 URL 被静默吞掉。改去重身份 = URL+引擎+type+selectedFormatId+playlistIndex 全同才算重复（core `isSameDownloadIdentity` + 13 条测试）；Room 唯一索引同步扩到全维度，DB v4→v5 只换索引不动数据。注意：升 v5 后回退旧包打不开数据库，覆盖升级无碍。
2. **删除运行中任务卡死队列**：原删除不停进程、不回收并发名额，删满 3 个后队列永久卡死。现顺序停图片→V2 cancel→`scheduler.forget` 回收名额→删行→pump；晚到回调空安全不 NPE。
3. **解析阶段暂停变取消**：FetchInfo 取消一律读 CANCELLED。现 pausedMarker 为真不论阶段都读 PAUSED。
4. **手动重试 3 次后永久不可重试**：上限只管自动重试，手动重试不受限且计数归零。
5. **重启恢复偏好一变判 FAILED**：重建 Seal Task 时显式传回已映射 sealId，偏好变化不再换执行身份。
6. **取消被终态回调覆盖**：cancel 无论进程是否存在都落 Canceled 记意图，晚到 onSuccess/onFailure 见 Canceled 丢弃；doYourWork 的 check() 改跳过，收集协程异常隔离不杀调度。
7. **图片下载截断判成功**：校验 Content-Length/Content-Range、空体判失败、416 视为已完成、进度不重复累计（core +6 组测试，app 透传 Content-Range）。
8. **Cookie 红线两处**：临时 cookies 文件改 createTempFile 原子唯一名（旧随机名并发撞名会串站）、release 按实际长度覆写、启动清扫残留明文；图片 Cookie 改按 host 逐请求注入，跨 host/降级重定向剥离 Cookie（旧实现共享 headers 会发给无关 CDN）。

## 速度

- 视频进度回调原无节流且每次放大成 JSON 全量编码+MMKV 写+Room 全表同步+通知+泵查询。现入口节流 300ms/0.5%、通知节流到整数百分比或 1s、scheduler 接管后不再写 MMKV 备份、同步只 diff 变化任务、core onProgress 不再触发通知泵风暴。
- ProbeCache 键收窄到 probe 相关字段（改名/设定时不再导致重跑 probe）。
- `getTemplate()` 去掉主线程 runBlocking 轮询（最长冻 500ms 且可抛异常），改只读缓存。
- yt-dlp/FFmpeg init 完成门控，probe/下载 execute 前等待（30s 超时放行）；aria2c 改首次启用懒 init，失败回落内置下载器。

未动（审计确认但风险/收益不合本轮）：非 debuggable 构建类型（冷启动大项，需用户确认交付形态后 A/B）、图片网格原图预览改 previewUrl、图集内并行下载、历史页 Flow 共享、probe 与下载两次提取合并（--load-info-json，风险高）、下载完成全目录扫描收窄。订阅 seenKeys/失败重试、备份导入原子性、单帧 ffmpeg 超时列为下一轮候选。

## UI 细节

主页筛选整页空白、格式页无格式白屏+FAB 消失、纯图片帖下载按钮粘底、解析失败页人话提示+详情折叠+Retry 本地化、Cookie 页两个假动作、历史页加载闪现空状态、单帧打开误报预览失败、操作卡删除加确认、扫码/导航/暂停语义与状态图标、图片勾选与勾选行 toggleable、FormatItem containsAudio 误用修正、改名弹窗清除逻辑+singleLine、订阅无效 URL 红字原因+「已停用」本地化+检查中转圈、播放列表/任务列表空状态、输入链接弹窗滚动+imePadding+空链接就地提示。新增 11 条字符串三语同步，繁中补齐本轮触及的 12 条。无新动画，主按钮粘底/FAB 常驻。

## 构建与验证

- 提交：`bfb874cf`（主提交 41 文件）+ `de2d547b`（去重索引测试适配），已推 Muse-TideDL/TideDL main。
- tidedl-core 本地测试：1651/1651（1576 + 新增 75）。
- 云构建：首跑 49768695597 因 Room 去重索引旧测试断言失败（索引扩维度后 NULL 列语义变化，测试已按新语义修正并加不同 playlistIndex 并存断言）；重跑 49769519633 success（含 Robolectric 单测）。
- APK：`~/workspace/tidedl/build-check/debug-apk-fix-round14/TideDL-0.1.0-alpha.14-generic-arm64-v8a-debug.apk`（只留 arm64，其余架构包已删），69,307,908 字节（alpha.13 为 69,273,900，+34,008），SHA-256 `b6235c4dfd30df42ba71a941549f132dda23401bd88a21ad7ffce21488036776`。
- 包名 `com.tidedl.app.debug`，versionCode 1000242，versionName `0.1.0-alpha.14-debug`，证书 SHA-256 `1c2990d386e2aa0e2d2ef0cd8d98b008c69c23d5a128afdef19aa6faedbc981b` 与 alpha.13 相同可覆盖，包内 yt-dlp 2026.12.12 哈希与官方一致。

## 真机验收短清单

1. 覆盖安装 alpha.13 → 版本 alpha.14，冷启动/历史/设置不闪退（DB v5 迁移）。
2. 播放列表选 3 条批量下载 → 3 条都入队都下载（本轮最重要）。
3. 下载中删一个运行任务 → 其余继续、队列不卡；解析阶段点暂停 → 显示已暂停可继续。
4. 下一条混合帖（视频+图片）确认图片 Cookie 按 host 过滤后仍能下原图；失败链接重试。
5. 纯图片帖多图时下载按钮粘底可见；主页切筛选无空白；解析失败页有人话提示。
6. 下载进行中首页滚动与发热体感（进度节流）。

## 未验证

真机全部路径未验（等用户）；图片 Cookie 域名口径变严（无前导点只发精确 host），X/IG 子域 CDN 登录态图片需真机确认；init 门控若有主线程同步 probe 路径冷启动可能等待（审计未发现，待真机）；DB v5 迁移只经 Robolectric，未真机升级验。
