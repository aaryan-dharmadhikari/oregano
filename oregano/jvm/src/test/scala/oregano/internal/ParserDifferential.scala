/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import org.scalatest.flatspec.AnyFlatSpec

/** Accepts what java accepts, and rejects what java rejects.
  *
  * The escape gap (`"\*".regex` failing to parse) was found by accident, in a test about
  * character classes. This asks the question directly, over a corpus that walks java's syntax:
  * groups, classes, escapes, anchors, quantifiers, alternation, nesting, and the malformed
  * forms that a parser is supposed to reject. A parser that *accepts* too much is as wrong as
  * one that accepts too little -- it silently changes what a pattern means -- so both
  * directions are checked.
  */
class ParserDifferential extends AnyFlatSpec {

  private def oreganoAccepts(re: String): Boolean =
    try { val _ = Pattern.compile(re); true }
    catch { case _: Throwable => false }

  private def javaAccepts(re: String): Boolean =
    try { val _ = java.util.regex.Pattern.compile(re); true }
    catch { case _: Throwable => false }

  it should "accept every pattern java accepts" in {
    val corpus = List(
      // literals and escapes
      "abc", "a\\.b", "\\*", "\\]", "\\{", "\\$", "\\^", "\\-", "\\\\", "\\Qa.b\\E",
      "\\t\\n\\r\\f", "\\x41", "\\u0041", "\\012", "\\cA",
      // classes
      "[abc]", "[^abc]", "[a-z]", "[^a-z]", "[a-cx-z]", "[\\]]", "[\\w-]", "[a-]",
      "[\\t-\\r]", "[^\\n]", "[a&&b]",
      // groups, alternation, nesting
      "(a)", "(?:a)", "((a))", "(a|b)", "(a|b)+", "((a)(b))", "(?:a|b)*c",
      // quantifiers
      "a*", "a+", "a?", "a{2}", "a{2,}", "a{2,3}", "a*?", "a+?", "a??", "a{2,3}?",
      // anchors
      "^a$", "\\ba\\b", "\\Aa\\z", "^\\s*$",
      // dotted
      ".", ".*", "a.c"
    )

    val rejected = corpus.filterNot(javaAccepts)
    assert(rejected.isEmpty, s"corpus has patterns java rejects: $rejected")

    // Lazy quantifiers are a feature gap, not a bug: java 8+ accepts `a*?` and matches as
    // few characters as possible, Oregano's parser rejects the `?` after a quantifier.
    // Implementing laziness means changing the order the backtracker and the Pike VM try
    // their alternatives -- a different exploration, not a patch -- so it is pinned here
    // rather than half-done.
    val knownRejected = Set("a*?", "a+?", "a??", "a{2,3}?")

    val failures  = corpus.filterNot(oreganoAccepts)
    val newFaults = failures.toSet -- knownRejected
    assert(newFaults.isEmpty, s"Oregano rejects ${newFaults.size} patterns java accepts: $newFaults")

    val stillRejected = knownRejected.intersect(failures.toSet)
    assert(stillRejected.size == knownRejected.size,
      s"these parse now and should be removed from knownRejected: ${knownRejected -- stillRejected}")
  }

  it should "reject the malformed patterns java rejects" in {
    val corpus = List(
      "(", ")", "a)", "(a", "[", "[]", "[a", "a{2,1}", "*a", "+a", "?a",
      "\\", "\\q", "[z-a]", "(?", "(?<", "a**", "[a-\\d]"
    )

    val accepted = corpus.filter(javaAccepts)
    assert(accepted.isEmpty, s"corpus has patterns java accepts: $accepted")

    // Over-acceptance is a divergence, not a nicety: a pattern java rejects has no defined
    // meaning, and a parser that accepts it gives the user a matcher that silently does
    // something. These two are pinned rather than fixed -- both need a change to how the
    // postfix operators and class ranges compose, which is a parser rewrite, not a patch:
    //   "a**"     java: "dangling meta character", i.e. a quantifier cannot follow a
    //             quantifier. Oregano reads it as a repeated repetition.
    //   "[a-\d]"  java: a range endpoint cannot be a class escape. Oregano accepts it.
    val knownOverAccepted = Set("a**", "[a-\\d]")

    val failures  = corpus.filter(oreganoAccepts)
    val newFaults = failures.toSet -- knownOverAccepted
    assert(newFaults.isEmpty, s"Oregano accepts ${newFaults.size} malformed patterns: $newFaults")

    // if one of these stops being accepted, this test should be told, so the pin cannot rot
    val stillAccepted = knownOverAccepted.intersect(failures.toSet)
    assert(stillAccepted.size == knownOverAccepted.size,
      s"these are now rejected and should be removed from knownOverAccepted: ${knownOverAccepted -- stillAccepted}")
  }
}
