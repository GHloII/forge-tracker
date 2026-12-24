# Changelog

## 1.1.0

### Added

- Optional Small, Medium, and Large effort estimates for issues. Changing an estimate preserves approval.
- Separate **Assigned to me** and **Created by me** sidebar tabs with project filtering.
- A list of saved issue revisions. Select any revision to preview it, or edit its requirements to create a new revision while keeping the full history.

### Changed

- Allow human project managers to mark approved issues Done in their own projects.

- Generate project keys from project names and allow a manual override. Project URLs use keys, and existing numeric URLs redirect to the new format.
- Use a shared panel layout for viewing, creating, and editing issues.
- Accept up to 1,000,000 characters in issue descriptions.
- Follow the browser’s color scheme by default and remember an explicit Light or Dark choice.
- Move self-service MCP connection creation to **Settings → MCP connections**.
- Renew sign-in during use with a rolling 400-day cookie. Sessions persist across graceful restarts.
- Use the app version in MCP server information. Docker and CI package the app with a stable JAR filename.

### Fixed

- Refresh stale issues automatically during saves. Merge edits to different fields and retain the draft when edits overlap.
- Keep the sign-out button inside the sidebar with long usernames.
- Align shortcut badges with their button labels and icons.
