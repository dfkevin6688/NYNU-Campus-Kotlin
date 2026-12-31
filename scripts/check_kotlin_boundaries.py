#!/usr/bin/env python3
"""Kotlin package / module ownership boundary guard (P7-06).

Two operating modes:

* Policy mode (default for the real repository, when scripts/architecture_policy.json is
  present): every managed module's production and test Kotlin sources are scanned. Each
  import is resolved to the module that *declares* the symbol (by declaration, not by
  package name alone), so packages shared by several modules (cn.nynu.campusdemo root
  package, cn.nynu.campusdemo.feature.map, cn.nynu.campusdemo.feature.library, ...) are
  attributed per symbol. Aliases and fully-qualified names are handled; wildcard imports
  are accepted only when the package target is determinable and every matching owner is
  allowed; same-package references without import are checked for clearly determined type
  positions. Cross-module references are allowed only along approved Gradle edges:
  production sources use the policy production edges, test sources additionally allow the
  exact testOnly targets (e.g. :core:testing tools only for the admitted consumers' tests).
  Pure feature modules keep their stricter static bans (Compose, network implementation
  packages) and exact import exceptions (academic/cats URI, hot HttpURLConnection/URL).

* Legacy mode (no architecture policy, e.g. tiny synthetic fixtures): keeps the earlier
  per-module allow-list behaviour used before P7-06.

App baseline checks (package layout, root-package legacy list, common/designsystem/data
rules, cross-feature pairs and page imports against scripts/kotlin_boundaries.json) and the
:core:model no-Compose check run in both modes; exception lists are never extended here.

Out of static scope (manual review): reflection and dynamic calls, calls whose static
target cannot be attributed without a full Kotlin symbol table, generated-code semantics,
and copy-paste logic (tracked by scripts/kotlin_duplicate_report.py / P7-14).

Usage: python scripts/check_kotlin_boundaries.py [--root <repo-root>] [--stats]
       [--source-roots <manifest.json|->]
"""
import argparse
import collections
import json
import os
import re
import sys
from pathlib import Path

from check_module_deps import modules, load_policy

DEFAULT_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APP_MAIN_KOTLIN = "app/src/main/kotlin"
APP_ROOT_PACKAGE = "cn.nynu.campusdemo"
BASE_REL = APP_MAIN_KOTLIN + "/" + APP_ROOT_PACKAGE.replace(".", "/")
COMPONENT_COMPAT_ROOT = {
    "feature/learning/LearningTaskActivity.kt",
    "feature/library/LibraryLoginActivity.kt",
    "feature/cats/MimiUploadJobService.kt",
    "feature/timetable/CompatibilityTimetableActivity.kt",
}
PAGE_SUFFIX = re.compile(r"(Screen|Activity|Page|Panel|Dialog|Viewer)$")
IDENTIFIER = r"(?:\w+|\x60[^\x60\n]+\x60)"
QUALIFIED = rf"{IDENTIFIER}(?:[ \t]*\.[ \t]*{IDENTIFIER})*"
DIRECTIVE = re.compile(
    rf"(?:^|;)[ \t]*(package|import)[ \t]+({QUALIFIED}(?:[ \t]*\.[ \t]*\*)?)"
    rf"(?:[ \t]+as[ \t]+{IDENTIFIER})?[ \t]*(?=;|$)",
    re.M,
)
DIRECTIVE_ALIAS = re.compile(
    rf"(?:^|;)[ \t]*import[ \t]+({QUALIFIED}(?:[ \t]*\.[ \t]*\*)?)[ \t]+as[ \t]+({IDENTIFIER})[ \t]*(?=;|$)",
    re.M,
)
LEXICAL_START = re.compile(r'//|/\*|"""|["\x27\x60]')
BLOCK_BOUNDARY = re.compile(r"/\*|\*/")
TEMPLATE_TOKEN = re.compile(r'//|/\*|"""|["\x27\x60{}]')
STRING_TOKEN = {
    '"': re.compile(r'\\[^\n]|\$\{|["\n]'),
    '"""': re.compile(r'\$\{|"{3,}'),
}
CHARACTER = re.compile(r"\\[^\n]|[\x27\n]")

# Library modules whose (production) Kotlin sources get their own boundary rules. The path is
# relative to the repo root; `campus_allowed` lists the only cn.nynu.campusdemo.* packages a
# module may import (shared pure-model code from :core:model). Everything else under
# cn.nynu.campusdemo is app or another feature and is rejected for module sources.
MODULE_ROOT = "feature/catalogue/src/main/kotlin"
MODULE_CAMPUS_ALLOWED = ("cn.nynu.campusdemo.core.model.", "cn.nynu.campusdemo.core.request.")
MODULE_FORBIDDEN_IMPORTS = (
    ("androidx.compose.", "Compose"),
    ("okhttp3.", "network implementation"),
    ("okhttp.", "network implementation"),
    ("java.net.", "network implementation"),
    ("javax.net.", "network implementation"),
    ("org.apache.http.", "network implementation"),
)
NETWORK_MODULE_PACKAGE = "cn.nynu.campusdemo.core.network"
# :feature:academic carries FitnessBrowserRules, which only parses already-built HTTPS strings with
# the value types java.net.URI / URISyntaxException. No socket, URL connection or host lookup is allowed.
ACADEMIC_ALLOWED_IMPORTS = ("java.net.URI", "java.net.URISyntaxException")
# :core:qr ships a Compose scan launcher and its own layouts/Activity. It may use Compose and the
# R generated for its own namespace; app/other-feature imports and network implementations stay banned.
QR_MODULE_ROOT = "core/qr/src/main/kotlin"
QR_CAMPUS_ALLOWED = ("cn.nynu.campusdemo.feature.qr.R",)
QR_FORBIDDEN_IMPORTS = tuple(pair for pair in MODULE_FORBIDDEN_IMPORTS if pair[0] != "androidx.compose.")

