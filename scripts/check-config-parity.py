#!/usr/bin/env python3
"""Repo-wide configuration default parity checker.

Checks that defaults documented or repeated across application.properties,
docker-compose.yml, README.md and .env.example stay in lockstep.
"""

from __future__ import annotations

import argparse
import re
import sys
from decimal import Decimal, InvalidOperation
from pathlib import Path

PROPERTIES_FILES = (
    "curator/src/main/resources/application.properties",
    "aura-sync-sidecar/src/main/resources/application.properties",
)
JAVA_MAIN_DIRS = (
    "curator/src/main/java",
    "aura-sync-sidecar/src/main/java",
)
SIDECAR_SETTINGS_FILE = (
    "aura-sync-sidecar/src/main/java/dev/schaefer/immich/sidecar/application/SidecarRunSettings.java"
)
SIDECAR_SETTINGS_CONSTANTS = (
    ("DEFAULT_DELAY_BETWEEN_ASSETS_MS", "sidecar.upload.delay-between-assets-ms", False),
    ("DEFAULT_MAX_ATTEMPTS", "sidecar.upload.max-attempts", False),
    ("DEFAULT_RETRY_BACKOFF_MS", "sidecar.upload.retry-backoff-ms", True),
    ("DEFAULT_MIN_SUCCESS_RATIO", "sidecar.cleanup.min-success-ratio", False),
)
HOST_DIR_VARS = ("STAGING_HOST_DIR", "STATE_HOST_DIR", "EXPORT_HOST_DIR")
REQUIRED_EXTENSIONS = ("hif", "jp2", "psd", "svg", "3fr", "raw", "x3f")


def read_required(root: Path, relative: str, errors: list[str]) -> str | None:
    path = root / relative
    if not path.is_file():
        errors.append(f"required file is missing: {relative}")
        return None
    return path.read_text()


def load_properties(root: Path, errors: list[str]) -> tuple[dict[str, str], dict[str, str]]:
    property_defaults: dict[str, str] = {}
    env_defaults: dict[str, str] = {}
    for relative in PROPERTIES_FILES:
        text = read_required(root, relative, errors)
        if text is None:
            continue
        for line in text.splitlines():
            match = re.match(r"^([A-Za-z0-9_.-]+)=\$\{([A-Z0-9_]+):(.*)\}$", line.strip())
            if not match:
                continue
            key, var, default = match.group(1), match.group(2), match.group(3)
            value = default if default else "unset"
            if key in property_defaults and property_defaults[key] != value:
                errors.append(
                    f"conflicting defaults for property {key} "
                    f"({property_defaults[key]} vs {value})"
                )
            else:
                property_defaults[key] = value
            if var in env_defaults and env_defaults[var] != value:
                errors.append(
                    f"conflicting defaults for {var} across application.properties files "
                    f"({env_defaults[var]} vs {value})"
                )
            else:
                env_defaults[var] = value
    return property_defaults, env_defaults


def load_readme(root: Path, errors: list[str]) -> str | None:
    return read_required(root, "README.md", errors)


def strip_java_comments(source: str) -> str:
    result: list[str] = []
    index = 0
    length = len(source)
    state = "code"
    while index < length:
        char = source[index]
        following = source[index + 1] if index + 1 < length else ""
        if state == "code":
            if char == "/" and following == "/":
                state = "line"
                index += 2
                continue
            if char == "/" and following == "*":
                state = "block"
                index += 2
                continue
            if char == '"':
                state = "string"
            elif char == "'":
                state = "char"
            result.append(char)
            index += 1
        elif state == "line":
            if char == "\n":
                result.append(char)
                state = "code"
            index += 1
        elif state == "block":
            if char == "*" and following == "/":
                state = "code"
                index += 2
            else:
                index += 1
        elif state == "string":
            result.append(char)
            if char == "\\" and index + 1 < length:
                result.append(source[index + 1])
                index += 2
                continue
            if char == '"':
                state = "code"
            index += 1
        elif state == "char":
            result.append(char)
            if char == "\\" and index + 1 < length:
                result.append(source[index + 1])
                index += 2
                continue
            if char == "'":
                state = "code"
            index += 1
    return "".join(result)


