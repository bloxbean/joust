//// Named checks: under `-Pjoust.traces` a failing check traces its name, the same name JuLC's traced validator
//// traces, so that a refusal names the failing check on both backends (ADR-0026 D4, I8). Both JOUST builds are
//// `aiken build -t compact`, which keeps every `fail @"key"` (the transition `require` keys, as JuLC keeps them in
//// every build); the default build differs only in that the generator never calls `check` (#230 review round 4, D7),
//// as JuLC's default validator never traces a check's name.

/// `ok`; when `ok` is false, traces `name` first.
///
/// JuLC twin: ValidatorGenerator's traced `check(boolean ok, String what)` (`ContextsLib.trace(what)`).
pub fn check(ok: Bool, name: String) -> Bool {
  if ok {
    True
  } else {
    trace name
    False
  }
}

test check_passes_its_value_through() {
  check(True, @"sameAddress") && !check(False, @"sameAddress")
}
