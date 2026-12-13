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
    required: Set[Int],
    first: Set[Int]
) {
  def isEmpty: Boolean =
    minLength == 0 && prefix.isEmpty && suffix.isEmpty && required.isEmpty && first.isEmpty

  /** Necessary conditions for `matches` (anchored at both ends). */
  def mayFullMatch(input: CharSequence): Boolean =
    input.length >= minLength && hasAllRequired(input) &&
      startsWithPrefix(input) && startsWithFirstChar(input) && endsWithSuffix(input)

  /** Necessary conditions for `lookingAt` (anchored at the start only). */
  def mayStartMatch(input: CharSequence): Boolean =
    input.length >= minLength && hasAllRequired(input) &&
      startsWithPrefix(input) && startsWithFirstChar(input)

  /** Necessary conditions for `find` (anywhere). */
  def mayContainMatch(input: CharSequence): Boolean =
    input.length >= minLength && hasAllRequired(input)

  /** java's `First` node: no match can start with a character outside this set. Only
    * claimed when the pattern cannot match empty, since then position 0 is the first
    * character by definition.
    */
  private def startsWithFirstChar(input: CharSequence): Boolean =
    first.isEmpty || (input.length > 0 && first.contains(input.charAt(0).toInt))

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

  val none: Prefilter = Prefilter(0, "", "", Set.empty, Set.empty)

  given ToExpr[Prefilter] with {
    def apply(pf: Prefilter)(using Quotes): Expr[Prefilter] = {
      val reqExpr   = Expr.ofList(pf.required.toList.sorted.map(Expr(_)))
      val firstExpr = Expr.ofList(pf.first.toList.sorted.map(Expr(_)))
      '{ Prefilter(${Expr(pf.minLength)}, ${Expr(pf.prefix)}, ${Expr(pf.suffix)},
                   $reqExpr.toSet, $firstExpr.toSet) }
    }
  }

  /** Above this many characters a first-set is not worth carrying: `.` and big classes
    * would put 65 536 entries in the prefilter for no benefit. */
  private val FirstSetLimit = 64

  def of(p: Pattern): Prefilter = {
    val a        = analyse(p)
    val minLen   = a.minLen
    val pre      = a.prefix
    val suf      = a.suffix
    val req      = a.required
    val firstSet = if (a.nullable) Set.empty[Int] else a.first.getOrElse(Set.empty)
    if (minLen == 0 && pre.isEmpty && suf.isEmpty && req.isEmpty && firstSet.isEmpty) none
    else Prefilter(minLen, pre, suf, req, firstSet)
  }

  /** `first` is `None` when unbounded (a dot, a big class): it then makes no claim.
    * `Some(s)` means every match starts with a character in `s`.
    */
  private final case class Analysis(minLen: Int, prefix: String, suffix: String,
                                    required: Set[Int], first: Option[Set[Int]],
                                    nullable: Boolean)

  private def analyse(p: Pattern): Analysis = p match {
    case Pattern.Lit(c) =>
      val s = new String(Array(c.toChar))
      Analysis(1, s, s, Set(c), Some(Set(c)), nullable = false)
    case Pattern.Class(d) =>
      // A class is one character, but only a small one is worth carrying as a set -- and it has
      // to be measured *before* it is built: `.` is the whole BMP, so materialising it was 65 536
      // set insertions per visit, and `analyse` visits an element up to three times (first run,
      // prefix run, suffix run), which made `(.*)*b` cost 20-28 ms to compile where `(?:a+)+b`
      // costs 0.3. Counting ranges and bailing out is O(ranges).
      var size = 0
      val it   = d.toIterator
      while (it.hasNext && size <= FirstSetLimit) {
        val r = it.next()
        size += r.end - r.start + 1
      }
      val chars = if (size > FirstSetLimit) None
                  else Some(d.toIterator.flatMap(r => (r.start to r.end)).toSet)
      Analysis(1, "", "", Set.empty, chars, nullable = false)
    case Pattern.Emp(_)  => Analysis(0, "", "", Set.empty, Some(Set.empty), nullable = true)
    case Pattern.Cat(ps) => analyseCat(ps)
    case Pattern.Alt(a, b) =>
      val x = analyse(a)
      val y = analyse(b)
      val firstSet = (x.first, y.first) match {
        case (Some(p), Some(q)) => Some(p ++ q)
        case _                  => None
      }
      // only what both branches require is required of the input
      Analysis(math.min(x.minLen, y.minLen), "", "", x.required intersect y.required,
        firstSet, nullable = x.nullable || y.nullable)
    case Pattern.Capture(_, x) => analyse(x)
    case Pattern.Rep0(x, _, _) =>
      // can match empty, so the set it contributes is only a lower bound on the first
      // character -- the surrounding Cat unions it with what follows, which is why a
      // nullable element keeps `firstOpen` open rather than being merged here
      Analysis(0, "", "", Set.empty, analyse(x).first, nullable = true)
  }

  private def analyseCat(ps: List[Pattern]): Analysis = {
    val arr = ps.toArray
    var minLen        = 0
    var req           = Set.empty[Int]
    var first: Option[Set[Int]] = Some(Set.empty)
    var firstOpen     = true
    var nullableSoFar = true
    val pre           = new StringBuilder
    var preOpen       = true

    var i = 0
    while (i < arr.length) {
      val a = analyse(arr(i))
      minLen += a.minLen
      req ++= a.required
      if (firstOpen) {
        first = (first, a.first) match {
          case (Some(x), Some(y)) => Some(x ++ y)
          case _                  => None // unbounded somewhere in the leading run
        }
        if (!a.nullable) firstOpen = false
      }
      if (preOpen) arr(i) match {
        case Pattern.Emp(_) => ()
        case Pattern.Lit(_) => pre ++= a.prefix
        case _              => preOpen = false
      }
      nullableSoFar &&= a.nullable
      i += 1
    }

    val sufs    = scala.collection.mutable.ListBuffer.empty[String]
    var sufOpen = true
    var j       = arr.length - 1
    while (j >= 0 && sufOpen) {
      arr(j) match {
        case Pattern.Emp(_) => ()
        case Pattern.Lit(_) => sufs.prepend(analyse(arr(j)).suffix)
        case _              => sufOpen = false
      }
      j -= 1
    }

    Analysis(minLen, pre.toString, sufs.mkString, req, first, nullableSoFar)
  }
}