def find_matching_brace(source: str, open_index: int) -> int:
    depth = 0
    index = open_index
    in_string = False
    in_char = False
    while index < len(source):
        char = source[index]
        if in_string:
            if char == "\\":
                index += 2
                continue
            if char == '"':
                in_string = False
        elif in_char:
            if char == "\\":
                index += 2
                continue
            if char == "'":
                in_char = False
        elif char == '"':
            in_string = True
        elif char == "'":
            in_char = True
        elif char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return index
        index += 1
    return -1


def camel_to_kebab(name: str) -> str:
    return re.sub(r"(?<!^)([A-Z])", r"-\1", name).lower()


def unescape_java_string(raw: str) -> str:
    escapes = {"n": "\n", "r": "\r", "t": "\t", '"': '"', "\\": "\\", "'": "'"}
    return re.sub(r"\\(.)", lambda match: escapes.get(match.group(1), match.group(1)), raw)


def parse_java_config_defaults(root: Path, errors: list[str]) -> dict[str, str]:
    defaults: dict[str, str] = {}
    for relative in JAVA_MAIN_DIRS:
        base = root / relative
        if not base.is_dir():
            errors.append(f"required source directory is missing: {relative}")
            continue
        for path in sorted(base.rglob("*.java")):
            source = strip_java_comments(path.read_text())
            blocks = []
            for match in re.finditer(r"\binterface\s+(\w+)", source):
                open_index = source.find("{", match.end())
                if open_index < 0:
                    continue
                end = find_matching_brace(source, open_index)
                if end < 0:
                    continue
                blocks.append(
                    {
                        "name": match.group(1),
                        "start": match.start(),
                        "body_start": open_index,
                        "end": end,
                        "parent": -1,
                    }
                )
            for index, block in enumerate(blocks):
                candidates = [
                    other_index
                    for other_index, other in enumerate(blocks)
                    if other["start"] < block["start"] and block["end"] < other["end"]
                ]
                if candidates:
                    block["parent"] = min(
                        candidates, key=lambda candidate: blocks[candidate]["end"] - blocks[candidate]["start"]
                    )
            for block in sorted(blocks, key=lambda item: item["end"] - item["body_start"], reverse=True):
                preceding = source[max(0, block["start"] - 500) : block["start"]]
                mapping = re.search(
                    r'@ConfigMapping\s*\(\s*prefix\s*=\s*"([^"]+)"\s*\)\s*(?:public\s+)?$',
                    preceding,
                )
                if mapping:
                    block["prefix"] = mapping.group(1)
                elif block["parent"] >= 0 and blocks[block["parent"]].get("prefix"):
                    block["prefix"] = (
                        blocks[block["parent"]]["prefix"] + "." + camel_to_kebab(block["name"])
                    )
                else:
                    block["prefix"] = None

            for annotation in re.finditer(r"@WithDefault\s*\(([^)]*)\)", source):
                candidates = [
                    block
                    for block in blocks
                    if block.get("prefix")
                    and block["body_start"] <= annotation.start() < block["end"]
                ]
                if not candidates:
                    continue
                block = min(candidates, key=lambda item: item["end"] - item["body_start"])
                parts = re.findall(r'"((?:[^"\\]|\\.)*)"', annotation.group(1))
                if not parts:
                    errors.append(
                        f"{path.relative_to(root)}: could not parse @WithDefault value for {block['name']}"
                    )
                    continue
                value = "".join(unescape_java_string(part) for part in parts)
                following = source[annotation.end() :]
                method = re.match(
                    r"\s*(?:public\s+)?(?:[\w.$]+(?:\s*<[^>]*>)?(?:\s*\[\])?)\s+(\w+)\s*\(\s*\)\s*;",
                    following,
                )
                if not method:
                    errors.append(
                        f"{path.relative_to(root)}: could not parse method for @WithDefault in {block['name']}"
                    )
                    continue
                prop = block["prefix"] + "." + camel_to_kebab(method.group(1))
                if prop in defaults and defaults[prop] != value:
                    errors.append(
                        f"conflicting Java @WithDefault values for {prop} "
                        f"({defaults[prop]} vs {value})"
                    )
                else:
                    defaults[prop] = value
    return defaults


