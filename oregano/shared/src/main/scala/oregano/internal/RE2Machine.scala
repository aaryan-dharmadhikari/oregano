/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

abstract class Machine {
    def matches(input: CharSequence): Boolean
}

type StepFn = (Int, Int, RE2Queue, RE2Queue, Int, RE2Machine) => Unit

/*
A Scala port of the RE2J machine, currently to help me reason about things
 */
class RE2Thread(var cap: Array[Int]) {
    def this(n: Int) = this(new Array[Int](n))
    var inst: Inst = scala.compiletime.uninitialized
}

class RE2Queue(n: Int) {
    val denseThreads: Array[RE2Thread | Null] = new Array[RE2Thread | Null](n)
    val densePcs: Array[Int] = new Array[Int](n)
    val sparse: Array[Int] = new Array[Int](n)
    var size: Int = 0
    var anchorEnd: Boolean = false

    def contains(pc: Int): Boolean = {
        val j = sparse(pc)
        j < size && densePcs(j) == pc
    }

    def isEmpty: Boolean = size == 0

    def add(pc: Int): Int = {
        val j = size
        sparse(pc) = j
        denseThreads(j) = null
        densePcs(j) = pc
        size += 1
        j
    }

    def getThread(pc: Int): RE2Thread | Null = {
        val j = sparse(pc)
        if j < size && densePcs(j) == pc then denseThreads(j)
        else null
    }

    def clearThread(pc: Int): Unit = {
        val j = sparse(pc)
        if j < size && densePcs(j) == pc then denseThreads(j) = null
    }

    def clear(): Unit = size = 0
    def getCap(pc: Int): Array[Int] = denseThreads(sparse(pc)).nn.cap
}

class RE2Machine(val prog: Prog) extends Machine {
    val q0 = new RE2Queue(prog.numInst)
    val q1 = new RE2Queue(prog.numInst)
    var pool: Array[RE2Thread] = Array.fill(10)(RE2Thread(prog.numCap))
    var poolSize: Int = pool.length
    var matched: Boolean = false
    /** Thread visits performed since the machine was created. A deterministic proxy for the
      * work a single match does -- the queue simulation only ever does constant work per
      * visit -- so "linear in the input" can be asserted without wall-clock timing, which on
      * a shared core is dominated by scheduling noise. See `LinearScalingProperties`. */
    private var visits: Long = 0
    def threadVisits: Long = visits
    var matchcap: Array[Int] = new Array[Int](prog.numCap)
    // note: re2 will match twice, only tracking groups if .group is called: this is an API decision, for simplicity we track all groups
    // if desired, can be set to 2 to prevent tracking all groups
    // var ncap = 2
    var ncap: Int = prog.numCap
    var anchorEnd = true

    // used if recycling machines across mutliple expressions
    // def init(ncap: Int): Unit =
    //   this.ncap = ncap
    //   if (ncap > matchcap.length) then
    //     pool.foreach(t => t.cap = new Array[Int](ncap))
    //     matchcap = new Array[Int](ncap)
    //   else
    //     for i <- 0 until poolSize do
    //       val t = pool(i)
    //       if t != null then
    //         t.cap = new Array[Int](ncap)
    //         pool(i) = t

    def submatches: Array[Int] = if ncap == 0 then Array.empty[Int] else Array.copyOf(matchcap, ncap)

    def alloc(inst: Inst): RE2Thread = {
        val t =
            if (poolSize > 0) {
                poolSize -= 1
                pool(poolSize)
            }
            else RE2Thread(new Array[Int](matchcap.length))
        t.inst = inst
        t
    }

    def free(q: RE2Queue): Unit = free(q, 0)

    def free(q: RE2Queue, from: Int): Unit = {
        val needed = poolSize + (q.size - from)
        if (pool.length < needed) {
            pool = Array.copyOf(pool, math.max(pool.length * 2, needed))
        }

        for (i <- from until q.size) {
            val t = q.denseThreads(i)
            if (t != null) {
                pool(poolSize) = t
                poolSize += 1
            }
        }
        q.clear()
    }

    def free(t: RE2Thread): Unit = {
        if (pool.length <= poolSize) pool = Array.copyOf(pool, pool.length * 2)
        pool(poolSize) = t
        poolSize += 1
    }

