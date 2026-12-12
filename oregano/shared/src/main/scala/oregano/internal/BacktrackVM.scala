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
    /** Anchored full match: the match must start at 0 and finish at the end of the input. */
    def matches(prog: Prog, input: CharSequence): Boolean = {
        if (!prog.prefilter.mayFullMatch(input)) return false
        val (loopId, numLoops) = prog.loopTable
        run(prog, loopId, numLoops, input, 0, anchorEnd = true)
    }

    /** `Matcher.find()`-style search: a match may start at any position and end anywhere. */
    def find(prog: Prog, input: CharSequence): Boolean = {
        if (!prog.prefilter.mayContainMatch(input)) return false
        val (loopId, numLoops) = prog.loopTable
        val len = input.length
        var start = 0
        while (start <= len) {
            if (run(prog, loopId, numLoops, input, start, anchorEnd = false)) return true
            start += 1
        }
        false
    }

    private def run(prog: Prog, loopId: Array[Int], numLoops: Int,
                    input: CharSequence, start: Int, anchorEnd: Boolean): Boolean = {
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
        var sp = 0
        def push(pc: Int, pos: Int, loop: Int, saved: Int): Unit = {
            if (sp == cap) {
                cap *= 2
                csPc    = java.util.Arrays.copyOf(csPc, cap)
                csPos   = java.util.Arrays.copyOf(csPos, cap)
                csLoop  = java.util.Arrays.copyOf(csLoop, cap)
                csSaved = java.util.Arrays.copyOf(csSaved, cap)
            }
            csPc(sp) = pc; csPos(sp) = pos; csLoop(sp) = loop; csSaved(sp) = saved
            sp += 1
        }

        var pc = prog.start
        var pos = start
        var matched = false
        var done = false
        while (!done) {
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
                        loopEntry(id) = pos
                        push(inst.arg, pos, id, saved)      // exit alternative (restores loopEntry)
                        pc = inst.out                       // greedily enter the body
                    }
            }
            if (fail) {
                if (sp > 0) {
                    sp -= 1
                    pc = csPc(sp); pos = csPos(sp)
                    if (csLoop(sp) >= 0) loopEntry(csLoop(sp)) = csSaved(sp)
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