# ---- P7-06 policy-mode tables (local profile, the 23 managed modules) ----
PURE_FEATURE_MODULES = (
    ":feature:catalogue", ":feature:library", ":feature:feedback", ":feature:timetable",
    ":feature:academic", ":feature:learning", ":feature:trajectory", ":feature:power",
    ":feature:water", ":feature:laundry", ":feature:home", ":feature:cats", ":feature:map",
    ":feature:quiz",
)
# :feature:hot owns a Compose UI. It may import Compose and its own feature.hot types, the
# approved core:designsystem root-package symbols, core:model/core:request, core:network
# (currently only Http, allowed through the project edge) and keeps exactly the two existing
# java.net value types used by HotImageStore.kt. Everything else network related stays banned.
HOT_ALLOWED_IMPORTS = ("java.net.HttpURLConnection", "java.net.URL")
HOT_FORBIDDEN_IMPORTS = tuple(pair for pair in MODULE_FORBIDDEN_IMPORTS if pair[0] != "androidx.compose.")
COMPOSE_FORBIDDEN = tuple(pair for pair in MODULE_FORBIDDEN_IMPORTS if pair[0] == "androidx.compose.")
# Modules whose production path structure must match the declared package (package-layout rule).
PATH_PACKAGE_MODULES = PURE_FEATURE_MODULES + (":feature:hot", ":core:qr")
GENERATED_NAMES = ("R", "BuildConfig")


def skip_block_comment(source, start):
    depth = 1
    for match in BLOCK_BOUNDARY.finditer(source, start + 2):
        depth += 1 if match[0] == "/*" else -1
        if depth == 0:
            return match.end()
    return len(source)


def skip_template(source, start):
    depth = 1
    while match := TEMPLATE_TOKEN.search(source, start):
        if match[0] in ("{", "}"):
            depth += 1 if match[0] == "{" else -1
            start = match.end()
            if depth == 0:
                return start
        else:
            start = skip_token(source, match)
    return len(source)


def skip_token(source, start):
    token = start[0]
    if token == "//":
        end = source.find("\n", start.end())
        return len(source) if end == -1 else end
    if token == "/*":
        return skip_block_comment(source, start.start())
    if token == chr(96):
        identifier = re.compile(IDENTIFIER).match(source, start.start())
        return identifier.end() if identifier else start.end()
    if token == "'":
        end = CHARACTER.search(source, start.end())
        while end and end[0].startswith("\\"):
            end = CHARACTER.search(source, end.end())
        return end.end() if end else len(source)

    cursor = start.end()
    while end := STRING_TOKEN[token].search(source, cursor):
        cursor = end.end()
        if end[0] == "\n":
            return end.start()
        if end[0].startswith('"'):
            return cursor
        if end[0] == chr(36) + "{":
            cursor = skip_template(source, cursor)
    return len(source)


def kotlin_skeleton(source):
    """Return source with comments and string/char literals blanked.

    Newlines are kept; backtick-quoted identifiers are preserved; every other literal span is
    replaced by a non-whitespace placeholder so literal text cannot look like code.
    """
    source = source.replace("\r\n", "\n").replace("\r", "\n").removeprefix("\ufeff")
    parts = []
    cursor = 0
    while match := LEXICAL_START.search(source, cursor):
        parts.append(source[cursor:match.start()])
        cursor = skip_token(source, match)
        span = source[match.start():cursor]
        if match[0] == chr(96):
            parts.append(span)
        elif match[0] in ("//", "/*"):
            parts.append(re.sub(r"[^\n]", " ", span))
        else:
            # Keep a non-whitespace placeholder so literal text cannot join two tokens.
            parts.append("~" + "\n" * span.count("\n") + "~")
    parts.append(source[cursor:])
    return "".join(parts)


def kotlin_directives(source):
    """Scan directives without treating comments or string contents as Kotlin code."""
    for match in DIRECTIVE.finditer(kotlin_skeleton(source)):
        name = re.sub(r"[ \t]*\.[ \t]*", ".", match[2]).replace(chr(96), "")
        yield match[1], name


def import_aliases(skeleton):
    """Return (alias -> imported name) for `import x.y.Z as Alias` statements."""
    aliases = {}
    for match in DIRECTIVE_ALIAS.finditer(skeleton):
        name = re.sub(r"[ \t]*\.[ \t]*", ".", match[1]).replace(chr(96), "")
        alias = match[2].strip(chr(96))
        aliases[alias] = name
    return aliases


def fixed_package_for(rel):
    parts = rel.split("/")
    if parts[0] == "common" and len(parts) > 1:
        return "cn.nynu.campusdemo.common"
    if parts[0] == "designsystem" and len(parts) > 1:
        return "cn.nynu.campusdemo.designsystem"
    if parts[0] == "data" and len(parts) > 2 and parts[1] == "local":
        return "cn.nynu.campusdemo.data.local"
    if parts[0] == "feature" and len(parts) >= 3:
        return "cn.nynu.campusdemo.feature." + ".".join(parts[1:-1])
    if parts[0] in ("host", "startup", "update", "widget") and len(parts) > 1:
        return "cn.nynu.campusdemo." + parts[0]
    if len(parts) == 1:
        return "cn.nynu.campusdemo"
    return "cn.nynu.campusdemo." + ".".join(parts[:-1])


def module_import_label(imported, campus_allowed, forbidden_imports, allowed_imports=()):
    """Return the boundary category a module import violates, or None when it is allowed."""
    if imported in allowed_imports:
        return None
    for prefix, label in forbidden_imports:
        if imported.startswith(prefix):
            return label
    if imported == NETWORK_MODULE_PACKAGE or imported.startswith(NETWORK_MODULE_PACKAGE + "."):
        return "network implementation"
    if imported == "cn.nynu.campusdemo" or imported.startswith("cn.nynu.campusdemo."):
        if not any(imported.startswith(p) or imported == p[:-1] for p in campus_allowed):
            return "app"
    return None


def module_errors(root, module=":feature:catalogue", source_root=MODULE_ROOT,
                  campus_allowed=MODULE_CAMPUS_ALLOWED, forbidden_imports=MODULE_FORBIDDEN_IMPORTS,
                  allowed_imports=()):
    """Legacy allow-list check for one reviewed module (pre-policy mode)."""
    repo = Path(root)
    base = repo / source_root
    label_prefix = "[" + module.lstrip(":") + "]"
    if not base.is_dir():
        return [label_prefix + " production source directory not found: " + source_root]
    errors = []
    for path in sorted(base.rglob("*.kt")):
        rel = path.relative_to(repo).as_posix()
        expected = ".".join(path.relative_to(base).parent.parts)
        pkg = ""
        imports = []
        for directive, name in kotlin_directives(path.read_text(encoding="utf-8")):
            if directive == "package":
                pkg = name
            else:
                imports.append(name)
        if pkg != expected:
            errors.append("%s %s declares package %s, expected %s" %
                          (label_prefix, rel, pkg or "(none)", expected))
        for imported in imports:
            label = module_import_label(imported, campus_allowed, forbidden_imports, allowed_imports)
            if label:
                errors.append("%s %s must not import %s: %s" % (label_prefix, rel, label, imported))
    return errors


