package cn.nynu.campusdemo.feature.learning

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun StudyJournalCover(journal: StudyJournal, ready: Boolean, note: String?, dark: Boolean) {
    val shape = RoundedCornerShape(25.dp)
    val gradient = if (dark) listOf(Color(0xff163e5a), Color(0xff443a69))
        else listOf(Color(0xffcce7ff), Color(0xffe6defe))
    val count = journal.tasks.size
    val empty = ready && note == null && count == 0
    val headline = when {
        !ready || (note != null && count == 0) -> note ?: "等待同步"
        empty -> "暂无待办"
        else -> "还有 $count 项待办"
    }
    val caption = when {
        note != null && ready && count > 0 -> note
        note != null -> "学习通 · 课程作业"
        empty -> "休息一下吧"
        else -> "今天有 ${journal.today} 项截止"
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(120.dp).clip(shape)
        .background(Brush.linearGradient(gradient)).border(1.dp, Color.White.copy(if (dark) .13f else .68f), shape)) {
        val art = minOf(maxWidth * .46f, 186.dp)
        JournalCat(Modifier.align(Alignment.CenterEnd).width(art).fillMaxHeight(),
            empty, journal.today > 0, journal.urgent)
        Column(Modifier.align(Alignment.CenterStart).fillMaxWidth().padding(start = 16.dp, end = art),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val ink = if (dark) Color(0xfff1f6ff) else Color(0xff173857)
            if (journal.urgent && note == null) {
                Text("有作业即将截止", color = if (dark) Color(0xffffbdc3) else Color(0xffa42747),
                    fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(headline, fontWeight = FontWeight.Bold, color = ink, maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 24.sp))
            Text(caption, color = ink.copy(alpha = .82f), maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 14.sp))
        }
    }
}