def check_java_defaults(
    property_defaults: dict[str, str], java_defaults: dict[str, str], errors: list[str]
) -> None:
    for prop, value in sorted(java_defaults.items()):
        if prop not in property_defaults:
            errors.append(f"Java @WithDefault property {prop} has no application.properties default")
        elif property_defaults[prop] != value:
            errors.append(
                f"Java @WithDefault for {prop} ({value}) differs from "
                f"application.properties ({property_defaults[prop]})"
            )


def normalize_number(raw: str) -> Decimal | str:
    token = raw.strip().rstrip("lLfFdD")
    try:
        return Decimal(token)
    except InvalidOperation:
        return raw.strip()


def parse_sidecar_run_settings(root: Path, errors: list[str]) -> dict[str, str]:
    source_text = read_required(root, SIDECAR_SETTINGS_FILE, errors)
    if source_text is None:
        return {}
    source = strip_java_comments(source_text)
    values: dict[str, str] = {}
    for match in re.finditer(
        r"\bstatic\s+final\s+(?:long|int|double)\s+(DEFAULT_[A-Z0-9_]+)\s*=\s*([^;]+);",
        source,
    ):
        numbers = re.findall(r"-?\d+(?:\.\d+)?", match.group(2))
        if numbers:
            values[match.group(1)] = numbers[0]
    for match in re.finditer(
        r"\bstatic\s+final\s+List\s*<\s*Long\s*>\s+(DEFAULT_[A-Z0-9_]+)\s*=\s*List\.of\(([^)]*)\)\s*;",
        source,
    ):
        values[match.group(1)] = ",".join(re.findall(r"-?\d+(?:\.\d+)?", match.group(2)))
    return values


def check_sidecar_run_settings(
    property_defaults: dict[str, str], errors: list[str], root: Path
) -> None:
    settings = parse_sidecar_run_settings(root, errors)
    for constant, prop, is_list in SIDECAR_SETTINGS_CONSTANTS:
        if constant not in settings:
            errors.append(f"SidecarRunSettings constant {constant} is missing")
            continue
        expected = property_defaults.get(prop)
        if expected is None:
            errors.append(f"SidecarRunSettings constant {constant} has no application.properties default {prop}")
            continue
        actual_tokens = [token for token in settings[constant].split(",") if token]
        expected_tokens = [token for token in expected.split(",") if token]
        try:
            if is_list:
                matches = [normalize_number(token) for token in actual_tokens] == [
                    normalize_number(token) for token in expected_tokens
                ]
            else:
                matches = (
                    len(actual_tokens) == 1
                    and len(expected_tokens) == 1
                    and normalize_number(actual_tokens[0]) == normalize_number(expected_tokens[0])
                )
        except Exception:
            matches = False
        if not matches:
            errors.append(
                f"SidecarRunSettings {constant} ({settings[constant]}) differs from "
                f"application.properties {prop} ({expected})"
            )


def parse_readme_table(readme_text: str) -> dict[str, str]:
    table: dict[str, str] = {}
    for line in readme_text.splitlines():
        match = re.match(r"^\|\s*`([A-Z][A-Z0-9_]*)`\s*\|\s*`?([^`|]+?)`?\s*\|", line)
        if match:
            table[match.group(1)] = match.group(2).strip()
    return table


def check_properties_against_readme(
    properties: dict[str, str], readme_text: str, errors: list[str]
) -> None:
    readme = parse_readme_table(readme_text)
    for var, default in sorted(properties.items()):
        if var not in readme:
            errors.append(f"README configuration table is missing {var}")
        elif var == "AURA_TOKEN_CACHE_FILE":
            if readme[var] != "<state>/sidecar/aura-token.json":
                errors.append(
                    f"README default for {var} ({readme[var]}) differs from expected derived default "
                    "<state>/sidecar/aura-token.json"
                )
        elif readme[var] != default:
            errors.append(
                f"README default for {var} ({readme[var]}) differs from application.properties ({default})"
            )