def core_model_errors(root):
    repo = Path(root)
    main = repo / "core/model/src/main"
    for source in (main / "kotlin", main / "java"):
        for path in sorted(source.rglob("*.kt")):
            for directive, imported in kotlin_directives(path.read_text(encoding="utf-8")):
                if directive != "import" or not imported.startswith("androidx.compose."):
                    continue
                yield f"[core:model] {path.relative_to(repo).as_posix()} must not import Compose: {imported}"


# ---------------------------------------------------------------------------
# Kotlin top-level declaration parsing (P7-06 ownership index)
# ---------------------------------------------------------------------------
_MODIFIERS = (
    "public", "private", "internal", "protected", "expect", "actual", "inline", "value", "data",
    "sealed", "enum", "annotation", "fun", "abstract", "open", "final", "override", "suspend",
    "operator", "infix", "tailrec", "external", "const", "lateinit", "vararg", "noinline",
    "crossinline", "reified", "companion",
)
_ANNOTATION = r"@[A-Za-z_][\w.:]*(?:\((?:[^()]|\([^()]*\))*\))?"
_DECL = re.compile(
    r"^\s*(?:" + _ANNOTATION + r"\s+)*(?:(?:" + "|".join(_MODIFIERS) + r")\s+)*"
    r"(?P<kind>class|interface|object|fun|val|var|typealias)\s+(?P<rest>.*)$"
)
_IDENT = r"[A-Za-z_][A-Za-z0-9_]*"


def _strip_type_parameters(text):
    """Drop a leading `<...>` type-parameter list (best effort, balanced angle brackets)."""
    text = text.lstrip()
    if not text.startswith("<"):
        return text
    depth = 0
    for index, char in enumerate(text):
        if char == "<":
            depth += 1
        elif char == ">":
            depth -= 1
            if depth == 0:
                return text[index + 1:].lstrip()
    return text


def parse_top_level_declaration(line):
    """Return (kind, name) for a top-level Kotlin declaration line, or None.

    kind is one of 'type' (class/interface/object/typealias) or 'callable' (fun/val/var).
    Extension receivers are handled (`fun Context.name(...)`, `val Foo.bar`).
    """
    match = _DECL.match(line)
    if not match:
        return None
    kind = match.group("kind")
    rest = match.group("rest")
    if kind in ("class", "interface", "object"):
        found = re.match(r"(" + _IDENT + r")", rest)
        return ("type", found.group(1)) if found else None
    if kind == "typealias":
        found = re.match(r"(" + _IDENT + r")", rest)
        return ("type", found.group(1)) if found else None
    if kind == "fun":
        body = _strip_type_parameters(rest)
        found = re.match(r"(?:[\w.<>?, *]+\.)?\s*(" + _IDENT + r"|\x60[^\x60]+\x60)\s*\(", body)
        if found:
            return ("callable", found.group(1).strip(chr(96)))
        found = re.search(r"(" + _IDENT + r"|\x60[^\x60]+\x60)\s*\(", body)
        return ("callable", found.group(1).strip(chr(96))) if found else None
    body = _strip_type_parameters(rest)
    found = re.match(r"(?:[\w.<>?, *]+\.)?\s*(" + _IDENT + r"|\x60[^\x60]+\x60)\s*(?::|=|by|\s|$)", body)
    if found:
        return ("callable", found.group(1).strip(chr(96)))
    return None


def top_level_declarations(skeleton):
    """Return {name: kind} for declarations at brace depth 0 of cleaned Kotlin source."""
    names = {}
    depth = 0
    for line in skeleton.split("\n"):
        if depth == 0:
            parsed = parse_top_level_declaration(line)
            if parsed:
                kind, name = parsed
                names.setdefault(name, kind)
        depth += line.count("{") - line.count("}")
        if depth < 0:
            depth = 0
    return names


# ---------------------------------------------------------------------------
# Module registry, policy edges and symbol ownership index
# ---------------------------------------------------------------------------
def _module_dir(module_path):
    return module_path.lstrip(":").replace(":", "/")


def _is_test_source_set(name):
    return name.startswith("test") or name.startswith("androidTest")


def _module_code_roots(repo, module_dir):
    """Return [(sourceSetName, scope, lang, absDir)] for real dirs under <module>/src."""
    roots = []
    src = os.path.join(repo, *module_dir.split("/"), "src")
    if not os.path.isdir(src):
        return roots
    try:
        sets = sorted(os.listdir(src))
    except OSError:
        return roots
    for source_set in sets:
        set_dir = os.path.join(src, source_set)
        if not os.path.isdir(set_dir) or source_set in ("build", ".gradle"):
            continue
        for lang in ("kotlin", "java"):
            code_dir = os.path.join(set_dir, lang)
            if os.path.isdir(code_dir):
                scope = "test" if _is_test_source_set(source_set) else "production"
                roots.append((source_set, scope, lang, os.path.join(module_dir, "src", source_set, lang)))
    return roots


# Gradle scope names (init script scopeOfSet) mapped onto the two scan scopes used here.
MANIFEST_SCOPES = {
    "production": "production",
    "unitTest": "test",
    "androidTest": "test",
    "testFixtures": "test",
}


