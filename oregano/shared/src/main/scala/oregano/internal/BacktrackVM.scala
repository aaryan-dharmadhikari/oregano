/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

/** A non-recursive backtracking matcher over the Prog IR, driven by an explicit
  * choice-point stack instead of the call stack (the "N-backoffs" idea: every
  * unexplored alternative is a frame on a stack, not a pending recursive call).
  *
  * This is the *runtime* reference realisation — boolean, captures ignored for now,
  * with both an anchored full match (`matches`) and a search (`find`, i.e. java's
  * `Matcher.find`) — used to validate the approach before staging it.
  * Two stacks' worth of work, folded into one frame type:
  *   - choice points (the failure continuation): at every greedy decision — an ALT
  *     (left vs right) or a LOOP (iterate vs exit) — we push the alternative we did
  *     NOT take, with the position to resume at. On a mismatch we pop the top frame,
  *     restore, and resume there.
  *   - completion (the success continuation) is implicit in the Prog graph: after a
  *     fragment matches we just follow `out`/`arg`, so no separate return stack is
  *     needed for this flat instruction tape.
  *
  * The one subtlety the recursive path gets for free (via its `next != p` guard) is
  * the empty-iteration guard for nullable loop bodies. Here we track each loop's
  * entry position in `loopEntry`, trailed on the choice stack so backtracking
  * restores it: arriving back at a LOOP at the same position means the body matched
  * empty, so we must exit rather than spin.
  *
  * NOTE: the staged `BacktrackingProgMatcher` (what the macro emits) still treats
  * `EMPTY_WIDTH` as a no-op (`go(inst.out)`), so anchors are runtime-only for now,
  * and `RE2Machine` throws on `EMPTY_WIDTH` outright.
  */
object BacktrackVM {
    /** Steps a single call may take before it is abandoned.
      *
      * The budget has to scale with the input: a *linear* backtracker still needs
      * O(n · program) steps, so a flat number would either cut off legitimate long
      * matches or waste milliseconds before falling back on short ones. `8 × n ×
      * program` is the linear requirement with 8x headroom -- deliberately tight, since
      * every step spent above it is pure waste before the hand-off. Measured: at 64x on
      * `(a|a?){8}b` the budget is ~1.1M steps and the fallback costs 1.4 ms; at 8x it is
      * ~0.14M and the fallback costs 0.17 ms, with every test still green.
      */
    private[internal] def budgetFor(prog: Prog, len: Int): Long = {
        val linear = 8L * (len.toLong + 1L) * (prog.numInst.toLong + 1L)
        if (linear < 20000L) 20000L else linear
    }

    private final class BudgetExceeded extends scala.util.control.ControlThrowable

    /** Anchored full match: the match must start at 0 and finish at the end of the input.
      *
      * Runs the backtracker under a step budget. If the budget is exhausted the search is
      * abandoned and the same program is finished on the linear engine, which is what the
      * pathology bench argues for: `(a?){12}b` on an input containing the required literal
      * grows 247x per two characters here and 1.0x there (`docs/pathology-report.md`).
      *
      * Zero-width assertions are lowered by `RE2Machine` too, so the fallback is available
      * for those programs; only a genuinely unsupported instruction would run the
      * backtracker to completion.
      */
    def matches(prog: Prog, input: CharSequence): Boolean = {
        if (!prog.prefilter.mayFullMatch(input)) return false
        val (loopId, numLoops) = prog.loopTable
        try run(prog, loopId, numLoops, input, 0, anchorEnd = true, budgetFor(prog, input.length))
        catch {
            case _: BudgetExceeded =>
                if (prog.hasEmptyWidth) {
                    try RE2Machine(prog).matches(input)
                    catch { case _: Throwable => run(prog, loopId, numLoops, input, 0, anchorEnd = true, -1L) }
                } else RE2Machine(prog).matches(input)
        }
    }