    /** Epsilon closure, small programs take the recursive form (fewer instructions per step),
      * large ones the iterative form (the recursive one overflows the JVM stack on a counted
      * repetition expanded into a deep ALT/NOP chain). The threshold is a measured compromise:
      * `a{0,500}?b` (1503 instructions) is three times faster iteratively, while ordinary
      * patterns are faster recursively.
      */
    def add(pc: Int, pos: Int, cap: Array[Int], q: RE2Queue, t: RE2Thread | Null, input: CharSequence | Null = null): RE2Thread | Null =
        if (prog.numInst > 512) addIterative(pc, pos, cap, q, t, input)
        else addRecursive(pc, pos, cap, q, t, input)

    private def addRecursive(pc: Int, pos: Int, cap: Array[Int], q: RE2Queue, t: RE2Thread | Null, input: CharSequence | Null): RE2Thread | Null = {
        if (pc == 0) t
        else if (q.contains(pc)) t
        else {
            val d = q.add(pc)
            val inst = prog.insts(pc)

            inst.op match {
                case InstOp.FAIL => t
                case InstOp.NOP => addRecursive(inst.out, pos, cap, q, t, input)

                case InstOp.ALT | InstOp.LOOP =>
                    val t1 = addRecursive(inst.out, pos, cap, q, t, input)
                    addRecursive(inst.arg, pos, cap, q, t1, input)

                case InstOp.LOOP_LAZY =>
                    val t1 = addRecursive(inst.arg, pos, cap, q, t, input)
                    addRecursive(inst.out, pos, cap, q, t1, input)

                case InstOp.CAPTURE =>
                    if (inst.arg < ncap) {
                        val old = cap(inst.arg)
                        cap(inst.arg) = pos
                        addRecursive(inst.out, pos, cap, q, null, input)
                        cap(inst.arg) = old
                        t
                    }
                    else addRecursive(inst.out, pos, cap, q, t, input)

                case InstOp.EMPTY_WIDTH =>
                    if (input == null) throw new IllegalStateException("add needs the input to evaluate EMPTY_WIDTH")
                    else if (EmptyWidth.test(inst.arg, input, pos)) addRecursive(inst.out, pos, cap, q, t, input)
                    else t

                case InstOp.MATCH | InstOp.RUNE | InstOp.RUNE1 | InstOp.RUNE_ANY | InstOp.RUNE_ANY_NOT_NL =>
                    val thread = if t == null then alloc(inst) else { t.inst = inst; t }
                    if (ncap > 0 && (thread.cap ne cap)) {
                        Array.copy(cap, 0, thread.cap, 0, ncap)
                    }
                    q.denseThreads(d) = thread
                    null

                case _ => throw new IllegalStateException(s"bad inst: ${inst.op}")
            }
        }
    }

    // `add` is a depth-first epsilon closure. It used to be written directly:
    //
    //   case NOP      => add(inst.out, ...)
    //   case ALT|LOOP => add(inst.arg, ..., add(inst.out, ...))
    //   case CAPTURE  => add(inst.out, ...); cap(slot) = old
    //
    // which recurses once per instruction in the epsilon closure. A counted repetition is
    // expanded by `PatternBuilder`, so `a{0,2000}b` is a 2000-deep chain of ALTs and NOPs; the
    // closure overflowed the JVM stack, `re2FindCaps` caught the `Throwable`, and `runtimeEngine`
    // silently fell back to a CPS matcher that restarts at every start position -- measured at
    // >90 s on a 256-character input. The iterative form below is the same depth-first traversal
    // with an explicit action stack. `a{0,2000}b` and its lazy form both lower now.
    //
    // The scratch arrays are per machine, not per call: `add` runs once per input position and is
    // not re-entrant, so allocating the stack here would put an O(numInst) allocation in the
    // inner loop. They grow only if a closure nests deeper than `prog.numInst`.
    private var addPcKind: Array[Int] = new Array[Int](16)
    private var addPc: Array[Int] = new Array[Int](16)
    private var addT: Array[RE2Thread | Null] = new Array[RE2Thread | Null](16)
    private var addSlot: Array[Int] = new Array[Int](16)
    private var addOld: Array[Int] = new Array[Int](16)

