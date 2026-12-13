/-
  Theorem 1 of `docs/backoffs-completeness.md`, the sufficiency direction, in Lean 4.

  The document's claim is about *positions*, not characters: once the loop body is
  fixed-width and unambiguous, the only thing the two engines disagree about is how
  they search the set of loop-end positions. So the model keeps exactly the part of a
  matcher the claim quantifies over -- the body's effect on the position -- and drops
  the characters.

  What is modelled:
    * `Body` is a fixed-width, unambiguous body: at each position it either fails or
      consumes `w` characters. Unambiguity *is* the fact that it is a function.
    * `cps` is the greedy CPS / recursive loop: at each position, either take another
      iteration (preferred) or hand over to the continuation.
    * `iter` is the position after `k` iterations.

  What is proven:
    `cps_iff`: after `n` units of fuel the CPS loop succeeds iff some `k ≤ n`
    iterations land on a position the continuation accepts. Since `iter` is the only
    thing a single chain can reach, the Backoffs chain -- which enumerates the same
    `iter` values -- searches exactly the same set.

  What is *not* modelled: characters and the character-level language; the engines'
  bookkeeping (frames, allocation); fuel as anything but a bound on the search (the
  loop stops at `none`, so termination is not in question).
-/

namespace Backoffs

/-- A loop body, seen only through its effect on the position. `ok p` means "the body
matches the `w` characters at `p`". Being a function is exactly the unambiguity
hypothesis of Theorem 1. -/
structure Body where
  w : Nat
  ok : Nat → Bool

/-- One iteration of the body: success advances by the fixed width, failure stops the
loop. -/
def Body.step (B : Body) (p : Nat) : Option Nat :=
  if B.ok p then some (p + B.w) else none

/-- `k` iterations of the body, `none` if any of them fails. -/
def iter (B : Body) : Nat → Nat → Option Nat
  | 0, p => some p
  | n + 1, p => (B.step p).bind (iter B n)

/-- The greedy CPS loop: prefer another iteration, fall back to the continuation. -/
def cps (B : Body) (rest : Nat → Bool) : Nat → Nat → Bool
  | 0, p => rest p
  | n + 1, p => (B.step p).any (cps B rest n) || rest p

/-! ### Two helpers -/

/-- `iter` read one step at a time. -/
theorem iter_succ (B : Body) (n p q : Nat) :
    iter B (n + 1) p = some q ↔ ∃ r, B.step p = some r ∧ iter B n r = some q := by
  cases h : B.step p with
  | none => simp [iter, h]
  | some r => simp [iter, h]

/-- The width is the body's, not the position's: the "fixed-width" half of the
hypothesis, and the only place arithmetic enters. -/
theorem step_width (B : Body) (p q : Nat) (h : B.step p = some q) : q = p + B.w := by
  unfold Body.step at h
  split at h
  · simp only [Option.some.injEq] at h
    exact h.symm
  · exact absurd h (by simp)

/-! ### Theorem 1 (sufficiency) -/

/-- **Theorem 1, sufficiency.** With a fixed-width unambiguous body, the greedy CPS
loop succeeds within `n` iterations iff some number of iterations lands on a position
the continuation accepts. -/
theorem cps_iff (B : Body) (rest : Nat → Bool) (n p : Nat) :
    cps B rest n p = true ↔ ∃ k, k ≤ n ∧ ∃ q, iter B k p = some q ∧ rest q = true := by
  induction n generalizing p with
  | zero =>
    constructor
    · intro h
      exact ⟨0, Nat.le_refl 0, p, rfl, h⟩
    · rintro ⟨k, hk, q, hq, hrest⟩
      have hk0 : k = 0 := Nat.le_zero.mp hk
      subst hk0
      simp only [iter, Option.some.injEq] at hq
      subst hq
      exact hrest
  | succ n ih =>
    cases hstep : B.step p with
    | none =>
      constructor
      · intro h
        simp [cps, hstep] at h
        exact ⟨0, Nat.zero_le _, p, rfl, h⟩
      · rintro ⟨k, hk, q, hq, hrest⟩
        cases k with
        | zero =>
          simp only [iter, Option.some.injEq] at hq
          cases hq
          simp [cps, hstep, hrest]
        | succ k =>
          rcases (iter_succ B k p q).mp hq with ⟨r, hs, _⟩
          rw [hstep] at hs
          exact absurd hs (by simp)
    | some r =>
      constructor
      · intro h
        simp [cps, hstep] at h
        rcases h with hc | hr
        · rcases (ih r).mp hc with ⟨k, hk, q, hq, hrest⟩
          exact ⟨k + 1, Nat.succ_le_succ hk, q, (iter_succ B k p q).mpr ⟨r, hstep, hq⟩, hrest⟩
        · exact ⟨0, Nat.zero_le _, p, rfl, hr⟩
      · rintro ⟨k, hk, q, hq, hrest⟩
        cases k with
        | zero =>
          simp only [iter, Option.some.injEq] at hq
          cases hq
          simp [cps, hstep, hrest]
        | succ k =>
          rcases (iter_succ B k p q).mp hq with ⟨r', hs, hq'⟩
          rw [hstep] at hs
          simp only [Option.some.injEq] at hs
          cases hs
          have hk' : k ≤ n := Nat.le_of_succ_le_succ hk
          simp [cps, hstep, (ih r).mpr ⟨k, hk', q, hq', hrest⟩]

/-- **Corollary (the reachable set is an arithmetic progression).** Every position the
chain can reach after `k` iterations is `start + k·w`, so the set of loop-end positions
is exactly `{start, start+w, start+2w, ...}` and "arithmetic alone" suffices to walk it,
as the document argues. -/
theorem positions_are_progression (B : Body) :
    ∀ (k p q : Nat), iter B k p = some q → q = p + k * B.w := by
  intro k
  induction k with
  | zero =>
    intro p q h
    simp only [iter, Option.some.injEq] at h
    cases h
    simp
  | succ k ih =>
    intro p q h
    rcases (iter_succ B k p q).mp h with ⟨r, hstep, hr⟩
    rw [ih r q hr, step_width B p r hstep, Nat.succ_mul]
    ac_rfl

end Backoffs
