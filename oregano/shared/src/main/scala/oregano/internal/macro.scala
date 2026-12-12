/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import scala.quoted.*

private [oregano] def compileMacro(s: String)(using Quotes): Expr[oregano.Regex[?]] = {
    import quotes.reflect.report
    parse(s) match
        case Right(ast) =>
            // report.info(s"$ast")
            // val patternResult = Pattern.compile(ast)
            val PatternResult(p, groupCount, _) = Pattern.compile(ast)
            // report.info(s"expr: $s\nParsley AST: ${ast.toString}\nPattern: ${patternResult.pattern}, groupCount: ${patternResult.groupCount}")
            val prog = ProgramCompiler.compileRegexp(p, groupCount)
            // report.info(s"Prog:\n$prog")
            //val liftedProgExpr = Expr(prog)
            // println(s"Prog:\n$prog")

            // The staged Prog backtracking matcher now handles the full supported syntax,
            // including nested loops and variable-width alternation under repetition: it
            // uses the flat Backoffs fast-path for fixed-width unambiguous loop bodies and a
            // recursive continuation-threaded path otherwise (see `bodyNeedsRecursivePath`
            // and docs/backoffs-completeness.md). There is no longer a class of patterns that
            // needs the CPS fallback, so we always stage Prog. (`CPSMatcher` survives only as
            // a differential-test oracle.)
            // Staging is not always possible: the continuation is threaded by splicing,
            // so an alternation duplicates it into both branches and the generated code
            // size is exponential in the number of alternations along a path. `(a?){12}b`
            // is twelve nested alternations and used to exhaust the compiler's heap.
            // When the expansion blows the budget, fall back to the runtime matcher
            // instead of failing the build: `X.regex` should always produce something
            // that works, and the runtime matcher is correct, just not specialised.
            val staged: Option[(Expr[CharSequence => Option[Array[Int]]],
                                Expr[CharSequence => Boolean],
                                Expr[(Int, CharSequence) => Int])] =
                try Some((BacktrackingProgMatcher.genMatcherWithCaps(prog, s),
                          BacktrackingProgMatcher.genMatcher(prog, s),
                          BacktrackingProgMatcher.genPrefixFind(prog, s)))
                catch {
                    case e: BacktrackingProgMatcher.StagedTooLarge =>
                        report.warning(s"pattern is too large to stage (${e.getMessage}); " +
                            "using the runtime matcher for it")
                        None
                }

            // an early exit keeps the rest of this branch at its existing indentation
            staged match
                case None    => return '{ oregano.Regex.runtime(${Expr(s)}) }
                case Some(_) => ()

            val (capsE, matchesE, prefixE) = staged.get

            val backtrackingMatcherWithCapsExpr: Expr[CharSequence => Option[Array[Int]]] = capsE

            val backtrackingMatcherExpr: Expr[CharSequence => Boolean] = matchesE

            val backtrackingPrefixFinderExpr: Expr[(Int, CharSequence) => Int] = prefixE

            // `findFirstIn` and `split` walk the input a start position at a time, calling
            // the prefix finder at each one. For a program the staged backtracker cannot
            // handle linearly, that call delegates to CPS's prefix matcher -- which restarts
            // the search at every position, so the whole scan is n backtracking runs
            // (measured: 49 ms on `(?:a+)+b` at n=1024). Delegating these two methods as a
            // whole instead lets the Pike VM do one unanchored pass (1.2 ms, and flat).
            val linearScan: Boolean = BacktrackingProgMatcher.isLinearlySearchable(prog)
            val linearScanE: Expr[Boolean] = Expr(linearScan)
            // One runtime engine per generated class, not one per call: building it compiles the
            // pattern again (parse, program, prefilter) and cost ~20-25 ms per call on `(.*)*b`
            // -- far more than the search it is delegating to, and the reason delegating looked
            // slower than staging. Users hoist their regexes; the generated code does the same.
            // The field is `rt` below, and the delegation sites call it directly (`rt.findFirstIn`)
            // rather than splicing an expression, which would inline a fresh engine per call.
            val rtE: Expr[oregano.Regex[List[String]]] = '{ oregano.Regex.runtimeEngine(${Expr(s)}) }
            // useful for debugging:
            // val backtrackCPSMatcherExpr = CPSMatcher.genMatcherPattern(p)
            // val backtrackingCPSMatcherWithCaps = CPSMatcher.genMatcherPatternWithCaps(p, groupCount)
            // val backtrackProgMatcherExpr = BacktrackingProgMatcher.genMatcher(prog)
            // val backtrackProgMatcherWithCaps = BacktrackingProgMatcher.genMatcherWithCaps(prog)

            // Linear matching stuff (TODO: how do we want to do this in practice?)
            /*
            var linearMatcherExpr = StagedMachine.generateStepLoop(prog)
            val willBeLinearStaged = Utils.countNodes(linearMatcherExpr) < 4500 // heuristic
            if (!willBeLinearStaged) report.warning(s"Matcher for $s is too large, will not be linear staged")
                // set linearMatcherExpr to just use runtime
                linearMatcherExpr = '{ (m: RE2Machine, input: CharSequence) =>
                m.matches(input)
            }
            */

            // for testing:
            // val nodeCount = Utils.countNodes(backtrackingMatcherExpr)
            // println(s"regex: $s counted nodes: $nodeCount, numInst: ${prog.numInst}")
            // val nodeCountWithCaps = Utils.countNodes(backtrackProgMatcherWithCaps)
            // println(s"regex: $s counted nodes: $nodeCountWithCaps, numInst: ${prog.numInst}")
            '{
                new oregano.Regex[List[String]] {
                    // the necessary conditions, spliced in once and shared by every entry point
                    private val pf = ${Expr(prog.prefilter)}
                    // the delegation target, built once (see rtE): constructing it per call
                    // compiles the pattern again and dominates the search it is meant to save.
                    // `@unused`: for a pattern that is linearly searchable the delegation branch
                    // is dead code (`linearScan` is a literal), so the field has no reader there.
                    @scala.annotation.unused
                    private lazy val rt = $rtE
                    //val prog = $liftedProgExpr
                    //val re2Machine = RE2Machine(prog)

                    def matches(input: CharSequence): Boolean = $backtrackingMatcherExpr(input)
                    // def matches(input: CharSequence): Boolean = regex.matches(input)
                    def matchesWithCaps(input: CharSequence): Option[Array[Int]] = $backtrackingMatcherWithCapsExpr(input)
                    /*def matchesLinear(input: CharSequence): Boolean = $linearMatcherExpr(re2Machine, input)*/
                    def findPrefixOf(source: CharSequence): Option[String] = {
                        val matchPos = $backtrackingPrefixFinderExpr(0, source)
                        Option.when(matchPos != -1) {
                            (source.subSequence(0, matchPos).toString)
                        }
                    }
                    // TODO: tailrec
                    def findFirstIn(source: CharSequence): Option[String] = {
                        // no start position can work if the input cannot hold the pattern
                        if (!pf.mayContainMatch(source)) return None
                        if (!$linearScanE) rt.findFirstIn(source)
                        else {
                        val len = source.length
                        var pos = 0
                        // `<=`, not `<`: java's `find` also tries the position *after* the last
                        // character, which is where an empty match at the end of input lives,
                        // and it is the only position that exists on an empty input.
                        while (pos <= len) {
                            val matchPos = $backtrackingPrefixFinderExpr(pos, source)
                            if (matchPos != -1) return Some(source.subSequence(pos, matchPos).toString)
                            pos += 1
                        }
                        None
                        }
                    }

                    def split(toSplit: CharSequence): Array[String] = {
                        if (!pf.mayContainMatch(toSplit)) return Array(toSplit.toString)
                        if (!$linearScanE) rt.split(toSplit)
                        else {
                        val result = scala.collection.mutable.ArrayBuffer.empty[String]
                        val len = toSplit.length
                        var pos = 0
                        var lastEnd = 0

                        // java splits the empty input into one empty field, whatever the pattern.
                        if (len == 0) return Array("")

                        var any = false
                        while (pos < len) {
                            val matchEnd = $backtrackingPrefixFinderExpr(pos, toSplit)
                            if (matchEnd != -1) {
                                any = true
                                // java keeps a leading empty piece after a positive-width
                                // match at 0, but not after a zero-width one
                                if (!(result.isEmpty && pos == 0 && matchEnd == 0))
                                    result += toSplit.subSequence(lastEnd, pos).toString
                                lastEnd = matchEnd
                                pos = if matchEnd == pos then pos + 1 else matchEnd
                            }
                            else pos += 1
                        }

                        if (!any) Array(toSplit.toString)
                        else {
                            result += toSplit.subSequence(lastEnd, len).toString
                            // and java drops trailing empty pieces (limit 0), which can
                            // leave the array empty
                            while (result.nonEmpty && result.last.isEmpty) { result.remove(result.length - 1); () }
                            result.toArray
                        }
                        }
                    }

                    def unapplySeq(input: CharSequence): Option[List[String]] = {
                        matchesWithCaps(input).map { caps =>
                        // a Scala extractor binds the groups, not the whole match, and an
                        // unmatched group is `null` rather than absent: dropping it shortens
                        // the list, which is a different answer from java's and Scala's
                        (1 until caps.length / 2).toList.map { i =>
                            val start = caps(2 * i)
                            val end   = caps(2 * i + 1)
                            if (start < 0 || end < 0) null.asInstanceOf[String]
                            else input.subSequence(start, end).toString
                        }
                        }
                    }
                }
            }
        case Left(err) => report.errorAndAbort(err)
}
