package com.example.data

import kotlinx.coroutines.flow.Flow

data class VaultLabelInfo(
    val id: Long,
    val label: String,
    val accountHint: String,
    val usageCount: Int = 0,
    val lastUsedAt: Long? = null
)

data class RelevantMemorySelection(
    val memories: List<MemoryNoteEntity>,
    val keywordMatchedIds: List<Long>
)

class AndeeRepository(private val db: AndeeDatabase) {
    private val memoryDao = db.memoryNoteDao()
    private val vaultDao = db.vaultSecretDao()
    private val timelineDao = db.timelineEventDao()
    private val taskDao = db.scheduledTaskDao()
    private val skillDao = db.agentSkillDao()

    val memories: Flow<List<MemoryNoteEntity>> = memoryDao.observeAll()
    val vaultSecrets: Flow<List<VaultSecretEntity>> = vaultDao.observeAll()
    val timelineEvents: Flow<List<TimelineEventEntity>> = timelineDao.observeRecent()
    val scheduledTasks: Flow<List<ScheduledTaskEntity>> = taskDao.observeAll()
    val skills: Flow<List<AgentSkillEntity>> = skillDao.observeAll()

    suspend fun getAllMemoriesSnapshot(): List<MemoryNoteEntity> = memoryDao.getAll()
    suspend fun getAllSkillsSnapshot(): List<AgentSkillEntity> = skillDao.getAll()
    suspend fun getAllScheduledTasksSnapshot(): List<ScheduledTaskEntity> = taskDao.getAll()

    suspend fun reconcileMemoryFromCloud(
        title: String,
        content: String,
        category: String,
        isPinned: Boolean,
        usageCount: Int,
        updatedAtMs: Long
    ) {
        val cleanTitle = title.trim().take(96)
        if (cleanTitle.isBlank()) return
        val cleanContent = content.trim().take(600)
        val cleanCategory = category.trim().ifBlank { "Preferensi" }.take(36)
        val existing = memoryDao.findByTitleIgnoreCase(cleanTitle)
        if (existing != null) {
            if (updatedAtMs > existing.updatedAt ||
                existing.content != cleanContent ||
                existing.isPinned != isPinned
            ) {
                memoryDao.updateNote(
                    id = existing.id,
                    title = cleanTitle,
                    content = cleanContent,
                    category = cleanCategory,
                    isPinned = isPinned,
                    updatedAt = updatedAtMs.coerceAtLeast(existing.updatedAt),
                    usageCount = maxOf(existing.usageCount, usageCount)
                )
            }
        } else if (cleanContent.isNotBlank()) {
            val safeTs = updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
            memoryDao.insert(
                MemoryNoteEntity(
                    title = cleanTitle,
                    content = cleanContent,
                    category = cleanCategory,
                    isPinned = isPinned,
                    createdAt = safeTs,
                    updatedAt = safeTs,
                    usageCount = usageCount.coerceAtLeast(1)
                )
            )
        }
    }

    suspend fun reconcileSkillFromCloud(
        name: String,
        triggerPhrase: String,
        targetPackage: String,
        stepsSummary: String,
        toolSequenceJson: String,
        usageCount: Int,
        successCount: Int,
        isEnabled: Boolean,
        isAutoLearned: Boolean,
        updatedAtMs: Long
    ) {
        val cleanName = name.trim().take(80)
        if (cleanName.isBlank()) return
        val existing = skillDao.findByNameIgnoreCase(cleanName)
        if (existing != null) {
            if (updatedAtMs > existing.updatedAt) {
                skillDao.insert(
                    existing.copy(
                        triggerPhrase = triggerPhrase.trim().ifBlank { cleanName }.take(140),
                        targetPackage = targetPackage.trim().take(96),
                        stepsSummary = stepsSummary.trim().take(800),
                        toolSequenceJson = toolSequenceJson.ifBlank { "[]" },
                        usageCount = maxOf(existing.usageCount, usageCount),
                        successCount = maxOf(existing.successCount, successCount),
                        isEnabled = isEnabled,
                        isAutoLearned = isAutoLearned,
                        updatedAt = updatedAtMs
                    )
                )
            }
        } else if (stepsSummary.isNotBlank()) {
            val safeTs = updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
            skillDao.insert(
                AgentSkillEntity(
                    name = cleanName,
                    triggerPhrase = triggerPhrase.trim().ifBlank { cleanName }.take(140),
                    targetPackage = targetPackage.trim().take(96),
                    stepsSummary = stepsSummary.trim().take(800),
                    toolSequenceJson = toolSequenceJson.ifBlank { "[]" },
                    usageCount = usageCount.coerceAtLeast(0),
                    successCount = successCount.coerceAtLeast(0),
                    isEnabled = isEnabled,
                    isAutoLearned = isAutoLearned,
                    createdAt = safeTs,
                    updatedAt = safeTs
                )
            )
        }
    }

