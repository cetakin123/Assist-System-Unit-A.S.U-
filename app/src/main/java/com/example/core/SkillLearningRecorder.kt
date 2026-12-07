package com.example.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RecordedUiStep(
    val actionType: String,
    val packageName: String,
    val targetLabel: String,
    val viewId: String = "",
    val textEntered: String = "",
    val direction: String = "",
    val x: Int = 0,
    val y: Int = 0,
    val screenContextHint: String = "",
    val isSensitive: Boolean = false,
    val isEditableTarget: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
) {
    fun toHumanDescription(): String = when (actionType) {
        "open_app" -> "Buka ${targetLabel.ifBlank { packageName }}"
        "tap_node" -> "Tap '${targetLabel.ifBlank { viewId }}'"
        "tap_xy" -> "Tap posisi ($x,$y)"
        "long_press" -> "Tahan '${targetLabel.ifBlank { "($x,$y)" }}'"
        "scroll" -> "Geser ke ${directionLabel(direction)}"
        "type_text" -> if (isSensitive) {
            "Isi kredensial di '${targetLabel.ifBlank { "kolom sandi" }}' (Vault)"
        } else {
            "Ketik '${textEntered.take(36)}' di '${targetLabel.ifBlank { "kolom teks" }}'"
        }
        else -> actionType
    }

    companion object {
        private fun directionLabel(dir: String): String = when (dir.lowercase()) {
            "down" -> "bawah"
            "up" -> "atas"
            "left" -> "kiri"
            "right" -> "kanan"
            else -> dir
        }
    }
}

data class SkillLearningState(
    val isRecording: Boolean = false,
    val isSaving: Boolean = false,
    val steps: List<RecordedUiStep> = emptyList(),
    val observedPackages: List<String> = emptyList(),
    val lastActionFeedback: String = "",
    val startedAtMs: Long = 0L,
    val lastSavedSkillName: String? = null
)

/**
 * Records genuine user interactions (app launches, taps, long-presses, swipes/scrolls,
 * and non-sensitive text inputs) observed via Android AccessibilityService while Mode Belajar is active,
 * then turns them into reusable Skills stored in Room.
 */
class SkillLearningRecorder {
    private val _state = MutableStateFlow(SkillLearningState())
    val state: StateFlow<SkillLearningState> = _state.asStateFlow()

    private var lastTextInputAtMs: Long = 0L
    private var lastEditableTapAtMs: Long = 0L

    @Synchronized
    fun startRecording(
        initialPackage: String = "",
        initialAppLabel: String = "",
        screenContextHint: String = ""
    ) {
        val now = System.currentTimeMillis()
        lastTextInputAtMs = 0L
        lastEditableTapAtMs = 0L
        val initialSteps = if (initialPackage.isNotBlank() && !isIgnoredSystemPackage(initialPackage)) {
            listOf(
                RecordedUiStep(
                    actionType = "open_app",
                    packageName = initialPackage,
                    targetLabel = initialAppLabel.ifBlank { initialPackage.substringAfterLast('.') },
                    screenContextHint = screenContextHint.take(96),
                    timestampMs = now
                )
            )
        } else {
            emptyList()
        }
        _state.value = SkillLearningState(
            isRecording = true,
            isSaving = false,
            steps = initialSteps,
            observedPackages = initialSteps.map { it.packageName }.distinct(),
            lastActionFeedback = if (initialSteps.isNotEmpty()) {
                "Membaca ${initialSteps.first().targetLabel}..."
            } else {
                "Siap merekam langkah di layar..."
            },
            startedAtMs = now,
            lastSavedSkillName = null
        )
    }

