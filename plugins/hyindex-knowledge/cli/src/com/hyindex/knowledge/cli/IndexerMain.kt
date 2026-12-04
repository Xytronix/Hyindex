// Copyright 2026 Xytronix
// SPDX-License-Identifier: Apache-2.0
package com.hyindex.knowledge.cli

import com.hyindex.common.settings.HytaleVersionDetector
import com.hyindex.knowledge.core.config.KnowledgeConfig
import com.hyindex.knowledge.core.db.EmbeddingCacheDatabase
import com.hyindex.knowledge.core.db.Corpus
import com.hyindex.knowledge.core.db.KnowledgeDatabase
import com.hyindex.knowledge.core.index.EmbeddingCacheService
import com.hyindex.knowledge.core.index.IndexContext
import com.hyindex.knowledge.core.diff.DiffEngine
import com.hyindex.knowledge.core.logging.StdoutLogProvider
import com.hyindex.knowledge.core.progress.StdoutProgressReporter
import com.hyindex.knowledge.core.source.GitSourceProvider
import com.hyindex.knowledge.core.version.RetentionPruner
import com.hyindex.knowledge.core.version.VersionResolver
import com.hyindex.knowledge.index.BuildAllIndexer
import com.hyindex.knowledge.index.CorpusVectorRebuilder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.lang.management.ManagementFactory


const val MAX_TARGET_HEAP = 8L * 1024 * 1024 * 1024


internal fun targetHeapBytes(physicalBytes: Long): Long =
    if (physicalBytes <= 0) 0 else minOf(physicalBytes * 3 / 4, MAX_TARGET_HEAP)


internal fun needsLargerHeap(currentMaxBytes: Long, physicalBytes: Long): Boolean {
    val target = targetHeapBytes(physicalBytes)
    return target > 0 && currentMaxBytes < target * 9 / 10
}


private fun physicalMemoryBytes(): Long =
    (ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean)
        ?.totalMemorySize ?: 0L


private fun relaunchWithLargerHeapOrNull(args: Array<String>): Int? {
    if (System.getenv("HYINDEX_INDEXER_HEAP_OK") == "1") return null
    val physical = physicalMemoryBytes()
    if (!needsLargerHeap(Runtime.getRuntime().maxMemory(), physical)) return null

    val javaBin = File(File(System.getProperty("java.home"), "bin"), "java").absolutePath
    val xmxMb = targetHeapBytes(physical) / (1024 * 1024)


    val cmd = listOf(javaBin, "-Xmx${xmxMb}m", "--add-modules", "jdk.incubator.vector",
        "-cp", System.getProperty("java.class.path"),
        "com.hyindex.knowledge.cli.IndexerMainKt") + args
    println("Heap too small for indexing; relaunching with -Xmx${xmxMb}m")
    return ProcessBuilder(cmd).inheritIO()
        .also { it.environment()["HYINDEX_INDEXER_HEAP_OK"] = "1" }
        .start().waitFor()
}


private fun readRecordedVersion(versionDir: java.io.File): String? {
    val meta = java.io.File(versionDir, "version_meta.json")
    if (!meta.exists()) return null
    return Regex("\"version\"\\s*:\\s*\"([^\"]+)\"").find(meta.readText())?.groupValues?.get(1)
}


internal fun isCompletedGitRevision(versionDir: File, versionInfo: HytaleVersionDetector.HytaleVersionInfo): Boolean {
    if (versionInfo.fullRevision.isBlank() || versionInfo.treeRevision.isBlank()) return false
    return runCatching {
        val meta = Json.parseToJsonElement(File(versionDir, "version_meta.json").readText()).jsonObject
        meta["fullRevision"]?.jsonPrimitive?.content == versionInfo.fullRevision &&
            meta["treeRevision"]?.jsonPrimitive?.content == versionInfo.treeRevision
    }.getOrDefault(false)
}

private fun seedFromPrevious(fromDir: java.io.File, toDir: java.io.File, log: com.hyindex.knowledge.core.logging.LogProvider) {
    for (name in listOf("knowledge.db", "knowledge.db-wal", "knowledge.db-shm")) {
        val src = java.io.File(fromDir, name)
        if (src.exists()) src.copyTo(java.io.File(toDir, name), overwrite = true)
    }
    val hnsw = java.io.File(fromDir, "hnsw")
    if (hnsw.isDirectory) hnsw.copyRecursively(java.io.File(toDir, "hnsw"), overwrite = true)
    log.info("Seeded ${toDir.name} from ${fromDir.name} for incremental indexing")
}


