# Operator Request: Free Tailscale Auth for Mattermost (2026-12-30)

- **Date:** 2026-12-30
- **Operator prompts:**
  - "I cannot login to mattermost"
  - "Why not use Tailscale auth"
  - "Stick to free"
- **Constraint:** Stay strictly on free open-source **Mattermost Team Edition** (no paid Enterprise/Professional license for OIDC/SAML/LDAP) and zero extra containers.
- **Architectural Fact:**
  - Kipinä Core already authenticates the owner directly from Tailscale Serve's `Tailscale-User-Login` header (`kipina.auth/owner`).
  - Mattermost Team Edition supports **GitLab OAuth2** (`GitLabSettings`) for free (`AuthEndpoint`, `TokenEndpoint`, `UserAPIEndpoint`, `Id`, `Secret`, `Scope: "read_user"`, `ButtonText`).
  - Therefore, exposing a minimal, fail-closed GitLab-OAuth2-compatible Tailscale SSO bridge on Kipinä Core (`GET /oauth/authorize`, `POST /oauth/token`, `GET /api/v4/user`) enables 1-click zero-password Tailscale login into Mattermost Team Edition with zero extra containers and zero credentials in git.
