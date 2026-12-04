// Copyright 2026 Xytronix
// SPDX-License-Identifier: Apache-2.0
package com.hyindex.knowledge.core.embedding

import com.hyindex.knowledge.core.config.EmbeddingProfile
import com.hyindex.knowledge.core.config.KnowledgeConfig
import com.hyindex.knowledge.core.db.Corpus
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIf

class LocalEmbeddingProviderTest {

    @Test
    fun `local provider reports missing plugin when onnx jar absent`() {
        if (LocalEmbeddingProvider.pluginAvailable()) return
        val provider = EmbeddingProvider.fromConfig(KnowledgeConfig(embeddingProfiles = mapOf("local" to EmbeddingProfile("local", documentModel = "local")), corpusEmbeddingProfiles = mapOf("code" to "local", "docs" to "local", "gamedata" to "local", "client" to "local")), Corpus.CODE)
        assertTrue(provider is LocalEmbeddingProvider)
        val ex = assertThrows(IllegalStateException::class.java) {
            runBlocking { provider.validate() }
        }
        assertTrue(ex.message!!.contains("hyindex-embeddings-local.jar"), ex.message)
    }

    @Test
    @EnabledIf("pluginPresent")
    fun `local provider embeds when plugin present`() = runBlocking {
        val provider = LocalEmbeddingProvider()
        val vectors = provider.embed(listOf("hello world", "hyindex local embeddings"))
        assertEquals(2, vectors.size)
        assertEquals(384, vectors[0].size)
        assertEquals(384, provider.embedQuery("query").size)
    }

    companion object {
        @JvmStatic
        fun pluginPresent(): Boolean = LocalEmbeddingProvider.pluginAvailable()
    }
}
