#!/usr/bin/env python3

import re
import json
from pathlib import Path
from datetime import datetime

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "app" / "src" / "main"
REPORT = ROOT / "auditor" / "reports" / "source-scan.json"

PATTERNS = {
    "TODO": r"\bTODO\b",
    "FIXME": r"\bFIXME\b",
    "NOT_IMPLEMENTED": r"NotImplementedError",
    "UNSUPPORTED": r"UnsupportedOperationException",
    "EMPTY_CATCH": r"catch\s*\([^)]*\)\s*\{\s*\}",
    "SUPPRESSED_WARNING": r"@Suppress",
    "PLACEHOLDER": r"(?i)placeholder|coming soon|not implemented",
}

results = []

for path in SOURCE.rglob("*"):
    if not path.is_file() or path.suffix not in {".kt", ".java", ".xml"}:
        continue

    try:
        lines = path.read_text(encoding="utf-8").splitlines()
    except (UnicodeError, OSError):
        continue

    for number, line in enumerate(lines, 1):
        for category, pattern in PATTERNS.items():
            if re.search(pattern, line):
                results.append({
                    "category": category,
                    "file": str(path.relative_to(ROOT)),
                    "line": number,
                    "code": line.strip()
                })

report = {
    "project": "PIXIT-SE",
    "generated": datetime.now().astimezone().isoformat(),
    "total_findings": len(results),
    "findings": results
}

REPORT.parent.mkdir(parents=True, exist_ok=True)
REPORT.write_text(json.dumps(report, indent=2), encoding="utf-8")

print("PIXIT-SE SOURCE SCAN")
print("====================")
print(f"Files scanned: {sum(1 for p in SOURCE.rglob('*') if p.is_file() and p.suffix in {'.kt', '.java', '.xml'})}")
print(f"Findings: {len(results)}")

for item in results:
    print(f"[{item['category']}] {item['file']}:{item['line']}")
    print(f"  {item['code']}")

print(f"\nReport: {REPORT.relative_to(ROOT)}")
