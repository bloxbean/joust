//// Named checks: under `-Pjoust.traces` (`aiken build -t compact`) a failing check traces its name, the same name
//// JuLC's traced validator traces, so that a refusal names the failing check on both backends (ADR-0026 D4, I8).
//// Under `-t silent` the trace is compiled away and `check(ok, name)` is `ok`.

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
