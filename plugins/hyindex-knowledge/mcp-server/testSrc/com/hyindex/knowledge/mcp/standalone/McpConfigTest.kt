// Copyright 2026 Hyve
// Copyright 2026 Xytronix
// SPDX-License-Identifier: Apache-2.0
package com.hyindex.knowledge.mcp.standalone

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class McpConfigTest {

    @Test
    fun `load returns defaults when no config file or env vars exist`() {
        val config = McpConfig.load()
        assertFalse(config.embeddingProfiles.isEmpty())
        assertEquals("openai", config.embeddingProfiles["code"]?.provider)
        assertEquals("text-embedding-3-large", config.embeddingProfiles["code"]?.documentModel)
        assertNull(config.rerankerProfile)
        assertEquals(10, config.resultsPerCorpus)
        assertEquals(5, config.maxRelatedConnections)
    }

    @Test
    fun `configFilePath points to hyindex knowledge directory`() {
        val path = McpConfig.configFilePath().absolutePath
        assertTrue(
            path.contains(".hyindex") && path.contains("knowledge") && path.endsWith("config.json"),
            "Config path should be ~/.hyindex/knowledge/config.json, got: $path"
        )
    }
}
