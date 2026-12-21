"""Run from the repo root before a commit: names any infrastructure/.env value (8+ chars) found in the staged diff; never prints values."""
import subprocess
diff = subprocess.run(["git", "diff", "--cached"], capture_output=True, text=True).stdout
hits = []
for line in open("infrastructure/.env", encoding="utf-8"):
    line = line.strip()
    if not line or line.startswith("#") or "=" not in line: continue
    k, v = line.split("=", 1); v = v.strip().strip('"').strip("'")
    if len(v) >= 8 and v in diff: hits.append(k)
print("env values found in staged diff:", hits or "none")
