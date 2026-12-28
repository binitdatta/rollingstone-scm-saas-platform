#!/usr/bin/env python3
"""Creates or completes infrastructure/.env, the only place the platform's local secrets live.

    python3 tools/setup/init-env.py            create it (first time) or add what a newer version of the repository needs
    python3 tools/setup/init-env.py --check    only report what is missing; change nothing

Every setting name comes from infrastructure/.env.example. For each one that is missing or empty in .env:
  SCM_LOCAL_DB_USER, SCM_LOCAL_DB_PASSWORD  asked (the MySQL login every service uses; the password is typed hidden)
  SCM_DEMO_USER_PASSWORD                    asked twice, hidden, and checked against the realm's password policy
  everything else (*_SECRET, *_PASSWORD,    a new random value (32 random bytes, URL-safe)
  *_KEY)
Values that are already set are never changed: Keycloak and MySQL already hold them. No value is ever printed, only
the names and counts of what was filled. The file is written with mode 600.

Without a terminal (or with --yes), the questions are answered from the environment variables of the same names;
SCM_DEMO_USER_PASSWORD is generated when it is not given (read it in .env).
Python standard library only.
"""
import argparse, getpass, os, re, secrets, string, sys, tempfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
EXAMPLE = os.path.join(ROOT, "infrastructure", ".env.example")
ENV = os.path.join(ROOT, "infrastructure", ".env")
ASKED = ("SCM_LOCAL_DB_USER", "SCM_LOCAL_DB_PASSWORD", "SCM_DEMO_USER_PASSWORD")
SPECIAL = "!#%+-.:=?@^_~"          # safe in .env files, JSON and shells


def keys_of(path):
    with open(path, encoding="utf-8") as f:
        return [m.group(1) for m in (re.match(r"([A-Z][A-Z0-9_]*)=", line) for line in f) if m]


def read_env(path):
    values = {}
    if os.path.exists(path):
        with open(path, encoding="utf-8") as f:
            for line in f:
                m = re.match(r"([A-Z][A-Z0-9_]*)=(.*)$", line.rstrip("\n"))
                if m:
                    values[m.group(1)] = m.group(2).strip().strip('"').strip("'")
    return values


def policy_problem(pw, username_like=("admin", "acme", "platform", "globex")):
    if len(pw) < 12:
        return "at least 12 characters"
    for test, what in ((str.islower, "a lower-case letter"), (str.isupper, "an upper-case letter"), (str.isdigit, "a digit")):
        if not any(test(c) for c in pw):
            return what
    if not any(not c.isalnum() for c in pw):
        return "a special character"
    if any(ch in pw for ch in " \"'$`\\#"):
        return "no spaces, quotes, $, `, \\ or # (they break .env files)"
    if any(u in pw.lower() for u in username_like):
        return "not containing a user name"
    return None


def demo_password():
    while True:
        pw = "".join(secrets.choice(string.ascii_letters + string.digits) for _ in range(14)) + secrets.choice(SPECIAL) + secrets.choice(string.digits)
        if not policy_problem(pw):
            return pw


def ask(key, interactive):
    if not interactive:
        if os.environ.get(key):
            return os.environ[key]
        if key == "SCM_DEMO_USER_PASSWORD":
            return demo_password()
        sys.exit(f"{key} is needed: run in a terminal, or set the environment variable {key}")
    if key == "SCM_LOCAL_DB_USER":
        v = input("MySQL login for the services (an admin login that can create databases and triggers) [root]: ").strip()
        return v or "root"
    if key == "SCM_LOCAL_DB_PASSWORD":
        while True:
            v = getpass.getpass("Its MySQL password (typing is hidden): ")
            if v:
                return v
    while True:   # SCM_DEMO_USER_PASSWORD
        v = getpass.getpass("Choose the demo people's password (12+ chars, upper, lower, digit, special; hidden): ")
        problem = policy_problem(v)
        if problem:
            print("  The realm's password policy needs " + problem + ". Try again.")
            continue
        if getpass.getpass("Type it again: ") != v:
            print("  The two did not match. Try again.")
            continue
        return v


def main():
    ap = argparse.ArgumentParser(description="Create or complete infrastructure/.env")
    ap.add_argument("--check", action="store_true", help="report what is missing, change nothing")
    ap.add_argument("--yes", action="store_true", help="ask nothing: answers come from environment variables")
    args = ap.parse_args()

    wanted = keys_of(EXAMPLE)
    current = read_env(ENV)
    missing = [k for k in wanted if not current.get(k) or current[k] == "change-me"]
    if args.check:
        print(f"infrastructure/.env: {len(wanted) - len(missing)} of {len(wanted)} settings are set")
        for k in missing:
            print("  missing:", k)
        sys.exit(1 if missing else 0)
    if not missing:
        print(f"infrastructure/.env already has all {len(wanted)} settings: nothing to do")
        return
    interactive = sys.stdin.isatty() and not args.yes
    filled = {}
    for k in missing:
        filled[k] = ask(k, interactive) if k in ASKED else secrets.token_urlsafe(32)

    # keep the existing file as it is (comments, order, values); fill empty lines in place, append the rest
    lines = open(ENV, encoding="utf-8").read().splitlines() if os.path.exists(ENV) else []
    done = set()
    for i, line in enumerate(lines):
        m = re.match(r"([A-Z][A-Z0-9_]*)=", line)
        if m and m.group(1) in filled and m.group(1) not in done:
            lines[i] = f"{m.group(1)}={filled[m.group(1)]}"
            done.add(m.group(1))
    rest = [k for k in missing if k not in done]
    if rest:
        if not lines:   # a new file: the example's layout and comments, with the values filled in
            for line in open(EXAMPLE, encoding="utf-8").read().splitlines():
                m = re.match(r"([A-Z][A-Z0-9_]*)=", line)
                lines.append(f"{m.group(1)}={filled[m.group(1)]}" if m and m.group(1) in filled else line)
        else:
            lines += ["", "# ---- added by tools/setup/init-env.py"] + [f"{k}={filled[k]}" for k in rest]
    fd, tmp = tempfile.mkstemp(dir=os.path.dirname(ENV), prefix=".env.")
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    os.chmod(tmp, 0o600)
    os.replace(tmp, ENV)

    generated = [k for k in missing if k not in ASKED]
    print(f"infrastructure/.env: {len(missing)} settings filled (values not printed), {len(wanted)} in all, mode 600")
    for k in missing:
        if k in ASKED:
            print("  asked:    ", k if interactive or os.environ.get(k) else k + " (generated: read it in infrastructure/.env)")
    print(f"  generated: {len(generated)} random secrets")


if __name__ == "__main__":
    main()
