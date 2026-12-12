/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

import scala.quoted.*

/** A cheap necessary condition for a match, computed from the compiled pattern and
  * checked before the engine runs.
  *
  * Why this exists: the pathological cases (`(?:a+)+b`, `(a*)*b`, `(a|aa)*c`) do not
  * defeat `java.util.regex` because java has a better backtracker -- it has the same
  * exponential one. They do not defeat it because java never *enters* the backtracker:
  * its compiled tree carries a `Slice`/`Bm` node for the required literal, so an input
  * that cannot contain it costs one linear scan instead of 2²⁴ states. Measured on
  * `"a" * 24`: java 0.18 ms, `BacktrackVM` 619 ms, `CPSMatcher` 1574 ms.
  *
  * Oregano has no such node, so this is the equivalent check applied ahead of the
  * engine: every literal character in the pattern must occur in the input, the input
  * must be at least as long as the shortest possible match, and -- for an anchored full
  * match -- it must start with the pattern's literal prefix and end with its literal
  * suffix.
  *
  * What it cannot do: once the required characters *are* present, this buys nothing and
  * the exponential remains (Theorem 2, `docs/backoffs-completeness.md`). It never
  * changes a verdict, only how quickly a rejection is reached.
  */
private[internal] final case class Prefilter(
    minLength: Int,
    prefix: String,
    suffix: String,
    required: Set[Int]
) {
  def isEmpty: Boolean = minLength == 0 && prefix.isEmpty && suffix.isEmpty && required.isEmpty

  /** Necessary conditions for `matches` (anchored at both ends). */
  def mayFullMatch(input: CharSequence): Boolean =
    input.length >= minLength && hasAllRequired(input) &&
      startsWithPrefix(input) && endsWithSuffix(input)

  /** Necessary conditions for `lookingAt` (anchored at the start only). */
  def mayStartMatch(input: CharSequence): Boolean =
    input.length >= minLength && hasAllRequired(input) && startsWithPrefix(input)

  /** Necessary conditions for `find` (anywhere). */
  def mayContainMatch(input: CharSequence): Boolean =
    input.length >= minLength && hasAllRequired(input)

  private def hasAllRequired(input: CharSequence): Boolean = {
    if (required.isEmpty) true
    else {
      var missing: Set[Int] = required
      var i = 0
      val n = input.length
      while (i < n && missing.nonEmpty) {
        missing -= input.charAt(i).toInt
        i += 1
      }
      missing.isEmpty
    }
  }

  private def startsWithPrefix(input: CharSequence): Boolean = {
    if (prefix.isEmpty) true
    else if (input.length < prefix.length) false
    else {
      var i  = 0
      var ok = true
      while (i < prefix.length && ok) { if (input.charAt(i) != prefix.charAt(i)) ok = false; i += 1 }
      ok
    }
  }

  private def endsWithSuffix(input: CharSequence): Boolean = {
    if (suffix.isEmpty) true
    else if (input.length < suffix.length) false
    else {
      val off = input.length - suffix.length
      var i   = 0
      var ok  = true
      while (i < suffix.length && ok) { if (input.charAt(off + i) != suffix.charAt(i)) ok = false; i += 1 }
      ok
    }
  }
}

private[internal] object Prefilter {

  val none: Prefilter = Prefilter(0, "", "", Set.empty)

  given ToExpr[Prefilter] with {
    def apply(pf: Prefilter)(using Quotes): Expr[Prefilter] = {
      val reqExpr = Expr.ofList(pf.required.toList.sorted.map(Expr(_)))
      '{ Prefilter(${Expr(pf.minLength)}, ${Expr(pf.prefix)}, ${Expr(pf.suffix)}, $reqExpr.toSet) }
    }
  }

  def of(p: Pattern): Prefilter = {
    val (minLen, pre, suf, req) = analyse(p)
    if (minLen == 0 && pre.isEmpty && suf.isEmpty && req.isEmpty) none
    else Prefilter(minLen, pre, suf, req)
  }

  /** `(minLength, literal prefix, literal suffix, characters that must all occur)`. */
  private def analyse(p: Pattern): (Int, String, String, Set[Int]) = p match {
    case Pattern.Lit(c) =>
      val s = new String(Array(c.toChar))
      (1, s, s, Set(c))
    case Pattern.Class(_) => (1, "", "", Set.empty)
    case Pattern.Emp(_)   => (0, "", "", Set.empty)
    case Pattern.Cat(ps)  => analyseCat(ps)
    case Pattern.Alt(a, b) =>
      val (la, _, _, ra) = analyse(a)
      val (lb, _, _, rb) = analyse(b)
      // only what both branches require is required of the input
      (math.min(la, lb), "", "", ra intersect rb)
    case Pattern.Capture(_, x) => analyse(x)
    case Pattern.Rep0(x, _)    =>
      val _ = x
      (0, "", "", Set.empty)
  }

  private def analyseCat(ps: List[Pattern]): (Int, String, String, Set[Int]) = {
    val arr    = ps.toArray
    var minLen = 0
    var req    = Set.empty[Int]
    val pre    = new StringBuilder
    var preOpen = true

    var i = 0
    while (i < arr.length) {
      val (l, p, _, r) = analyse(arr(i))
      minLen += l
      req ++= r
      if (preOpen) arr(i) match {
        // zero-width assertions do not move the start position, so they do not break a
        // literal prefix (`^abc` still starts with "abc")
        case Pattern.Emp(_) => ()
        case Pattern.Lit(_) => pre ++= p
        // anything else either consumes a non-literal character, or may consume nothing
        // at all -- in both cases a following literal is not necessarily at position 0
        case _ => preOpen = false
      }
      i += 1
    }

    val sufs    = scala.collection.mutable.ListBuffer.empty[String]
    var sufOpen = true
    var j       = arr.length - 1
    while (j >= 0 && sufOpen) {
      val (l, _, s, _) = analyse(arr(j))
      arr(j) match {
        case Pattern.Emp(_) => ()
        case Pattern.Lit(_) => sufs.prepend(s)
        case _              => sufOpen = false
      }
      val _ = l
      j -= 1
    }
    (minLen, pre.toString, sufs.mkString, req)
  }
}
