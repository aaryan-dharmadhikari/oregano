/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

/** Static control-flow analysis over the flat [[Prog]] instruction graph.
  *
  * The Prog emitted by [[ProgramCompiler]] is a directed graph: `out`/`arg` are the
  * successor(s) of an instruction (one for the straight-line and consuming opcodes, two
  * for `ALT`/`ALT_MATCH`/`LOOP`), and `MATCH`/`FAIL` are terminal. Only the four rune
  * opcodes (`RUNE`, `RUNE1`, `RUNE_ANY`, `RUNE_ANY_NOT_NL`) advance the input position,
  * which is monotone, so a `LOOP` can spin forever **iff** its head can reach itself
  * through a path of zero-width instructions only. Every iteration of such a path leaves
  * the position unchanged, and the loop repeats the same path indefinitely.
  *
  * The analysis classifies every `LOOP` instruction as one of:
  *   - [[ProgAnalysis.LoopKind.Consumes]]: no zero-width cycle through the head exists, so
  *     each iteration consumes at least one character and the loop runs at most
  *     `input.length` times;
  *   - [[ProgAnalysis.LoopKind.Guarded]]: a zero-width cycle does exist (the body is
  *     nullable), so termination rests on the runtime empty-iteration guard
  *     (`loopEntry` in [[BacktrackVM]], the `next != p` check in the recursive matchers) —
  *     said explicitly rather than pretending the loop consumes;
  *   - [[ProgAnalysis.LoopKind.Unreachable]]: the head cannot be entered from `prog.start`
  *     at all.
  *
  * The search for the zero-width cycle is restricted to the head's *natural loop*,
  * `{n | head dominates n and n can reach head}`. The dominance restriction is what keeps
  * an inner loop honest: in `((a*)b)*c` the inner `a*` can reach itself at zero cost only
  * by leaving through its exit, running the enclosing iteration and being re-entered by
  * the outer back edge — but the enclosing head is not dominated by the inner head, so
  * that path is not an iteration of the inner loop. (The outer loop, whose body really is
  * nullable, is the one that gets flagged.)
  *
  * Pure and stdlib-only: no mutation of the Prog, no dependencies beyond the standard
  * library, and findings are sorted by instruction index so output is deterministic.
  */
object ProgAnalysis {

    /** How a `LOOP` instruction is classified by [[loopSafety]]. */
    enum LoopKind {
        case Consumes, Guarded, Unreachable

        /** True when the loop is `Consumes` or `Guarded` — i.e. it is not dead code. */
        def isLive: Boolean = this match {
            case Consumes | Guarded => true
            case Unreachable        => false
        }
    }

    /** One finding per `LOOP` instruction.
      *
      * @param pc   instruction index of the loop head
      * @param kind the classification
      * @param cycle for `Guarded`, the instruction indices of a shortest zero-width cycle
      *              through the head, starting and ending at `pc` (empty otherwise)
      * @param cycleOps the opcode names on that cycle, aligned with `cycle` (empty otherwise)
      */
    final case class LoopFinding(
        pc: Int,
        kind: LoopKind,
        cycle: List[Int],
        cycleOps: List[String]
    ) {
        def describe: String = kind match {
            case LoopKind.Consumes => s"loop at pc $pc consumes input on every iteration"
            case LoopKind.Unreachable => s"loop at pc $pc is unreachable from prog.start"
            case LoopKind.Guarded =>
                val path = cycle.zip(cycleOps).map((q, op) => s"$q:$op").mkString(" -> ")
                s"loop at pc $pc has a nullable body ($path); termination relies on the " +
                    "runtime empty-iteration guard"
        }
    }

    /** Classify every loop instruction (`LOOP` or `LOOP_LAZY`) in `prog`, ordered by pc. */
    def loopSafety(prog: Prog): List[LoopFinding] = {
        val succ = successors(prog)
        val preds = predecessors(succ)
        val reachable = closure(succ, Set(prog.start))

        val reachablePreds = preds.view.mapValues(_.filter(reachable.contains)).toMap
        val dom = dominators(reachable.toList.sorted, prog.start, reachablePreds)

        (0 until prog.numInst).toList
            .filter(pc => prog.getInst(pc).op == InstOp.LOOP || prog.getInst(pc).op == InstOp.LOOP_LAZY)
            .map { pc =>
                if (!reachable.contains(pc)) LoopFinding(pc, LoopKind.Unreachable, Nil, Nil)
                else {
                    val canReachHead = closure(preds, Set(pc))
                    val loopNodes = canReachHead.filter(n => dom.getOrElse(n, Set.empty).contains(pc))
                    zeroWidthCycle(prog, succ, pc, loopNodes) match {
                        case None => LoopFinding(pc, LoopKind.Consumes, Nil, Nil)
                        case Some(path) =>
                            LoopFinding(pc, LoopKind.Guarded, path, path.map(q => prog.getInst(q).op.toString))
                    }
                }
            }
    }