// Original mini-illustration on a 176 × 120 artboard. No network images or emoji/font dependencies.
@Composable
private fun JournalCat(modifier: Modifier, asleep: Boolean, alarm: Boolean, urgent: Boolean) {
    val paths = remember {
        listOf(
            "M54 61 Q47 53 51 40 L50 20 Q51 15 56 18 L72 27 Q85 22 99 27 L115 18 Q121 15 121 22 L120 40 Q129 71 88 73 Q62 73 54 61 Z",
            "M53 36 L54 22 L67 30 Z M104 30 L117 22 L117 36 Z",
            "M71 26 Q72 40 77 36 L78 25 M82 25 Q85 45 89 25 M93 26 Q94 39 99 28",
            "M79 54 Q83 58 86 53 Q89 58 93 54",
            "M64 49 Q68 53 73 49 M98 49 Q103 53 107 49",
            "M29 78 Q52 69 84 83 Q114 70 143 76 L148 101 Q115 96 85 109 Q58 97 22 103 Z",
            "M31 72 Q54 66 84 80 Q111 66 140 71 L145 98 Q115 93 85 105 Q56 94 25 99 Z",
            "M84 80 Q87 92 85 105 M39 79 Q60 77 76 85 M37 85 Q56 83 73 90 M94 85 Q110 78 128 78 M95 91 Q113 84 134 84",
            "M0 -6 Q1 -1 6 0 Q1 1 0 6 Q-1 1 -6 0 Q-1 -1 0 -6",
            "M0 0 L6 0 L3 10 Z",
        ).map { PathParser().parsePathString(it).toPath() }
    }
    Canvas(modifier) {
        val unit = minOf(size.width / 176f, size.height / 120f)
        val ink = Color(0xff49374a)
        val fur = Color(0xffffbc70)
        val cream = Color(0xfffff3dd)
        val coral = Color(0xffe96a72)
        fun handle(x: Float, y: Float, w: Float, h: Float, r: Float, c: Color) =
            drawRoundRect(c, Offset(x,y), Size(w,h), CornerRadius(r))
        fun line(x: Float, y: Float, tx: Float, ty: Float, c: Color, width: Float = 1.8f) =
            drawLine(c, Offset(x,y), Offset(tx,ty), width, StrokeCap.Round)
        fun spark(x: Float, y: Float, c: Color) = withTransform({ translate(x,y) }) { drawPath(paths[8], c) }
        withTransform({
            translate((size.width - 176f * unit) / 2, (size.height - 120f * unit) / 2)
            scale(unit, unit, Offset.Zero)
        }) {
            drawCircle(Color.White.copy(.27f), 55f, Offset(92f,64f))
            drawOval(Color(0x24454293), Offset(12f,97f), Size(151f,18f))
            spark(29f, 39f, Color(0xfff7aa3a))
            spark(142f, 27f, Color.White)
            spark(126f, 12f, Color(0xffffc55a))
            drawCircle(Color.White, 2.5f, Offset(16f,53f))
            drawCircle(Color.White, 2f, Offset(153f,42f))
            // Stacked clothbound books and a striped tail curling around the bindings.
            handle(29f, 94f, 116f, 14f, 6f, Color(0xff6473cf))
            handle(34f, 97f, 111f, 8f, 4f, cream)
            handle(42f, 82f, 109f, 14f, 6f, Color(0xff42a7a4))
            handle(43f, 85f, 101f, 8f, 4f, cream)
            drawArc(fur, 345f, 226f, false, Offset(19f,53f), Size(53f,31f), style = Stroke(10f, cap = StrokeCap.Round))
            line(14f,68f,23f,70f,Color(0xffe58539),3f)
            line(21f,78f,28f,73f,Color(0xffe58539),3f)
            handle(48f,47f,76f,40f,18f,fur)
            withTransform({ translate(0f, if (asleep) 9f else 0f) }) {
                drawPath(paths[0],fur)
                drawPath(paths[1],Color(0xfff28c7b))
                drawPath(paths[2],Color(0xffe78640))
                drawOval(cream, Offset(68f, 47f), Size(36f,24f))
                if (asleep) drawPath(paths[4],ink,style = Stroke(2.4f, cap = StrokeCap.Round))
                else for (x in listOf(69f,102f)) {
                    drawOval(ink,Offset(x-3f,43f),Size(6f,9f))
                    drawCircle(Color.White,1.1f,Offset(x+1f,45f))
                }
                drawCircle(ink,2.1f,Offset(86f,51f))
                drawPath(paths[3],ink,style = Stroke(1.5f, cap = StrokeCap.Round))
                for (x in listOf(60f,111f)) drawOval(Color(0xfffa9080),Offset(x-5f,52f),Size(10f,5f))
                for (side in listOf(-1f,1f)) {
                    line(86f+side*29f,50f,86f+side*42f,47f,ink,1.3f)
                    line(86f+side*29f,55f,86f+side*42f,57f,ink,1.3f)
                }
            }
            drawPath(paths[5], Color(0xff7186de))
            drawPath(paths[6], Color(0xfffffff6))
            drawPath(paths[7], Color(0xffb3c8e1), style = Stroke(1.5f,cap = StrokeCap.Round))
            line(107f,98f,111f,107f,coral,5f)
            if (alarm) {
                drawCircle(coral,6f,Offset(135f,53f))
                drawCircle(coral,6f,Offset(157f,53f))
                drawCircle(Color(0xffde5569),16f,Offset(146f,65f))
                drawCircle(cream,12f,Offset(146f,65f))
                line(146f,58f,146f,65f,ink)
                line(146f,65f,151f,68f,ink)
            }
            val px = if (urgent) 64f else 35f
            rotate(if (urgent) -58f else 22f, Offset(px,74f)) {
                handle(px-3f,49f,6f,43f,2f,Color(0xfffda431))
                handle(px-3f,46f,6f,6f,2f,coral)
                line(px-2f,53f,px+2f,53f,Color.White,2f)
                withTransform({translate(px-3f,91f)}) {drawPath(paths[9],Color(0xffca8644))}
                line(px,98f,px,100f,ink)
            }
            for (x in listOf(59f,110f)) {
                handle(x-9f,66f,18f,13f,6f,Color(0xffef9d55))
                handle(x-9f,65f,18f,12f,6f,cream)
                line(x-2f,74f,x-2f,76f,Color(0xffcd9659),1f)
                line(x+2f,74f,x+2f,76f,Color(0xffcd9659),1f)
            }
        }
    }
}