    /** `Matcher.find()`-style search: a match may start at any position and end anywhere.
      *
      * The Pike VM runs first when the program can be lowered: an unanchored search is one
      * linear pass with the start thread seeded at every position, whereas the backtracker
      * restarts at each position and can spend its whole budget at each one. Measured on
      * `(?:a+)+b` with the literal present: 13-31 ms through the per-position loop, and the
      * loop is only faster for the programs the VM cannot lower at all (or when an
      * assertion is outside the Pike VM's implemented set).
      */
    def find(prog: Prog, input: CharSequence): Boolean = {
        if (!prog.prefilter.mayContainMatch(input)) return false
        // The Pike VM evaluates zero-width assertions in its epsilon closure, so try it first;
        // anything it genuinely cannot lower throws and is retried by the per-position backtracker
        // below. Keep the catch: a silently wrong "cannot lower" would change a verdict.
        try return RE2Machine(prog).find(input)
        catch { case _: Throwable => () }
        val (loopId, numLoops) = prog.loopTable
        val len = input.length

        // one unanchored pass of the Pike VM rather than the anchored machine once per
        // start position: same answer, linear instead of O(n^2 m) -- see RE2Machine.find
        def linearFrom(from: Int): Boolean =
            if (from > len) false else RE2Machine(prog).find(input.subSequence(from, len))

        var start = 0
        while (start <= len) {
            val matched =
                try run(prog, loopId, numLoops, input, start, anchorEnd = false, budgetFor(prog, len - start))
                catch {
                    case _: BudgetExceeded =>
                        // The search is exponential from here. Either way the *scan* continues:
                        // returning the verdict for this start position was the bug -- on
                        // `((?:[bc]*)+)+\u0000{2}|\Z` over "cccb" position 0 exhausts the budget, the
                        // `\Z` branch only matches at 4, and the early `return` reported no match
                        // where java matches empty at the end of the input.
                        if (prog.hasEmptyWidth) {
                            try return linearFrom(start)
                            catch { case _: Throwable => run(prog, loopId, numLoops, input, start, anchorEnd = false, -1L) }
                        } else return linearFrom(start)
                }
            if (matched) return true
            start += 1
        }
        false
    }

    private def run(prog: Prog, loopId: Array[Int], numLoops: Int,
                    input: CharSequence, start: Int, anchorEnd: Boolean,
                    budget: Long): Boolean = {
        val len = input.length
        // The LOOP id map is a property of the program, so it is built once and cached
        // on it; only the per-match trail (loopEntry) is allocated here.
        val loopEntry = Array.fill(if (numLoops == 0) 1 else numLoops)(-1)

        // Choice-point stack as parallel arrays, pre-sized from the program: a program
        // small enough to fit the floor never regrows, and a bigger one starts at its
        // own instruction count instead of doubling up from 16. Loops still deepen the
        // stack with the input, so the grow path stays.
        var cap = if (prog.numInst > 16) prog.numInst else 16
        var csPc    = new Array[Int](cap)
        var csPos   = new Array[Int](cap)
        var csLoop  = new Array[Int](cap) // loop id whose entry to restore, or -1
        var csSaved = new Array[Int](cap) // previous loopEntry value
        var csMark  = new Array[Int](cap) // trail length at this choice point
        var sp = 0

        // Loop entries are path-dependent state. An ALT branch that changes one must not leak it
        // into the next branch, or a lazy loop can see entry == pos from a path where its body was
        // never entered and skip the body (a false negative). Trail every change and rewind to
        // the length stored in the choice point on backtracking.
        var trailId  = new Array[Int](64)
        var trailOld = new Array[Int](64)
        var trailSize = 0
        def setEntry(id: Int, value: Int): Unit = {
            val old = loopEntry(id)
            if (old != value) {
                if (trailSize == trailId.length) {
                    val n = trailId.length * 2
                    trailId  = java.util.Arrays.copyOf(trailId, n)
                    trailOld = java.util.Arrays.copyOf(trailOld, n)
                }
                trailId(trailSize) = id
                trailOld(trailSize) = old
                trailSize += 1
                loopEntry(id) = value
            }
        }
        def undoTrail(mark: Int): Unit = {
            while (trailSize > mark) {
                trailSize -= 1
                loopEntry(trailId(trailSize)) = trailOld(trailSize)
            }
        }
        def push(pc: Int, pos: Int, loop: Int, saved: Int): Unit = {
            if (sp == cap) {
                cap *= 2
                csPc    = java.util.Arrays.copyOf(csPc, cap)
                csPos   = java.util.Arrays.copyOf(csPos, cap)
                csLoop  = java.util.Arrays.copyOf(csLoop, cap)
                csSaved = java.util.Arrays.copyOf(csSaved, cap)
                csMark  = java.util.Arrays.copyOf(csMark, cap)
            }
            csPc(sp) = pc; csPos(sp) = pos; csLoop(sp) = loop; csSaved(sp) = saved
            csMark(sp) = trailSize
            sp += 1
        }

        var pc = prog.start
        var pos = start
        var matched = false
        var done = false
        var steps = 0L
        while (!done) {
            if (budget >= 0) {
                steps += 1
                if (steps > budget) throw new BudgetExceeded
            }
            val inst = prog.getInst(pc)
            var fail = false
            inst.op match {
                case InstOp.MATCH =>
                    if (!anchorEnd || pos == len) { matched = true; done = true } else fail = true
                case InstOp.FAIL  => fail = true
                case InstOp.RUNE | InstOp.RUNE1 | InstOp.RUNE_ANY | InstOp.RUNE_ANY_NOT_NL =>
                    if (pos < len && inst.matchRune(input.charAt(pos).toInt)) { pos += 1; pc = inst.out }
                    else fail = true
                case InstOp.NOP | InstOp.CAPTURE => pc = inst.out
                case InstOp.EMPTY_WIDTH =>
                    // `^ $ \b \B \A \z \Z`: zero width, but only at the right position
                    if (EmptyWidth.test(inst.arg, input, pos)) pc = inst.out else fail = true
                case InstOp.ALT | InstOp.ALT_MATCH =>
                    push(inst.arg, pos, -1, 0)  // try `out` first, `arg` on backtrack
                    pc = inst.out
                case InstOp.LOOP =>
                    val id = loopId(pc)
                    if (loopEntry(id) == pos) pc = inst.arg // body matched empty -> exit, don't spin
                    else {
                        val saved = loopEntry(id)
                        setEntry(id, pos)
                        push(inst.arg, pos, id, saved)      // exit alternative
                        pc = inst.out                       // greedily enter the body
                    }
                case InstOp.LOOP_LAZY =>
                    // The mirror image: exit now, and keep one more iteration as the alternative.
                    // The guard is the same one -- if the body was already entered at this position
                    // and consumed nothing, entering it again cannot make progress, so only the
                    // exit remains. Getting the pair backwards is how a lazy loop becomes greedy
                    // in one engine and not the others.
                    val id = loopId(pc)
                    if (loopEntry(id) == pos) pc = inst.arg
                    else {
                        setEntry(id, pos)
                        // The body alternative must come back to *this* position's marker, not
                        // to the previous one: if the body matches empty, the guard above has to
                        // see entry == pos and force the exit.
                        push(inst.out, pos, id, pos)        // body alternative
                        pc = inst.arg                       // lazily take the exit
                    }
            }
            if (fail) {
                if (sp > 0) {
                    sp -= 1
                    pc = csPc(sp); pos = csPos(sp)
                    undoTrail(csMark(sp))
                    if (csLoop(sp) >= 0) setEntry(csLoop(sp), csSaved(sp))
                } else done = true
            }
        }
        matched
    }
}

