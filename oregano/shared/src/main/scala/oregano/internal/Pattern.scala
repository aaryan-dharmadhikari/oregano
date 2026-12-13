/*
 * Copyright 2024 Oregano Contributors <https://github.com/j-mie6/oregano/graphs/contributors>
 *
 * SPDX-License-Identifier: BSD-3-Clause
 */
package oregano.internal

//import scala.quoted.*
//import cats.collections.{Diet, Range}
import cats.collections.Diet

enum Pattern {
    case Lit(c: Int)
    case Cat(patterns: List[Pattern])
    case Alt(left: Pattern, right: Pattern)
    case Class(diet: Diet[Int])
    /** `x*`, and with `lazyQ` set `x*?`: an unbounded repetition. `idx` identifies the loop for the
      * engines' empty-body guard. Note that laziness is a *runtime ordering* property: the
      * instruction layout is the same either way (`out` = body, `arg` = exit), which is what keeps
      * the patch topology and every loop analysis unchanged.
      */
    case Rep0(pat: Pattern, idx: Int, lazyQ: Boolean = false)
    case Capture(groupIdx: Int, pat: Pattern)

    /** A zero-width assertion: matches the empty string, but only where the input is positioned
      * appropriately. `code` is a bit-flag identifying the assertion, so that (as in RE2) several
      * could be folded into one mask (see `Prog.startCond`):
      *
      *   1  LineStart         `^`   java: Begin  (non-MULTILINE, i.e. only at position 0)
      *   2  LineEnd           `$`   java: Dollar (end, or before the final terminator)
      *   4  WordBoundary      `\b`  java: Bound(BOTH)
      *   8  NonWordBoundary   `\B`  java: Bound(NONE)
      *  16  InputStart        `\A`  java: Begin
      *  32  InputEnd          `\z`  java: End  (only at the end of input)
      *  64  InputEndSansFinal `\Z`  java: Dollar (the same node as a non-MULTILINE `$`)
      *
      * These numbers are not RE2's `kEmpty*` ones (`kEmptyBeginLine` is 1, `kEmptyEndLine` 2, but
      * `kEmptyBeginText`/`kEmptyEndText` are 4/8 and the boundaries 16/32 there); the repo has no
      * `kEmpty*` definitions to copy, so the layout above is ours and is documented here.
      */
    case Emp(code: Int)

    def optimize: Pattern = this match {
        case Cat(ps) => Cat {
            ps.flatMap {
                case Cat(subs) => subs.map(_.optimize)
                case p         => List(p.optimize)
            }
        }
        case Alt(p1, p2) => Alt(p1.optimize, p2.optimize)
        // Emp is atomic: nothing to optimise, and it must not be dropped as if it were empty
        case Emp(_) => this
        case _ => this
    }
}
object Pattern {
    /*
    given ToExpr[Pattern] {
        def apply(pat: Pattern)(using Quotes): Expr[Pattern] = pat match {
            case Pattern.Lit(c)                 => '{ Pattern.Lit(${ Expr(c) }) }
            case Pattern.Cat(patterns)          => '{ Pattern.Cat(${ Expr(patterns) }) }
            case Pattern.Alt(left, right)       => '{ Pattern.Alt(${ Expr(left) }, ${ Expr(right) }) }
            case Pattern.Class(diet)            => '{ Pattern.Class(${ Expr(diet) }) }
            case Pattern.Rep0(pat, idx)         => '{ Pattern.Rep0(${ Expr(pat) }, ${ Expr(idx) }) }
            case Pattern.Capture(groupIdx, pat) => '{ Pattern.Capture(${ Expr(groupIdx) }, ${ Expr(pat) }) }
        }

    private given ToExpr[Range[Int]] {
        def apply(rng: Range[Int])(using Quotes): Expr[Range[Int]] = '{ Range(${ Expr(rng.start) }, ${ Expr(rng.end) }) }
    }
    private given ToExpr[Diet[Int]] {
        def apply(diet: Diet[Int])(using Quotes): Expr[Diet[Int]] = {
            diet.toIterator.foldLeft('{ Diet.empty[Int] }) { (acc, rng) => '{ $acc.addRange(${Expr(rng)}) }}
        }
    }
    */

    /** Java's `Pattern` line terminators, which default `.` excludes. */
    private[internal] val javaLineTerminators: List[Int] = List(0x000a, 0x000d, 0x0085, 0x2028, 0x2029)

    private[internal] def isLineTerminator(r: Int): Boolean = javaLineTerminators.contains(r)

    /** The default-dot class, and its flattened range representation for the compiler's
      * opcode recognition.
      */
    private[internal] val javaDotSet: Diet[Int] =
        javaLineTerminators.foldLeft(Regex.AllSet)((set, c) => set -- Diet.one(c))

    private[internal] val javaDotRunes: Array[Int] =
        javaDotSet.toIterator.flatMap(r => Array(r.start, r.end)).toArray

    def lit(c: Int): Pattern = Pattern.Lit(c)
    def concat(ps: Pattern*): Pattern = Pattern.Cat(ps.toList)
    def alt(p1: Pattern, p2: Pattern): Pattern = Pattern.Alt(p1, p2)
    def charClass(diet: Diet[Int]): Pattern = Pattern.Class(diet)
    def rep0(pat: Pattern): Pattern = Pattern.Rep0(pat, 0) // idx is not used here

    def compile(regex: Regex): PatternResult = {
        val pat = new PatternBuilder()
        pat.build(regex)
    }

    def compile(regex: String): PatternResult = {
        val re: Regex = parse(regex).getOrElse(throw IllegalArgumentException(s"Invalid regex: $regex"))
        compile(re)
    }
}

final case class PatternResult(pattern: Pattern, groupCount: Int, numReps: Int)

