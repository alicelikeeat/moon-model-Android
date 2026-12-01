package com.moonmodel.studio.core.scene

import kotlin.math.abs

/**
 * 把另一个文件里的动画加到当前模型上（例如 Mixamo「Without Skin」下载的 FBX、另一个 GLB）。
 * 按骨骼 / 节点名字对应（忽略 "mixamorig:" 之类的命名空间前缀和大小写），
 * 两边单位不同时（cm / m）按静止姿态的骨骼长度自动换算平移。要求两边是同一套骨骼。
 */
object AnimationMerger {
    data class Result(
        val added: List<MAnimation>,
        /** 对上的节点数 / 来源动画涉及的节点数 */
        val matchedNodes: Int,
        val animatedNodes: Int,
        val unmatched: List<String>,
        /** 平移的单位换算倍数（1 = 同单位） */
        val translationScale: Float,
    )

    /** 统一骨骼名：去掉 "xxx:" / "xxx|" 命名空间、空格和下划线差异，转小写。 */
    fun normalize(name: String): String =
        name.substringAfterLast(':').substringAfterLast('|').lowercase().replace(Regex("[\\s_.-]"), "")

    fun merge(target: MScene, source: MScene): Result {
        val animated = source.animations.flatMap { a -> a.channels.map { it.node } }.distinct()
        if (source.animations.isEmpty() || animated.isEmpty()) {
            throw SceneLoadException("这个文件里没有动画。 / This file has no animation.")
        }
        // 目标节点按名字索引：优先骨骼，其次其他节点；同名取第一个
        val byName = LinkedHashMap<String, MNode>()
        val bones = target.bones().toSet()
        for (n in target.allNodes().sortedBy { if (it in bones || it.isJoint) 0 else 1 }) {
            byName.putIfAbsent(normalize(n.name), n)
        }
        val map = HashMap<MNode, MNode>()
        val unmatched = ArrayList<String>()
        for (n in animated) {
            val t = byName[normalize(n.name)]
            if (t != null && n.name.isNotBlank()) map[n] = t else unmatched.add(n.name)
        }
        // 至少一半的动画节点对得上，才认为是同一套骨骼
        if (map.isEmpty() || map.size * 2 < animated.size) {
            throw SceneLoadException(
                "动画的骨骼和模型对不上（${map.size}/${animated.size} 个节点同名）。请用同一套骨骼的动画，例如都来自 Mixamo。\n" +
                    "The animation's skeleton doesn't match this model (${map.size}/${animated.size} nodes share names). Use an animation made for the same rig, e.g. both from Mixamo.",
            )
        }
        // 单位换算：比较静止姿态下的骨骼平移长度，取中位数
        val ratios = map.mapNotNull { (s, t) ->
            val ls = s.translation.length(); val lt = t.translation.length()
            if (ls > 1e-5f && lt > 1e-5f) lt / ls else null
        }.sorted()
        var scale = if (ratios.isEmpty()) 1f else ratios[ratios.size / 2]
        if (abs(scale - 1f) < 0.05f) scale = 1f

        val existing = target.animations.map { it.name }.toMutableSet()
        val added = source.animations.mapNotNull { a ->
            var name = a.name.ifBlank { "Animation" }
            var i = 2
            while (name in existing) name = "${a.name} ($i)".also { i++ }
            existing.add(name)
            val out = MAnimation(name)
            for (c in a.channels) {
                val node = map[c.node] ?: continue
                val values = if (c.path == AnimPath.TRANSLATION && scale != 1f) FloatArray(c.values.size) { c.values[it] * scale } else c.values
                out.channels.add(MChannel(node, c.path, c.times, values, c.interpolation))
            }
            out.takeIf { it.channels.isNotEmpty() }
        }
        return Result(added, map.size, animated.size, unmatched, scale)
    }
}