    suspend fun reconcileScheduledTaskFromCloud(
        title: String,
        instruction: String,
        intervalMinutes: Int,
        isEnabled: Boolean,
        lastRunAtMs: Long
    ) {
        val cleanTitle = title.trim().take(160)
        val cleanInstr = instruction.trim().take(2000)
        if (cleanTitle.isBlank() || cleanInstr.isBlank()) return
        val existing = taskDao.getAll().firstOrNull {
            it.title.trim().equals(cleanTitle, ignoreCase = true)
        }
        if (existing != null) {
            val latestRun = maxOf(existing.lastRunAt ?: 0L, lastRunAtMs)
            taskDao.insert(
                existing.copy(
                    instruction = cleanInstr,
                    intervalMinutes = intervalMinutes.coerceIn(1, 10080),
                    isEnabled = isEnabled,
                    lastRunAt = latestRun.takeIf { it > 0L }
                )
            )
        } else {
            taskDao.insert(
                ScheduledTaskEntity(
                    title = cleanTitle,
                    instruction = cleanInstr,
                    intervalMinutes = intervalMinutes.coerceIn(1, 10080),
                    isEnabled = isEnabled,
                    lastRunAt = lastRunAtMs.takeIf { it > 0L }
                )
            )
        }
    }

    suspend fun getRecentMemoriesForBrain(limit: Int = 12): List<MemoryNoteEntity> =
        memoryDao.getRecent(limit)

    suspend fun getRelevantMemoriesForBrain(
        userGoal: String,
        activePackage: String = "",
        limit: Int = 16
    ): RelevantMemorySelection {
        val all = memoryDao.getAll()
        return selectRelevantMemories(all, userGoal, limit, activePackage)
    }

    suspend fun recordMemoryUsage(ids: List<Long>) {
        if (ids.isEmpty()) return
        memoryDao.incrementUsageByIds(ids.distinct(), System.currentTimeMillis())
    }

    suspend fun searchMemory(query: String): List<MemoryNoteEntity> {
        val clean = query.trim()
        if (clean.isBlank()) return memoryDao.getRecent(10)

        val matchedMap = linkedMapOf<Long, MemoryNoteEntity>()
        memoryDao.search(clean).forEach { matchedMap[it.id] = it }

        val tokens = tokenizeQuery(clean)
        for (token in tokens.take(5)) {
            memoryDao.search(token).forEach { note ->
                matchedMap.putIfAbsent(note.id, note)
            }
        }

        val results = matchedMap.values.take(12)
        if (results.isNotEmpty()) {
            recordMemoryUsage(results.map { it.id })
        }
        return results
    }

    suspend fun saveMemory(
        title: String,
        content: String,
        category: String = "Catatan Agen",
        isPinned: Boolean = false
    ): Long = upsertLearnedMemory(
        title = title,
        content = content,
        category = category,
        isPinned = isPinned
    )

    suspend fun upsertLearnedMemory(
        title: String,
        content: String,
        category: String = "Preferensi",
        isPinned: Boolean = false
    ): Long {
        val cleanTitle = title.trim().ifBlank { "Catatan A.S.U" }.take(96)
        val cleanContent = content.trim().take(600)
        if (cleanContent.isBlank()) return -1L
        val cleanCategory = category.trim().ifBlank { "Preferensi" }.take(36)
        val now = System.currentTimeMillis()

        val existing = memoryDao.findByTitleIgnoreCase(cleanTitle)
        if (existing != null) {
            val mergedContent = mergeNoteContent(existing.content, cleanContent)
            val resolvedCategory = if (cleanCategory == "Catatan Agen" && existing.category.isNotBlank()) {
                existing.category
            } else {
                cleanCategory
            }
            memoryDao.updateNote(
                id = existing.id,
                title = cleanTitle,
                content = mergedContent,
                category = resolvedCategory,
                isPinned = existing.isPinned || isPinned,
                updatedAt = now,
                usageCount = existing.usageCount + 1
            )
            return existing.id
        }

        return memoryDao.insert(
            MemoryNoteEntity(
                title = cleanTitle,
                content = cleanContent,
                category = cleanCategory,
                isPinned = isPinned,
                createdAt = now,
                updatedAt = now,
                usageCount = 1
            )
        )
    }

