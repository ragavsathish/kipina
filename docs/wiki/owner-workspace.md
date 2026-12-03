# Owner Workspace

The owner workspace is a private surface for one authenticated owner to hold
conversations and delegate bounded units of work.

## Authority and Isolation

- Only an authenticated owner may open the workspace, submit turns, admit tasks,
  or read history.
- A caller-supplied identity claim without verified authentication is never authority.
- When the workspace runs behind an explicitly trusted private-network tunnel
  proxy, the proxy-verified owner login is accepted as owner identity; arbitrary
  caller-supplied owner headers remain refused.
- Another owner can never admit work under, or read history belonging to, a
  different owner.
- Only safe transcript and task records are exposed; private credentials and
  internal system details are never returned.

## Usable Refusals

- When a request is refused (such as conflicting reuse of a request identity or an
  ineligible workspace), the refusal names what was rejected and what the owner
  can do next without asking again.
