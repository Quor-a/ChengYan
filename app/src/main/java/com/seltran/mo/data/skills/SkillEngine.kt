package com.seltran.mo.data.skills

import android.content.Context

/**
 * ★ Seltran mo自己的技能引擎 ★（忠实移植自 开源上游 的 ClusterSkillEngine.kt，适配Seltran mo无集群角色卡的现状）
 *
 * 在「技能库直接读」之上，本引擎补上「技能依赖」这一整层语义：
 *
 * - **依赖解析**：技能可以声明 `dependsOn`（依赖另一门技能）与 `requiresTools`
 *   （执行这门技能需要的宿主工具）。装配一组技能时，引擎先对种子技能做
 *   **传递闭包**解析 —— 依赖的技能即使没有显式选中，也会一并装配进来，
 *   保证「主技能」的规程可以引用「前置技能」的规矩。
 *
 * - **循环检测**：技能依赖成环（A 依赖 B、B 依赖 A）会让装配死循环。
 *   引擎在解析闭包时同步做环检测，命中环就把环上技能排除并如实报告，
 *   绝不静默卡死。
 *
 * - **工具需求校验**：每门技能声明它执行时要用哪些宿主工具。
 *   引擎把全部需求汇总，与实际可用的工具面求交；缺失的工具**显式报告**，
 *   绝不假装技能可用。
 *
 * ## 装配产物
 *
 * [assemble] 返回 [AssembledSkills]：
 * - `skills`：装配后的完整技能集（种子 + 传递依赖解析出来的），带依赖来源说明；
 * - `summaryLines`：供 UI / 工具展示的一行摘要（全部装配技能）；
 * - `bodies`：注入提示词的正文（按预算收口）；
 * - `missingDependencies`：依赖声明了但库中不存在的技能 id/名（如实报告）；
 * - `cycles`：被检测出的依赖环（环上技能已从装配中剔除）；
 * - `missingTools`：技能声明需要、但实际没有的工具名。
 */
object SkillEngine {

    /** 技能 id 或名称（依赖声明里两种都允许）。 */
    data class SkillRef(
        val id: String,
        val name: String,
    )

    /** 一个技能在装配结果里的来源说明。 */
    data class AssembledSkill(
        val skill: SeltranSkill,
        /** `direct` = 显式种子；否则是依赖来源技能名。 */
        val via: String,
    )

    data class AssembledSkills(
        val skills: List<SeltranSkill> = emptyList(),
        val summaryLines: List<String> = emptyList(),
        val bodies: List<String> = emptyList(),
        val missingDependencies: List<String> = emptyList(),
        val cycles: List<List<String>> = emptyList(),
        val missingTools: List<String> = emptyList(),
    )

    /** 解析依赖声明：先按 id 精确查，再按名字精确查；两种都查不到就加入 missingDependencies。 */
    private fun resolveDep(
        libById: Map<String, SeltranSkill>,
        libByName: Map<String, SeltranSkill>,
        dep: String,
    ): SeltranSkill? {
        val id = dep.trim()
        if (id.isEmpty()) return null
        return libById[id] ?: libByName[id]
    }

    /** 对一组种子技能做传递闭包依赖解析，返回 (装配技能含来源, 缺失依赖, 依赖环)。 */
    private fun resolveClosure(
        seeds: List<SeltranSkill>,
        libById: Map<String, SeltranSkill>,
        libByName: Map<String, SeltranSkill>,
    ): Triple<List<AssembledSkill>, List<String>, List<List<String>>> {
        val resolved = LinkedHashMap<String, AssembledSkill>()
        // 当前 DFS 路径（只含「根 → 当前节点」的链，用于精确环检测）
        val path = mutableListOf<String>()
        val missing = LinkedHashSet<String>()
        val cycles = mutableListOf<List<String>>()

        fun visit(skill: SeltranSkill, via: String) {
            val key = skill.id
            // 已在当前路径中 = 成环。环 = 路径中 key 的位置到末尾，再闭合回 key。
            val idx = path.indexOf(key)
            if (idx >= 0) {
                cycles += path.subList(idx, path.size) + key
                return
            }
            // 已完整解析过（不在路径，说明依赖都已处理）→ 直接复用。
            if (resolved.containsKey(key)) return
            path.add(key)
            resolved[key] = AssembledSkill(skill, via)
            for (dep in skill.dependsOn) {
                val d = resolveDep(libById, libByName, dep)
                if (d == null) {
                    missing += dep
                    continue
                }
                visit(d, via = skill.name)
            }
            path.removeAt(path.size - 1)
        }

        for (s in seeds) visit(s, via = "direct")
        return Triple(resolved.values.toList(), missing.toList(), cycles.distinct())
    }

    /** 汇总装配后全部技能声明的工具需求，与实际可用的工具求交，返回缺失的工具名（去重、保序）。 */
    internal fun missingTools(
        assembled: List<SeltranSkill>,
        actualToolNames: Set<String>,
    ): List<String> {
        val required = assembled.flatMap { it.requiresTools }
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        return required.filter { it !in actualToolNames }
    }

    /**
     * 装配技能。
     *
     * @param context 上下文（读技能库）。
     * @param seedIdsOrNames 种子技能（id 或名称列表，可空）。
     * @param actualToolNames 实际可用的工具名集合（用于工具需求校验；空 = 不做校验）。
     * @param bodyBudget 注入正文的字符预算（超出截断收口）。
     */
    fun assemble(
        context: Context,
        seedIdsOrNames: List<String> = emptyList(),
        actualToolNames: Set<String> = emptySet(),
        bodyBudget: Int = 12000,
    ): AssembledSkills {
        val all = runCatching { SkillStore.load(context) }.getOrElse { emptyList() }
        if (all.isEmpty()) return AssembledSkills()
        val byId = all.associateBy { it.id }
        val byName = all.associateBy { it.name }
        val seeds = seedIdsOrNames.mapNotNull { key -> byId[key.trim()] ?: byName[key.trim()] }
            .ifEmpty { all.filter { it.enabled && it.prompt.isNotBlank() } }

        val (assembled, missingDeps, cycles) = resolveClosure(seeds, byId, byName)
        // 把环上技能从装配结果中剔除（环上的技能不能可靠地作为前置）
        val cycleIds = cycles.flatten().toSet()
        val usableAssembled = assembled.filter { it.skill.id !in cycleIds }
        val usableSkills = usableAssembled.map { it.skill }

        val missingToolList = missingTools(usableSkills, actualToolNames)

        // 正文按预算收口：超出预算的技能只进摘要不进正文
        val bodies = buildString {
            append("【Skills 工作规程】以下是已装配的技能规程，匹配当前任务时严格照做：\n")
            for (s in usableSkills) {
                val block = "\n## ${s.name}" + (if (s.description.isNotBlank()) " — ${s.description}" else "") + "\n" + s.prompt.trim() + "\n"
                if (length + block.length > bodyBudget) { append("\n（更多技能超出预算未注入正文）"); break }
                append(block)
            }
        }
        val bodyTexts = if (usableSkills.isEmpty()) emptyList() else listOf(bodies)

        val summaryLines = usableSkills.map {
            val via = usableAssembled.first { a -> a.skill.id == it.id }.via
            val depNote = if (via == "direct") "" else "（依赖 $via）"
            "- 「${it.name}」${it.description.ifBlank { "（无说明）" }.take(80)}$depNote"
        }

        return AssembledSkills(
            skills = usableSkills,
            summaryLines = summaryLines,
            bodies = bodyTexts,
            missingDependencies = missingDeps,
            cycles = cycles,
            missingTools = missingToolList,
        )
    }
}