    private def ensureAddStack(n: Int): Unit = {
        if (addPc.length < n) {
            val cap = math.max(n, addPc.length * 2)
            addPcKind = java.util.Arrays.copyOf(addPcKind, cap)
            addPc = java.util.Arrays.copyOf(addPc, cap)
            addT = java.util.Arrays.copyOf(addT, cap)
            addSlot = java.util.Arrays.copyOf(addSlot, cap)
            addOld = java.util.Arrays.copyOf(addOld, cap)
        }
    }

    // stack action kinds
    private inline val AddCall = 0     // evaluate pc with t
    private inline val AddAltRight = 1 // evaluate pc with the result of the left branch
    private inline val AddCapRestore = 2 // restore a capture slot after the whole subtree

    private def addIterative(pc: Int, pos: Int, cap: Array[Int], q: RE2Queue, t: RE2Thread | Null, input: CharSequence | Null): RE2Thread | Null = {
        ensureAddStack(2 * prog.numInst + 8)
        var sp = 0
        var res: RE2Thread | Null = null

        // push the initial call
        addPcKind(0) = AddCall; addPc(0) = pc; addT(0) = t; sp = 1

        while (sp > 0) {
            sp -= 1
            val kind = addPcKind(sp)

            if (kind == AddAltRight) {
                // the left subtree of an ALT/LOOP has been fully added; its unused thread object
                // is passed to the right subtree, exactly as the recursive `add(arg, ..., t1)` did
                addPcKind(sp) = AddCall
                addT(sp) = res
                sp += 1
            }
            else if (kind == AddCapRestore) {
                // the recursive CAPTURE discarded the subtree's thread and returned `t`
                cap(addSlot(sp)) = addOld(sp)
                res = addT(sp)
            }
            else {
                val curPc = addPc(sp)
                val curT  = addT(sp)
                if (curPc == 0 || q.contains(curPc)) res = curT
                else {
                    val d = q.add(curPc)
                    val inst = prog.insts(curPc)
                    inst.op match {
                        case InstOp.FAIL => res = curT

                        case InstOp.NOP =>
                            addPcKind(sp) = AddCall; addPc(sp) = inst.out; addT(sp) = curT; sp += 1

                        case InstOp.ALT | InstOp.LOOP =>
                            addPcKind(sp) = AddAltRight; addPc(sp) = inst.arg; sp += 1
                            addPcKind(sp) = AddCall; addPc(sp) = inst.out; addT(sp) = curT; sp += 1

                        case InstOp.LOOP_LAZY =>
                            // exit first, then the body as the lower-priority alternative
                            addPcKind(sp) = AddAltRight; addPc(sp) = inst.out; sp += 1
                            addPcKind(sp) = AddCall; addPc(sp) = inst.arg; addT(sp) = curT; sp += 1

                        case InstOp.EMPTY_WIDTH =>
                            if (input == null) throw new IllegalStateException("add needs the input to evaluate EMPTY_WIDTH")
                            else if (EmptyWidth.test(inst.arg, input, pos)) {
                                addPcKind(sp) = AddCall; addPc(sp) = inst.out; addT(sp) = curT; sp += 1
                            }
                            else res = curT

                        case InstOp.CAPTURE =>
                            if (inst.arg < ncap) {
                                val old = cap(inst.arg)
                                cap(inst.arg) = pos
                                addPcKind(sp) = AddCapRestore
                                addT(sp) = curT
                                addSlot(sp) = inst.arg
                                addOld(sp) = old
                                sp += 1
                                addPcKind(sp) = AddCall; addPc(sp) = inst.out; addT(sp) = null; sp += 1
                            }
                            else {
                                addPcKind(sp) = AddCall; addPc(sp) = inst.out; addT(sp) = curT; sp += 1
                            }

                        case InstOp.MATCH | InstOp.RUNE | InstOp.RUNE1 | InstOp.RUNE_ANY | InstOp.RUNE_ANY_NOT_NL =>
                            val thread = if curT == null then alloc(inst) else { curT.inst = inst; curT }
                            if (ncap > 0 && (thread.cap ne cap)) {
                                Array.copy(cap, 0, thread.cap, 0, ncap)
                            }
                            q.denseThreads(d) = thread
                            res = null

                        case _ => throw new IllegalStateException(s"bad inst: ${inst.op}")
                    }
                }
            }
        }
        res
    }

