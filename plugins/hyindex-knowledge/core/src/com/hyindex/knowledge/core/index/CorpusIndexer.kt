// Copyright 2026 Xytronix
// SPDX-License-Identifier: Apache-2.0
package com.hyindex.knowledge.core.index

interface CorpusIndexer {
    val corpus: String
    fun index(ctx: IndexContext): IndexResult
}