/** The empty-width assertions of `Pattern.Emp` / `InstOp.EMPTY_WIDTH`, as `java.util.regex`
  * (JDK 21, default flags) defines them. The codes are the bit flags documented on `Pattern.Emp`:
  *
  *   1  `^`  LineStart          position 0 (java's Begin: a non-MULTILINE `^` is `\A`)
  *   2  `$`  LineEnd            end of input, or before the final terminator (java's Dollar)
  *   4  `\b` WordBoundary       a word/non-word transition, including an edge next to a word char
  *   8  `\B` NonWordBoundary    the complement of `\b`
  *  16  `\A` InputStart         position 0
  *  32  `\z` InputEnd           the end of the input
  *  64  `\Z` InputEndSansFinal  end of input, or before the final terminator
  *
  * `$` and `\Z` share a test because java compiles both to `Dollar(false)`; likewise `^` and `\A`
  * are both `Begin`, since MULTILINE/UNIX_LINES are not supported yet. Line terminators are
  * java's: `\n`, `\r`, `\r\n`, `\u0085`, `\u2028`, `\u2029`. Word characters are java's default
  * (`UNICODE_CHARACTER_CLASS` off) set for `\b`, which is ASCII: `[A-Za-z0-9_]`. (java also
  * treats a `NON_SPACING_MARK` with a base character as a word character; not implemented.)
  */
private[internal] object EmptyWidth {
    private def isWord(c: Char): Boolean =
        (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_'

    private def isLineTerminator(c: Char): Boolean =
        c == '\n' || c == '\r' || c == '\u0085' || c == '\u2028' || c == '\u2029'

    /** The end of the input, or just before the final terminator, where `\r\n` is one terminator
      * (so the position between `\r` and `\n` is not an end of line). Mirrors java's `Dollar`.
      */
    private def atEndLine(input: CharSequence, pos: Int, len: Int): Boolean =
        if (pos >= len) pos == len
        else if (pos < len - 2) false
        else if (pos == len - 2) input.charAt(pos) == '\r' && input.charAt(pos + 1) == '\n'
        else {
            val c = input.charAt(pos)
            if (c == '\n') !(pos > 0 && input.charAt(pos - 1) == '\r')
            else isLineTerminator(c)
        }

    def test(code: Int, input: CharSequence, pos: Int): Boolean = {
        val len = input.length
        code match {
            case 1 | 16 => pos == 0
            case 2 | 64 => atEndLine(input, pos, len)
            case 32     => pos == len
            case 4 | 8 =>
                val left = pos > 0 && isWord(input.charAt(pos - 1))
                val right = pos < len && isWord(input.charAt(pos))
                if (code == 4) left != right else left == right
            case _ => throw IllegalArgumentException(s"bad empty-width code: $code")
        }
    }
}