    def step(runq: RE2Queue, nextq: RE2Queue, pos: Int, rune: Int, input: CharSequence | Null = null): Boolean = {
        var matchedHere = false
        var j = 0

        while (j < runq.size) {
            visits += 1
            var t = runq.denseThreads(j)
            if (t != null) {
                val inst = t.inst

                var addNext = false
                inst.op match {
                    case InstOp.MATCH =>
                        // copy thread freeing semantics from RE2J, only return true if full match found
                        // in practice, partial matches tracked using t.cap(1), anchors for full matches
                        // Scala 3: only the first line at this indentation was the body of the `if`,
                        // so a mid-input MATCH recorded the thread as a full match and cut the
                        // lower-priority threads behind it -- killing live matches and turning
                        // `true` into `false` (docs/verification.md §1.1). All four statements are
                        // inside the guard now: recording a match is a full-match event only at EOF
                        // when anchoring at the end.
                        if anchorEnd && rune == -1 || !anchorEnd then
                            t.cap(1) = pos
                            Array.copy(t.cap, 0, matchcap, 0, ncap)
                            matchedHere = true
                            free(runq, j + 1)

                    // A consuming instruction never matches EOF. Without the `rune >= 0`
                    // guards the any-rune opcodes accepted -1 and could synthesise a match
                    // one position past the input.
                    case InstOp.RUNE => addNext = rune >= 0 && inst.matchRune(rune)
                    case InstOp.RUNE1 => addNext = rune >= 0 && rune == inst.runes(0)
                    case InstOp.RUNE_ANY => addNext = rune >= 0
                    case InstOp.RUNE_ANY_NOT_NL =>
                        addNext = rune >= 0 && !Pattern.isLineTerminator(rune)
                    case _ => throw new IllegalStateException(s"bad inst: ${inst.op}")
                }
                if (addNext) t = add(inst.out, pos + 1, t.cap, nextq, t, input)
                if (t != null) {
                    free(t)
                    runq.denseThreads(j) = null
                }
            }
            j += 1
        }
        runq.clear()
        matchedHere
    }

    def matches(input: CharSequence): Boolean =
        try {
            if (!prog.prefilter.mayFullMatch(input)) {
                // rejected before the machine ran: still report no spans, so the
                // capture buffer never reads as a half-written match (§2)
                matchcap.indices.foreach(i => matchcap(i) = -1)
                false
            } else runMatch(input)
        }
        catch {
            case e: Throwable =>
                // Leave the machine as if no call had happened. `add` can throw after writing its
                // slot into the queue (for example on an unsupported instruction), so without this
                // the next call finds the slot taken and skips the instruction -- see
                // docs/verification.md §1.3.
                q0.clear()
                q1.clear()
                // ...and the spans too: a failed call must not leave a half-written
                // capture array behind for the next caller to read (docs/verification.md §2).
                matchcap.indices.foreach(i => matchcap(i) = -1)
                throw e
        }

    /** `lookingAt`: anchored at the start, free at the end. Same Pike machine as `matches`,
      * but a MATCH thread is a result at any position; used by the budgeted CPS fallback for
      * prefix searches so assertions keep the original input context.
      */
    private[internal] def matchesPrefix(input: CharSequence): Boolean =
        matchesPrefixWithCaps(input).isDefined

    /** `matchesPrefix` with Oregano-layout capture spans. */
    private[internal] def matchesPrefixWithCaps(input: CharSequence): Option[Array[Int]] = {
        val savedAnchor = anchorEnd
        anchorEnd = false
        try {
            if (!prog.prefilter.mayStartMatch(input)) {
                matchcap.indices.foreach(i => matchcap(i) = -1)
                None
            } else if (runMatch(input)) Some(submatches)
            else None
        } catch {
            case e: Throwable =>
                q0.clear()
                q1.clear()
                matchcap.indices.foreach(i => matchcap(i) = -1)
                throw e
        } finally anchorEnd = savedAnchor
    }

