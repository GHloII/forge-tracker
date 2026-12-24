import { resolve } from '$app/paths';

// Typed link destinations; SvelteKit owns route matching and navigation.
const paths = {
  Inbox: '/inbox',
  'Assigned to me': '/assigned-to-me',
  'Created by me': '/created-by-me',
  Approvals: '/approvals',
  'All Issues': '/issues',
  Board: '/board',
  Projects: '/projects',
} as const;
const sections = {
  Account: '/settings/account',
  People: '/settings/people',
  'MCP connections': '/settings/mcp-connections',
  'Audit log': '/settings/audit-log',
} as const;

export function pageUrl(view: string, projectRef = '', section = 'Account'): string {
  if (view === 'Project settings')
    return resolve('/projects/[projectRef=project]/settings', { projectRef });
  const path = view === 'Settings'
    ? sections[section as keyof typeof sections] ?? '/settings/account'
    : paths[view as keyof typeof paths] ?? '/issues';
  if (projectRef) {
    const params = { projectRef };
    switch (view) {
      case 'All Issues': return resolve('/projects/[projectRef=project]/issues', params);
      case 'Assigned to me': return resolve('/projects/[projectRef=project]/assigned-to-me', params);
      case 'Created by me': return resolve('/projects/[projectRef=project]/created-by-me', params);
      case 'Approvals': return resolve('/projects/[projectRef=project]/approvals', params);
      case 'Board': return resolve('/projects/[projectRef=project]/board', params);
    }
  }
  return resolve(path);
}
