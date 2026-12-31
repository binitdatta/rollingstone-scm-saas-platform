"""Rollingstone SCM MCP gateway (port 7117): the inventory, order-management and purchase-order read APIs as MCP tools for
AI agents, one MCP server per domain (/mcp/inventory, /mcp/orders, /mcp/procurement, /mcp/warehouse), plus proposal tools whose actions
wait for a human. Every call is authorized against tenant-scoped grants and recorded in scm_mcp_registry_db."""

SERVICE_NAME = "mcp-gateway"
VERSION = "1.0.0"