class PatternBuilder {
    var nextGroup: Int = 1 // note that 1 is reserved for the whole match, as with other engines
    var numReps = 0 // initially used for caching nested Rep0 loops safely: TODO: doesn't work and isn't neccessary, delete!

    def compile(regex: Regex): Pattern = regex match {
        case Regex.Lit(c) => Pattern.Lit(c)
        // NB: map (not foldRight). foldRight forces its cons cells right-to-left, so it would
        // call `compile` on the rightmost child FIRST — and since `compile` allocates capture
        // group ids as a side effect (nextGroup += 1), that reversed sibling group numbering
        // (e.g. `(a)(b)` numbered b=1, a=2). map evaluates left-to-right, matching java.
        case Regex.Cat(rs) => Pattern.Cat(rs.map(compile))
        case Regex.Alt(r1, r2) => Pattern.Alt(compile(r1), compile(r2))
        case Regex.Class(d) => Pattern.Class(d)

        case Regex.Rep0(r) =>
            val p = compile(r)
            val idx = numReps
            numReps += 1
            Pattern.Rep0(p, idx)

        // Given we use a shared `p`, capture indicies are propogated safely so I believe this to be safe
        // That being said, not doing this could yield a more terse Prog, but I don't have time
        // I'd expect the more terse Prog to be more performant
        case Regex.Rep1(r) =>
            val p = compile(r)
            val idx = numReps
            numReps += 1
            Pattern.Cat(List(p, Pattern.Rep0(p, idx)))

        // Every one of the counted forms below compiles the body exactly ONCE and reuses that
        // same `Pattern` value in each expanded copy. That is what keeps capture numbering equal
        // to java's: `(a){3}` is one group (id allocated once), written once per copy, so the
        // last iteration wins -- exactly like the Rep1 case above.
        case Regex.Opt(r) =>
            val p = compile(r)
            Pattern.Alt(p, Pattern.Cat(Nil))

        // `Cat(Nil)` is the identity (it compiles to a nop), so `n == 0` collapses for free.
        case Regex.Exactly(r, n) =>
            val p = compile(r)
            Pattern.Cat(List.fill(n)(p))

        case Regex.AtLeast(r, n) =>
            val p = compile(r)
            val idx = numReps
            numReps += 1
            Pattern.Cat(List.fill(n)(p) :+ Pattern.Rep0(p, idx))

        case Regex.Between(r, n, m) =>
            val p = compile(r)
            Pattern.Cat(List.fill(n)(p) ++ List.fill(m - n)(Pattern.Alt(p, Pattern.Cat(Nil))))

        // Laziness is decided per quantifier form, once, here.
        case Regex.Lazy(inner) => inner match {
            // `x*?`: the loop prefers to exit and enters the body only on backtracking.
            case Regex.Rep0(r) =>
                val p = compile(r)
                val idx = numReps
                numReps += 1
                Pattern.Rep0(p, idx, lazyQ = true)

            // `x+?`: one mandatory copy, then a lazy loop -- `a+?` must still consume one.
            case Regex.Rep1(r) =>
                val p = compile(r)
                val idx = numReps
                numReps += 1
                Pattern.Cat(List(p, Pattern.Rep0(p, idx, lazyQ = true)))

            // `x??`: exit first. No loop, so no opcode: an `Alt` with the empty branch on the left.
            case Regex.Opt(r) =>
                val p = compile(r)
                Pattern.Alt(Pattern.Cat(Nil), p)

            // `x{n}?`: an exact count cannot be lazy -- java accepts it and behaves greedily.
            case Regex.Exactly(r, n) =>
                val p = compile(r)
                Pattern.Cat(List.fill(n)(p))

            case Regex.AtLeast(r, n) =>
                val p = compile(r)
                val idx = numReps
                numReps += 1
                Pattern.Cat(List.fill(n)(p) :+ Pattern.Rep0(p, idx, lazyQ = true))

            // `x{n,m}?`: EVERY optional copy is lazy, not just the last one. Making only the tail
            // lazy passes `a{2,3}?` but turns `a{0,3}?` into something that prefers two `a`s.
            case Regex.Between(r, n, m) =>
                val p = compile(r)
                Pattern.Cat(List.fill(n)(p) ++ List.fill(m - n)(Pattern.Alt(Pattern.Cat(Nil), p)))

            case other =>
                throw IllegalArgumentException(s"Lazy can only wrap a quantifier, got: $other")
        }

        case Regex.Capture(r) =>
            val groupId = nextGroup
            nextGroup += 1
            val p = compile(r)
            Pattern.Capture(groupId, p)

        case Regex.NonCapture(r) => compile(r)

        // zero-width assertions; the codes are documented on `Pattern.Emp`
        case Regex.LineStart         => Pattern.Emp(1)
        case Regex.LineEnd           => Pattern.Emp(2)
        case Regex.WordBoundary      => Pattern.Emp(4)
        case Regex.NonWordBoundary   => Pattern.Emp(8)
        case Regex.InputStart        => Pattern.Emp(16)
        case Regex.InputEnd          => Pattern.Emp(32)
        case Regex.InputEndSansFinal => Pattern.Emp(64)

        // Java's default `.` excludes every line terminator, not just LF: CR, NEL, LS and PS
        // too. `ProgramCompiler` recognises this exact range set and uses the compact
        // RUNE_ANY_NOT_NL opcode for it; an explicit `[^\n]` stays a generic class.
        case Regex.Dot => Pattern.Class(Pattern.javaDotSet)
        case _ => throw IllegalArgumentException(s"Unsupported regex: $regex")
    }

    def build(regex: Regex): PatternResult = {
        val pattern = compile(regex)
        val groupCount = nextGroup
        val numReps = this.numReps + 1
        PatternResult(pattern, groupCount, numReps)
    }
}
