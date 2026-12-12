/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import scala.quoted.*
import cats.collections.Diet

// TODO: does this belong here, is it private or public?
/*final case class MatchResult(input: CharSequence, matches: Array[Int]) {
    def start(group: Int): Int = matches(2 * group)
    def end(group: Int): Int = matches(2 * group + 1)
    def group(group: Int): String = input.subSequence(start(group), end(group)).toString
}*/

// // essentially copy matchRuneExpr; todo: use a common function?
private def dietContains(diet: Diet[Int])(using Quotes): Expr[Int] => Expr[Boolean] = {
    val runes: List[Int] = Utils.dietToRanges(diet)

    val pairs: List[(Int, Int)] = runes.grouped(2).collect { case List(lo, hi) => (lo, hi) }.toList

    (r: Expr[Int]) => {
        val conditions: List[Expr[Boolean]] = pairs.map { (lo, hi) =>
            if lo == hi then '{ $r == ${Expr(lo)} }
            else '{ $r >= ${Expr(lo)} && $r <= ${Expr(hi)} }
        }
        conditions.reduceLeft((a, b) => '{ $a || $b })
    }
}

/** LEGACY. The staged Prog backtracking matcher (`BacktrackingProgMatcher`) now handles
  * the full supported syntax and is what the macro stages (see macro.scala). `CPSMatcher`
  * is no longer routed to in production; it is retained as an independent differential-test
  * oracle (it operates directly on `Pattern`, not the `Prog` IR, so it is a genuinely
  * separate implementation against which Prog's behaviour is checked). See
  * docs/backoffs-completeness.md ("CPSMatcher the engine: redundant").
  */
private[oregano] object CPSMatcher {
    private def compile(p: Pattern, input: Expr[CharSequence], noCaps: Int, pos: Expr[Int], cont: Expr[Int] => Expr[Int], groupsExpr: Option[Expr[Array[Int]]])(using Quotes): Expr[Int] = p match {
        case Pattern.Lit(c) => '{if $pos < $input.length && $input.charAt($pos) == ${Expr(c)} then ${cont('{ $pos + 1 })} else -1}
        case Pattern.Class(diet) =>
            val runeCheck: Expr[Int] => Expr[Boolean] = dietContains(diet)
            val condExpr: Expr[Boolean] = runeCheck('{ $input.charAt($pos).toInt })
            '{if $pos < $input.length && $condExpr then ${ cont('{ $pos + 1 }) } else -1}
        case Pattern.Cat(ps) => ps.foldRight(cont)((sub, next) => (p: Expr[Int]) => compile(sub, input, noCaps, p, next, groupsExpr))(pos)
        case Pattern.Alt(p1, p2) =>
            val left  = compile(p1, input, noCaps, pos, cont, groupsExpr)
            val right = compile(p2, input, noCaps, pos, cont, groupsExpr)
            '{ val lp = $left; if lp >= 0 then lp else $right }

        case Pattern.Rep0(sub, _, lazyQ) => '{
            def self(p: Int): Int =
                // Empty-match iteration (next == p): don't recurse (infinite loop) and don't
                // return -1 (that would unwind the empty iteration's captures). Run the loop
                // exit at that position so the final empty iteration's group writes survive,
                // matching java/PCRE last-iteration-wins semantics (see BacktrackingProgMatcher).
                val step = ${compile(sub, input, noCaps, 'p, (next: Expr[Int]) => '{ if $next != p then self($next) else ${cont(next)} }, groupsExpr)}
                if step >= 0 then step else ${cont('p)}
            if ${Expr(lazyQ)} then {
                // Lazy is the same recursion with the exit tried first. When the body matches empty
                // the exit has already failed, so returning -1 abandons that iteration -- recursing
                // would not terminate and re-running the exit would repeat a failure.
                def lazySelf(p: Int): Int = {
                    val exit = ${cont('p)}
                    if exit >= 0 then exit
                    else ${compile(sub, input, noCaps, 'p, (next: Expr[Int]) => '{ if $next != p then lazySelf($next) else -1 }, groupsExpr)}
                }
                lazySelf($pos)
            } else self($pos)
        }

        case Pattern.Capture(idx, sub) => groupsExpr match {
            case Some(groupsExpr) if idx < noCaps =>
                val startIdx = Expr(2 * idx)
                val endIdx   = Expr(2 * idx + 1)

                val newCont: Expr[Int] => Expr[Int] = (endPos: Expr[Int]) => '{
                    val savedEnd = $groupsExpr($endIdx)
                    $groupsExpr($endIdx) = $endPos
                    val res = ${ cont(endPos) }
                    if (res >= 0) res
                    else {
                        $groupsExpr($endIdx) = savedEnd
                        -1
                    }
                }

                val inner = compile(sub, input, noCaps, pos, newCont, Some(groupsExpr))

                '{
                    val savedStart = $groupsExpr($startIdx)
                    $groupsExpr($startIdx) = $pos
                    val res = $inner
                    if (res >= 0) res
                    else {
                        $groupsExpr($startIdx) = savedStart
                        -1
                    }
                }
            case _ => compile(sub, input, noCaps, pos, cont, None)
        }

        // NOTE: staged empty-width assertions are not implemented: only the runtime path tests
        // them (see `EmptyWidth` in BacktrackVM.scala). `BacktrackingProgMatcher`, which is what
        // the macro emits, still ignores `EMPTY_WIDTH` too.
        case Pattern.Emp(_) => quotes.reflect.report.errorAndAbort(
            "zero-width assertions (^ $ \\b \\B \\A \\z \\Z) are not supported by the staged CPS matcher: they are runtime-only"
        )
    }

    def genMatcherPattern(pattern: Pattern)(using Quotes): Expr[CharSequence => Boolean] = '{ (input: CharSequence) =>
        val result = ${compile(pattern, 'input, 0, '{ 0 }, (i: Expr[Int]) => '{ if $i == input.length then $i else -1 }, None)}
        result == input.length
    }

    def genMatcherPatternWithCaps(pattern: Pattern, numGroups: Int)(using Quotes): Expr[CharSequence => Option[Array[Int]]] = '{ (input: CharSequence) =>
        val inputLen = input.length
        val groups = Array.fill(${Expr(numGroups * 2)})(-1)
        groups(0) = 0

        val result = ${compile(pattern, 'input, numGroups, '{0}, (i: Expr[Int]) => '{ if $i == inputLen then $i else -1 }, Some('groups))}

        if (result == inputLen) {
            groups(1) = result
            Some(groups)
        }
        else None
    }

    def genPrefixFinderPattern(pattern: Pattern, numGroups: Int)(using Quotes): Expr[(Int, CharSequence) => Int] = '{ (startPos: Int, input: CharSequence) =>
        ${compile(pattern, 'input, numGroups, 'startPos, identity, None)}
    }

    // FIXME: this seems to be only used with tests, can the tests just use the staging? perhaps runtime staging?
    private def makeMatcher(pattern: Pattern, numGroups: Int, budget: Long = -1L)(input: CharSequence, startPos: Int, anchorEnd: Boolean): Option[Array[Int]] = {
        var steps = 0L
        def spend(): Unit = {
            if (budget >= 0) {
                steps += 1
                if (steps > budget) throw new BudgetExceeded
            }
        }
        val inputLen = input.length
        val groups: Array[Int] = Array.fill(numGroups * 2)(-1)
        groups(0) = startPos

        val endCont: (Int, Array[Int]) => Int =
            if anchorEnd then (i, _) => if i == inputLen then i else -1
            else (i, _) => if i != -1 then i else -1 // no specific end condition, just return the position

        def compile(p: Pattern)(cont: (Int, Array[Int]) => Int): (Int, Array[Int]) => Int = p match {
            case Pattern.Lit(c)      => (pos, groups) => { spend(); if pos < inputLen && input.charAt(pos) == c.toChar then cont(pos + 1, groups) else -1 }
            case Pattern.Class(diet) => (pos, groups) => { spend(); if pos < inputLen && diet.contains(input.charAt(pos).toInt) then cont(pos + 1, groups) else -1 }
            case Pattern.Emp(code)   => (pos, groups) => { spend(); if EmptyWidth.test(code, input, pos) then cont(pos, groups) else -1 }
            case Pattern.Cat(ps)     => ps.foldRight(cont)((sub, acc) => compile(sub)(acc))
            case Pattern.Alt(l, r) =>
                val left = compile(l)(cont)
                val right = compile(r)(cont)
                (pos, groups) => {
                    val lp = left(pos, groups)
                    if lp >= 0 then lp else right(pos, groups)
                }

            case Pattern.Rep0(sub, _, lazyQ) =>
                def loop(pos: Int, groups: Array[Int]): Int = {
                    val step = compile(sub) { (nextPos, _) =>
                        if (nextPos != pos) {
                            val rec = loop(nextPos, groups)
                            if rec >= 0 then rec else -1
                        }
                        // empty match: exit here (keeping this iteration's captures) rather than
                        // returning -1 (which unwinds them) — java last-iteration-wins semantics
                        else cont(nextPos, groups)
                    }

                    val out = step(pos, groups)
                    if out >= 0 then out else cont(pos, groups)
                }

                def lazyLoop(pos: Int, groups: Array[Int]): Int = {
                    val exit = cont(pos, groups)
                    if exit >= 0 then exit
                    else compile(sub) { (nextPos, _) =>
                        if (nextPos != pos) lazyLoop(nextPos, groups) else -1
                    }(pos, groups)
                }

                if (lazyQ) lazyLoop else loop

            case Pattern.Capture(idx, sub) =>
                val inner = compile(sub) { (endPos, _) =>
                    val savedEnd = groups(2 * idx + 1)
                    groups(2 * idx + 1) = endPos
                    val result = cont(endPos, groups)
                    if (result >= 0) result
                    else {
                        groups(2 * idx + 1) = savedEnd
                        -1
                    }
                }

                (pos, groups) => {
                    val savedStart = groups(2 * idx)
                    groups(2 * idx) = pos
                    val result = inner(pos, groups)
                    if (result >= 0) result
                    else {
                        groups(2 * idx) = savedStart
                        -1
                    }
                }
        }

        val entryFn = compile(pattern)(endCont)
        val matched = entryFn(startPos, groups)
        if (matched >= 0) {
            groups(1) = matched
            Some(groups)
        }
        else None
    }

    private final class BudgetExceeded extends scala.util.control.ControlThrowable

    /** Steps per call, scaled like `BacktrackVM.budgetFor`: a linear search needs
      * O(n · pattern) steps, so a flat number is wrong in both directions. The node
      * count is a stand-in for instruction count -- cheap to compute and monotone in
      * what it is standing in for.
      */
    private def budgetFor(pattern: Pattern, len: Int): Long = {
        val linear = 8L * (len.toLong + 1L) * (nodeCount(pattern).toLong + 1L)
        if (linear < 20000L) 20000L else linear
    }

    private def nodeCount(p: Pattern): Int = p match {
        case Pattern.Lit(_) | Pattern.Class(_) | Pattern.Emp(_) => 1
        case Pattern.Cat(ps)                                    => ps.foldLeft(1)((n, q) => n + nodeCount(q))
        case Pattern.Alt(l, r)                                  => 1 + nodeCount(l) + nodeCount(r)
        case Pattern.Rep0(x, _, _)                                 => 1 + nodeCount(x)
        case Pattern.Capture(_, x)                              => 1 + nodeCount(x)
    }

    private def hasEmptyWidth(p: Pattern): Boolean = p match {
        case Pattern.Emp(_)      => true
        case Pattern.Lit(_) | Pattern.Class(_) => false
        case Pattern.Cat(ps)     => ps.exists(hasEmptyWidth)
        case Pattern.Alt(l, r)   => hasEmptyWidth(l) || hasEmptyWidth(r)
        case Pattern.Rep0(x, _, _)  => hasEmptyWidth(x)
        case Pattern.Capture(_, x) => hasEmptyWidth(x)
    }

    /** The linear engine, as `matches` or as `lookingAt` (which is a full match of a
      * prefix, so it is one anchored run per candidate end, longest first).
      */
    private def linearMatch(pattern: Pattern, numGroups: Int, input: CharSequence, anchorEnd: Boolean): Boolean = {
        val prog = ProgramCompiler.compileRegexp(pattern, numGroups)
        if (anchorEnd) RE2Machine(prog).matches(input)
        else {
            var end = input.length
            while (end >= 0) {
                if (RE2Machine(prog).matches(input.subSequence(0, end))) return true
                end -= 1
            }
            false
        }
    }

    def matchesWithCaps(pattern: Pattern, numGroups: Int, input: CharSequence): Option[Array[Int]] =
        if (!Prefilter.of(pattern).mayFullMatch(input)) None
        else budgetedCaps(pattern, numGroups, input)

    /** Test hook: the same capture search with the budget chosen by the caller, so the
      * hand-off can be exercised without waiting for a real blow-up.
      */
    private[internal] def matchesWithCapsBudget(pattern: Pattern, numGroups: Int, input: CharSequence, budget: Long): Option[Array[Int]] =
        try makeMatcher(pattern, numGroups, budget)(input, 0, anchorEnd = true)
        catch {
            case _: BudgetExceeded =>
                if (hasEmptyWidth(pattern)) makeMatcher(pattern, numGroups, -1L)(input, 0, anchorEnd = true)
                else RE2Machine(ProgramCompiler.compileRegexp(pattern, numGroups)).matchesWithCaps(input)
        }

    /** Budgeted capture search: the Pike VM threads a capture array per thread, so it can
      * answer this too -- that is what makes the hand-off possible for captures and not
      * just for verdicts.
      */
    private def budgetedCaps(pattern: Pattern, numGroups: Int, input: CharSequence): Option[Array[Int]] = {
        val budget = budgetFor(pattern, input.length)
        try makeMatcher(pattern, numGroups, budget)(input, 0, anchorEnd = true)
        catch {
            case _: BudgetExceeded =>
                if (hasEmptyWidth(pattern)) makeMatcher(pattern, numGroups, -1L)(input, 0, anchorEnd = true)
                else RE2Machine(ProgramCompiler.compileRegexp(pattern, numGroups)).matchesWithCaps(input)
        }
    }

    def matches(pattern: Pattern, numGroups: Int, input: CharSequence): Boolean =
        budgeted(pattern, numGroups, input, anchorEnd = true)

    /** `Matcher.lookingAt()`: anchored at the start, free at the end — the semantics
      * behind `findPrefixOf`, exposed so it can be checked on generated programs
      * rather than only through the compile-time macro.
      */
    def findPrefix(pattern: Pattern, numGroups: Int, input: CharSequence): Boolean =
        if (!Prefilter.of(pattern).mayStartMatch(input)) false
        else budgeted(pattern, numGroups, input, anchorEnd = false)

    /** `lookingAt` with captures: the match must start at 0, and may end anywhere. */
    def prefixCaps(pattern: Pattern, numGroups: Int, input: CharSequence): Option[Array[Int]] =
        if (!Prefilter.of(pattern).mayStartMatch(input)) None
        else makeMatcher(pattern, numGroups)(input, 0, anchorEnd = false)

    /** One unanchored Pike VM pass from `from`, captures included.
      *
      * `None` means the program could not be lowered (a zero-width assertion), so the caller
      * must use the CPS matcher; `Some(None)` means the machine ran and found nothing.
      * Lives here rather than in `Regex` because `RE2Machine.find` is `private[internal]`.
      */
    private[oregano] def re2FindCaps(prog: Prog, input: CharSequence, from: Int): Option[Option[Array[Int]]] =
        if (from > input.length) Some(None)
        else
            try {
                val m   = RE2Machine(prog)
                val sub = input.subSequence(from, input.length)
                if (!m.find(sub)) Some(None)
                else {
                    val c = m.submatches
                    var i = 0
                    while (i < c.length) { if (c(i) >= 0) c(i) += from; i += 1 }
                    Some(Some(c))
                }
            }
            catch { case _: Throwable => None }

    /** `find` with captures: the leftmost match starting at or after `from`, ending anywhere. */
    def findCaps(pattern: Pattern, numGroups: Int, input: CharSequence, from: Int): Option[Array[Int]] = {
        val len = input.length
        var pos = from
        while (pos <= len) {
            val r = makeMatcher(pattern, numGroups)(input, pos, anchorEnd = false)
            if (r.isDefined) return r
            pos += 1
        }
        None
    }

    /** Run the CPS matcher under a step budget; hand over to the linear engine when it is
      * exhausted. Zero-width assertions stay on the CPS path here: the unanchored
      * `linearMatch` below truncates the input, which would change `^`/`\b` context, so the
      * Pike VM's new assertion support is used through `BacktrackVM` instead.
      */
    private def budgeted(pattern: Pattern, numGroups: Int, input: CharSequence, anchorEnd: Boolean): Boolean = {
        // the necessary condition first: without it, a rejected input still costs the full
        // step budget before the linear engine confirms what the filter already knew
        if (!Prefilter.of(pattern).mayContainMatch(input)) return false
        try makeMatcher(pattern, numGroups, budgetFor(pattern, input.length))(input, 0, anchorEnd).isDefined
        catch {
            case _: BudgetExceeded =>
                if (hasEmptyWidth(pattern)) makeMatcher(pattern, numGroups, -1L)(input, 0, anchorEnd).isDefined
                else linearMatch(pattern, numGroups, input, anchorEnd)
        }
    }

    /** `Matcher.find()`: the leftmost match anywhere, i.e. try every start position in turn. */
    def find(pattern: Pattern, numGroups: Int, input: CharSequence): Boolean = {
        // the same necessary condition, at the cheapest level: the input must at least be
        // long enough and contain the required literals, or no start position can work
        if (!Prefilter.of(pattern).mayContainMatch(input)) return false
        val len = input.length
        var start = 0
        while (start <= len) {
            if (makeMatcher(pattern, numGroups)(input, start, anchorEnd = false).isDefined) return true
            start += 1
        }
        false
    }
}