    @Synchronized
    fun recordAppSwitch(
        packageName: String,
        appLabel: String,
        screenContextHint: String = "",
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cur = _state.value
        if (!cur.isRecording) return
        val cleanPkg = packageName.trim()
        if (cleanPkg.isBlank() || isIgnoredSystemPackage(cleanPkg)) return

        val last = cur.steps.lastOrNull()
        if (last?.actionType == "open_app" && last.packageName == cleanPkg && nowMs - last.timestampMs < 2500L) {
            return
        }
        if (cur.observedPackages.lastOrNull() == cleanPkg && cur.steps.any { it.packageName == cleanPkg }) {
            return
        }

        val resolvedLabel = appLabel.trim().ifBlank { cleanPkg.substringAfterLast('.') }
        val step = RecordedUiStep(
            actionType = "open_app",
            packageName = cleanPkg,
            targetLabel = resolvedLabel.take(60),
            screenContextHint = screenContextHint.take(96),
            timestampMs = nowMs
        )
        appendStep(step, "Buka $resolvedLabel")
    }

    @Synchronized
    fun recordTap(
        packageName: String,
        label: String,
        viewId: String,
        x: Int,
        y: Int,
        isLongPress: Boolean = false,
        screenContextHint: String = "",
        isEditableTarget: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cur = _state.value
        if (!cur.isRecording) return
        val cleanPkg = packageName.trim()
        if (cleanPkg.isBlank() || isIgnoredSystemPackage(cleanPkg)) return

        val cleanLabel = label.trim().take(72)
        val cleanViewId = viewId.trim().take(64)
        if (isEditableTarget) {
            lastEditableTapAtMs = nowMs
        }

        val actionType = when {
            isLongPress -> "long_press"
            cleanLabel.isNotBlank() || cleanViewId.isNotBlank() -> "tap_node"
            else -> "tap_xy"
        }

        val last = cur.steps.lastOrNull()
        if (last != null &&
            last.actionType == actionType &&
            last.packageName == cleanPkg &&
            (nowMs - last.timestampMs) < 650L
        ) {
            val sameLabel = cleanLabel.isNotBlank() && last.targetLabel == cleanLabel
            val sameId = cleanViewId.isNotBlank() && last.viewId == cleanViewId
            val nearCoords = x > 0 && y > 0 && last.x > 0 && last.y > 0 &&
                kotlin.math.abs(last.x - x) <= 42 && kotlin.math.abs(last.y - y) <= 42
            if (sameLabel || sameId || nearCoords) {
                return
            }
        }

        val step = RecordedUiStep(
            actionType = actionType,
            packageName = cleanPkg,
            targetLabel = cleanLabel,
            viewId = cleanViewId,
            x = x,
            y = y,
            screenContextHint = screenContextHint.take(96),
            isEditableTarget = isEditableTarget,
            timestampMs = nowMs
        )
        val feedback = when (actionType) {
            "long_press" -> "Tahan: ${cleanLabel.ifBlank { cleanViewId.ifBlank { "($x,$y)" } }}"
            "tap_node" -> "Tap: ${cleanLabel.ifBlank { cleanViewId }}"
            else -> "Tap: ($x,$y)"
        }
        appendStep(step, feedback.take(40))
    }

