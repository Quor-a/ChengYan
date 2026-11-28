package com.chengyan.app.ui.components

/**
 * 行内公式渲染：LaTeX 子集 → Unicode 数学排版。
 *
 * ## 为什么行内不做 WebView
 * 一条消息里可能有十几个行内公式，每个塞一个 WebView 会让列表滚动直接卡死
 * （WebView 实例初始化 50~150ms/个）。行内用 Unicode 直接进 [AnnotatedString]：
 * 零额外 View、零网络、永不换行。
 *
 * 块级公式 `$$ … $$` 走 KaTeX（见 `MathView`），那里能承受 WebView 代价且需要真正的分式/矩阵排版。
 *
 * 支持：希腊字母、常用运算符、`^`/`_`（含 `^{}`/`_{}` 分组）、`\frac`、`\sqrt`、
 * `\hat`/`\bar`/`\vec`、`\text`、`\left`/`\right`（忽略）、`\,`/`\;`/`\quad`（空格）。
 */
object MathUnicode {

    private val SYMBOLS = mapOf(
        // 希腊
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε",
        "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η", "theta" to "θ", "vartheta" to "ϑ",
        "iota" to "ι", "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν",
        "xi" to "ξ", "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ",
        "upsilon" to "υ", "phi" to "φ", "varphi" to "ϕ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ",
        "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        // 大算符
        "sum" to "∑", "prod" to "∏", "coprod" to "∐", "int" to "∫", "iint" to "∬",
        "iiint" to "∭", "oint" to "∮", "bigcup" to "⋃", "bigcap" to "⋂",
        // 关系与运算
        "pm" to "±", "mp" to "∓", "times" to "×", "div" to "÷", "cdot" to "·",
        "ast" to "∗", "star" to "⋆", "circ" to "∘", "bullet" to "•",
        "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥", "ne" to "≠", "neq" to "≠",
        "approx" to "≈", "equiv" to "≡", "sim" to "∼", "simeq" to "≃", "cong" to "≅",
        "propto" to "∝", "ll" to "≪", "gg" to "≫",
        // 箭头
        "to" to "→", "rightarrow" to "→", "leftarrow" to "←", "gets" to "←",
        "Rightarrow" to "⇒", "Leftarrow" to "⇐", "leftrightarrow" to "↔",
        "Leftrightarrow" to "⇔", "mapsto" to "↦", "uparrow" to "↑", "downarrow" to "↓",
        "implies" to "⟹", "iff" to "⟺",
        // 集合与逻辑
        "in" to "∈", "notin" to "∉", "ni" to "∋", "subset" to "⊂", "supset" to "⊃",
        "subseteq" to "⊆", "supseteq" to "⊇", "cup" to "∪", "cap" to "∩",
        "forall" to "∀", "exists" to "∃", "nexists" to "∄", "emptyset" to "∅",
        "varnothing" to "∅", "neg" to "¬", "land" to "∧", "lor" to "∨", "therefore" to "∴",
        "because" to "∵",
        // 其它
        "infty" to "∞", "partial" to "∂", "nabla" to "∇", "angle" to "∠",
        "perp" to "⊥", "parallel" to "∥", "degree" to "°", "prime" to "′",
        "dots" to "…", "ldots" to "…", "cdots" to "⋯", "vdots" to "⋮", "ddots" to "⋱",
        "ell" to "ℓ", "hbar" to "ℏ", "Re" to "ℜ", "Im" to "ℑ", "aleph" to "ℵ",
        "langle" to "⟨", "rangle" to "⟩", "lceil" to "⌈", "rceil" to "⌉",
        "lfloor" to "⌊", "rfloor" to "⌋", "setminus" to "∖", "oplus" to "⊕", "otimes" to "⊗",
        // 函数名（正体，但这里只求可读）
        "sin" to "sin", "cos" to "cos", "tan" to "tan", "log" to "log", "ln" to "ln",
        "exp" to "exp", "lim" to "lim", "max" to "max", "min" to "min", "det" to "det",
        "left" to "", "right" to "", "displaystyle" to "", "textstyle" to "",
        "limits" to "", "nolimits" to "",
    )

    private const val SUP = "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾ⁿⁱᵃᵇᶜᵈᵉᶠᵍʰʲᵏˡᵐᵒᵖʳˢᵗᵘᵛʷˣʸᶻᴬᴮᴰᴱᴳᴴᴵᴶᴷᴸᴹᴺᴼᴾᴿᵀᵁⱽᵂ"
    private const val SUB = "₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎ₙᵢⱼₐₑₒₓₕₖₗₘₚₛₜ"

    private fun toSup(s: String): String = buildString {
        s.forEach { c ->
            val idx = "0123456789+-=()niabcdefghijklmnoprstuvwxyz".indexOf(c)
            if (idx in 0 until SUP.length) append(SUP[idx]) else if (c == ' ') Unit else append(c)
        }
    }

