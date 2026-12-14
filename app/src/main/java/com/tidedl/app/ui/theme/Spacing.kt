package com.tidedl.app.ui.theme

import androidx.compose.ui.unit.dp

/**
 * 第十三轮 UI 打磨：统一间距 token（4dp 基准阶梯）。
 * 新代码与本轮触及页面优先用这里的值，避免 3/6/10/14dp 等零散间距；
 * 圆角走 [Shapes]，字阶走 [Typography]。
 */
object TideSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp

    /** 页面水平边距。 */
    val pageHorizontal = 20.dp

    /** 卡片内边距。 */
    val cardPadding = 16.dp
}