    suspend fun replacePinnedReferenceMemory(
        title: String,
        content: String,
        category: String = "Referensi"
    ): Long {
        val cleanTitle = title.trim().ifBlank { "Referensi Sistem" }.take(96)
        val cleanContent = content.trim().take(600)
        if (cleanContent.isBlank()) return -1L
        val cleanCategory = category.trim().ifBlank { "Referensi" }.take(36)
        val now = System.currentTimeMillis()
        val existing = memoryDao.findByTitleIgnoreCase(cleanTitle)
        if (existing != null) {
            memoryDao.updateNote(
                id = existing.id,
                title = cleanTitle,
                content = cleanContent,
                category = cleanCategory,
                isPinned = true,
                updatedAt = now,
                usageCount = existing.usageCount + 1
            )
            return existing.id
        }
        return memoryDao.insert(
            MemoryNoteEntity(
                title = cleanTitle,
                content = cleanContent,
                category = cleanCategory,
                isPinned = true,
                createdAt = now,
                updatedAt = now,
                usageCount = 1
            )
        )
    }

    suspend fun updateMemory(
        id: Long,
        title: String,
        content: String,
        category: String
    ) {
        val cleanTitle = title.trim().ifBlank { "Catatan A.S.U" }.take(96)
        val cleanContent = content.trim().take(600)
        if (cleanContent.isBlank()) return
        val cleanCategory = category.trim().ifBlank { "Preferensi" }.take(36)
        memoryDao.updateNoteDetails(
            id = id,
            title = cleanTitle,
            content = cleanContent,
            category = cleanCategory,
            updatedAt = System.currentTimeMillis()
        )
    }

    suspend fun toggleMemoryPin(id: Long, pinned: Boolean) = memoryDao.setPinned(id, pinned)

    suspend fun deleteMemory(id: Long) = memoryDao.deleteById(id)

    suspend fun saveVaultSecret(label: String, accountHint: String, plaintextSecret: String): Long {
        val cleanLabel = label.trim()
        val cleanHint = accountHint.trim()
        val encrypted = VaultCrypto.encrypt(plaintextSecret)
        val existing = vaultDao.findByLabel(cleanLabel)
        return if (existing != null) {
            vaultDao.insert(
                existing.copy(
                    label = cleanLabel,
                    accountHint = cleanHint.ifBlank { existing.accountHint },
                    cipherBase64 = encrypted.cipherBase64,
                    ivBase64 = encrypted.ivBase64
                )
            )
        } else {
            vaultDao.insert(
                VaultSecretEntity(
                    label = cleanLabel,
                    accountHint = cleanHint,
                    cipherBase64 = encrypted.cipherBase64,
                    ivBase64 = encrypted.ivBase64
                )
            )
        }
    }

    /**
     * Returns ONLY labels, non-secret hints, and usage telemetry for the Brain prompt—never decrypted values.
     */
    suspend fun getVaultLabelsForBrain(): List<VaultLabelInfo> =
        vaultDao.getAll().map {
            VaultLabelInfo(
                id = it.id,
                label = it.label,
                accountHint = it.accountHint,
                usageCount = it.usageCount,
                lastUsedAt = it.lastUsedAt
            )
        }

    suspend fun getVaultLabelInfo(label: String, activePackage: String = ""): VaultLabelInfo? {
        val clean = label.trim()
        if (clean.isBlank()) return null
        val entity = vaultDao.findByLabel(clean)
            ?: findBestVaultMatch(vaultDao.getAll(), clean, activePackage)
            ?: return null
        return VaultLabelInfo(
            id = entity.id,
            label = entity.label,
            accountHint = entity.accountHint,
            usageCount = entity.usageCount,
            lastUsedAt = entity.lastUsedAt
        )
    }