    private fun toSub(s: String): String = buildString {
        s.forEach { c ->
            val idx = "0123456789+-=()nijaeohklmpstx".indexOf(c)
            if (idx in 0 until SUB.length) append(SUB[idx]) else if (c == ' ') Unit else append(c)
        }
    }

    /** 从 `start` 读一个「组」：`{...}`（可嵌套）或单个字符。返回 (内容, 下一个位置)。 */
    private fun readGroup(s: String, start: Int): Pair<String, Int> {
        if (start >= s.length) return "" to start
        if (s[start] != '{') return s[start].toString() to start + 1
        val sb = StringBuilder()
        var depth = 0
        var i = start
        while (i < s.length) {
            val ch = s[i]
            when {
                ch == '{' -> {
                    depth++
                    if (depth > 1) sb.append(ch)
                }
                ch == '}' -> {
                    depth--
                    if (depth == 0) return sb.toString() to i + 1
                    sb.append(ch)
                }
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString() to s.length
    }

    /** 行内公式渲染（不含首尾 `$`）。 */
    fun inline(tex: String): String {
        val s = tex.trim()
        if (s.isEmpty()) return ""
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                // \命令
                c == '\\' -> {
                    val cs = i + 1
                    var j = cs
                    while (j < s.length && s[j].isLetter()) j++
                    if (j == cs) {
                        // 非字母命令：\, \; \! \  \quad 已在字母分支；这里处理单个符号/空格
                        when (val sym = s.getOrNull(cs)) {
                            ',', ';', ':', ' ' -> out.append(' ')
                            '!' -> Unit
                            '\\' -> out.append('\n')
                            '$' -> out.append('$')
                            '{' -> out.append('{')
                            '}' -> out.append('}')
                            '%' -> out.append('%')
                            '&' -> out.append(' ')
                            null -> Unit
                            else -> out.append(sym)
                        }
                        i = cs + 1
                        continue
                    }
                    val name = s.substring(cs, j)
                    when (name) {
                        "frac", "dfrac", "tfrac" -> {
                            val (a, p1) = readGroup(s, j)
                            val (b, p2) = readGroup(s, p1)
                            out.append('(').append(inline(a)).append(")/(").append(inline(b)).append(')')
                            i = p2
                        }
                        "sqrt" -> {
                            val (a, p1) = readGroup(s, j)
                            out.append('√').append('(').append(inline(a)).append(')')
                            i = p1
                        }
                        "text", "mathrm", "textrm", "operatorname", "mathbf", "mathit" -> {
                            val (a, p1) = readGroup(s, j)
                            out.append(a)
                            i = p1
                        }
                        "hat", "widehat" -> {
                            val (a, p1) = readGroup(s, j)
                            out.append(inline(a)).append('\u0302')
                            i = p1
                        }
                        "bar", "overline" -> {
                            val (a, p1) = readGroup(s, j)
                            out.append(inline(a)).append('\u0304')
                            i = p1
                        }
                        "vec" -> {
                            val (a, p1) = readGroup(s, j)
                            out.append(inline(a)).append('\u20D7')
                            i = p1
                        }
                        "quad" -> { out.append("  "); i = j }
                        "qquad" -> { out.append("    "); i = j }
                        else -> {
                            out.append(SYMBOLS[name] ?: name)
                            i = j
                            // 命令后可能紧跟 ^{} / _{}
                            continue
                        }
                    }
                }
                // 上标
                c == '^' -> {
                    val (a, next) = readGroup(s, i + 1)
                    out.append(toSup(inline(a)))
                    i = next
                }
                // 下标
                c == '_' -> {
                    val (a, next) = readGroup(s, i + 1)
                    out.append(toSub(inline(a)))
                    i = next
                }
                // 分组符号本身不显示
                c == '{' || c == '}' -> i++
                c == '&' -> { out.append(' '); i++ }
                // ~ 是不换行空格
                c == '~' -> { out.append('\u00A0'); i++ }
                else -> {
                    out.append(c); i++
                }
            }
        }
        return out.toString().replace(Regex(" +"), " ").trim()
    }

    /**
     * 块级公式的**纯文本兜底**（KaTeX 加载失败时用）。
     * 把 `\begin{pmatrix}`/`\begin{cases}` 等环境压平，至少让人看得懂结构。
     */
    fun blockFallback(tex: String): String {
        var t = tex
        t = Regex("\\\\begin\\{(pmatrix|bmatrix|matrix|vmatrix)\\}").replace(t, " [ ")
        t = Regex("\\\\end\\{(pmatrix|bmatrix|matrix|vmatrix)\\}").replace(t, " ] ")
        t = Regex("\\\\begin\\{cases\\}").replace(t, " { ")
        t = Regex("\\\\end\\{cases\\}").replace(t, " } ")
        t = t.replace("\\\\", "  ⏎  ").replace("&", "  ")
        return inline(t)
    }
}