def _normalise_manifest(manifest, repo, policy):
    """Validate a Gradle source-root manifest and resolve the registered roots.

    Returns (roots, problems): roots = [(module, sourceSet, scope, relRoot, absDir)] sorted
    by (module, relRoot, sourceSet). The manifest carries the source roots that Gradle
    actually found registered for the policy modules together with the scope Gradle
    assigned, so custom roots (srcDir outside the src/<set>/<lang> convention) enter the
    package check with their real production/test scope. It is authoritative: convention
    directories are not scanned in addition.
    """
    if not isinstance(manifest, dict) or set(manifest) != {"schema", "modules", "roots"}:
        return [], ["[source-roots] manifest must be an object with exactly schema/modules/roots"]
    if type(manifest["schema"]) is not int or manifest["schema"] != 1:
        return [], ["[source-roots] unsupported manifest schema: %r" % (manifest["schema"],)]
    modules = manifest["modules"]
    if (not isinstance(modules, list) or not all(isinstance(m, str) for m in modules)
            or len(set(modules)) != len(modules)):
        return [], ["[source-roots] manifest modules must be a duplicate-free list of module paths"]
    if sorted(modules) != sorted(policy["modules"]):
        return [], ["[source-roots] manifest modules do not match the policy modules"]
    entries = manifest["roots"]
    if not isinstance(entries, list):
        return [], ["[source-roots] manifest roots must be a list"]
    problems = []
    roots = []
    for index, entry in enumerate(entries):
        if not isinstance(entry, dict) or set(entry) != {"module", "sourceSet", "scope", "path"}:
            problems.append("[source-roots] root #%d must have exactly module/sourceSet/scope/path" % index)
            continue
        module = entry["module"]
        source_set = entry["sourceSet"]
        scope = entry["scope"]
        rel_root = entry["path"]
        if not isinstance(module, str) or module not in policy["modules"]:
            problems.append("[source-roots] root #%d names an unmanaged module: %r" % (index, module))
            continue
        if not isinstance(source_set, str) or not source_set or any(c in source_set for c in "/\\"):
            problems.append("[source-roots] root #%d has an invalid sourceSet: %r" % (index, source_set))
            continue
        if scope not in MANIFEST_SCOPES:
            problems.append("[source-roots] root #%d has an unknown scope: %r" % (index, scope))
            continue
        if (not isinstance(rel_root, str) or not rel_root or rel_root.startswith("/")
                or any(c in rel_root for c in "\\:")
                or any(part in ("", ".", "..") for part in rel_root.split("/"))):
            problems.append("[source-roots] root #%d path must be a normalised module-relative path: %r"
                            % (index, rel_root))
            continue
        module_abs = os.path.join(repo, *_module_dir(module).split("/"))
        module_real = os.path.realpath(module_abs)
        abs_dir = os.path.join(module_abs, *rel_root.split("/"))
        real_dir = os.path.realpath(abs_dir)
        try:
            inside = os.path.commonpath([module_real, real_dir]) == module_real and real_dir != module_real
        except ValueError:
            inside = False
        if not inside:
            problems.append("[source-roots] root %s %s %s resolves outside its module: %s"
                            % (module, source_set, rel_root, real_dir))
            continue
        if not os.path.isdir(real_dir):
            problems.append("[source-roots] root %s %s %s does not exist" % (module, source_set, rel_root))
            continue
        roots.append((module, source_set, MANIFEST_SCOPES[scope], rel_root, abs_dir))
    if problems:
        return [], problems
    roots.sort(key=lambda r: (r[0], r[3], r[1]))
    deduped = []
    seen = {}
    for module, source_set, scope, rel_root, abs_dir in roots:
        key = (module, os.path.normcase(os.path.realpath(abs_dir)))
        if key in seen:
            if seen[key] != scope:
                problems.append("[source-roots] root %s %s is registered in both production and test scope"
                                % (module, rel_root))
            continue
        seen[key] = scope
        deduped.append((module, source_set, scope, rel_root, abs_dir))
    if problems:
        return [], problems
    return deduped, []


def _read_namespaces(repo, module_paths):
    namespaces = {}
    for module in module_paths:
        build_file = os.path.join(repo, *(_module_dir(module) + "/build.gradle").split("/"))
        if not os.path.isfile(build_file):
            continue
        text = Path(build_file).read_text(encoding="utf-8", errors="replace")
        found = re.search(r"namespace\s*=\s*['\"]([^'\"]+)['\"]", text)
        if found:
            namespaces.setdefault(found.group(1), module)
    return namespaces


class ProjectIndex:
    """Per-package declaration ownership built from the scanned module sources."""

    def __init__(self):
        self.prod_symbols = collections.defaultdict(dict)   # pkg -> name -> {module: kind}
        self.test_symbols = collections.defaultdict(dict)   # pkg -> name -> {module: kind}
        self.namespaces = {}
        self.ambiguous = 0

    def add(self, scope, module, pkg, name, kind):
        table = self.prod_symbols if scope == "production" else self.test_symbols
        table[pkg].setdefault(name, {})[module] = kind

    def package_owners(self, pkg, module, is_test):
        owners = set()
        for owners_by_module in self.prod_symbols.get(pkg, {}).values():
            owners.update(owners_by_module.keys())
        if is_test:
            for owners_by_module in self.test_symbols.get(pkg, {}).values():
                if module in owners_by_module:
                    owners.add(module)
        return owners

    def symbol_owners(self, pkg, name, module, is_test, kind=None):
        owners = set()
        for owner, owner_kind in self.prod_symbols.get(pkg, {}).get(name, {}).items():
            if kind is None or owner_kind == kind:
                owners.add(owner)
        if is_test:
            owner_kind = self.test_symbols.get(pkg, {}).get(name, {}).get(module)
            if owner_kind is not None and (kind is None or owner_kind == kind):
                owners.add(module)
        return owners


def _allowed_targets(policy, module, is_test):
    allowed = {module}
    spec = policy["modules"].get(module, {})
    allowed.update(spec.get("production", []))
    if is_test:
        for record in policy["testOnly"]:
            if record["from"] == module:
                allowed.add(record["to"])
    return allowed


def _resolve_import(imported, module, is_test, index):
    """Resolve an imported name to owner modules.

    Returns (status, owners) with status in wildcard / symbol / generated / package / unresolved.
    """
    if imported.endswith(".*"):
        pkg = imported[:-2]
        return "wildcard", index.package_owners(pkg, module, is_test)
    parts = imported.split(".")
    for cut in range(len(parts) - 1, 0, -1):
        pkg = ".".join(parts[:cut])
        name = parts[cut]
        owners = index.symbol_owners(pkg, name, module, is_test)
        if owners:
            return "symbol", owners
        if name in GENERATED_NAMES and pkg in index.namespaces:
            return "generated", {index.namespaces[pkg]}
    for cut in range(len(parts) - 1, 0, -1):
        pkg = ".".join(parts[:cut])
        owners = index.package_owners(pkg, module, is_test)
        if owners:
            return "package", owners
    return "unresolved", set()


def _judge(module, allowed, status, owners):
    """Return 'ok', 'ambiguous' (symbol collision with one legal owner; manual review) or 'violation'."""
    if status == "unresolved":
        return "violation"
    if not owners:
        return "violation"
    if owners <= allowed:
        return "ok"
    if status == "wildcard":
        # A star import is accepted only when the target is determinable and every matching
        # owner is allowed; shared packages get no blanket exemption.
        return "violation"
    if owners & allowed:
        return "ambiguous"
    return "violation"