def parse_compose(
    compose_text: str, errors: list[str]
) -> tuple[set[str], dict[str, str], set[str]]:
    compose_vars: set[str] = set()
    compose_defaults: dict[str, str] = {}
    required_vars: set[str] = set()
    for line in compose_text.splitlines():
        if line.strip().startswith("#"):
            continue
        for match in re.finditer(r"\$\{([A-Z0-9_]+)", line):
            compose_vars.add(match.group(1))
        match = re.match(r'^\s*([A-Z0-9_]+):\s*"\$\{\1:-([^}]*)\}"', line)
        if match:
            compose_defaults[match.group(1)] = match.group(2)
        match = re.match(r'^\s*([A-Z0-9_]+):\s*"\$\{\1:\?', line)
        if match:
            required_vars.add(match.group(1))
    if "CURATOR_EXCLUDED_EXTENSIONS" not in compose_defaults:
        errors.append("could not read CURATOR_EXCLUDED_EXTENSIONS default from docker-compose.yml")
    return compose_vars, compose_defaults, required_vars


def check_env_example(
    root: Path,
    compose_vars: set[str],
    required_vars: set[str],
    errors: list[str],
) -> set[str]:
    env_text = read_required(root, ".env.example", errors)
    if env_text is None:
        return set()
    env_vars: set[str] = set()
    env_uncommented: set[str] = set()
    for line in env_text.splitlines():
        match = re.match(r"^(#?)\s*([A-Z0-9_]+)=", line)
        if match:
            env_vars.add(match.group(2))
            if match.group(1) == "":
                env_uncommented.add(match.group(2))
    if compose_vars != env_vars:
        errors.append(
            ".env.example variables differ from docker-compose.yml "
            f"(missing: {sorted(compose_vars - env_vars)}; extra: {sorted(env_vars - compose_vars)})"
        )
    for var in sorted(required_vars):
        if var not in env_uncommented:
            errors.append(f".env.example must define required variable {var} uncommented")
    return env_vars


def check_readme_env_template(
    readme_text: str, known_env_vars: set[str], errors: list[str]
) -> None:
    duplicated: set[str] = set()
    for line in readme_text.splitlines():
        match = re.match(r"^\s*(?:#\s*)?(?:export\s+)?([A-Z][A-Z0-9_]*)\s*=", line)
        if match and match.group(1) in known_env_vars:
            duplicated.add(match.group(1))
    if duplicated:
        errors.append(
            "README appears to duplicate .env template entries: "
            + ", ".join(sorted(duplicated))
        )


def check_compose_contract(compose_text: str, errors: list[str]) -> None:
    if 'SIDECAR_ADAPTER: "${SIDECAR_ADAPTER:?' not in compose_text:
        errors.append(
            "docker-compose.yml SIDECAR_ADAPTER must be required explicitly "
            "with ${SIDECAR_ADAPTER:?...}"
        )
    if re.search(r'SIDECAR_ADAPTER:\s*"?\$\{SIDECAR_ADAPTER:-', compose_text):
        errors.append(
            "docker-compose.yml must not default SIDECAR_ADAPTER to an implicit adapter"
        )
    if '}:/staging:ro"' not in compose_text:
        errors.append("docker-compose.yml must mount staging read-only in the sidecar")
    if '}:/staging"' not in compose_text:
        errors.append("docker-compose.yml must mount staging read-write for the curator")
    if "CURATOR_SIDECAR_RESULTS_DIR: /state/results" not in compose_text:
        errors.append("docker-compose.yml must share /state/results with the curator")


def check_curator_dry_run_override(
    compose_defaults: dict[str, str], readme_text: str, errors: list[str]
) -> None:
    compose_value = compose_defaults.get("CURATOR_DRY_RUN")
    if compose_value is None:
        errors.append("docker-compose.yml must define a CURATOR_DRY_RUN default")
    elif compose_value != "false":
        errors.append(
            f"docker-compose.yml CURATOR_DRY_RUN override expected false, got {compose_value}"
        )
    documented = re.search(r"`CURATOR_DRY_RUN`\s+default\s+`([^`]+)`", readme_text)
    if not documented:
        errors.append("README must document the CURATOR_DRY_RUN Compose override")
    elif compose_value is not None and documented.group(1) != compose_value:
        errors.append(
            f"README CURATOR_DRY_RUN Compose override ({documented.group(1)}) differs from "
            f"docker-compose.yml ({compose_value})"
        )


