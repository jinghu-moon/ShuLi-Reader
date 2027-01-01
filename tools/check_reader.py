"""Local/CI checks for the reader. No private book is needed."""
import argparse
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from urllib.parse import unquote, urlsplit
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
ACCEPTANCE = "reader.layout.ReaderUpgradeAcceptanceTest"
LINK = re.compile(r"!?\[[^\]\n]*\]\((<[^>]+>|[^)\s]+)(?:\s+\"[^\"]+\")?\)")


def check_links():
    count = 0
    missing = []
    for doc in (ROOT / "docs").rglob("*.md"):
        fence = False
        for number, line in enumerate(doc.read_text(encoding="utf-8").splitlines(), 1):
            if line.lstrip().startswith(("~~~", "```")):
                fence = not fence
                continue
            if fence:
                continue
            for match in LINK.finditer(line):
                target = urlsplit(match.group(1).strip("<>"))
                if target.scheme or target.netloc or not target.path:
                    continue
                count += 1
                path = doc.parent / unquote(target.path)
                if not path.exists():
                    missing.append(f"{doc.name}:{number} {target.path}")
    if missing:
        raise SystemExit("Broken local links:\n" + "\n".join(missing))
    print(f"docs: {count} local links OK", flush=True)


def check_results(folder, strict):
    cases = [case for xml in folder.glob("TEST-*.xml")
             for case in ET.parse(xml).getroot().iter("testcase")]
    selected = [c for c in cases if c.get("classname") == ACCEPTANCE]
    skipped = [c for c in cases if c.find("skipped") is not None]
    failed = [c for c in cases if c.find("failure") is not None or c.find("error") is not None]
    print(f"JVM: {len(cases)} tests, {len(selected)} acceptance, {len(skipped)} skipped, {len(failed)} failed")
    if not any(c.get("classname") == "reader.layout.NovelInputTest" and
               c.get("name") == "giantParagraphsAndLongNovel" for c in cases):
        raise SystemExit("Missing novel fixture suite")
    if len({c.get("name") for c in selected}) < 8 or failed:
        raise SystemExit("Missing acceptance tests or failing JVM suite")
    if skipped and (strict or any(c not in selected for c in skipped)):
        raise SystemExit("Unexpected skipped tests")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--docs-only", action="store_true")
    mode.add_argument("--v3", action="store_true")
    args = parser.parse_args()
    check_links()
    if args.docs_only:
        return
    strict = args.v3 or os.getenv("SHULI_VERIFY_READER_V3") == "true"
    python = [sys.executable, "-B"]
    subprocess.run(python + ["-m", "unittest", "discover", "-s", "tools"], cwd=ROOT, check=True)
    with tempfile.TemporaryDirectory() as tmp:
        generator = python + ["tools/generate_large_chapter_fixtures.py", "--out-dir", tmp]
        subprocess.run(generator, cwd=ROOT, check=True)
        subprocess.run(generator + ["--verify"], cwd=ROOT, check=True)
        env = dict(os.environ, SHULI_FIXTURE_DIR=tmp, SHULI_VERIFY_READER_V3=str(strict).lower())
        wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
        result = subprocess.run([str(wrapper), ":app:testDebugUnitTest", "--rerun", "--console=plain"],
                                cwd=ROOT, env=env)
        if result.returncode:
            raise SystemExit(result.returncode)
        check_results(ROOT / "app/build/test-results/testDebugUnitTest", strict)


if __name__ == "__main__":
    main()
