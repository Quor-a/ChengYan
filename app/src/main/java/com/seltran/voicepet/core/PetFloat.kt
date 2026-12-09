package com.seltran.voicepet.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.random.Random

/**
 * 悬浮宠物的**物理活动内核**。
 *
 * 从旧版 `.addPet()` 的物理段（原 919–984 / 1036–1067 / 1145–1166）
 * 移植，但重写成纯状态机：不碰 View、不碰 WindowManager、不碰 SharedPreferences。
 * 原来那三段与 AI 层零交叉，只是被塞在 600 行的挂窗函数里；抽出来之后，
 * Service 只负责「读一次状态 → 移动窗口」，逻辑可以单独推理、也能直接测。
 *
 * 同时修掉源实现里几个明显毛病（都是实测出来的，不是猜的）：
 *  - 落地后姿态永久停在 `walk`，宠物一辈子在走 → 现在落地回 `baseAction`。
 *  - 每个 tick（40ms，25 次/秒）都写 SharedPreferences → 改成 [consumeSettled] 一次性上报。
 *  - 屏幕尺寸只在挂窗时快照一次，旋转后边界全错 → 现在每次 tick 现读。
 *  - `modeProfiles.baseAction` 从没被用过，大肥鱼的 `pinnedStill` / `freeIdle` 白送 → 现在用上。
 *  - `WRAP_CONTENT` 下气泡一出现窗口就变高，`floor = screenH - view.height` 把宠物顶上去了
 *    → 地面按**宠物本体**高度算，气泡不参与。
 */
