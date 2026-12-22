"""Rollingstone SCM approval inbox (port 7118): people approve or reject what AI agents proposed through mcp-gateway.
Requests follow tenant approval policies (stages, roles, quorum); a decision is bound to the exact action's hash; when the
last stage approves, the inbox carries the action out in the domain service as the approving person. Everything is
recorded in scm_ai_hitl_db."""

SERVICE_NAME = "approval-inbox"
VERSION = "1.0.0"
