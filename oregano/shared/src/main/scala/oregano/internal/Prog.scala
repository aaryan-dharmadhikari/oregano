/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import scala.quoted.*

final case class Prog(insts: IArray[Inst], start: Int, numCap: Int,
                      prefilter: Prefilter = Prefilter.none) {
    def getInst(pc: Int): Inst = insts(pc)

    /** True when the program contains a zero-width assertion (`^ $ \b \B \A \z \Z`).
      * `RE2Machine` evaluates these in its epsilon closure; callers use the flag where the
      * backtracker's own assertion path is still relevant.
      */
    private[internal] lazy val hasEmptyWidth: Boolean = {
        var i   = 0
        var hit = false
        while (i < insts.length && !hit) { if (insts(i).op == InstOp.EMPTY_WIDTH) hit = true; i += 1 }
        hit
    }

    /** A lazy loop anywhere in the program. The staged fast path refuses these: Backoffs'
      * Theorem 1 is an argument about greedy priority order, so a lazy loop has no soundness
      * proof there and must delegate.
      */
    private[internal] lazy val hasLazyLoop: Boolean = {
        var i   = 0
        var hit = false
        while (i < insts.length && !hit) { if (insts(i).op == InstOp.LOOP_LAZY) hit = true; i += 1 }
        hit
    }

    /** A greedy loop whose body can return to the head without consuming input. The Pike
      * VM's queue order is not Java's priority order for that shape: `(a|b*?)*` on `"ab"`
      * matches `"ab"` in the Pike VM and in PCRE/Python, but java's leftmost match is `"a"`.
      * Callers that promise java parity for `find`/`split`/prefix captures use the CPS
      * matcher for these programs; full-match verdict and captures stay on the Pike VM
      * when that is cheaper.
      */
    private[internal] lazy val hasGuardedGreedyLoop: Boolean = {
        var i = 0
        var hasLoop = false
        while (i < numInst && !hasLoop) {
            val op = insts(i).op
            if (op == InstOp.LOOP || op == InstOp.LOOP_LAZY) hasLoop = true
            i += 1
        }
        hasLoop && ProgAnalysis.loopSafety(this).exists { f =>
            f.kind == ProgAnalysis.LoopKind.Guarded && insts(f.pc).op == InstOp.LOOP
        }
    }
    def numInst: Int = insts.length

    /** Dense id per LOOP or LOOP_LAZY instruction, plus the number of loops, computed once
      * for the program and read-only afterwards. `_1(pc)` is the id of a loop instruction
      * (0 for every other pc, which must not be read) and `_2` is the number of ids, so a
      * matcher can index its per-loop trail by id without rebuilding this each call.
      *
      * A lazy loop needs its own id exactly as a greedy one does. When this table only
      * counted `LOOP`, every `LOOP_LAZY` in a program shared id 0, so the `loopEntry` guard
      * of an outer lazy loop fired against an inner one at the same position: `(a*?b*?)*?b`
      * failed a full match of `"aaabbb"` that java and the Pike VM accept.
      */
    private[internal] lazy val loopTable: (Array[Int], Int) = {
        val ids = new Array[Int](numInst)
        var n = 0
        var i = 0
        while (i < numInst) {
            val op = insts(i).op
            if (op == InstOp.LOOP || op == InstOp.LOOP_LAZY) { ids(i) = n; n += 1 }
            i += 1
        }
        (ids, n)
    }

    def skipNop(pc: Int): Inst = {
        var i = insts(pc)
        var currentPc = pc
        while (i.op == InstOp.NOP || i.op == InstOp.CAPTURE) {
            currentPc = i.out
            i = insts(currentPc)
        }
        i
    }

    def appendCodePoint(sb: StringBuilder, codePoint: Int): Unit = {
        if (Character.isBmpCodePoint(codePoint)) sb.append(codePoint.toChar)
        else {
        sb.append(Character.highSurrogate(codePoint))
        sb.append(Character.lowSurrogate(codePoint))
        }
    }

    def prefix: (String, Boolean) = {
        val sb = new StringBuilder
        var i = skipNop(start)

        if (!i.op.isRuneOp || i.runes.length != 1) ("", i.op == InstOp.MATCH)
        else {
            while (i.op.isRuneOp && i.runes.length == 1) {
                appendCodePoint(sb, i.runes(0))
                i = skipNop(i.out)
            }
            (sb.toString, i.op == InstOp.MATCH)
        }
    }

    // FIXME: tail recursion
    def startCond: Int = {
        var flag = 0
        var pc = start

        while (true) {
        val i = insts(pc)
        i.op match
            case InstOp.EMPTY_WIDTH          => flag |= i.arg; pc = i.out
            case InstOp.FAIL                 => return -1
            case InstOp.CAPTURE | InstOp.NOP => pc = i.out
            case _                           => return flag
        }
        flag
    }

    def next(l: Int): Int = {
        val i = insts(l >> 1)
        if (l & 1) == 0 then i.out else i.arg
    }

    override def toString: String = insts.zipWithIndex
                                         .map { (inst, pc) =>
                                             val mark = if pc == start then "*" else ""
                                             f"$pc$mark%-3s  ${inst.toString}"
                                         }
                                         .mkString("\n")
}

object Prog {
    given ToExpr[Prog] {
        def apply(prog: Prog)(using Quotes): Expr[Prog] = {
            val instExprs: Expr[Seq[Inst]] = Expr.ofSeq(prog.insts.toSeq.map(Expr(_)))
            val pfExpr = Expr(prog.prefilter)
            '{Prog(IArray.from($instExprs), ${Expr(prog.start)}, ${Expr(prog.numCap)}, $pfExpr)}
        }
    }
}
