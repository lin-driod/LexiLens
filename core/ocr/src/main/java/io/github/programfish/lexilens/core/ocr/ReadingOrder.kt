package io.github.programfish.lexilens.core.ocr

import io.github.programfish.lexilens.core.model.Quad
import kotlin.math.abs

/**
 * 阅读顺序排序（M0-T1 验证过的规则）
 *
 * 先把 y 相近的归为同一"行带"，带内按 x 升序。
 */
internal object ReadingOrder {

    /** 同行的 y 容差：相对行高的比例 */
    private const val ROW_TOLERANCE = 0.6f

    fun sort(quads: List<Quad>): List<Quad> {
        if (quads.size <= 1) return quads

        // 按中心 y 排序
        val items = quads.sortedBy { it.centerY }

        // 行带：每个带记录当前中心 y 和成员
        val rows = ArrayList<RowBand>()
        for (q in items) {
            val cy = q.centerY
            val tol = q.height * ROW_TOLERANCE
            val hit = rows.firstOrNull { abs(it.centerY - cy) < tol }
            if (hit != null) {
                hit.add(q)
            } else {
                rows.add(RowBand(cy).also { it.add(q) })
            }
        }

        rows.sortBy { it.centerY }
        return rows.flatMap { row -> row.items.sortedBy { it.minX } }
    }

    private class RowBand(var centerY: Float) {
        val items = ArrayList<Quad>()
        fun add(q: Quad) {
            items.add(q)
            centerY = items.sumOf { it.centerY.toDouble() }.toFloat() / items.size
        }
    }
}