    @Synchronized
    fun recordScroll(
        packageName: String,
        direction: String,
        screenContextHint: String = "",
        deltaPx: Int = 240,
        itemDelta: Int = 0,
        minScrollDeltaPx: Int = 48,
        isEditableSource: Boolean = false,
        isImeVisible: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cur = _state.value
        if (!cur.isRecording) return
        val cleanPkg = packageName.trim()
        if (cleanPkg.isBlank() || isIgnoredSystemPackage(cleanPkg)) return
        if (isEditableSource) return

        val absDeltaPx = kotlin.math.abs(deltaPx)
        val absItemDelta = kotlin.math.abs(itemDelta)
        val minThreshold = minScrollDeltaPx.coerceAtLeast(24)

        // Ignore empty / sub-threshold micro-jitter scroll events
        if (absDeltaPx == 0 && absItemDelta == 0) return
        if (absItemDelta == 0 && absDeltaPx < minThreshold) return

        // Suppress automatic scroll-into-view / keyboard resize scrolls right after tapping an input box or while typing
        val msSinceEditableTap = if (lastEditableTapAtMs > 0L) nowMs - lastEditableTapAtMs else Long.MAX_VALUE
        if (msSinceEditableTap in 0L..1099L && (isImeVisible || absDeltaPx < minThreshold * 5)) {
            return
        }
        val msSinceTextInput = if (lastTextInputAtMs > 0L) nowMs - lastTextInputAtMs else Long.MAX_VALUE
        val typingSuppressWindow = if (isImeVisible) 1600L else 900L
        if (msSinceTextInput in 0L until typingSuppressWindow) {
            // While keyboard is active/typing, ignore modest auto-scroll adjustments; allow only large manual swipes
            if (absDeltaPx < minThreshold * 3) {
                return
            }
        }
        if (isImeVisible && absItemDelta == 0 && absDeltaPx < minThreshold * 2) {
            return
        }

        val normDir = when (direction.trim().lowercase()) {
            "up", "atas" -> "up"
            "left", "kiri" -> "left"
            "right", "kanan" -> "right"
            else -> "down"
        }

        val last = cur.steps.lastOrNull()
        // Suppress quick overscroll / fling bounce-back in the opposite direction
        if (last != null &&
            last.actionType == "scroll" &&
            last.packageName == cleanPkg &&
            isOppositeDirection(last.direction, normDir) &&
            (nowMs - last.timestampMs) <= 450L &&
            absDeltaPx < minThreshold * 2
        ) {
            return
        }

        // Coalesce continuous scroll/swipe bursts (including fling deceleration) in the same direction within 1.8s
        if (last != null &&
            last.actionType == "scroll" &&
            last.packageName == cleanPkg &&
            last.direction == normDir &&
            (nowMs - last.timestampMs) <= 1800L
        ) {
            val updated = cur.steps.dropLast(1) + last.copy(timestampMs = nowMs)
            _state.value = cur.copy(
                steps = updated,
                lastActionFeedback = "Geser: ${directionIndo(normDir)}"
            )
            return
        }

        val step = RecordedUiStep(
            actionType = "scroll",
            packageName = cleanPkg,
            targetLabel = normDir,
            direction = normDir,
            screenContextHint = screenContextHint.take(96),
            timestampMs = nowMs
        )
        appendStep(step, "Geser: ${directionIndo(normDir)}")
    }

    @Synchronized
    fun recordTextInput(
        packageName: String,
        targetLabel: String,
        viewId: String,
        enteredText: String,
        isSensitiveField: Boolean,
        screenContextHint: String = "",
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cur = _state.value
        if (!cur.isRecording) return
        val cleanPkg = packageName.trim()
        if (cleanPkg.isBlank() || isIgnoredSystemPackage(cleanPkg)) return

        lastTextInputAtMs = nowMs
        val sensitive = isSensitiveField || AgentBrain.containsPotentialSecretLeak(enteredText)
        val cleanText = if (sensitive) "" else enteredText.trim().take(120)
        if (!sensitive && cleanText.isBlank()) return

        val cleanTarget = targetLabel.trim().take(64)
        val cleanViewId = viewId.trim().take(64)
        val last = cur.steps.lastOrNull()

        // Merge typing keystroke updates on the same field within 4.5 seconds
        if (last != null &&
            last.actionType == "type_text" &&
            last.packageName == cleanPkg &&
            isSameField(last.viewId, last.targetLabel, cleanViewId, cleanTarget) &&
            (nowMs - last.timestampMs) <= 4500L
        ) {
            val merged = last.copy(
                textEntered = cleanText,
                isSensitive = last.isSensitive || sensitive,
                timestampMs = nowMs
            )
            _state.value = cur.copy(
                steps = cur.steps.dropLast(1) + merged,
                lastActionFeedback = if (merged.isSensitive) {
                    "Input sandi (Vault)"
                } else {
                    "Ketik: ${cleanText.take(22)}"
                }
            )
            return
        }

        // Absorb redundant pre-typing focus tap on the exact same editable field into this type_text step
        val replacePrecedingFocusTap = last != null &&
            last.actionType == "tap_node" &&
            last.packageName == cleanPkg &&
            (nowMs - last.timestampMs) <= 4000L &&
            (last.isEditableTarget ||
                (cleanViewId.isNotBlank() && last.viewId == cleanViewId))

        val step = RecordedUiStep(
            actionType = "type_text",
            packageName = cleanPkg,
            targetLabel = cleanTarget,
            viewId = cleanViewId,
            textEntered = cleanText,
            screenContextHint = screenContextHint.take(96),
            isSensitive = sensitive,
            isEditableTarget = true,
            timestampMs = nowMs
        )
        val feedback = if (sensitive) "Input sandi (aman)" else "Ketik: ${cleanText.take(22)}"
        if (replacePrecedingFocusTap) {
            val updatedSteps = (cur.steps.dropLast(1) + step).takeLast(40)
            _state.value = cur.copy(
                steps = updatedSteps,
                lastActionFeedback = feedback
            )
        } else {
            appendStep(step, feedback)
        }
    }

