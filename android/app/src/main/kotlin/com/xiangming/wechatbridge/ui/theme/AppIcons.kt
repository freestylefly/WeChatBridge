package com.xiangming.wechatbridge.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * 全站定制矢量图标（不依赖 material-icons-extended，替代 Emoji，保持克制与一致的圆润线框质感）。
 */
object AppIcons {

    /** 底部 Tab：中转站（层叠流动）。 */
    val NavRelay: ImageVector by lazy {
        strokeIcon("NavRelay") {
            addPath(
                addPathNodes("M12,3 L2,8 L12,13 L22,8 Z"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                addPathNodes("M2,13 L12,18 L22,13"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                addPathNodes("M2,17.5 L12,22.5 L22,17.5"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }

    /** 底部 Tab：场景（四宫格卡片）。 */
    val NavScenes: ImageVector by lazy {
        strokeIcon("NavScenes") {
            val rects = listOf(
                "M4.5,3 H9.5 A1.5,1.5 0 0 1 11,4.5 V9.5 A1.5,1.5 0 0 1 9.5,11 H4.5 A1.5,1.5 0 0 1 3,9.5 V4.5 A1.5,1.5 0 0 1 4.5,3 Z",
                "M14.5,3 H19.5 A1.5,1.5 0 0 1 21,4.5 V9.5 A1.5,1.5 0 0 1 19.5,11 H14.5 A1.5,1.5 0 0 1 13,9.5 V4.5 A1.5,1.5 0 0 1 14.5,3 Z",
                "M4.5,13 H9.5 A1.5,1.5 0 0 1 11,14.5 V19.5 A1.5,1.5 0 0 1 9.5,21 H4.5 A1.5,1.5 0 0 1 3,19.5 V14.5 A1.5,1.5 0 0 1 4.5,13 Z",
                "M14.5,13 H19.5 A1.5,1.5 0 0 1 21,14.5 V19.5 A1.5,1.5 0 0 1 19.5,21 H14.5 A1.5,1.5 0 0 1 13,19.5 V14.5 A1.5,1.5 0 0 1 14.5,13 Z",
            )
            for (d in rects) {
                addPath(
                    addPathNodes(d),
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 1.9f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }
    }

    /** 底部 Tab：设置（极简滑块/齿轮感）。 */
    val NavSettings: ImageVector by lazy {
        strokeIcon("NavSettings") {
            addPath(
                addPathNodes("M12,15 A3,3 0 1 0 12,9 A3,3 0 1 0 12,15 Z"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
            )
            addPath(
                addPathNodes(
                    "M19.4,15 A1.65,1.65 0 0 0 19.73,16.82 L19.79,16.88 A2,2 0 1 1 16.96,19.71 L16.9,19.65 A1.65,1.65 0 0 0 15.08,19.32 A1.65,1.65 0 0 0 14.08,20.83 V21 A2,2 0 0 1 10.08,21 V20.91 A1.65,1.65 0 0 0 9,19.4 A1.65,1.65 0 0 0 7.18,19.73 L7.12,19.79 A2,2 0 1 1 4.29,16.96 L4.35,16.9 A1.65,1.65 0 0 0 4.68,15.08 A1.65,1.65 0 0 0 3.17,14.08 H3 A2,2 0 0 1 3,10.08 H3.09 A1.65,1.65 0 0 0 4.6,9 A1.65,1.65 0 0 0 4.27,7.18 L4.21,7.12 A2,2 0 1 1 7.04,4.29 L7.1,4.35 A1.65,1.65 0 0 0 8.92,4.68 H9 A1.65,1.65 0 0 0 10,3.17 V3 A2,2 0 0 1 14,3 V3.09 A1.65,1.65 0 0 0 15,4.6 A1.65,1.65 0 0 0 16.82,4.27 L16.88,4.21 A2,2 0 1 1 19.71,7.04 L19.65,7.1 A1.65,1.65 0 0 0 19.32,8.92 V9 A1.65,1.65 0 0 0 20.83,10 H21 A2,2 0 0 1 21,14 H20.91 A1.65,1.65 0 0 0 19.4,15 Z",
                ),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }

    /** 聊天气泡实心图标。 */
    val ChatBubble: ImageVector by lazy {
        ImageVector.Builder("ChatBubble", 24.dp, 24.dp, 24f, 24f)
            .addPath(
                addPathNodes("M20,3 H4 C2.9,3 2,3.9 2,5 V21 L6,17 H20 C21.1,17 22,16.1 22,15 V5 C22,3.9 21.1,3 20,3 Z"),
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.NonZero,
            )
            .build()
    }

    /** 链接图标。 */
    val LinkChain: ImageVector by lazy {
        strokeIcon("LinkChain") {
            addPath(
                addPathNodes("M10,13 A5,5 0 0 0 17.54,13.54 L20.54,10.54 A5,5 0 0 0 13.47,3.47 L11.75,5.18"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.1f,
                strokeLineCap = StrokeCap.Round,
            )
            addPath(
                addPathNodes("M14,11 A5,5 0 0 0 6.46,10.46 L3.46,13.46 A5,5 0 0 0 10.53,20.53 L12.24,18.82"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.1f,
                strokeLineCap = StrokeCap.Round,
            )
        }
    }

    /** 文本笔记图标。 */
    val NoteDocument: ImageVector by lazy {
        strokeIcon("NoteDocument") {
            addPath(
                addPathNodes("M14,2 H6 A2,2 0 0 0 4,4 V20 A2,2 0 0 0 6,22 H18 A2,2 0 0 0 20,20 V8 Z"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                addPathNodes("M14,2 V8 H20 M8,13 H16 M8,17 H13"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }

    /** 文件附件图标。 */
    val FileAttachment: ImageVector by lazy {
        strokeIcon("FileAttachment") {
            addPath(
                addPathNodes("M13,2 H6 A2,2 0 0 0 4,4 V20 A2,2 0 0 0 6,22 H18 A2,2 0 0 0 20,20 V9 Z"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                addPathNodes("M13,2 V9 H20"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }

    /** 右向轻箭头（卡片快捷投递按钮用）。 */
    val ArrowRight: ImageVector by lazy {
        strokeIcon("ArrowRight") {
            addPath(
                addPathNodes("M5,12 H19 M13,6 L19,12 L13,18"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }

    /** 列表右向尖括号。 */
    val ChevronRight: ImageVector by lazy {
        strokeIcon("ChevronRight") {
            addPath(
                addPathNodes("M9,6 L15,12 L9,18"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.1f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }

    /** 搜索放大镜图标（中转站关键词搜索用）。 */
    val Search: ImageVector by lazy {
        strokeIcon("Search") {
            addPath(
                addPathNodes("M18,11 A7,7 0 1 1 4,11 A7,7 0 1 1 18,11 Z"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                addPathNodes("M16.2,16.2 L20.5,20.5"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            )
        }
    }

    /** 官方场景：客户复盘（人物与反馈）。 */
    val SceneCustomer: ImageVector by lazy {
        strokeIcon("SceneCustomer") {
            addPath(
                addPathNodes("M16,21 V19 A4,4 0 0 0 12,15 H6 A4,4 0 0 0 2,19 V21"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            )
            addPath(
                addPathNodes("M9,11 A4,4 0 1 0 9,3 A4,4 0 1 0 9,11 Z M17,4 A3.5,3.5 0 0 1 17,11 M22,21 V19 A4,4 0 0 0 18,15.2"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            )
        }
    }

    /** 官方场景：项目周会（清单与进度）。 */
    val SceneProject: ImageVector by lazy {
        strokeIcon("SceneProject") {
            addPath(
                addPathNodes("M9,4 H6 A2,2 0 0 0 4,6 V20 A2,2 0 0 0 6,22 H18 A2,2 0 0 0 20,20 V6 A2,2 0 0 0 18,4 H15"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                addPathNodes("M9,2 H15 V6 H9 Z M8,12 L10,14 L14,10 M8,18 H16"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }

    /** 官方场景：日常摘要（时间线）。 */
    val SceneSummary: ImageVector by lazy {
        strokeIcon("SceneSummary") {
            addPath(
                addPathNodes("M5,3 V21 M5,6 H16 M5,12 H19 M5,18 H14"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            )
        }
    }

    /** 官方场景：公众号文章提取（图文文档）。 */
    val SceneArticle: ImageVector by lazy {
        strokeIcon("SceneArticle") {
            addPath(
                addPathNodes("M14,2 H6 A2,2 0 0 0 4,4 V20 A2,2 0 0 0 6,22 H18 A2,2 0 0 0 20,20 V8 Z M14,2 V8 H20"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                addPathNodes("M8,13 H10 L11,15 L13,11 L15,15 L16,13 H18 M8,18 H16"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }

    /** 官方场景：视频信息读取（播放帧）。 */
    val SceneVideo: ImageVector by lazy {
        strokeIcon("SceneVideo") {
            addPath(
                addPathNodes("M3,5 H21 V19 H3 Z"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                addPathNodes("M10,9 L16,12 L10,15 Z"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }

    /** 填入笔形图标（替代闪电 Emoji）。 */
    val FillInput: ImageVector by lazy {
        strokeIcon("FillInput") {
            addPath(
                addPathNodes("M12,20 H21 M16.5,3.5 A2.12,2.12 0 0 1 19.5,6.5 L7,19 L3,20 L4,16 Z"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }

    private inline fun strokeIcon(
        name: String,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(block).build()
}
