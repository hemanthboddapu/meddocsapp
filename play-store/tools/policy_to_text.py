#!/usr/bin/env python3
"""Regenerate the in-app privacy policy text from docs/PRIVACY_POLICY.md.

    python3 play-store/tools/policy_to_text.py
"""
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
md = open(os.path.join(ROOT, "docs/PRIVACY_POLICY.md"), encoding="utf-8").read()
out = []
for line in md.splitlines():
    if line.startswith("# ") or line.strip() == "---" or re.match(r"^\|[-| ]+\|$", line.strip()):
        continue
    if line.startswith("|"):
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        if cells[0] in ("Data", "Permission"):
            continue  # table header
        line = "• " + cells[0] + ": " + cells[1] + (" (" + cells[2] + ")" if len(cells) > 2 else "")
    m = re.match(r"^## (.*)", line)
    if m:
        line = m.group(1).upper()
    line = re.sub(r"\[([^\]]+)\]\(([^)]+)\)",
                  lambda m: m.group(1) if m.group(1).startswith("myaccount") else f"{m.group(1)} ({m.group(2)})", line)
    line = line.replace("**", "").replace("`", "").replace("*", "")
    line = re.sub(r"^- ", "• ", line)
    out.append(line)
text = re.sub(r"\n{3,}", "\n\n", "\n".join(out)).strip() + "\n"
path = os.path.join(ROOT, "app/src/main/res/raw/privacy_policy.txt")
open(path, "w", encoding="utf-8").write(text)
print("wrote", path)