class PetFloat(
    private val screenWidth: () -> Int,
    private val screenHeight: () -> Int,
    /** 宠物本体尺寸（不含气泡），窗口再高也不影响落地高度。 */
    private val bodyWidth: () -> Int,
    private val bodyHeight: () -> Int,
    /** 当前模式的静止动作名，来自宠物包 modeProfiles[mode].baseAction。 */
    private val baseAction: () -> String = { "stand" },
    /**
     * 底部预留（像素）：给宠物下方的状态胶囊留位置。
     * 不留的话宠物贴着屏幕最底边，"在听…/思考中"整条都被裁在屏幕外，等于没有反馈。
     */
    private val bubbleReserve: () -> Int = { 0 },
) {

    companion object {
        const val MODE_PHYSICS = "physics"     // 受重力，站在桌面底部走动
        const val MODE_FREEROAM = "freeroam"   // 屏幕内自由漂浮游走
        const val MODE_PINNED = "pinned"       // 固定位置，不自己动

        /** 重力加速度（px/s²）。手机上 2000 左右手感接近「有点重但不会砸下来」。 */
        private const val GRAVITY = 2000f
        /** 竖直速度上限，避免低端机上一帧掉出屏幕。 */
        private const val MAX_FALL = 2600f
        /** 空气阻力系数（1/s）：vx *= exp(-k·dt)。 */
        private const val AIR_DRAG = 1.6f
        /** 落地时水平速度保留比例。 */
        private const val GROUND_FRICTION = 0.55f
        /** 撞墙反弹保留比例。 */
        private const val WALL_BOUNCE = 0.5f
        /** 自己散步的速度（px/s）。 */
        private const val WALK_SPEED = 55f
        /** 抛出判定：抬手速度超过这个值才算「扔」，否则只是松手。 */
        private const val THROW_MIN_SPEED = 260f
        /** 浮空时每帧给的一点点下沉，让它像有浮力而不是纯自由落体。 */
        private const val FLOAT_SINK = 40f
    }

    // ── 位置与速度（px, px/s）──
    var x: Float = 0f
        private set
    var y: Float = 0f
        private set
    var vx: Float = 0f
        private set
    var vy: Float = 0f
        private set

    /** 当前姿态（喂给 petPoseAnimationCandidates）。 */
    var pose: String = "stand"
        private set
    var facingRight: Boolean = true
        private set

    var mode: String = MODE_PHYSICS
        private set
    var isDragging: Boolean = false
        private set

    /** 一次 tick 里位置变过没有——没变就不用调 updateViewLayout。 */
    private var moved = false
    /** 自上次上报以来是否发生过「该落盘」的事件（落地 / 停下 / 松手）。 */
    private var settled = false

    private var wanderUntil = 0L        // 这轮散步的结束时间
    private var nextWanderAt = 0L       // 下一次决定散步的时间
    private var roamTarget: Pair<Float, Float>? = null
    private var roamDwell = 0f

    private val rnd = Random(System.currentTimeMillis())

    /** 是否已经落在桌面（物理模式的底部 / 浮空模式的静止点）。 */
    private fun floorY(): Float =
        (screenHeight() - bodyHeight() - bubbleReserve()).toFloat()

    private fun maxX(): Float = (screenWidth() - bodyWidth()).coerceAtLeast(0).toFloat()

    // ── 外部驱动 ──

    fun spawnAt(px: Float, py: Float) {
        x = px.coerceIn(0f, maxX())
        y = py.coerceIn(0f, floorY().coerceAtLeast(0f))
        vx = 0f; vy = 0f
        pose = baseAction()
        settled = true
    }

    fun startDrag(px: Float, py: Float) {
        isDragging = true
        vx = 0f; vy = 0f
        pose = "dragged"
        moveTo(px, py)
    }

    fun dragTo(px: Float, py: Float) {
        if (!isDragging) return
        moveTo(px, py)
    }

    /**
     * 松手。传入抬手时的瞬时速度（px/s，由调用方按最近几次 MOVE 采样算）。
     * 慢速松手 = 放下；快速甩动 = 抛出，带惯性。
     */
    fun release(pushVx: Float, pushVy: Float) {
        if (!isDragging) return
        isDragging = false
        val speed = hypot(pushVx, pushVy)
        if (speed >= THROW_MIN_SPEED) {
            // 抛出限个速，别让一次猛甩把宠物甩到屏幕外再弹回来
            vx = pushVx.coerceIn(-2200f, 2200f)
            vy = pushVy.coerceIn(-2600f, 1400f)
            pose = "thrown"
        } else {
            vx = 0f; vy = 0f
            pose = baseAction()
            settled = true
        }
    }

    /** 修正边界（改分辨率 / 换模式后调用）。 */
    fun clamp() {
        x = x.coerceIn(0f, maxX())
        val fy = floorY().coerceAtLeast(0f)
        y = y.coerceIn(0f, fy)
        if (y >= fy && vy > 0) vy = 0f
    }

    fun setMode(m: String) {
        mode = m
        roamTarget = null
        roamDwell = 0f
        if (m == MODE_PINNED) {
            vx = 0f; vy = 0f
            y = floorY().coerceAtLeast(0f)
            pose = baseAction()
            settled = true
        }
    }

    /** 取走「该落盘」标记：为 true 时调用方持久化一次坐标。 */
    fun consumeSettled(): Boolean {
        val s = settled
        settled = false
        return s
    }

    fun consumeMoved(): Boolean {
        val m = moved
        moved = false
        return m
    }

    private fun moveTo(px: Float, py: Float) {
        val nx = px.coerceIn(0f, maxX())
        val ny = py.coerceIn(0f, floorY().coerceAtLeast(0f))
        if (nx != x || ny != y) {
            x = nx; y = ny
            moved = true
        }
    }

    // ── 推进 ──

    /**
     * 前进一帧。dtMs 是真实帧间隔（不要假设固定 40ms —— 掉帧时物理会变速）。
     * 返回 true 表示位置变了，调用方需要 updateViewLayout。
     */
    fun tick(nowMs: Long, dtMs: Long): Boolean {
        moved = false
        if (isDragging) { settleIfOnFloor(); return false }

        val dt = (dtMs.coerceIn(1L, 80L)) / 1000f
        when (mode) {
            MODE_PINNED -> {
                // 固定模式：只被拖动，不自己动。仍需夹边界——转屏后旧坐标可能已经在屏幕外
                val nx = x.coerceIn(0f, maxX())
                val ny = y.coerceIn(0f, floorY().coerceAtLeast(0f))
                if (nx != x || ny != y) { x = nx; y = ny; moved = true }
            }
            MODE_FREEROAM -> tickFreeRoam(nowMs, dt)
            else -> tickPhysics(nowMs, dt)
        }

        settleIfOnFloor()
        return moved
    }

    /** 物理模式：重力 + 落地 + 地面走动。 */
    private fun tickPhysics(nowMs: Long, dt: Float) {
        val floor = floorY().coerceAtLeast(0f)
        val air = exp(-AIR_DRAG * dt)

        if (y < floor || vy != 0f) {
            // 空中：重力加速（浮空模式给一点下沉而不是纯自由落体，手感更轻）
            vy = (vy + GRAVITY * dt).coerceAtMost(MAX_FALL)
            vx *= air
            val ny = y + vy * dt
            var nx = x + vx * dt
            if (nx < 0f) { nx = 0f; vx = -vx * WALL_BOUNCE }
            if (nx > maxX()) { nx = maxX(); vx = -vx * WALL_BOUNCE }
            if (ny >= floor) {
                // 落地：竖直速度清零，水平按摩擦衰减
                y = floor
                vy = 0f
                vx *= GROUND_FRICTION
                if (abs(vx) < 12f) vx = 0f
                pose = if (abs(vx) > 40f) "walk" else baseAction()
                if (abs(vx) <= 40f) settled = true
                facingRight = vx >= 0f
            } else {
                y = ny
                pose = if (vy > 0f) "fall" else "thrown"
            }
            x = nx
            moved = true
            return
        }

        // 地面上：惯性滑行 + 自己散步
        if (abs(vx) > 4f) {
            vx *= air
            var nx = x + vx * dt
            if (nx < 0f) { nx = 0f; vx = -vx * WALL_BOUNCE }
            if (nx > maxX()) { nx = maxX(); vx = -vx * WALL_BOUNCE }
            x = nx
            facingRight = vx >= 0f
            pose = if (abs(vx) > 40f) "walk" else baseAction()
            moved = true
            if (abs(vx) <= 4f) {
                vx = 0f
                pose = baseAction()
                settled = true
            }
            return
        }

        vx = 0f
        // 站着发呆：32% 概率过一会儿自己走一段，避免像个贴纸
        if (nowMs >= nextWanderAt) {
            if (rnd.nextFloat() < 0.32f) {
                facingRight = if (x <= 0f) true else if (x >= maxX()) false else rnd.nextBoolean()
                vx = if (facingRight) WALK_SPEED else -WALK_SPEED
                pose = "walk"
                wanderUntil = nowMs + rnd.nextLong(900, 2600)
            }
            nextWanderAt = nowMs + rnd.nextLong(2600, 7000)
        }
        if (nowMs < wanderUntil && vx == 0f) {
            vx = if (facingRight) WALK_SPEED else -WALK_SPEED
            pose = "walk"
        }
        if (pose != "walk") pose = baseAction()
    }

    /** 自由漂浮：在屏幕中部五个点之间慢慢游走，到点停一会儿。 */
    private fun tickFreeRoam(nowMs: Long, dt: Float) {
        val w = maxX()
        val h = (floorY() * 0.84f).coerceAtLeast(0f)

        if (roamDwell > 0f) {
            roamDwell -= dt
            pose = baseAction()
            if (roamDwell <= 0f) roamTarget = null
            return
        }
        val target = roamTarget ?: run {
            // 五点：左中 / 上中 / 右中 / 下中 / 中心，带一点随机，别每次都同一条路线
            val cx = w / 2f
            val cy = h / 2f
            val pts = listOf(
                cx * 0.6f to cy,
                cx to cy * 0.35f,
                w - cx * 0.6f to cy,
                cx to cy * 1.7f,
                cx to cy,
            )
            val p = pts[rnd.nextInt(pts.size)]
            // 每次落点带一点随机偏移，不要每次都走同一条路线
            val pt = (p.first + rnd.nextFloat() * 24f - 12f) to (p.second + rnd.nextFloat() * 24f - 12f)
            roamTarget = pt
            pt
        }

        val dx = target.first - x
        val dy = target.second - y
        val dist = hypot(dx, dy)
        if (dist <= 16f) {
            roamDwell = rnd.nextFloat() * 2.2f + 1.2f
            pose = baseAction()
            settled = true
            return
        }
        val speed = 90f * dt
        x = (x + dx / dist * speed).coerceIn(0f, w)
        y = (y + dy / dist * speed).coerceIn(0f, floorY().coerceAtLeast(0f))
        facingRight = dx >= 0f
        // 飘着用 walk 的帧，比原地站着更像"在飞"
        pose = "walk"
        moved = true
    }

    private fun settleIfOnFloor() {
        if (!isDragging && mode == MODE_PHYSICS && y >= floorY() - 0.5f && vy == 0f && abs(vx) < 4f) {
            pose = baseAction()
        }
    }
}