    /**
     * Decrypts a secret ONLY at the moment of local fill_secret execution inside DeviceCommsController.
     */
    suspend fun resolveSecretValueForExecution(label: String, activePackage: String = ""): String? {
        val clean = label.trim()
        if (clean.isBlank()) return null
        val entity = vaultDao.findByLabel(clean)
            ?: findBestVaultMatch(vaultDao.getAll(), clean, activePackage)
            ?: return null
        return VaultCrypto.decrypt(entity.cipherBase64, entity.ivBase64)
    }

    suspend fun markVaultSecretUsed(label: String, activePackage: String = "") {
        val clean = label.trim()
        if (clean.isBlank()) return
        val entity = vaultDao.findByLabel(clean)
            ?: findBestVaultMatch(vaultDao.getAll(), clean, activePackage)
            ?: return
        vaultDao.markUsed(entity.id, System.currentTimeMillis())
    }

    suspend fun deleteVaultSecret(id: Long) = vaultDao.deleteById(id)

    suspend fun logTimeline(
        source: String,
        summary: String,
        detail: String,
        status: String = "OK"
    ) {
        timelineDao.insert(
            TimelineEventEntity(
                source = source,
                summary = summary,
                detail = detail,
                status = status
            )
        )
    }

    suspend fun clearTimeline() = timelineDao.clearAll()

    suspend fun addScheduledTask(title: String, instruction: String, intervalMinutes: Int = 30): Long =
        taskDao.insert(
            ScheduledTaskEntity(
                title = title,
                instruction = instruction,
                intervalMinutes = intervalMinutes
            )
        )

    suspend fun getEnabledScheduledTasks(): List<ScheduledTaskEntity> = taskDao.getEnabledTasks()

    suspend fun setScheduledTaskEnabled(id: Long, enabled: Boolean) =
        taskDao.setEnabled(id, enabled)

    suspend fun markTaskExecuted(id: Long) = taskDao.updateLastRun(id, System.currentTimeMillis())

    suspend fun deleteScheduledTask(id: Long) = taskDao.deleteById(id)

    suspend fun getRelevantSkillsForBrain(
        userGoal: String,
        activePackage: String = "",
        limit: Int = 6
    ): List<AgentSkillEntity> {
        val enabled = skillDao.getEnabledSkills()
        return selectRelevantSkills(enabled, userGoal, limit, activePackage)
    }

    suspend fun findSkillByNameOrId(nameOrId: String): AgentSkillEntity? {
        val clean = nameOrId.trim()
        if (clean.isBlank()) return null
        clean.toLongOrNull()?.let { id ->
            skillDao.findById(id)?.let { return it }
        }
        skillDao.findByNameIgnoreCase(clean)?.let { return it }
        val lower = clean.lowercase()
        return skillDao.getEnabledSkills().firstOrNull { skill ->
            skill.name.lowercase().contains(lower) || skill.triggerPhrase.lowercase().contains(lower)
        }
    }

    suspend fun upsertSkill(
        name: String,
        triggerPhrase: String,
        targetPackage: String = "",
        stepsSummary: String,
        toolSequenceJson: String = "[]",
        isAutoLearned: Boolean = false
    ): Long {
        val cleanName = name.trim().ifBlank { "Skill Otomatis" }.take(80)
        val cleanTrigger = triggerPhrase.trim().ifBlank { cleanName }.take(140)
        val cleanSteps = stepsSummary.trim().take(800)
        if (cleanSteps.isBlank()) return -1L
        val now = System.currentTimeMillis()
        val existing = skillDao.findByNameIgnoreCase(cleanName)
        if (existing != null) {
            skillDao.updateSkill(
                id = existing.id,
                name = existing.name,
                triggerPhrase = cleanTrigger,
                targetPackage = targetPackage.trim().ifBlank { existing.targetPackage }.take(96),
                stepsSummary = cleanSteps,
                toolSequenceJson = toolSequenceJson.ifBlank { existing.toolSequenceJson },
                updatedAt = now
            )
            return existing.id
        }
        return skillDao.insert(
            AgentSkillEntity(
                name = cleanName,
                triggerPhrase = cleanTrigger,
                targetPackage = targetPackage.trim().take(96),
                stepsSummary = cleanSteps,
                toolSequenceJson = toolSequenceJson.ifBlank { "[]" },
                isEnabled = true,
                isAutoLearned = isAutoLearned,
                createdAt = now,
                updatedAt = now
            )
        )
    }

