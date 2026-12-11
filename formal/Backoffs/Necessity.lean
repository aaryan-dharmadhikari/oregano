/-
  The other half of Theorem 1: the *necessity* direction, as a machine-checked
  counterexample rather than a proof sketch.

  `docs/backoffs-completeness.md` argues necessity with witnesses -- `(a|ab)*c` on
  `"abc"` and `(b*)*bc` on `"bbc"` -- because the statement is negative: no single
  chain of positions is complete once the body is ambiguous. A negative claim is
  discharged by an example, so that is what is formalised here, in the same
  position-only model as `Basic`.

  The body below offers two endings from position 0 (consume 1 or consume 2), which is
  the shape of `(a|ab)`: greedy takes the 1, and a continuation that only succeeds after
  the 2 is unreachable from the greedy chain.

  What is proven:
    `backoffs_misses`      the greedy chain does not find the match,
    `cps_finds`            the CPS loop does,
    `fuel_cannot_help`     no amount of fuel fixes the chain,
    `backoffs_incomplete`  therefore a single-chain search following the greedy run is
                           not complete for ambiguous bodies.
-/

namespace Backoffs

/-- An ambiguous body: from position 0 it can consume either 1 or 2 characters. Greedy
prefers the shorter branch, which is the order java's alternation uses. -/
def body : Nat → Nat → Bool
  | 0, 1 => true
  | 0, 2 => true
  | _, _ => false

/-- CPS with backtracking over the body: continuation at this position, else take a
branch of the body and recurse. Fuel bounds the recursion. -/
def cpsRel (rest : Nat → Bool) : Nat → Nat → Bool
  | 0, _ => false
  | fuel + 1, p =>
      rest p
        || (body p 1 && cpsRel rest fuel (p + 1))
        || (body p 2 && cpsRel rest fuel (p + 2))

/-- The Backoffs chain: follow the greedy run, recording every position it passes
through. There is exactly one chain, because the search has no way to branch. -/
def chain : Nat → Nat → List Nat
  | 0, _ => []
  | fuel + 1, p => p :: (if body p 1 then chain fuel (p + 1) else [])

/-- Searching that chain: longest first, as backtracking would. -/
def chainSearch (rest : Nat → Bool) (fuel p : Nat) : Bool :=
  (chain fuel p).reverse.any rest

/-- The continuation of `(a|ab)*c` on `"abc"`: it accepts only at position 2. -/
def restAtC : Nat → Bool := fun q => q == 2

/-- The greedy chain from 0 is `{0, 1}`: it never reaches 2. -/
theorem chain_is_short : chain 4 0 = [0, 1] := by decide

/-- **Witness, negative half.** Backoffs does not find the match. -/
theorem backoffs_misses : chainSearch restAtC 4 0 = false := by decide

/-- **Witness, positive half.** CPS does: it gives the first branch back and takes the
second. -/
theorem cps_finds : cpsRel restAtC 8 0 = true := by decide

/-- **Theorem 1, necessity.** There is a continuation the greedy chain cannot reach, so
a single-chain search is incomplete once the body is ambiguous. -/
theorem backoffs_incomplete :
    ∃ (rest : Nat → Bool) (fuel : Nat),
      cpsRel rest fuel 0 = true ∧ chainSearch rest fuel 0 = false :=
  ⟨restAtC, 8, by decide, by decide⟩

/-- Whatever the fuel, the chain from 0 is one of three lists: empty, `[0]`, or `[0, 1]`.
It can never contain 2, because the width is baked into the greedy path rather than
searched. -/
theorem chain_grows_nothing (fuel : Nat) :
    chain fuel 0 = [] ∨ chain fuel 0 = [0] ∨ chain fuel 0 = [0, 1] := by
  cases fuel with
  | zero => exact Or.inl rfl
  | succ fuel =>
    cases fuel with
    | zero => exact Or.inr (Or.inl rfl)
    | succ fuel => exact Or.inr (Or.inr rfl)

/-- Hence no amount of fuel reaches the position the continuation needs. -/
theorem fuel_cannot_help (fuel : Nat) : chainSearch restAtC fuel 0 = false := by
  rcases chain_grows_nothing fuel with h | h | h <;> rw [chainSearch, h] <;> decide

end Backoffs
