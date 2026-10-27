package com.musicsync.autotag

/**
 * Port of Python's difflib.SequenceMatcher (isjunk=None, autojunk=True) over code points,
 * so similarity scores match the music-sync server bit for bit.
 */
internal class SequenceMatcher(first: String, second: String) {
    private val a = first.codePoints().toArray()
    private val b = second.codePoints().toArray()
    private val b2j = HashMap<Int, IntArray>()

    init {
        val lists = LinkedHashMap<Int, MutableList<Int>>()
        for ((i, elt) in this.b.withIndex()) lists.getOrPut(elt) { ArrayList() }.add(i)
        val n = this.b.size
        val ntest = n / 100 + 1
        for ((elt, idxs) in lists) {
            if (n >= 200 && idxs.size > ntest) continue
            b2j[elt] = idxs.toIntArray()
        }
    }

    private data class Match(val i: Int, val j: Int, val size: Int)

    private fun findLongestMatch(alo: Int, ahi: Int, blo: Int, bhi: Int): Match {
        var besti = alo
        var bestj = blo
        var bestsize = 0
        var j2len = HashMap<Int, Int>()
        for (i in alo until ahi) {
            val newj2len = HashMap<Int, Int>()
            val js = b2j[a[i]]
            if (js != null) {
                for (j in js) {
                    if (j < blo) continue
                    if (j >= bhi) break
                    val k = (j2len[j - 1] ?: 0) + 1
                    newj2len[j] = k
                    if (k > bestsize) {
                        besti = i - k + 1
                        bestj = j - k + 1
                        bestsize = k
                    }
                }
            }
            j2len = newj2len
        }
        while (besti > alo && bestj > blo && a[besti - 1] == b[bestj - 1]) {
            besti--; bestj--; bestsize++
        }
        while (besti + bestsize < ahi && bestj + bestsize < bhi && a[besti + bestsize] == b[bestj + bestsize]) {
            bestsize++
        }
        return Match(besti, bestj, bestsize)
    }

    private val matchingBlocks: List<Match> by lazy {
        val queue = ArrayDeque<IntArray>()
        queue.addLast(intArrayOf(0, a.size, 0, b.size))
        val blocks = ArrayList<Match>()
        while (queue.isNotEmpty()) {
            val (alo, ahi, blo, bhi) = queue.removeLast()
            val m = findLongestMatch(alo, ahi, blo, bhi)
            if (m.size > 0) {
                blocks.add(m)
                if (alo < m.i && blo < m.j) queue.addLast(intArrayOf(alo, m.i, blo, m.j))
                if (m.i + m.size < ahi && m.j + m.size < bhi) {
                    queue.addLast(intArrayOf(m.i + m.size, ahi, m.j + m.size, bhi))
                }
            }
        }
        blocks.sortWith(compareBy<Match>({ it.i }, { it.j }, { it.size }))
        val out = ArrayList<Match>()
        var i1 = 0
        var j1 = 0
        var k1 = 0
        for (m in blocks) {
            if (i1 + k1 == m.i && j1 + k1 == m.j) {
                k1 += m.size
            } else {
                if (k1 > 0) out.add(Match(i1, j1, k1))
                i1 = m.i; j1 = m.j; k1 = m.size
            }
        }
        if (k1 > 0) out.add(Match(i1, j1, k1))
        out.add(Match(a.size, b.size, 0))
        out
    }

    fun ratio(): Double {
        val total = a.size + b.size
        if (total == 0) return 1.0
        return 2.0 * matchingBlocks.sumOf { it.size } / total
    }

    /** Whether the edit script contains a 'replace' opcode. */
    fun hasReplace(): Boolean {
        var i = 0
        var j = 0
        for (m in matchingBlocks) {
            if (i < m.i && j < m.j) return true
            i = m.i + m.size
            j = m.j + m.size
        }
        return false
    }
}