    suspend fun updateSkill(
        id: Long,
        name: String,
        triggerPhrase: String,
        targetPackage: String,
        stepsSummary: String,
        toolSequenceJson: String? = null
    ): Boolean {
        val existing = skillDao.findById(id) ?: return false
        val cleanName = name.trim().ifBlank { existing.name }.take(80)
        val cleanTrigger = triggerPhrase.trim().ifBlank { cleanName }.take(140)
        val cleanSteps = stepsSummary.trim().ifBlank { existing.stepsSummary }.take(800)
        val cleanPkg = targetPackage.trim().take(96)
        skillDao.updateSkill(
            id = id,
            name = cleanName,
            triggerPhrase = cleanTrigger,
            targetPackage = cleanPkg,
            stepsSummary = cleanSteps,
            toolSequenceJson = toolSequenceJson?.ifBlank { "[]" } ?: existing.toolSequenceJson,
            updatedAt = System.currentTimeMillis()
        )
        return true
    }

    suspend fun setSkillEnabled(id: Long, enabled: Boolean) =
        skillDao.setEnabled(id, enabled, System.currentTimeMillis())

    suspend fun recordSkillExecution(id: Long, succeeded: Boolean) =
        skillDao.recordExecution(id, succeeded, System.currentTimeMillis())

    suspend fun deleteSkill(id: Long) = skillDao.deleteById(id)