    @Synchronized
    fun markSaving(saving: Boolean) {
        _state.value = _state.value.copy(isSaving = saving)
    }

    @Synchronized
    fun stopAndTakeSteps(): List<RecordedUiStep> {
        val captured = _state.value.steps
        lastTextInputAtMs = 0L
        lastEditableTapAtMs = 0L
        _state.value = _state.value.copy(
            isRecording = false,
            isSaving = captured.isNotEmpty()
        )
        return captured
    }

    @Synchronized
    fun finishSaving(savedSkillName: String?) {
        _state.value = SkillLearningState(
            isRecording = false,
            isSaving = false,
            steps = emptyList(),
            observedPackages = emptyList(),
            lastActionFeedback = if (!savedSkillName.isNullOrBlank()) "Tersimpan: $savedSkillName" else "",
            lastSavedSkillName = savedSkillName
        )
    }

    @Synchronized
    fun cancelRecording() {
        lastTextInputAtMs = 0L
        lastEditableTapAtMs = 0L
        _state.value = SkillLearningState()
    }

    private fun appendStep(step: RecordedUiStep, feedback: String) {
        val cur = _state.value
        val updatedSteps = (cur.steps + step).takeLast(40)
        val updatedPkgs = (cur.observedPackages + step.packageName).distinct()
        _state.value = cur.copy(
            steps = updatedSteps,
            observedPackages = updatedPkgs,
            lastActionFeedback = feedback
        )
    }

    private fun isOppositeDirection(a: String, b: String): Boolean {
        return (a == "down" && b == "up") ||
            (a == "up" && b == "down") ||
            (a == "left" && b == "right") ||
            (a == "right" && b == "left")
    }

    private fun isSameField(
        prevId: String,
        prevLabel: String,
        curId: String,
        curLabel: String
    ): Boolean {
        if (prevId.isNotBlank() && curId.isNotBlank()) {
            return prevId == curId
        }
        return prevLabel == curLabel
    }

    private fun directionIndo(dir: String): String = when (dir) {
        "up" -> "atas"
        "left" -> "kiri"
        "right" -> "kanan"
        else -> "bawah"
    }