private fun snapshotVersionIndex(versionDir: java.io.File, version: String, log: com.hyindex.knowledge.core.logging.LogProvider) {
    val dbFile = java.io.File(versionDir, "knowledge.db")
    if (!dbFile.exists()) return
    val patchline = versionDir.name
    val base = versionDir.parentFile.parentFile
    val snapshotFile = java.io.File(base, "snapshots/$patchline/$version.json")
    if (snapshotFile.exists()) return
    runCatching {
        DiffEngine(log).writeSnapshot(dbFile, snapshotFile)
        log.info("Snapshot written: ${snapshotFile.absolutePath}")
    }.onFailure { e ->
        log.warn("Failed to write snapshot for $patchline/$version: ${e.message}")
    }
}


private fun wipeVersionIndex(versionDir: java.io.File) {
    java.io.File(versionDir, "knowledge.db").delete()
    java.io.File(versionDir, "knowledge.db-wal").delete()
    java.io.File(versionDir, "knowledge.db-shm").delete()
    java.io.File(versionDir, "hnsw").deleteRecursively()
    java.io.File(versionDir, "decompiled").deleteRecursively()
}

fun main(args: Array<String>) {
    if (args.firstOrNull() == "init") {
        if (args.getOrNull(1) in setOf("-h", "--help")) { println(InitArgs.USAGE); return }
        runInit(args.drop(1))
        return
    }
    if (args.firstOrNull() == "eval") {
        if (args.getOrNull(1) in setOf("-h", "--help")) { println(EvalArgs.USAGE); return }
        runEval(args.drop(1))
        return
    }
    val opts = IndexerArgs.parse(args)
    if (opts.help) { println(IndexerArgs.USAGE); return }
    relaunchWithLargerHeapOrNull(args)?.let { kotlin.system.exitProcess(it) }
    val baseConfig = KnowledgeConfig.loadFromFile() ?: KnowledgeConfig()
    val log = StdoutLogProvider
    val baseDir = baseConfig.resolvedBasePath()
    val patchlines = IndexerArgs.resolvePatchlines(opts, baseConfig)
    val corpora = IndexerArgs.resolveCorpora(opts, baseConfig)
    val docsSources = IndexerArgs.resolveDocsSources(opts, baseConfig)

    var hadError = false

    for (patchline in patchlines) {
        if (opts.reembed) {
            val slug = VersionResolver.latestSlug(baseDir, patchline) ?: run {
                log.warn("--reembed: no existing index for $patchline — skipping")
                continue
            }
            val cfg = baseConfig.copy(activeVersion = slug)
            val versionDir = cfg.resolvedIndexPath()
            val version = readRecordedVersion(versionDir) ?: run {
                log.warn("--reembed: no version_meta in $slug — skipping")
                continue
            }
            println("=== Re-embedding $slug ===")
            val db = KnowledgeDatabase.forFile(File(cfg.resolvedIndexPath(), "knowledge.db"), log)
            val cache = EmbeddingCacheService(EmbeddingCacheDatabase.forFile(File(baseDir, "embedding-cache.db"), log), log)
            val ctx = IndexContext(
                config = cfg, db = db, cache = cache, log = log, progress = StdoutProgressReporter(patchline),
                decompileDir = File(cfg.resolvedIndexPath(), "decompiled"),
                assetsZip = null,
                gameDataDir = null,
                clientFolder = null,
                docsDir = null,
            )
            val reembeddable = setOf(Corpus.CODE, Corpus.GAMEDATA, Corpus.CLIENT, Corpus.DOCS)
            val requestedBuiltIns = reembeddable.filter { it.id in corpora }
            val rebuilder = CorpusVectorRebuilder(ctx)
            val results = requestedBuiltIns.map { corpus ->
                runCatching { rebuilder.rebuild(corpus) }.getOrElse { error ->
                    com.hyindex.knowledge.core.index.IndexResult(
                        corpus.id,
                        indexed = 0,
                        skipped = false,
                        error = error.message ?: "unknown",
                    )
                }
            }.toMutableList()
            val sourceRequired = corpora - reembeddable.mapTo(mutableSetOf(), Corpus::id)
            if (sourceRequired.isNotEmpty()) {
                results += BuildAllIndexer(ctx, emptyList(), null, sourceRequired, false).run(true)
            }
            db.close()
            results.forEach { r ->
                val state = when { r.error != null -> "FAILED: ${r.error}"; r.skipped -> "skipped"; else -> "${r.indexed} indexed" }
                println("  ${r.corpus}: $state")
                if (r.error != null) hadError = true
            }
            continue
        }

        val gitPrepared = if (corpora.any { it in setOf("code", "gamedata", "client") })
            runCatching {
                GitSourceProvider.prepare(
                    patchline,
                    File(baseDir, "cache"),
                    log,
                    token = baseConfig.gitToken,
                )
            }
                .onFailure { log.warn("git source failed for $patchline: ${it.message}") }.getOrNull()
        else null

        if (corpora.any { it in setOf("code", "gamedata", "client") } && gitPrepared == null) {
            hadError = true; continue
        }

        val versionInfo = gitPrepared?.version ?: HytaleVersionDetector.HytaleVersionInfo(patchline, "", "", "", "")
        val slug = versionInfo.slug
        val cfg = baseConfig.copy(activeVersion = slug)
        val versionDir = cfg.resolvedIndexPath()

        val priorDir = if (!opts.force) {
            VersionResolver.latestSlug(baseDir, patchline)
                ?.let { baseConfig.copy(activeVersion = it).resolvedIndexPath() }
                ?.takeIf { File(it, "knowledge.db").exists() }
        } else null

        if (priorDir != null && isCompletedGitRevision(priorDir, versionInfo)) {
            log.info("Patchline $patchline: revision already indexed in ${priorDir.name} (${versionInfo.fullRevision.take(12)}) — skipping")
            continue
        }
        Files.deleteIfExists(File(versionDir, "version_meta.json").toPath())
        if (opts.force && versionDir.exists()) {
            log.info("Patchline $patchline: --force; wiping $slug")
            wipeVersionIndex(versionDir)
        }
        versionDir.mkdirs()
        if (priorDir != null && priorDir != versionDir && !File(versionDir, "knowledge.db").exists()) {
            seedFromPrevious(priorDir, versionDir, log)
        }

        println("=== Indexing $slug ===")

        val ctxDecompileDir = gitPrepared?.stageDir ?: File(cfg.resolvedIndexPath(), "decompiled")

        val docRoots = buildList {
            if ("docs" in corpora) {
                if ("server" in docsSources) gitPrepared?.worktree?.let { add(it) }
                if ("support" in docsSources)
                    runCatching { com.hyindex.knowledge.core.source.SupportDocsSource.fetchInto(File(baseDir, "cache"), log, force = opts.force) }.getOrNull()?.let { add(it) }
                if ("blog" in docsSources)
                    runCatching { com.hyindex.knowledge.core.source.BlogDocsSource.fetchInto(File(baseDir, "cache"), log, force = opts.force) }.getOrNull()?.let { add(it) }
                if ("official" in docsSources)
                    runCatching {
                        com.hyindex.knowledge.core.source.OfficialDocsSource.fetchInto(
                            File(baseDir, "cache"),
                            patchline,
                            log,
                        )
                    }.onFailure { log.warn("official docs failed for $patchline: ${it.message}") }
                        .getOrNull()
                        ?.let { add(it) }
            }
        }

        val includeGithubDocs = ("docs" in corpora) && ("modding" in docsSources)

        val db = KnowledgeDatabase.forFile(File(cfg.resolvedIndexPath(), "knowledge.db"), log)
        val cache = EmbeddingCacheService(EmbeddingCacheDatabase.forFile(File(baseDir, "embedding-cache.db"), log), log)
        val ctx = IndexContext(
            config = cfg, db = db, cache = cache, log = log, progress = StdoutProgressReporter(patchline),
            decompileDir = ctxDecompileDir,
            assetsZip = null,
            gameDataDir = gitPrepared?.let { File(it.worktree, "HytaleAssets") },
            manifestRoot = gitPrepared?.let { File(it.worktree, "HytaleServer") },
            clientFolder = gitPrepared?.let { File(it.worktree, "HytaleAssets/Common/UI") },
            docsDir = null,
        )
        val results = BuildAllIndexer(ctx, docRoots, versionInfo, corpora, includeGithubDocs).run(opts.force)
        db.close()

        KnowledgeConfig.writeToFile(cfg)
        val patchlineHadError = results.any { it.error != null }
        results.forEach { r ->
            val state = when { r.error != null -> "FAILED: ${r.error}"; r.skipped -> "skipped"; else -> "${r.indexed} indexed" }
            println("  ${r.corpus}: $state")
        }
        if (patchlineHadError) {
            hadError = true
        } else if (cfg.retentionCount > 0) {
            RetentionPruner.pruneRetention(baseDir, patchline, cfg.retentionCount)
        }
    }
    if (hadError) kotlin.system.exitProcess(1)
}
