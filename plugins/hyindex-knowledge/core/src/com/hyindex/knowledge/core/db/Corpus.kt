// Copyright 2026 Hyve
// Copyright 2026 Xytronix
// SPDX-License-Identifier: Apache-2.0
package com.hyindex.knowledge.core.db

enum class Corpus(
    val id: String,
    val displayName: String,
    val hnswFileName: String,
    val embeddingPurpose: EmbeddingPurpose,
) {
    CODE("code", "Server Code", "code.hnsw", EmbeddingPurpose.CODE),
    CLIENT("client", "Client UI", "client.hnsw", EmbeddingPurpose.TEXT),
    GAMEDATA("gamedata", "Game Data", "gamedata.hnsw", EmbeddingPurpose.TEXT),
    DOCS("docs", "Modding Docs", "docs.hnsw", EmbeddingPurpose.TEXT),
    VISUAL("visual", "Visual Assets", "visual.hnsw", EmbeddingPurpose.IMAGE),
    ;

    companion object {
        val SEARCH_DEFAULT: List<Corpus> = listOf(CODE, CLIENT, GAMEDATA, DOCS)
    }
}

enum class EmbeddingPurpose { CODE, TEXT, IMAGE }