def _owners_text(owners):
    return " ".join(sorted(owners))


def _reference_message(index, label, rel, module, allowed, status, owners, imported):
    if status == "unresolved" or not owners:
        return (f"[{label}] {rel} must not import app: {imported} "
                f"(no declaration found in scanned module sources)")
    if status == "wildcard":
        return (f"[{label}] {rel} must not import wildcard {imported}: package owners "
                f"{_owners_text(owners)} are not all allowed for {module} "
                f"(allowed: {_owners_text(allowed)})")
    target = "app" if owners == {":app"} else "module " + _owners_text(owners)
    return (f"[{label}] {rel} must not import {target}: {imported} "
            f"(declared in {_owners_text(owners)}; allowed targets for {module}: {_owners_text(allowed)})")


_FQN = re.compile(r"(?<![\w.])cn\.nynu\.campusdemo(?:\.[A-Za-z_]\w*)+")


def _resolve_fqn(text, module, is_test, index):
    parts = text.split(".")
    for cut in range(len(parts) - 1, 0, -1):
        pkg = ".".join(parts[:cut])
        name = parts[cut]
        owners = index.symbol_owners(pkg, name, module, is_test)
        if owners:
            return "symbol", owners
        if name in GENERATED_NAMES and pkg in index.namespaces:
            return "generated", {index.namespaces[pkg]}
    for cut in range(len(parts), 0, -1):
        pkg = ".".join(parts[:cut])
        owners = index.package_owners(pkg, module, is_test)
        if owners:
            return "package", owners
    return "unresolved", set()


def _type_position_re(name):
    return re.compile(r"(?<![.\w])" + re.escape(name) + r"(?![\w])")


_PRECEDING_TYPE = re.compile(r"(?::\s*|->\s*|\bas\s+|\bis\s+|::\s*)$")


def _same_package_type_violations(skeleton, module, pkg, is_test, allowed, index, imported_names, wildcard_packages):
    """Return [(name, owners)] for clearly type-position same-package references owned by others."""
    violations = []
    candidates = {}
    for name, by_module in index.prod_symbols.get(pkg, {}).items():
        if module in by_module:
            continue
        if any(kind == "type" for kind in by_module.values()):
            candidates[name] = {owner for owner, kind in by_module.items() if kind == "type"}
    for name in list(candidates):
        if not name[:1].isupper():
            del candidates[name]
    if not candidates:
        return violations
    for name in list(candidates):
        if name in imported_names:
            del candidates[name]
            continue
        # A name brought in by a wildcard import of another package is not a same-package reference.
        if any(name in index.prod_symbols.get(wild, {}) for wild in wildcard_packages):
            del candidates[name]
            continue
        # Declared locally anywhere in this file (top-level or nested).
        if re.search(r"\b(?:class|interface|object|typealias)\s+" + re.escape(name) + r"\b", skeleton):
            del candidates[name]
            continue
    for name, owners in candidates.items():
        for match in _type_position_re(name).finditer(skeleton):
            start = match.start()
            before = skeleton[max(0, start - 48):start]
            after = skeleton[match.end():match.end() + 2]
            if _PRECEDING_TYPE.search(before) or after.startswith("::"):
                if module not in owners:
                    violations.append((name, owners))
                break
    return violations


# ---------------------------------------------------------------------------
# Policy-mode check (P7-06)
# ---------------------------------------------------------------------------
def _static_rules_for(module):
    """Return (forbidden_imports, allowed_imports, ban_network_module) for production sources."""
    if module in PURE_FEATURE_MODULES:
        allowed = ()
        if module == ":feature:academic":
            allowed = ACADEMIC_ALLOWED_IMPORTS
        elif module == ":feature:cats":
            allowed = ("java.net.URI",)
        return MODULE_FORBIDDEN_IMPORTS, allowed, True
    if module == ":feature:hot":
        return HOT_FORBIDDEN_IMPORTS, HOT_ALLOWED_IMPORTS, False
    if module == ":core:qr":
        return QR_FORBIDDEN_IMPORTS, (), True
    if module == ":core:model":
        return COMPOSE_FORBIDDEN, (), False
    return (), (), False


def _static_label(imported, forbidden_imports, allowed_imports, ban_network_module):
    if imported in allowed_imports:
        return None
    for prefix, label in forbidden_imports:
        if imported.startswith(prefix):
            return label
    if ban_network_module and (imported == NETWORK_MODULE_PACKAGE or imported.startswith(NETWORK_MODULE_PACKAGE + ".")):
        return "network implementation"
    return None


def _policy_module_files(repo, policy, register_roots=None):
    """Return files = [(module, scope, sourceSet, relPath, absPath, codeRoot)].

    Without register_roots the historical convention layout (<module>/src/<set>/{kotlin,java})
    is enumerated. When the Gradle manifest roots are supplied they are authoritative: only
    registered roots are walked, each with the scope Gradle assigned, and a file reachable
    through several roots (shared variant dirs) is scanned once. Inside a source root,
    directory names such as build are ordinary path components.
    """
    files = []
    if register_roots is not None:
        seen = set()
        for module, source_set, scope, _rel_root, base in register_roots:
            module_real = os.path.realpath(os.path.join(repo, *_module_dir(module).split("/")))
            for dirpath, dirnames, filenames in os.walk(base):
                dirnames.sort()
                for filename in sorted(filenames):
                    if not filename.endswith(".kt"):
                        continue
                    abs_path = os.path.join(dirpath, filename)
                    real_path = os.path.realpath(abs_path)
                    try:
                        inside = os.path.commonpath([module_real, real_path]) == module_real
                    except ValueError:
                        inside = False
                    if not inside:
                        continue  # link escape is already rejected by Gradle as SOURCE_OWNER
                    key = (module, os.path.normcase(real_path))
                    if key in seen:
                        continue
                    seen.add(key)
                    rel_path = os.path.relpath(abs_path, repo).replace("\\", "/")
                    files.append((module, scope, source_set, rel_path, abs_path, base))
        return files
    for module in sorted(policy["modules"]):
        module_dir = _module_dir(module)
        for source_set, scope, _lang, rel_root in _module_code_roots(repo, module_dir):
            base = os.path.join(repo, *rel_root.split("/"))
            if not os.path.isdir(base):
                continue
            for dirpath, dirnames, filenames in os.walk(base):
                dirnames.sort()
                for filename in sorted(filenames):
                    if not filename.endswith(".kt"):
                        continue
                    abs_path = os.path.join(dirpath, filename)
                    rel_path = os.path.relpath(abs_path, repo).replace("\\", "/")
                    files.append((module, scope, source_set, rel_path, abs_path, base))
    return files


