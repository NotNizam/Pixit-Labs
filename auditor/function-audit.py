import re
from pathlib import Path

root = Path("app/src/main")
findings = []
total = 0

for file in root.rglob("*.kt"):
    lines = file.read_text(errors="replace").splitlines()

    i = 0
    while i < len(lines):
        match = re.search(
            r'\b(fun\s+[\w<>.?]+\s*\([^)]*\)[^{=]*\{|override\s+fun\s+[\w<>.?]+\s*\([^)]*\)[^{=]*\{)',
            lines[i]
        )
        if not match:
            i += 1
            continue

        start = i
        signature = lines[i].strip()
        depth = 0
        body = []
        opened = False

        while i < len(lines):
            line = lines[i]
            depth += line.count("{") - line.count("}")
            if "{" in line:
                opened = True
            body.append(line)
            i += 1
            if opened and depth <= 0:
                break

        total += 1
        content = "\n".join(body[1:-1]).strip()
        compact = re.sub(r'//.*|/\*.*?\*/', '', content, flags=re.S).strip()

        reasons = []
        if not compact:
            reasons.append("EMPTY FUNCTION")
        if re.search(r'\bTODO\b|\bFIXME\b|NotImplementedError', content):
            reasons.append("UNFINISHED MARKER")
        if re.fullmatch(r'(return\s+)?(null|false|true|0|""|Unit)\s*', compact):
            reasons.append("ONLY CONSTANT RETURN")
        if re.search(r'catch\s*\([^)]*\)\s*\{\s*\}', content):
            reasons.append("SILENT EXCEPTION")

        if reasons:
            findings.append((file, start + 1, signature, reasons))

print("PIXIT-SE FUNCTION COMPLETENESS AUDIT")
print("====================================")
print("Functions inspected:", total)
print("Suspicious functions:", len(findings))

for file, line, signature, reasons in findings:
    print(f"\n[{', '.join(reasons)}]")
    print(f"{file}:{line}")
    print(signature)

print("\nReview these findings before treating them as defects.")
