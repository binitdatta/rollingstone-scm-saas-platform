#!/usr/bin/env python3
"""Renders the importable Keycloak 26.2.5 realm file with real secrets.

realm/rollingstone-scm-realm.json is the template under version control. Its ${SCM_*} placeholders are resolved by
Keycloak only during the startup import (`--import-realm`). The admin console ("Create realm" -> Browse) and
`POST /admin/realms` take values literally, so they need this rendered file instead.

    python3 infrastructure/keycloak/render-realm.py
    -> infrastructure/keycloak/generated/rollingstone-scm-realm.json            full realm (Create realm -> Browse)
    -> infrastructure/keycloak/generated/rollingstone-scm-audit-additions.json  audit-service additions for an existing
       realm (Realm settings -> Action -> Partial import; "If a resource exists: Skip")
    -> infrastructure/keycloak/generated/rollingstone-scm-gateway-additions.json  api-gateway additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-reference-additions.json  reference-data-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-enterprise-additions.json enterprise-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-item-additions.json  item-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-supplier-additions.json  supplier-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-warehouse-additions.json  warehouse-config-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-customer-additions.json  customer-master-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-carrier-additions.json  carrier-master-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-store-additions.json  store-master-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-inventory-additions.json  inventory-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-purchase-order-additions.json  purchase-order-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-inbound-additions.json  inbound-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-order-management-additions.json  order-management-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-warehouse-outbound-additions.json  warehouse-outbound-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-shipping-additions.json  shipping-service additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-mcp-gateway-additions.json  mcp-gateway additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-approval-inbox-additions.json  approval-inbox additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-llm-gateway-additions.json  llm-gateway additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-agent-runtime-additions.json  agent-runtime additions (same way,
       but "If a resource exists: Overwrite": it adds the scm-llm-gateway audience to the existing AI employee clients)
    -> infrastructure/keycloak/generated/rollingstone-scm-ai-audit-additions.json  ai-audit additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-ai-workers-additions.json  ai-workers additions (same way)
    -> infrastructure/keycloak/generated/rollingstone-scm-ai-workers-riley-additions.json  Riley's additions ("If a resource exists": OVERWRITE)
    -> infrastructure/keycloak/generated/rollingstone-scm-ai-workers-morgan-additions.json  Morgan's additions ("If a resource exists": Skip)
    -> infrastructure/keycloak/generated/rollingstone-scm-ai-workers-quinn-additions.json  Quinn's additions ("If a resource exists": OVERWRITE)
    All are chmod 600 and git-ignored: they hold secrets.

Only ${SCM_...} placeholders are replaced, and every one must exist in infrastructure/.env.
Keycloak's own message keys such as ${profileScopeConsentText} are left untouched.
"""
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
TEMPLATES = ["rollingstone-scm-realm.json", "rollingstone-scm-audit-additions.json", "rollingstone-scm-gateway-additions.json",
             "rollingstone-scm-reference-additions.json", "rollingstone-scm-enterprise-additions.json",
             "rollingstone-scm-item-additions.json",
             "rollingstone-scm-supplier-additions.json",
             "rollingstone-scm-warehouse-additions.json",
             "rollingstone-scm-customer-additions.json",
             "rollingstone-scm-carrier-additions.json",
             "rollingstone-scm-store-additions.json",
             "rollingstone-scm-inventory-additions.json",
             "rollingstone-scm-purchase-order-additions.json",
             "rollingstone-scm-inbound-additions.json",
             "rollingstone-scm-order-management-additions.json",
             "rollingstone-scm-warehouse-outbound-additions.json",
             "rollingstone-scm-shipping-additions.json",
             "rollingstone-scm-mcp-gateway-additions.json",
             "rollingstone-scm-approval-inbox-additions.json",
             "rollingstone-scm-llm-gateway-additions.json",
             "rollingstone-scm-agent-runtime-additions.json",
             "rollingstone-scm-ai-audit-additions.json",
             "rollingstone-scm-ai-workers-additions.json",
             "rollingstone-scm-ai-workers-riley-additions.json", "rollingstone-scm-ai-workers-morgan-additions.json",
             "rollingstone-scm-ai-workers-quinn-additions.json"]
ENV_FILE = os.path.join(HERE, "..", ".env")
OUT_DIR = os.path.join(HERE, "generated")
PLACEHOLDER = re.compile(r"\$\{(SCM_[A-Z0-9_]+)\}")


def read_env(path):
    values = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                key, value = line.split("=", 1)
                values[key.strip()] = value.strip().strip('"').strip("'")
    return values


def render(name, env):
    with open(os.path.join(HERE, "realm", name), encoding="utf-8") as f:
        template = f.read()

    missing = sorted({key for key in PLACEHOLDER.findall(template) if not env.get(key)})
    if missing:
        sys.exit(f"{name}: missing or empty in infrastructure/.env: " + ", ".join(missing))

    # json.dumps escapes the value so a secret containing quotes or backslashes cannot break the document.
    rendered = PLACEHOLDER.sub(lambda m: json.dumps(env[m.group(1)])[1:-1], template)
    document = json.loads(rendered)  # fails loudly if the result is not valid JSON

    out = os.path.join(OUT_DIR, name)
    os.makedirs(OUT_DIR, mode=0o700, exist_ok=True)
    fd = os.open(out, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        json.dump(document, f, indent=2, ensure_ascii=False)
        f.write("\n")
    os.chmod(out, 0o600)

    print(f"Wrote {os.path.relpath(out, os.path.join(HERE, '..', '..'))}: "
          f"{len(document['clients'])} clients, {len(document['users'])} users, "
          f"{len(PLACEHOLDER.findall(template))} secrets resolved (values not printed).")


def main():
    env = read_env(ENV_FILE)
    for name in TEMPLATES:
        render(name, env)


if __name__ == "__main__":
    main()