def _validate_boundary_baseline(exceptions):
    """Strict structural validation of scripts/kotlin_boundaries.json (no silent schema growth)."""
    problems = []
    if not isinstance(exceptions, dict):
        return ["boundary baseline root must be an object"]
    expected = {"description", "common_allowed", "designsystem_allowed", "data_local_allowed",
                "feature_pair_baseline", "page_import_allowed", "legacy_root_files"}
    unknown = set(exceptions) - expected
    if unknown:
        problems.append("unknown baseline keys: " + ", ".join(sorted(unknown)))
    for key in ("common_allowed", "designsystem_allowed", "data_local_allowed"):
        items = exceptions.get(key, [])
        if not isinstance(items, list):
            problems.append(f"{key} must be a list")
            continue
        for item in items:
            if not isinstance(item, dict) or not {"file", "import"} <= set(item) or set(item) - {"file", "import", "reason"}:
                problems.append(f"{key} record must have file/import/reason: {item!r}")
    pair_seen = set()
    pair_items = exceptions.get("feature_pair_baseline", [])
    if not isinstance(pair_items, list):
        problems.append("feature_pair_baseline must be a list")
        pair_items = []
    for item in pair_items:
        if not isinstance(item, dict) or set(item) != {"from", "to", "count"}:
            problems.append(f"feature_pair_baseline record must have from/to/count: {item!r}")
            continue
        if type(item["count"]) is not int or item["count"] < 0:
            problems.append(f"feature_pair_baseline count must be a non-negative integer: {item!r}")
        key = (item["from"], item["to"])
        if key in pair_seen:
            problems.append(f"duplicate feature_pair_baseline record: {key}")
        pair_seen.add(key)
    page_items = exceptions.get("page_import_allowed", [])
    if not isinstance(page_items, list):
        problems.append("page_import_allowed must be a list")
        page_items = []
    for item in page_items:
        if not isinstance(item, dict) or not {"file", "import"} <= set(item) or set(item) - {"file", "import", "reason"}:
            problems.append(f"page_import_allowed record must have file/import/reason: {item!r}")
    if not isinstance(exceptions.get("legacy_root_files", []), list):
        problems.append("legacy_root_files must be a list")
    return problems


def _policy_errors(repo, policy, exceptions, stats, register_roots=None):
    errors = []
    files = _policy_module_files(repo, policy, register_roots)
    legacy_app_files = {BASE_REL + "/" + path for path in exceptions.get("legacy_root_files", [])}
    app_main_root = os.path.join(repo, *APP_MAIN_KOTLIN.split("/"))
    index = ProjectIndex()
    index.namespaces = _read_namespaces(repo, list(policy["modules"]))
    file_packages = {}
    skeletons = {}
    for module, scope, _source_set, rel_path, abs_path, _base in files:
        text = Path(abs_path).read_text(encoding="utf-8", errors="replace")
        skeleton = kotlin_skeleton(text)
        skeletons[rel_path] = (skeleton, text)
        pkg = ""
        for directive, name in kotlin_directives(text):
            if directive == "package":
                pkg = name
        file_packages[rel_path] = pkg
        for name, kind in top_level_declarations(skeleton).items():
            index.add(scope, module, pkg, name, kind)

    production_files = sum(1 for item in files if item[1] == "production")
    test_files = sum(1 for item in files if item[1] == "test")
    imports_checked = 0
    qualified_checked = 0
    same_package_checked = 0
    ambiguous = 0

    for module, scope, source_set, rel_path, abs_path, code_root in files:
        skeleton, text = skeletons[rel_path]
        is_test = scope == "test"
        label = module.lstrip(":") + ("/test" if is_test else "")
        allowed = _allowed_targets(policy, module, is_test)
        forbidden_imports, allowed_imports, ban_network_module = _static_rules_for(module)
        pkg = file_packages[rel_path]
        directives = list(kotlin_directives(text))
        raw_imports = [name for directive, name in directives if directive == "import"]
        imported_names = {name.split(".")[-1] for name in raw_imports}
        imported_names.update(import_aliases(skeleton))
        wildcard_packages = [name[:-2] for name in raw_imports if name.endswith(".*")]

        # 1) The Gradle gate checks the directory relative to the actual registered root.
        # Standalone boundary scans retain their conventional production checks.
        if register_roots is not None or (not is_test and module in PATH_PACKAGE_MODULES):
            rel_under_root = os.path.relpath(abs_path, code_root).replace("\\", "/")
            expected = ".".join(rel_under_root.split("/")[:-1])
            # The reviewed app/main exceptions are for exact paths in the old root package.
            # They never apply to tests, another package, or another registered root.
            legacy_layout = (module == ":app" and not is_test and code_root == app_main_root
                             and pkg == APP_ROOT_PACKAGE and rel_path in legacy_app_files)
            if pkg != expected and not legacy_layout:
                errors.append("[%s] %s declares package %s, directory package is %s" %
                              (label, rel_path, pkg or "(default)", expected or "(default)"))

        # 2) static library-level bans (Compose / network implementations / own-R allowlist)
        for directive, name in directives:
            if directive != "import":
                continue
            if module == ":core:model" and name.startswith("androidx.compose."):
                errors.append(f"[{label}] {rel_path} must not import Compose: {name}")
                continue
            banned = _static_label(name, forbidden_imports, allowed_imports, ban_network_module)
            if banned:
                errors.append(f"[{label}] {rel_path} must not import {banned}: {name}")
                continue
            if not (name == "cn.nynu.campusdemo" or name.startswith("cn.nynu.campusdemo.")
                    or name.startswith("cn.nynu.campus.")):
                continue
            imports_checked += 1
            status, owners = _resolve_import(name, module, is_test, index)
            verdict = _judge(module, allowed, status, owners)
            if verdict == "ok":
                continue
            if verdict == "ambiguous":
                ambiguous += 1
                continue
            errors.append(_reference_message(index, label, rel_path, module, allowed, status, owners, name))

        # 3) fully-qualified references inside code (not import lines)
        body = "\n".join(line for line in skeleton.split("\n")
                         if not re.match(r"^\s*(?:package|import)\b", line))
        for match in _FQN.finditer(body):
            qualified_checked += 1
            text_fqn = match.group(0)
            status, owners = _resolve_fqn(text_fqn, module, is_test, index)
            verdict = _judge(module, allowed, status, owners)
            if verdict == "ok":
                continue
            if verdict == "ambiguous":
                ambiguous += 1
                continue
            if status == "unresolved":
                continue  # not a project-owned reference; external/unresolvable names are manual review
            errors.append(
                f"[{label}] {rel_path} must not reference {text_fqn} "
                f"(declared in {_owners_text(owners)}; allowed targets for {module}: {_owners_text(allowed)})")

        # 4) same-package references without import (clearly determined type positions only)
        if pkg:
            for name, owners in _same_package_type_violations(
                    skeleton, module, pkg, is_test, allowed, index, imported_names, wildcard_packages):
                same_package_checked += 1
                if owners <= allowed:
                    continue
                if owners & allowed:
                    ambiguous += 1
                    continue
                errors.append(
                    f"[{label}] {rel_path} references package type {name} declared in {_owners_text(owners)} "
                    f"without import (allowed targets for {module}: {_owners_text(allowed)})")
        if stats is not None:
            stats["_ownership_files"] = stats.get("_ownership_files", 0) + 1

    index.ambiguous = ambiguous
    if stats is not None:
        stats["modules"] = len(policy["modules"])
        stats["production_files"] = production_files
        stats["test_files"] = test_files
        stats["imports_checked"] = imports_checked
        stats["qualified_checked"] = qualified_checked
        stats["same_package_checked"] = same_package_checked
        stats["ambiguous"] = ambiguous
    return errors