    companion object {
        private val stopWords = setOf(
            "yang", "dan", "atau", "untuk", "dari", "dengan", "pada", "dalam", "bisa", "tolong",
            "bantu", "saya", "aku", "kamu", "anda", "kita", "mereka", "ini", "itu", "ada", "jadi",
            "kalau", "jika", "saat", "lagi", "mau", "ingin", "buat", "buka", "cari", "coba",
            "the", "and", "for", "with", "this", "that", "from", "please", "open", "help"
        )

        fun tokenizeQuery(text: String): List<String> {
            return text.lowercase()
                .split(Regex("[^a-z0-9_]+"))
                .map { it.trim() }
                .filter { it.length >= 3 && it !in stopWords }
                .distinct()
        }

        fun mergeNoteContent(existing: String, incoming: String): String {
            val cleanExisting = existing.trim()
            val cleanIncoming = incoming.trim()
            if (cleanExisting.isBlank()) return cleanIncoming.take(600)
            if (cleanIncoming.isBlank()) return cleanExisting.take(600)
            if (cleanExisting.contains(cleanIncoming, ignoreCase = true)) {
                return cleanExisting.take(600)
            }
            if (cleanIncoming.contains(cleanExisting, ignoreCase = true)) {
                return cleanIncoming.take(600)
            }
            val combined = "$cleanExisting | $cleanIncoming"
            return if (combined.length <= 600) {
                combined
            } else {
                val tailBudget = 320
                val headBudget = 600 - tailBudget - 5
                "${cleanExisting.takeLast(headBudget).trim()} | ${cleanIncoming.take(tailBudget)}"
            }
        }

        fun normalizeVaultKey(raw: String): String =
            raw.lowercase().replace(Regex("[^a-z0-9]"), "")

        fun findBestVaultMatch(
            secrets: List<VaultSecretEntity>,
            query: String,
            activePackage: String = ""
        ): VaultSecretEntity? {
            val cleanQuery = query.trim()
            if (cleanQuery.isBlank() || secrets.isEmpty()) return null

            secrets.firstOrNull { it.label.trim().equals(cleanQuery, ignoreCase = true) }?.let { return it }

            val normQuery = normalizeVaultKey(cleanQuery)
            if (normQuery.isNotBlank()) {
                secrets.firstOrNull { normalizeVaultKey(it.label) == normQuery }?.let { return it }
            }

            secrets.firstOrNull {
                it.accountHint.isNotBlank() && (
                    it.accountHint.trim().equals(cleanQuery, ignoreCase = true) ||
                        (normQuery.isNotBlank() && normalizeVaultKey(it.accountHint) == normQuery)
                    )
            }?.let { return it }

            val tokens = tokenizeQuery("$cleanQuery $activePackage")
            if (tokens.isEmpty() && normQuery.isBlank()) return null

            return secrets.map { entry ->
                val labelLower = entry.label.lowercase()
                val hintLower = entry.accountHint.lowercase()
                var score = 0
                if (normQuery.isNotBlank()) {
                    val normLabel = normalizeVaultKey(entry.label)
                    val normHint = normalizeVaultKey(entry.accountHint)
                    if (normLabel.contains(normQuery) || normQuery.contains(normLabel)) score += 60
                    if (normHint.isNotBlank() && (normHint.contains(normQuery) || normQuery.contains(normHint))) score += 35
                }
                for (token in tokens) {
                    if (labelLower.contains(token)) score += 25
                    else if (hintLower.contains(token)) score += 15
                }
                entry to score
            }.filter { it.second > 0 }
                .maxWithOrNull(compareBy<Pair<VaultSecretEntity, Int>> { it.second }.thenBy { it.first.usageCount })
                ?.first
        }

        fun selectRelevantMemories(
            allMemories: List<MemoryNoteEntity>,
            userGoal: String,
            limit: Int = 16,
            activePackage: String = ""
        ): RelevantMemorySelection {
            if (allMemories.isEmpty() || limit <= 0) {
                return RelevantMemorySelection(emptyList(), emptyList())
            }
            val goalTokens = tokenizeQuery(userGoal)
            val appTokens = tokenizeQuery(activePackage)
            val allTokens = (goalTokens + appTokens).distinct()
            val scored = allMemories.map { note ->
                val titleLower = note.title.lowercase()
                val contentLower = note.content.lowercase()
                val categoryLower = note.category.lowercase()
                var hits = 0
                for (token in allTokens) {
                    if (titleLower.contains(token)) hits += 2
                    else if (contentLower.contains(token) || categoryLower.contains(token)) hits += 1
                }
                val appBoost = if (activePackage.isNotBlank() &&
                    (titleLower.contains(activePackage.lowercase()) || contentLower.contains(activePackage.lowercase()))
                ) 2 else 0
                val totalHits = hits + appBoost
                val score = (if (note.isPinned) 100 else 0) +
                    (totalHits * 30) +
                    (note.usageCount.coerceAtMost(10) * 2)
                Triple(note, score, totalHits)
            }.sortedWith(
                compareByDescending<Triple<MemoryNoteEntity, Int, Int>> { it.second }
                    .thenByDescending { it.first.updatedAt }
                    .thenByDescending { it.first.createdAt }
            )

            val selected = scored.take(limit).map { it.first }
            val matchedIds = scored
                .take(limit)
                .filter { it.third > 0 }
                .map { it.first.id }
            return RelevantMemorySelection(
                memories = selected,
                keywordMatchedIds = matchedIds
            )
        }

        fun selectRelevantSkills(
            skills: List<AgentSkillEntity>,
            userGoal: String,
            limit: Int = 6,
            activePackage: String = ""
        ): List<AgentSkillEntity> {
            val enabled = skills.filter { it.isEnabled }
            if (enabled.isEmpty() || limit <= 0) return emptyList()
            val cleanPkg = activePackage.trim().lowercase()
            val tokens = tokenizeQuery("$userGoal $activePackage")
            return enabled.map { skill ->
                val haystack = "${skill.name} ${skill.triggerPhrase} ${skill.stepsSummary} ${skill.targetPackage}".lowercase()
                var hits = 0
                for (t in tokens) {
                    if (skill.name.lowercase().contains(t) || skill.triggerPhrase.lowercase().contains(t)) {
                        hits += 2
                    } else if (haystack.contains(t)) {
                        hits += 1
                    }
                }
                val skillPkg = skill.targetPackage.trim().lowercase()
                val packageMatchBonus = if (cleanPkg.isNotBlank() && skillPkg.isNotBlank() &&
                    (cleanPkg == skillPkg || cleanPkg.contains(skillPkg) || skillPkg.contains(cleanPkg))
                ) {
                    65
                } else {
                    0
                }
                val score = (hits * 35) + packageMatchBonus + (skill.successCount.coerceAtMost(10) * 3) + (if (!skill.isAutoLearned) 5 else 0)
                skill to score
            }.sortedWith(
                compareByDescending<Pair<AgentSkillEntity, Int>> { it.second }
                    .thenByDescending { it.first.updatedAt }
            ).take(limit).map { it.first }
        }
    }
}
