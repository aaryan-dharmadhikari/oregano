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