# ---------------------------------------------------------------------------
# Legacy mode checks (no architecture policy present)
# ---------------------------------------------------------------------------
def _legacy_module_errors(root):
    errors = []
    errors.extend(core_model_errors(root))
    errors.extend(module_errors(root))
    settings = Path(root) / "settings.gradle"
    if settings.is_file() and ":feature:library" in modules(root):
        errors.extend(module_errors(root, ":feature:library", "feature/library/src/main/kotlin", ()))
    if settings.is_file() and ":feature:feedback" in modules(root):
        errors.extend(module_errors(root, ":feature:feedback", "feature/feedback/src/main/kotlin", ()))
    if settings.is_file() and ":feature:timetable" in modules(root):
        errors.extend(module_errors(root, ":feature:timetable", "feature/timetable/src/main/kotlin"))
    if settings.is_file() and ":feature:academic" in modules(root):
        errors.extend(module_errors(root, ":feature:academic", "feature/academic/src/main/kotlin",
                                    MODULE_CAMPUS_ALLOWED, MODULE_FORBIDDEN_IMPORTS, ACADEMIC_ALLOWED_IMPORTS))
    if settings.is_file() and ":feature:learning" in modules(root):
        errors.extend(module_errors(root, ":feature:learning", "feature/learning/src/main/kotlin"))
    if settings.is_file() and ":feature:trajectory" in modules(root):
        errors.extend(module_errors(root, ":feature:trajectory", "feature/trajectory/src/main/kotlin",
                                    campus_allowed=()))
    if settings.is_file() and ":feature:power" in modules(root):
        errors.extend(module_errors(root, ":feature:power", "feature/power/src/main/kotlin"))
    if settings.is_file() and ":feature:water" in modules(root):
        errors.extend(module_errors(root, ":feature:water", "feature/water/src/main/kotlin"))
    if settings.is_file() and ":feature:quiz" in modules(root):
        errors.extend(module_errors(root, ":feature:quiz", "feature/quiz/src/main/kotlin"))
    if settings.is_file() and ":feature:laundry" in modules(root):
        errors.extend(module_errors(root, ":feature:laundry", "feature/laundry/src/main/kotlin"))
    if settings.is_file() and ":feature:home" in modules(root):
        errors.extend(module_errors(root, ":feature:home", "feature/home/src/main/kotlin"))
    if settings.is_file() and ":feature:cats" in modules(root):
        errors.extend(module_errors(root, ":feature:cats", "feature/cats/src/main/kotlin",
                                    MODULE_CAMPUS_ALLOWED, MODULE_FORBIDDEN_IMPORTS, ("java.net.URI",)))
    if settings.is_file() and ":feature:map" in modules(root):
        errors.extend(module_errors(root, ":feature:map", "feature/map/src/main/kotlin"))
    if settings.is_file() and ":core:qr" in modules(root):
        errors.extend(module_errors(root, ":core:qr", QR_MODULE_ROOT, QR_CAMPUS_ALLOWED, QR_FORBIDDEN_IMPORTS))
    return errors