    /** Throw unless every loop in `prog` is `Consumes` or `Guarded`.
      *
      * An `Unreachable` loop fails this check on purpose: [[ProgramCompiler]] never emits
      * dead instructions, so a dead loop in compiled output is a code-generation bug, not a
      * harmless one. Message is a readable, one-line-per-loop description.
      */
    def assertSafe(prog: Prog): Unit = {
        val unsafe = loopSafety(prog).filterNot(_.kind.isLive)
        if (unsafe.nonEmpty) {
            val details = unsafe.map(f => s"  ${f.describe}").mkString("\n")
            throw new IllegalStateException(
                s"prog is not loop-safe: ${unsafe.size} loop(s) neither consume input nor have a " +
                    s"runtime guard\n$details"
            )
        }
    }

    // ---- CFG construction -------------------------------------------------------------

    /** Successors of every instruction: two for forks, none for terminals, one otherwise. */
    private def successors(prog: Prog): Map[Int, List[Int]] = {
        val n = prog.numInst
        def inRange(pc: Int): Boolean = pc >= 0 && pc < n
        (0 until n).iterator.map { pc =>
            val i = prog.getInst(pc)
            val ss = i.op match {
                case InstOp.MATCH | InstOp.FAIL => Nil
                // both fields are real targets: whichever edge is the body and whichever the
                // exit is not recoverable from a bare Prog, so the analysis is edge-symmetric
                case InstOp.ALT | InstOp.ALT_MATCH | InstOp.LOOP | InstOp.LOOP_LAZY =>
                    List(i.out, i.arg).filter(inRange).distinct
                case _                                           => List(i.out).filter(inRange)
            }
            pc -> ss
        }.toMap
    }

    private def predecessors(succ: Map[Int, List[Int]]): Map[Int, List[Int]] = {
        val inverted = succ.foldLeft(Map.empty[Int, List[Int]]) { case (acc, (from, tos)) =>
            tos.foldLeft(acc)((acc2, to) => acc2.updated(to, from :: acc2.getOrElse(to, Nil)))
        }
        inverted.view.mapValues(_.sorted).toMap
    }

    /** Least fixed point of `succ` from `init`. */
    private def closure(succ: Map[Int, List[Int]], init: Set[Int]): Set[Int] = {
        var seen = init
        var frontier = init
        while (frontier.nonEmpty) {
            val next = frontier.flatMap(pc => succ.getOrElse(pc, Nil)).filterNot(seen.contains)
            seen = seen ++ next
            frontier = next
        }
        seen
    }

    /** Classic iterative dominator computation over the reachable subgraph. */
    private def dominators(
        nodes: List[Int],
        start: Int,
        preds: Map[Int, List[Int]]
    ): Map[Int, Set[Int]] = {
        val all = nodes.toSet
        var dom = nodes.iterator.map(pc => pc -> (if (pc == start) Set(pc) else all)).toMap
        var changed = true
        while (changed) {
            changed = false
            for (pc <- nodes if pc != start) {
                val ps = preds.getOrElse(pc, Nil)
                val strict =
                    if (ps.isEmpty) Set.empty
                    else ps.map(q => dom(q)).reduce((a, b) => a & b)
                val next = strict + pc
                if (next != dom(pc)) {
                    dom = dom.updated(pc, next)
                    changed = true
                }
            }
        }
        dom
    }

    // ---- spin detection ---------------------------------------------------------------

    /** A shortest zero-width cycle from `head` back to `head` inside `loopNodes`, if any.
      *
      * Zero-width means every instruction on the path is a non-rune opcode, so the input
      * position is unchanged when the loop arrives back at its head: the iteration matched
      * empty and would be repeated forever without the runtime guard.
      */
    private def zeroWidthCycle(
        prog: Prog,
        succ: Map[Int, List[Int]],
        head: Int,
        loopNodes: Set[Int]
    ): Option[List[Int]] = {
        def zeroSucc(pc: Int): List[Int] =
            if (prog.getInst(pc).op.isRuneOp) Nil
            else succ.getOrElse(pc, Nil).filter(loopNodes.contains).sorted

        var queue: List[List[Int]] = zeroSucc(head).map(next => List(head, next))
        var seen: Set[Int] = Set(head)
        var found: Option[List[Int]] = None
        while (found.isEmpty && queue.nonEmpty) {
            val path = queue.head
            queue = queue.tail
            val pc = path.last
            if (pc == head) found = Some(path)
            else if (!seen.contains(pc)) {
                seen = seen + pc
                queue = queue ::: zeroSucc(pc).map(next => path :+ next)
            }
        }
        found
    }
}