def check_host_path_defaults(
    compose_text: str, readme_text: str, errors: list[str]
) -> None:
    active_compose = "\n".join(
        line for line in compose_text.splitlines() if not line.strip().startswith("#")
    )
    compose_host_defaults: dict[str, str] = {}
    for var in HOST_DIR_VARS:
        matches = re.findall(rf"\$\{{{var}:-([^}}]*)\}}", active_compose)
        if not matches:
            errors.append(f"docker-compose.yml is missing a default for {var}")
            continue
        if len(set(matches)) > 1:
            errors.append(
                f"conflicting docker-compose.yml defaults for {var}: {sorted(set(matches))}"
            )
            continue
        compose_host_defaults[var] = matches[0]

    documented = re.search(
        r"configurable\s+via\s+`STAGING_HOST_DIR`,\s*`STATE_HOST_DIR`,\s*`EXPORT_HOST_DIR`;"
        r"\s*defaults\s+`([^`]*)`,\s*`([^`]*)`,\s*`([^`]*)`",
        readme_text,
    )
    if not documented:
        errors.append(
            "could not read STAGING_HOST_DIR/STATE_HOST_DIR/EXPORT_HOST_DIR defaults from README"
        )
        return
    readme_host_defaults = dict(zip(HOST_DIR_VARS, documented.groups()))
    for var in HOST_DIR_VARS:
        if var not in compose_host_defaults:
            continue
        if compose_host_defaults[var] != readme_host_defaults[var]:
            errors.append(
                f"README default for {var} ({readme_host_defaults[var]}) differs from "
                f"docker-compose.yml ({compose_host_defaults[var]})"
            )


def check_compose_defaults(
    compose_defaults: dict[str, str],
    properties: dict[str, str],
    errors: list[str],
) -> None:
    for var, default in sorted(compose_defaults.items()):
        if not default:
            continue
        if var == "CURATOR_DRY_RUN":
            continue
        if var not in properties:
            errors.append(
                f"docker-compose.yml default for {var} has no application.properties default to compare"
            )
        elif properties[var] != default:
            errors.append(
                f"docker-compose.yml default for {var} ({default}) differs from "
                f"application.properties ({properties[var]})"
            )


def check_excluded_extensions(properties: dict[str, str], errors: list[str]) -> None:
    extensions = properties.get("CURATOR_EXCLUDED_EXTENSIONS", "")
    for extension in REQUIRED_EXTENSIONS:
        if f",{extension}," not in f",{extensions},":
            errors.append(f"CURATOR_EXCLUDED_EXTENSIONS default is missing {extension}")


def collect_errors(root: Path) -> list[str]:
    errors: list[str] = []
    property_defaults, env_defaults = load_properties(root, errors)
    readme_text = load_readme(root, errors)
    compose_text = read_required(root, "docker-compose.yml", errors)
    compose_vars: set[str] = set()
    compose_defaults: dict[str, str] = {}
    required_vars: set[str] = set()
    if compose_text is not None:
        compose_vars, compose_defaults, required_vars = parse_compose(compose_text, errors)
        check_compose_contract(compose_text, errors)

    env_vars = check_env_example(root, compose_vars, required_vars, errors)

    if compose_text is not None and readme_text is not None:
        check_host_path_defaults(compose_text, readme_text, errors)
        check_curator_dry_run_override(compose_defaults, readme_text, errors)

    if readme_text is not None:
        if ".env.example" not in readme_text:
            errors.append("README must reference .env.example instead of duplicating the env template")
        check_readme_env_template(
            readme_text, env_vars | compose_vars | set(env_defaults), errors
        )
        check_properties_against_readme(env_defaults, readme_text, errors)

    if compose_text is not None:
        check_compose_defaults(compose_defaults, env_defaults, errors)
    java_defaults = parse_java_config_defaults(root, errors)
    check_java_defaults(property_defaults, java_defaults, errors)
    check_sidecar_run_settings(property_defaults, errors, root)
    check_excluded_extensions(env_defaults, errors)
    return errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parent.parent,
        help="repository root to check",
    )
    args = parser.parse_args(argv)
    errors = collect_errors(args.root)
    if errors:
        for error in errors:
            print(error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