def _app_baseline_errors(root, exceptions, stats):
    errors = []
    base = os.path.join(root, *BASE_REL.split("/"))
    if not os.path.isdir(base):
        return ["Kotlin base directory not found: " + base]
    legacy_root = set(exceptions.get("legacy_root_files", []))
    files = []
    for dp, dn, fs in os.walk(base):
        dn.sort()
        for f in sorted(fs):
            if f.endswith(".kt"):
                p = os.path.join(dp, f)
                rel = os.path.relpath(p, base).replace("\\", "/")
                pkg = ""
                imports = []
                for directive, name in kotlin_directives(Path(p).read_text(encoding="utf-8")):
                    if directive == "package":
                        pkg = name
                    else:
                        imports.append(name)
                files.append((rel, pkg, imports))

    common_allowed = {(x["file"], x["import"]) for x in exceptions.get("common_allowed", [])}
    design_allowed = {(x["file"], x["import"]) for x in exceptions.get("designsystem_allowed", [])}
    data_allowed = {(x["file"], x["import"]) for x in exceptions.get("data_local_allowed", [])}
    page_allowed = {(x["file"], x["import"]) for x in exceptions.get("page_import_allowed", [])}
    pair_baseline = {(x["from"], x["to"]): x["count"] for x in exceptions.get("feature_pair_baseline", [])}
    pair_counts = collections.Counter()

    for rel, pkg, imports in files:
        expected = fixed_package_for(rel)
        root_pkg = pkg == APP_ROOT_PACKAGE
        if rel in COMPONENT_COMPAT_ROOT:
            if not root_pkg:
                errors.append("[layout] manifest compat component must stay in root package: %s -> %s" % (rel, pkg))
        elif root_pkg:
            if rel not in legacy_root:
                errors.append("[layout] new file must use its business package (root package only for recorded legacy files): %s" % rel)
        elif pkg != expected:
            errors.append("[layout] %s declares package %s, expected %s" % (rel, pkg, expected))
        if pkg == "cn.nynu.campusdemo.common" or rel.startswith("common/"):
            for im in imports:
                if (".feature." in im or im.endswith(".host") or ".host." in im) and (rel, im) not in common_allowed:
                    errors.append("[common] %s imports concrete business type %s (not in exceptions)" % (rel, im))
        if pkg == "cn.nynu.campusdemo.designsystem" or rel.startswith("designsystem/"):
            for im in imports:
                if ".feature." in im and (rel, im) not in design_allowed:
                    errors.append("[designsystem] %s imports feature package %s (not in exceptions)" % (rel, im))
        if rel.startswith("data/local/"):
            for im in imports:
                if im.startswith("androidx.compose"):
                    errors.append("[data] %s must not depend on Compose UI: %s" % (rel, im))
                elif (".feature." in im or ".host." in im) and (rel, im) not in data_allowed:
                    errors.append("[data] %s adds new feature/host dependency %s (not in exceptions)" % (rel, im))

        src_feature = re.search(r"^cn\.nynu\.campusdemo\.feature\.(\w+)", pkg)
        if src_feature:
            src = "feature." + src_feature.group(1)
            for im in imports:
                target = re.fullmatch(r"cn\.nynu\.campusdemo\.feature\.(\w+)\.(.+)", im)
                if im == "cn.nynu.campusdemo.feature.*" or (
                    target and "feature." + target[1] != src and im.endswith(".*")
                ):
                    errors.append(f"[feature-wildcard] {rel} must explicitly import cross-feature symbols: {im}")
                    continue
                if not target:
                    continue
                dst = "feature." + target[1]
                if dst == src:
                    continue
                pair_counts[(src, dst)] += 1
                imported_symbols = target[2].split(".")
                if any(PAGE_SUFFIX.search(symbol) for symbol in imported_symbols) and (rel, im) not in page_allowed:
                    errors.append("[page] %s imports another feature's concrete page %s (add explicit exception if justified)"
                                  % (rel, im))

    for pair, count in sorted(pair_counts.items()):
        base_count = pair_baseline.get(pair, 0)
        if count > base_count:
            errors.append("[feature-deps] %s -> %s imports increased %d -> %d; update boundaries only with review"
                          % (pair[0], pair[1], base_count, count))
    if stats is not None:
        stats.update(common=len(common_allowed), designsystem=len(design_allowed), data=len(data_allowed),
                     active_pairs=len(pair_counts), allowed_pairs=len(pair_baseline),
                     imports=sum(pair_counts.values()), allowed_imports=sum(pair_baseline.values()))
    return errors


def collect(root, exceptions_path, stats=None, source_roots=None):
    exceptions = json.loads(Path(exceptions_path).read_text(encoding="utf-8"))
    baseline_problems = _validate_boundary_baseline(exceptions)
    if baseline_problems:
        # Validate the exception baseline before any consumer indexes it (no crash on malformed records).
        return ["[baseline] " + problem for problem in baseline_problems]
    policy, _policy_error = load_policy(root)
    errors = _app_baseline_errors(root, exceptions, stats)
    if policy is None:
        # Legacy fixture mode: keep the earlier allow-list module checks.
        errors.extend(_legacy_module_errors(root))
    else:
        register_roots = None
        if source_roots is not None:
            register_roots, problems = _normalise_manifest(source_roots, root, policy)
            if problems:
                # A malformed or inconsistent manifest must never fall back to a narrower scan.
                return errors + problems
        if stats is not None:
            stats["source_roots_mode"] = "gradle-manifest" if register_roots is not None else "convention"
            stats["source_roots"] = len(register_roots) if register_roots is not None else 0
        errors.extend(_policy_errors(root, policy, exceptions, stats, register_roots))
    return errors


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default=DEFAULT_ROOT)
    ap.add_argument("--stats", action="store_true", help="print current dependency counts")
    ap.add_argument("--source-roots", metavar="MANIFEST",
                    help="Gradle source-root manifest (JSON file or '-' for stdin); "
                         "when given it is authoritative for the scanned roots")
    args = ap.parse_args()
    root = os.path.abspath(args.root)
    source_roots = None
    if args.source_roots is not None:
        try:
            if args.source_roots == "-":
                raw = sys.stdin.buffer.read().decode("utf-8")
            else:
                raw = Path(args.source_roots).read_text(encoding="utf-8")
            source_roots = json.loads(raw)
        except (OSError, ValueError) as exc:
            print("KOTLIN BOUNDARY CHECK FAILED (1)")
            print("  FAIL [source-roots] cannot read manifest: %s" % exc)
            return 1
    stats = {} if (args.stats or source_roots is not None) else None
    errors = collect(root, os.path.join(root, "scripts", "kotlin_boundaries.json"), stats, source_roots)
    if source_roots is not None and stats is not None and stats.get("source_roots_mode") == "gradle-manifest":
        print("SourceRoots: mode=gradle-manifest roots=%d files=%d productionFiles=%d testFiles=%d" % (
            stats.get("source_roots", 0),
            stats.get("production_files", 0) + stats.get("test_files", 0),
            stats.get("production_files", 0),
            stats.get("test_files", 0)))
    if stats and args.stats:
        print("Exceptions: common={common}, designsystem={designsystem}, data={data}; "
              "feature pairs={active_pairs}/{allowed_pairs}, imports={imports}/{allowed_imports}".format(**stats))
        if "modules" in stats:
            print("Modules: modules={modules}, productionFiles={production_files}, testFiles={test_files}, "
                  "importsChecked={imports_checked}, qualifiedNames={qualified_checked}, "
                  "samePackageChecked={same_package_checked}, ambiguousSkipped={ambiguous}".format(**stats))
    if errors:
        print("KOTLIN BOUNDARY CHECK FAILED (%d)" % len(errors))
        for err in errors:
            print("  FAIL", err)
        return 1
    print("Kotlin boundary check OK (app package boundaries, core:model Compose imports, module package ownership)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
