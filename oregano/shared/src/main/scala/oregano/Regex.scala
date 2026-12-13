/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano

import scala.quoted.*

abstract class Regex[Match] {
    def matches(input: CharSequence): Boolean
    def matchesWithCaps(input: CharSequence): Option[Array[Int]]
    //def matchesLinear(input: CharSequence): Boolean
    def findPrefixOf(source: CharSequence): Option[String]
    def findFirstIn(source: CharSequence): Option[String]
    def split(toSplit: CharSequence): Array[String]
    def unapplySeq(input: CharSequence): Option[List[String]]
}

object Regex {
    // Fallback method for runtime regexes
    def runtime(s: String): Regex[List[String]] = new Regex[List[String]] {
        private val compiled = s.r
        // `matchesWithCaps` is answered by Oregano's own engine, not by `scala.util.matching`:
        // the result has to be in the slot layout the rest of the API (and `internal.Match`)
        // expects, i.e. `[start_0, end_0, start_1, end_1, …]` with group 0 the whole match and
        // `-1` for an unmatched group, which is exactly what `CPSMatcher.matchesWithCaps`
        // produces (see docs/capture-semantics.md). Compilation is lazy so that building a
        // runtime regex from syntax Oregano's parser does not support still succeeds — only
        // asking for the captures fails.
        private lazy val capsMatcher: CharSequence => Option[Array[Int]] = {
            val patternResult = internal.Pattern.compile(s)
            val pattern = patternResult.pattern
            val numGroups = patternResult.groupCount
            (input: CharSequence) => internal.CPSMatcher.matchesWithCaps(pattern, numGroups, input)
        }
        def matches(input: CharSequence): Boolean = compiled.matches(input)
        def matchesWithCaps(input: CharSequence): Option[Array[Int]] = capsMatcher(input)
        //def matchesLinear(input: CharSequence): Boolean = re2Machine.matches(input)
        def findPrefixOf(source: CharSequence): Option[String] = compiled.findPrefixOf(source)
        def findFirstIn(source: CharSequence): Option[String] = compiled.findFirstIn(source)
        def split(toSplit: CharSequence): Array[String] = compiled.split(toSplit)
        def unapplySeq(input: CharSequence): Option[List[String]] = compiled.unapplySeq(input)
    }

    /** A runtime matcher backed by Oregano's own engines rather than `scala.util.matching`.
      *
      * `BacktrackVM` runs under a step budget and hands over to `RE2Machine` when it is
      * exhausted, so this is the bounded alternative to staging: used when a pattern is
      * too large to stage, or when its shape would make the staged backtracker
      * exponential (`BacktrackingProgMatcher.isLinearlySearchable`).
      */
    def runtimeEngine(s: String): Regex[List[String]] = new Regex[List[String]] {
        private lazy val parsed  = internal.Pattern.compile(s)
        private lazy val prog    = internal.ProgramCompiler.compileRegexp(parsed.pattern, parsed.groupCount)
        private lazy val groups  = parsed.groupCount

        def matches(input: CharSequence): Boolean =
            internal.BacktrackVM.matches(prog, input)

        def matchesWithCaps(input: CharSequence): Option[Array[Int]] =
            internal.CPSMatcher.matchesWithCaps(parsed.pattern, groups, input)

        private def text(input: CharSequence, caps: Array[Int]): String =
            input.subSequence(caps(0), caps(1)).toString

        /** One unanchored Pike VM pass, captures included, or `None` when the program cannot
          * be lowered, or when java-priority semantics require the CPS matcher instead.
          *
          * `CPSMatcher.findCaps` restarts the matcher at every start position, so on an
          * adversarial pattern the whole search is that many backtracking runs
          * (measured: 26 ms on `(?:a+)+b` at n=1024, docs/prefilters.md). The Pike VM seeds
          * a start thread per position in one pass and threads captures per thread anyway,
          * so nothing new is computed.
          */
        private def capsFind(from: Int, src: CharSequence): Option[Option[Array[Int]]] =
            internal.CPSMatcher.re2FindCaps(prog, src, from)

        /** Captures for the leftmost match at or after `from`; CPS only if the Pike VM cannot
          * lower the program.
          */
        private def findCapsFrom(src: CharSequence, from: Int): Option[Array[Int]] =
            capsFind(from, src) match {
                case Some(r) => r
                case None    => internal.CPSMatcher.findCaps(parsed.pattern, groups, src, from)
            }

        def findPrefixOf(source: CharSequence): Option[String] =
            internal.CPSMatcher.prefixCaps(parsed.pattern, groups, source).map(caps => text(source, caps))

        def findFirstIn(source: CharSequence): Option[String] =
            findCapsFrom(source, 0).map(caps => text(source, caps))

        def split(toSplit: CharSequence): Array[String] = {
            // java's rules: no leading empty string when the match starts at 0, trailing
            // empty strings dropped, and the whole input when nothing matches at all
            val len    = toSplit.length
            // java splits the empty input into one empty field, whatever the pattern -- even
            // when the pattern matches empty at position 0. Without this, the zero-width branch
            // below drops the only field and returns an empty array.
            if (len == 0) return Array("")
            val result = scala.collection.mutable.ArrayBuffer.empty[String]
            var last   = 0
            var pos    = 0
            var any    = false
            var caps   = findCapsFrom(toSplit, 0)
            while (caps.isDefined) {
                any = true
                val c = caps.get
                // java keeps a leading empty piece after a positive-width match at 0, but
                // not after a zero-width one
                if (!(result.isEmpty && c(0) == 0 && c(1) == 0))
                    result += toSplit.subSequence(last, c(0)).toString
                last = c(1)
                pos  = if (c(1) > c(0)) c(1) else c(1) + 1
                caps = if (pos > len) None else findCapsFrom(toSplit, pos)
            }
            if (!any) Array(toSplit.toString)
            else {
                result += toSplit.subSequence(last, len).toString
                while (result.nonEmpty && result.last.isEmpty) { result.remove(result.length - 1); () }
                result.toArray
            }
        }

        def unapplySeq(input: CharSequence): Option[List[String]] =
            matchesWithCaps(input).map { caps =>
                // a Scala extractor binds the *groups*, not the whole match, so group 0
                // is dropped -- same as `scala.util.matching.Regex.unapplySeq`
                (1 until caps.length / 2).toList.map { i =>
                    val st = caps(2 * i); val en = caps(2 * i + 1)
                    // an unset group is `null`, as in `java.util.regex`'s own unapplySeq
                    if (st < 0 || en < 0) null.asInstanceOf[String] else input.subSequence(st, en).toString
                }
            }
    }
}

extension (inline r: String) transparent inline def regex: Regex[?] = ${ isInlineable('r) }

private def isInlineable(regExpr: Expr[String])(using Quotes): Expr[Regex[?]] = regExpr match {
    // use the macro, inlineable
    case Expr(s) => internal.compileMacro(s)
    case '{StringContext.apply(${Expr(s)}).raw()} => internal.compileMacro(StringContext(s).raw())
    // fallback to runtime compilation
    case _ => '{ Regex.runtime($regExpr) }
}

// FIXME: wrong type, not sure how I want to process the typesafe bit yet, ideally avoid duplication, but might have to :(
//transparent inline def regex/*[S <: String & Singleton]*/(inline regex: String): Regex[?] = ${compileMacro('regex)}

// this, annoyingly, has to be here or else the splice above complains that it's in a different scope
private def compileMacro(s: Expr[String])(using Quotes): Expr[Regex[?]] =
  internal.compileMacro(s.valueOrAbort)