    /** The same anchored search, reporting capture spans in Oregano's layout:
      * `[start_0, end_0, start_1, end_1, …]` with `-1` for an unmatched group.
      *
      * This is what lets a budgeted backtracker hand *captures* over as well as verdicts.
      * The Pike VM already threads a capture array per thread (see the `CAPTURE` case), so
      * nothing new is computed: this is `matches` with the spans kept rather than dropped.
      */
    private[internal] def matchesWithCaps(input: CharSequence): Option[Array[Int]] =
        if (matches(input)) Some(Array.copyOf(matchcap, ncap)) else None

    /** Unanchored search: the leftmost match anywhere in the input, in one pass.
      *
      * The alternative -- running the anchored machine once per start position -- is what
      * `BacktrackVM.find` used to do, and it is O(n^2 m) by construction (measured: 29 ms on
      * `(?:a+)+b` at n=1024, docs/prefilters.md). A Pike VM does not need the loop: seed a
      * start thread at every position, appended *after* the live threads so the existing
      * higher-priority starts win, and stop seeding once a match has been seen -- that is
      * exactly java's leftmost-first rule. Continuing to drain the queue afterwards is what
      * lets a greedy higher-priority thread extend the match to its longest form.
      */
    private[internal] def find(input: CharSequence): Boolean = find(input, 0)

    /** `find` from an absolute start offset. The input is not sliced: `^`, `\A`, `\b`, `$`,
      * `\z` and `\Z` must see the original neighbours, and captures are absolute positions.
      * Start threads are seeded only at positions at or after `startAt`.
      */
    private[internal] def find(input: CharSequence, startAt: Int): Boolean = {
        if (startAt > input.length) {
            matchcap.indices.foreach(i => matchcap(i) = -1)
            return false
        }
        if (!prog.prefilter.mayContainMatch(input)) {
            matchcap.indices.foreach(i => matchcap(i) = -1)
            return false
        }
        val savedAnchor = anchorEnd
        anchorEnd = false
        try searchFrom(input, math.max(0, startAt))
        finally anchorEnd = savedAnchor
    }

    private def searchFrom(input: CharSequence, startAt: Int): Boolean = {
        val len = input.length
        var runq  = q0
        var nextq = q1
        var pos   = startAt
        var found = false
        var done  = false
        matchcap.indices.foreach(i => matchcap(i) = -1)

        // exactly len+1 steps: one per character, then the EOF step. Seeding happens at the
        // *start* of each step, so a zero-width match at the end of the input is still seen.
        // The first version seeded after the step and looped `while (!runq.isEmpty)`, which
        // never terminated at EOF: the fresh start thread kept the queue non-empty and the
        // position stopped advancing.
        while (!done) {
            if (!found) {
                val cap = new Array[Int](ncap)
                var i = 0
                while (i < ncap) { cap(i) = -1; i += 1 }
                cap(0) = pos
                val _ = add(prog.start, pos, cap, runq, null, input)
            }
            val rune = if pos < len then input.charAt(pos).toInt else -1
            if (step(runq, nextq, pos, rune, input)) found = true
            val tmp = runq; runq = nextq; nextq = tmp
            if (pos >= len) done = true else pos += 1
        }
        val verdict = matchcap(1) != -1
        if (!verdict) matchcap.indices.foreach(i => matchcap(i) = -1)
        verdict
    }

    private def runMatch(input: CharSequence): Boolean = {
        var runq = q0
        var nextq = q1
        var pos = 0
        matched = false
        matchcap.indices.foreach(i => matchcap(i) = -1)
        matchcap(0) = 0

        val _ = add(prog.start, 0, matchcap.clone(), runq, null, input)

        while (!runq.isEmpty) {
            val rune = if pos < input.length then input.charAt(pos).toInt else -1 // EOF
            matched = step(runq, nextq, pos, rune, input)
            // Only advance position if not at EOF
            if (pos < input.length) pos += 1
            val tmp = runq; runq = nextq; nextq = tmp
        }
        //println(matchcap.mkString(","))
        val verdict = if (anchorEnd) matchcap(1) == input.length else matchcap(1) != -1
        // A failed match reports no spans at all. Without this, group 0 keeps the `0`
        // start written by `add` and reads back as the malformed span `(0, -1)`, which
        // is neither a match nor "unset" -- found by the span-sanity property in
        // CaptureSanityProperties.
        if (!verdict) matchcap.indices.foreach(i => matchcap(i) = -1)
        verdict
    }
}