    companion object {
        private val ignoredPackages = setOf(
            "com.android.systemui",
            "com.google.android.inputmethod.latin",
            "com.samsung.android.honeyboard",
            "com.touchtype.swiftkey",
            "com.emoji.keyboard.touchpal",
            "com.andee.agent",
            "com.example"
        )

        fun isIgnoredSystemPackage(pkg: String): Boolean {
            val lower = pkg.trim().lowercase()
            if (lower in ignoredPackages) return true
            return lower.contains("inputmethod") || lower.endsWith(".keyboard")
        }

        fun toAgentToolCalls(steps: List<RecordedUiStep>): List<AgentToolCall> {
            return steps.mapNotNull { step ->
                when (step.actionType) {
                    "open_app" -> AgentToolCall(
                        toolName = "open_app",
                        arguments = mapOf("app_name" to step.targetLabel.ifBlank { step.packageName })
                    )
                    "tap_node" -> {
                        val query = step.targetLabel.ifBlank { step.viewId }
                        if (query.isNotBlank()) {
                            AgentToolCall("tap_node", mapOf("query" to query))
                        } else if (step.x > 0 && step.y > 0) {
                            AgentToolCall("tap_xy", mapOf("x" to step.x.toString(), "y" to step.y.toString()))
                        } else null
                    }
                    "tap_xy" -> if (step.x > 0 && step.y > 0) {
                        AgentToolCall("tap_xy", mapOf("x" to step.x.toString(), "y" to step.y.toString()))
                    } else null
                    "long_press" -> {
                        val args = buildMap {
                            val q = step.targetLabel.ifBlank { step.viewId }
                            if (q.isNotBlank()) put("query", q)
                            if (step.x > 0 && step.y > 0) {
                                put("x", step.x.toString())
                                put("y", step.y.toString())
                            }
                        }
                        if (args.isNotEmpty()) AgentToolCall("long_press", args) else null
                    }
                    "scroll" -> AgentToolCall(
                        toolName = "scroll",
                        arguments = mapOf("direction" to step.direction.ifBlank { "down" })
                    )
                    "type_text" -> if (step.isSensitive) {
                        AgentToolCall(
                            toolName = "ask_user_confirmation",
                            arguments = mapOf(
                                "title" to "Isi Kredensial Sensitif",
                                "message" to "Langkah ini memerlukan pengisian sandi/PIN (${step.targetLabel.ifBlank { "kolom sandi" }}). Gunakan Vault atau isi manual lalu lanjutkan."
                            )
                        )
                    } else {
                        val args = buildMap {
                            put("text", step.textEntered)
                            val tgt = step.targetLabel.ifBlank { step.viewId }
                            if (tgt.isNotBlank()) put("target", tgt)
                        }
                        AgentToolCall("type_text", args)
                    }
                    else -> null
                }
            }
        }

        fun buildFallbackSkillCandidate(steps: List<RecordedUiStep>): LearnedSkillCandidate {
            val calls = toAgentToolCalls(steps)
            val appNames = steps.filter { it.actionType == "open_app" }
                .mapNotNull { it.targetLabel.takeIf { l -> l.isNotBlank() } }
                .distinct()
            val primaryPkg = steps.lastOrNull { it.packageName.isNotBlank() }?.packageName.orEmpty()
            val primaryApp = appNames.lastOrNull() ?: primaryPkg.substringAfterLast('.').ifBlank { "Layar" }
            val actionLabels = steps.filter { it.actionType != "open_app" }
                .map { it.toHumanDescription() }
            val generatedName = if (actionLabels.isNotEmpty()) {
                "Alur $primaryApp: ${actionLabels.first().take(34)}".take(80)
            } else {
                "Buka $primaryApp".take(80)
            }
            val trigger = "lakukan alur $primaryApp ${actionLabels.take(2).joinToString(" ")}".trim().take(140)
            val summary = steps.mapIndexed { idx, s -> "${idx + 1}. ${s.toHumanDescription()}" }
                .joinToString(" -> ")
                .take(800)
            val deterministic = AgentBrain.buildDeterministicSkillCandidate(
                userGoal = trigger.ifBlank { generatedName },
                calls = calls,
                targetPackage = primaryPkg
            )
            return deterministic.copy(
                name = generatedName,
                triggerPhrase = trigger.ifBlank { generatedName },
                targetPackage = primaryPkg.take(96),
                stepsSummary = summary.ifBlank { deterministic.stepsSummary }
            )
        }
    }
}
