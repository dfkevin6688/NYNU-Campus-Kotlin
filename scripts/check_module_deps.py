#!/usr/bin/env python3
"""Check the Gradle module graph against the intended boundaries (read-only quick check).

Usage: python scripts/check_module_deps.py [--root <repo-root>]

The single authoritative policy is `<root>/scripts/architecture_policy.json` (P7-05).
This quick check only judges module/declaration forms it can recognise statically;
syntax it cannot recognise is listed as UNPARSED and never counts as Gradle acceptance.
Recognised rules: no cycles; production edges must be in the policy production list;
production scope must never consume test-only modules such as :core:testing;
test-scope edges may use the same module's approved production targets or an exact
testOnly record (from, configuration, to); unknown/missing modules fail.
"""
import argparse
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
POLICY_REL = os.path.join("scripts", "architecture_policy.json")
TOP_FIELDS = ("schemaVersion", "profile", "modules", "aggregates", "testOnly")
AGGREGATES = [":core", ":feature"]
LOCAL_ONLY = ":map-collector"
MODULE_PATH = re.compile(r"^:[A-Za-z][A-Za-z0-9_-]*(?::[A-Za-z][A-Za-z0-9_-]*)*$")


def _no_duplicate_keys(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("duplicate key %r" % (key,))
        result[key] = value
    return result


def _validate_policy(policy):
    """Strict policy schema check shared with the Gradle entry; raises ValueError."""
    if not isinstance(policy, dict):
        raise ValueError("root must be an object")
    if set(policy) != set(TOP_FIELDS):
        raise ValueError("fields must be exactly %s, got %s" % (list(TOP_FIELDS), sorted(policy)))
    version = policy.get("schemaVersion")
    if type(version) is not int or version != 1:
        raise ValueError("schemaVersion must be integer 1")
    if policy.get("profile") not in ("local", "public"):
        raise ValueError("profile must be local or public")
    if policy.get("aggregates") != AGGREGATES:
        raise ValueError("aggregates must be [\":core\", \":feature\"]")
    modules = policy.get("modules")
    if not isinstance(modules, dict) or not modules:
        raise ValueError("modules must be a non-empty object")
    for mod in modules:
        if not isinstance(mod, str) or not MODULE_PATH.match(mod):
            raise ValueError("bad module path %r" % (mod,))
        if mod in AGGREGATES:
            raise ValueError("module path overlaps aggregate %s" % mod)
    for mod, spec in modules.items():
        if not isinstance(spec, dict) or set(spec) != {"visibility", "production"}:
            raise ValueError("bad module entry %s" % mod)
        if spec.get("visibility") not in ("public", "local"):
            raise ValueError("bad visibility for %s" % mod)
        if spec["visibility"] == "local":
            if mod != LOCAL_ONLY:
                raise ValueError("only %s may be local, found %s" % (LOCAL_ONLY, mod))
            if policy["profile"] == "public":
                raise ValueError("public profile must not contain local module %s" % mod)
        prod = spec.get("production")
        if not isinstance(prod, list) or not all(isinstance(t, str) for t in prod):
            raise ValueError("production for %s must be a list of strings" % mod)
        if len(prod) != len(set(prod)):
            raise ValueError("production for %s has duplicate targets" % mod)
        if prod != sorted(prod):
            raise ValueError("production for %s must be a sorted unique list" % mod)
        for target in prod:
            if target not in modules:
                raise ValueError("unknown production target %r from %s" % (target, mod))
            if target == mod:
                raise ValueError("self reference %s" % mod)
    records = policy.get("testOnly")
    if not isinstance(records, list):
        raise ValueError("testOnly must be a list")
    seen = set()
    for rec in records:
        if not isinstance(rec, dict) or set(rec) != {"from", "configuration", "to"}:
            raise ValueError("bad testOnly record")
        if rec["from"] not in modules or rec["to"] not in modules:
            raise ValueError("testOnly references unknown module")
        if rec["from"] == rec["to"]:
            raise ValueError("testOnly self reference %s" % rec["from"])
        if not isinstance(rec["configuration"], str) or not rec["configuration"]:
            raise ValueError("testOnly configuration must be non-empty")
        key = (rec["from"], rec["configuration"], rec["to"])
        if key in seen:
            raise ValueError("duplicate testOnly record %s" % (key,))
        seen.add(key)
    return policy


# Backward-compatible view derived from the repository policy (no second whitelist).
def load_policy(root):
    path = os.path.join(root, POLICY_REL)
    if not os.path.isfile(path):
        return None, "missing architecture policy: %s" % POLICY_REL.replace(os.sep, "/")
    try:
        with open(path, encoding="utf-8") as handle:
            policy = json.load(handle, object_pairs_hook=_no_duplicate_keys)
    except (OSError, ValueError) as exc:
        return None, "invalid architecture policy JSON: %s" % exc
    try:
        return _validate_policy(policy), None
    except ValueError as exc:
        return None, "invalid architecture policy: %s" % exc


_POLICY, _POLICY_ERROR = load_policy(ROOT)
ALLOWED = ({mod: set(spec["production"]) for mod, spec in _POLICY["modules"].items()}
           if _POLICY else {})


def modules(root=ROOT):
    with open(os.path.join(root, "settings.gradle"), encoding="utf-8") as handle:
        text = handle.read()
    return set(re.findall(r"['\"](:[^'\"]+)['\"]", text.split("include", 1)[1])) if "include" in text else set()


DIRECT = re.compile(r"^([A-Za-z_][\w]*)\s+project\s*\(\s*['\"](:[^'\"]+)['\"]\s*\)")
ADD_DIRECT = re.compile(r"^add\s*\(\s*['\"]([A-Za-z_][\w]*)['\"]\s*,\s*project\s*\(\s*['\"](:[^'\"]+)['\"]\s*\)\s*\)")
HW = re.compile(r"\bproject\s*(?:\(|$)")


def scan_module(root, mod):
    """Return (recognised [(config, target, line)], unparsed [(rel, line, text)])."""
    rel = mod.strip(":").replace(":", "/") + "/build.gradle"
    path = os.path.join(root, *rel.split("/"))
    recognised, unparsed = [], []
    if not os.path.isfile(path):
        return recognised, unparsed
    with open(path, encoding="utf-8") as handle:
        for number, raw in enumerate(handle, 1):
            line = raw.split("//", 1)[0].strip()
            if not line:
                continue
            m = DIRECT.match(line) or ADD_DIRECT.match(line)
            if m:
                recognised.append((m.group(1), m.group(2), number))
            elif HW.search(line):
                unparsed.append((rel.replace(os.sep, "/"), number, line[:120]))
    return recognised, unparsed


def graph(root, mods):
    """Recognised production-scope edges (kept for callers/tests of the old view)."""
    out = {}
    for mod in mods:
        recognised, _ = scan_module(root, mod)
        deps = set()
        for config, target, _line in recognised:
            if config.lower().startswith(("test", "androidtest", "debugandroidtest")):
                continue
            deps.add(target)
        out[mod] = sorted(deps)
    return out


def has_cycle(g):
    """Return the first elementary cycle found, rotated to start at its smallest node."""
    state = {}

    def visit(node, stack):
        if state.get(node) == 1:
            idx = stack.index(node)
            cycle = stack[idx:]
            pivot = cycle.index(min(cycle))
            cycle = cycle[pivot:] + cycle[:pivot]
            return cycle + [cycle[0]]
        if state.get(node) == 2:
            return None
        state[node] = 1
        for nxt in g.get(node, []):
            cyc = visit(nxt, stack + [node])
            if cyc:
                return cyc
        state[node] = 2
        return None

    for mod in g:
        cyc = visit(mod, [])
        if cyc:
            return cyc
    return None


def main(argv=None):
    ap = argparse.ArgumentParser(description="Check the Gradle module graph against the intended boundaries (read-only).")
    ap.add_argument("--root", default=ROOT, help="repository root (default: parent of scripts/)")
    args = ap.parse_args(argv)
    root = os.path.abspath(args.root)
    policy, error = load_policy(root)
    failures = []
    if error:
        print("FAIL  " + error)
        return 1
    known = set(policy["modules"])
    aggregates = set(policy["aggregates"])
    listed = modules(root)
    for agg in sorted(aggregates):
        if agg in listed:
            rel = agg.strip(":").replace(":", "/")
            if os.path.isfile(os.path.join(root, *rel.split("/"), "build.gradle")):
                failures.append("aggregate %s must not have a build script" % agg)
    mods = listed - aggregates
    for mod in sorted(mods):
        if mod not in known:
            failures.append("undocumented module: %s" % mod)
    for mod in sorted(known):
        if mod not in mods:
            failures.append("expected module missing from settings.gradle: %s" % mod)
    for mod in sorted(known & mods):
        rel = mod.strip(":").replace(":", "/") + "/build.gradle"
        if not os.path.isfile(os.path.join(root, *rel.split("/"))):
            failures.append("module %s has no build.gradle" % mod)

    test_only = {}
    test_only_configs = {}
    for rec in policy["testOnly"]:
        test_only.setdefault(rec["from"], set()).add((rec["configuration"], rec["to"]))
        test_only_configs.setdefault(rec["from"], set()).add(rec["configuration"])

    test_edges = {}
    prod_edges = {}
    cycle_graph = {}
    unparsed_all = []
    for mod in sorted(mods):
        recognised, unparsed = scan_module(root, mod)
        for rel, number, text in unparsed:
            unparsed_all.append((rel, number, text))
        if mod not in known:
            continue
        allowed = set(policy["modules"][mod]["production"])
        exact = test_only.get(mod, set())
        exact_configs = test_only_configs.get(mod, set())
        test_bad, prod_bad = set(), set()
        all_targets, prod_targets = set(), set()
        for config, target, _line in recognised:
            all_targets.add(target)
            lower = config.lower()
            is_test_name = lower.startswith(("test", "androidtest", "debugandroidtest"))
            if not is_test_name and config not in exact_configs:
                prod_targets.add(target)
            if target in allowed or (config, target) in exact:
                if not is_test_name:
                    prod_edges.setdefault(mod, set()).add(target)
                else:
                    test_edges.setdefault(mod, set()).add(target)
                continue
            if is_test_name or config in exact_configs:
                test_bad.add(target)
            else:
                prod_bad.add(target)
        if prod_bad:
            failures.append("%s has forbidden project dependencies: %s" % (mod, sorted(prod_bad)))
        if test_bad:
            failures.append("%s has forbidden test project dependencies: %s" % (mod, sorted(test_bad)))
        # Full recognised graph for reporting/cycle checks (production + test + violations).
        cycle_graph[mod] = set(all_targets)
        if all_targets:
            print("%s -> %s" % (mod, ", ".join(sorted(all_targets))))
        else:
            print("%s -> (none)" % mod)
    # Preserve the familiar line for modules with no recognised dependency after failure cases.
    for mod in sorted(known - mods):
        print("%s -> (none)" % mod)

    cycle = has_cycle(cycle_graph)
    if cycle:
        failures.append("dependency cycle: " + " -> ".join(cycle))
    for rel, number, text in unparsed_all:
        print("UNPARSED %s:%d: %s" % (rel, number, text))
    if failures:
        for item in failures:
            print("FAIL  " + item)
        return 1
    print("module dependency graph OK (%d modules)" % len(mods))
    return 0


if __name__ == "__main__":
    sys.exit(main())
