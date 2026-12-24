import { expect, test } from '@playwright/test';

const project = { id: 42, key: 'TEST', name: 'Sample project', description: '', repository: '' };

test('paste an image into an issue description', async ({ page }) => {
  await page.goto('/issues#task=TEST-1');
  await page.getByRole('button', { name: 'Edit', exact: true }).click();
  const editor = page.getByRole('textbox', { name: 'Description', exact: true });
  await editor.fill('Before after');
  await editor.evaluate((element) => {
    const selection = window.getSelection()!;
    selection.setPosition(element.firstChild, 7);
    const data = new DataTransfer();
    data.items.add(new File([Uint8Array.from(atob('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII='), (char) => char.charCodeAt(0))], 'image.png', { type: 'image/png' }));
    element.dispatchEvent(new ClipboardEvent('paste', { clipboardData: data, bubbles: true, cancelable: true }));
  });
  await expect(editor.locator('img')).toBeVisible();
  await expect.poll(() => editor.locator('img').evaluate((image) => (image as HTMLImageElement).naturalWidth)).toBe(1);
  await page.keyboard.press('Backspace');
  await expect(editor.locator('img')).toHaveCount(0);
  await page.keyboard.press('ControlOrMeta+z');
  await expect(editor.locator('img')).toHaveCount(1);
  await expect(editor).toHaveText('Before after');
  await page.getByRole('button', { name: 'Preview Markdown' }).click();
  await expect(page.locator('.markdown img')).toHaveCount(1);
  let saved = '';
  let uploads = 0;
  let saves = 0;
  await page.route('**/api/attachments/pasted', (route) => route.fulfill({ contentType: 'image/png', body: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=', 'base64') }));
  await page.route('**/api/tasks/TEST-1/attachments', (route) => {
    uploads++;
    return route.fulfill({ json: { id: 'pasted' } });
  });
  await page.route('**/api/tasks/TEST-1', async (route) => {
    if (route.request().method() !== 'PUT') return route.fallback();
    if (++saves === 1) return route.fulfill({ status: 500, json: { message: 'Save failed' } });
    saved = route.request().postDataJSON().task.description;
    await route.fulfill({ json: {} });
  });
  await page.getByRole('button', { name: 'Save changes', exact: true }).click();
  await expect(page.getByRole('alert').first()).toContainText('Save failed');
  await page.getByRole('button', { name: 'Save changes', exact: true }).click();
  await expect.poll(() => saved).toBe('Before ![Pasted image](/api/attachments/pasted)after');
  expect(uploads).toBe(1);
});

test('pasted images in a new issue are attached after creation', async ({ page }) => {
  let created = 0;
  let saved = '';
  await page.route('**/api/attachments/new-image', (route) => route.fulfill({ contentType: 'image/png', body: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=', 'base64') }));
  await page.route('**/api/tasks', async (route) => {
    if (route.request().method() !== 'POST') return route.fallback();
    created++;
    expect(route.request().postDataJSON().task.description).not.toContain('blob:');
    await route.fulfill({ json: { identifier: 'TEST-1' } });
  });
  await page.route('**/api/tasks/TEST-1/attachments', (route) => route.fulfill({ json: { id: 'new-image' } }));
  await page.route('**/api/tasks/TEST-1', async (route) => {
    if (route.request().method() !== 'PUT') return route.fallback();
    saved = route.request().postDataJSON().task.description;
    await route.fulfill({ json: {} });
  });
  await page.goto('/issues');
  await page.getByRole('button', { name: 'New issue' }).click();
  const dialog = page.getByRole('dialog', { name: 'Create issue' });
  await dialog.getByLabel('Issue title').fill('Screenshot issue');
  await dialog.getByRole('textbox', { name: 'Description' }).fill('First line');
  await page.keyboard.press('Enter');
  await page.keyboard.press('Enter');
  await page.keyboard.type('Second line');
  await dialog.getByLabel('Description').evaluate((element) => {
    (element as HTMLElement).focus();
    const data = new DataTransfer();
    data.items.add(new File([Uint8Array.from(atob('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII='), (char) => char.charCodeAt(0))], 'image.png', { type: 'image/png' }));
    element.dispatchEvent(new ClipboardEvent('paste', { clipboardData: data, bubbles: true, cancelable: true }));
  });
  await expect(dialog.getByRole('textbox', { name: 'Description' }).locator('img')).toBeVisible();
  await dialog.getByRole('button', { name: 'Create issue', exact: true }).click();
  await expect.poll(() => saved).toBe('First line\n\nSecond line![Pasted image](/api/attachments/new-image)');
  expect(created).toBe(1);
});

test.beforeEach(async ({ context }) => {
  await context.route('**/api/**', async (route) => {
    const url = new URL(route.request().url());
    let body: unknown;
    switch (url.pathname) {
      case '/api/me': body = { id: 7, username: 'owner', kind: 'OWNER' }; break;
      case '/api/projects': body = [project]; break;
      case '/api/projects/42': body = { project, participants: [] }; break;
      case '/api/notifications': body = { items: [], total: 0, unread: 0 }; break;
      case '/api/tasks/TEST-1': body = {
        task: {
          id: 1, projectId: 42, identifier: 'TEST-1', title: 'Deep-linked issue',
          description: '', type: 'FEATURE', priority: 'MEDIUM', status: 'BACKLOG',
          approval: 'APPROVED', creatorId: 7, assigneeId: null, category: '', labels: '[]',
          subscribed: false, archived: false, version: 1, revision: 1,
          createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-01T00:00:00Z',
        },
        subscribed: false, attachments: [], links: [], approvals: [],
      }; break;
      case '/api/tasks/TEST-1/comments':
      case '/api/tasks/TEST-1/activity': body = { items: [], total: 0, page: 0, size: 50 }; break;
      case '/api/tasks': body = { items: [], total: 0, page: 0, size: 50 }; break;
      case '/api/csrf': body = { token: 'test-csrf', header: 'X-CSRF-TOKEN' }; break;
      case '/api/invitations/accept': body = { project_id: 42 }; break;
      case '/api/users':
      case '/api/projects/42/roles':
      case '/api/projects/42/invitations':
      case '/api/tokens':
      case '/api/audit': body = []; break;
      default: throw new Error(`Unexpected API request: ${url.pathname}`);
    }
    await route.fulfill({ json: body });
  });
});

for (const status of [403, 404]) {
  test(`unavailable project (${status}) keeps the signed-in workspace usable`, async ({ page }) => {
    await page.route('**/api/projects/999999', (route) => route.fulfill({
      status, json: { message: 'Project unavailable.' },
    }));
    await page.goto('/issues?project=999999');
    await expect(page.getByRole('alert')).toContainText('Project unavailable.');
    await expect(page.getByRole('heading', { name: 'Welcome to Forge' })).toHaveCount(0);
    await page.locator('.sidebar').getByRole('link', { name: 'All projects', exact: false }).click();
    await expect(page).toHaveURL('/issues');
    await expect(page.getByRole('alert')).toHaveCount(0);
    await expect(page.getByRole('heading', { name: 'All Issues', exact: false })).toBeVisible();
  });
}

test('an unauthenticated visitor still sees sign in', async ({ page }) => {
  await page.route('**/api/me', (route) => route.fulfill({
    status: 401, json: { message: 'Authentication required.' },
  }));
  await page.goto('/issues');
  await expect(page.getByRole('heading', { name: 'Welcome to Forge' })).toBeVisible();
  await expect(page.locator('.app-shell')).toHaveCount(0);
});

test('pressing Enter submits the sign-in form', async ({ page }) => {
  let signedIn = false;
  await page.route('**/api/me', (route) => signedIn
    ? route.fallback()
    : route.fulfill({ status: 401, json: { message: 'Authentication required.' } }));
  await page.route('**/api/login', async (route) => {
    const credentials = new URLSearchParams(route.request().postData() ?? '');
    expect(credentials.get('username')).toBe('owner');
    signedIn = true;
    await route.fulfill({ json: {} });
  });
  await page.goto('/issues');
  await page.getByLabel('Username').fill('owner');
  const password = page.getByLabel('Password', { exact: true });
  await password.fill('test-password');
  await password.press('Enter');
  await expect(page.getByRole('heading', { name: 'All Issues', exact: false })).toBeVisible();
});

test('assigned and created tabs use separate filters and keep the project scope', async ({ page }) => {
  const assigned = page.waitForRequest((request) => {
    const url = new URL(request.url());
    return url.pathname === '/api/tasks' && url.searchParams.get('project') === '42'
      && url.searchParams.get('assignee') === '7' && !url.searchParams.has('creator');
  });
  await page.goto('/projects/TEST/assigned-to-me');
  await assigned;
  await expect(page.getByText('No issues here yet')).toBeVisible();
  const created = page.waitForRequest((request) => {
    const url = new URL(request.url());
    return url.pathname === '/api/tasks' && url.searchParams.get('project') === '42'
      && url.searchParams.get('creator') === '7' && !url.searchParams.has('assignee');
  });
  const createdTab = page.locator('.sidebar').getByRole('link', { name: 'Created by me', exact: true });
  await createdTab.click();
  await created;
  await expect(page).toHaveURL('/projects/TEST/created-by-me');
  await expect(createdTab).toHaveAttribute('aria-current', 'page');
  await page.reload();
  await expect(page.getByRole('heading', { name: 'Created by me', exact: false })).toBeVisible();
});

for (const overlapping of [false, true]) {
  test(`a concurrent issue edit ${overlapping ? 'preserves the draft for confirmation' : 'merges independent changes'}`, async ({ page }) => {
    let attempts = 0;
    await page.route('**/api/tasks/TEST-1', async (route) => {
      if (route.request().method() === 'GET') {
        if (!attempts) return route.fallback();
        return route.fulfill({ json: {
          task: {
            id: 1, projectId: 42, identifier: 'TEST-1',
            title: overlapping ? 'Other title' : 'Deep-linked issue',
            description: 'Other description', type: 'FEATURE', priority: 'MEDIUM',
            status: 'BACKLOG', approval: 'APPROVED', creatorId: 7, assigneeId: null,
            category: '', labels: '[]', version: 2, revision: 1,
            createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-01T00:00:00Z',
          },
          subscribed: false, attachments: [], links: [], approvals: [],
        } });
      }
      const payload = route.request().postDataJSON();
      if (++attempts === 1) {
        expect(payload.version).toBe(1);
        return route.fulfill({ status: 409, json: { message: 'This task changed. Refresh before saving.' } });
      }
      expect(payload.version).toBe(2);
      expect(payload.task).toMatchObject({ title: 'My title', description: 'Other description' });
      return route.fulfill({ json: {} });
    });
    await page.goto('/issues#task=TEST-1');
    await page.getByRole('button', { name: 'Edit', exact: true }).click();
    await page.getByLabel('Title', { exact: true }).fill('My title');
    const save = page.getByRole('button', { name: 'Save changes', exact: true });
    await save.click();
    if (overlapping) {
      await expect(page.getByRole('alert').first()).toContainText('Another edit changed title.');
      await expect(page.getByLabel('Title', { exact: true })).toHaveValue('My title');
      expect(attempts).toBe(1);
      await save.click();
    }
    await expect(save).toHaveCount(0);
    expect(attempts).toBe(2);
  });
}

test('navigation shows loading until issues arrive, then shows the empty state', async ({ page }) => {
  await page.goto('/projects');
  await expect(page.getByRole('heading', { name: 'Projects', exact: false })).toBeVisible();
  let release!: () => void;
  const responseReady = new Promise<void>((resolve) => { release = resolve; });
  await page.route('**/api/tasks?**', async (route) => {
    await responseReady;
    await route.fulfill({ json: { items: [], total: 0, page: 0, size: 50 } });
  });
  try {
    await page.locator('.sidebar').getByRole('link', { name: 'All Issues' }).click();
    await expect(page.getByRole('status')).toHaveText('Loading content…');
    await expect(page.getByText('No issues here yet', { exact: true })).toHaveCount(0);
    await expect(page.getByText('0 issues', { exact: true })).toHaveCount(0);
  } finally {
    release();
  }
  await expect(page.getByRole('status')).toHaveCount(0);
  await expect(page.getByText('No issues here yet', { exact: true })).toBeVisible();
});

test('a failed filter request clears the loading indicator and shows the error', async ({ page }) => {
  await page.goto('/issues');
  await expect(page.getByText('No issues here yet', { exact: true })).toBeVisible();
  let release!: () => void;
  const responseReady = new Promise<void>((resolve) => { release = resolve; });
  await page.route('**/api/tasks?**', async (route) => {
    await responseReady;
    await route.fulfill({ status: 500, json: { message: 'Unable to load issues.' } });
  });
  try {
    await page.getByRole('combobox', { name: 'Status filter', exact: true }).selectOption('READY');
    await expect(page.getByRole('status')).toHaveText('Loading issues…');
    await expect(page.getByText('No issues here yet', { exact: true })).toHaveCount(0);
  } finally {
    release();
  }
  await expect(page.getByRole('status')).toHaveCount(0);
  await expect(page.getByRole('alert')).toContainText('Unable to load issues.');
});

test('a project manager can accept an issue in review', async ({ page }) => {
  const manager = { id: 8, username: 'manager', display_name: 'Project Manager', kind: 'DEVELOPER', permission: 'MANAGE' };
  const task = {
    id: 1, projectId: 42, identifier: 'TEST-1', title: 'Ready for review', description: '',
    type: 'FEATURE', priority: 'MEDIUM', status: 'IN_REVIEW', approval: 'APPROVED', creatorId: 7,
    assigneeId: 7, category: '', labels: '[]', archived: false, version: 1, revision: 1,
    createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-01T00:00:00Z',
  };
  await page.route('**/api/me', route => route.fulfill({ json: manager }));
  await page.route('**/api/projects/42', route => route.fulfill({ json: { project, participants: [manager] } }));
  await page.route('**/api/tasks/TEST-1', route =>
    route.fulfill({ json: { task, attachments: [], links: [], approvals: [] } }));
  await page.route('**/api/tasks/TEST-1/status', route => {
    expect(route.request().postDataJSON()).toEqual({ version: 1, status: 'DONE' });
    task.status = 'DONE';
    return route.fulfill({ json: task });
  });
  await page.goto('/issues#task=TEST-1');
  await page.getByRole('button', { name: 'Accept & mark done' }).click();
  await expect(page.getByRole('combobox', { name: 'Issue status' })).toHaveValue('DONE');
});

test('issue columns fit their contents and priority indicators match their values', async ({ page }) => {
  const priorities = ['NONE', 'LOW', 'MEDIUM', 'HIGH', 'URGENT'];
  const approvals = ['PENDING', 'APPROVED', 'CHANGES_REQUESTED', 'REJECTED', 'PENDING'];
  await page.route('**/api/tasks?**', async (route) => {
    const items = priorities.map((priority, index) => ({
      id: index + 1, projectId: 42, identifier: `TEST-${index + 1}`,
      title: index === 1 ? 'A longer issue title to size the column' : 'Issue',
      description: '', type: 'FEATURE', priority, status: 'BACKLOG', approval: approvals[index],
      creatorId: 7, assigneeId: null, category: '', labels: '[]', subscribed: false,
      archived: false, version: 1, revision: 1,
      createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-01T00:00:00Z',
    }));
    await route.fulfill({ json: { items, total: items.length, page: 0, size: 50 } });
  });
  await page.goto('/issues');
  const rows = page.locator('.compact-issues .issue-row');
  await expect(rows).toHaveCount(5);
  for (const [index, priority] of priorities.entries()) {
    const marker = rows.nth(index).locator('.priority');
    await expect(marker).toHaveAttribute('title', `Priority: ${priority[0] + priority.slice(1).toLowerCase()}`);
    const style = await marker.evaluate((element) => {
      const pseudo = getComputedStyle(element, '::before');
      return { content: pseudo.content, background: pseudo.backgroundColor, opacity: pseudo.opacity, color: pseudo.color };
    });
    expect(style.content).toBe(priority === 'HIGH' || priority === 'URGENT' ? '"!"' : '""');
    if (priority === 'LOW') expect(style.opacity).toBe('0.5');
    if (priority === 'MEDIUM') expect(style.background).toBe('rgb(88, 155, 255)');
    if (priority === 'HIGH') expect(style.color).toBe('rgb(242, 201, 76)');
    if (priority === 'URGENT') expect(style.color).toBe('rgb(240, 91, 100)');
  }
  const authors = rows.locator('.creator-cell > span:last-child');
  for (const author of await authors.all()) {
    expect(await author.evaluate((element) => element.scrollWidth <= element.clientWidth)).toBe(true);
  }
  const titleLefts = await rows.locator('.issue-title').evaluateAll((elements) =>
    elements.map((element) => element.getBoundingClientRect().left),
  );
  expect(new Set(titleLefts).size).toBe(1);
  await expect(page.locator('.compact-issues .table-head')).toContainText('Approval');
  await expect(rows.locator('.approval-cell')).toHaveText([
    'Pending', 'Approved', 'Changes requested', 'Rejected', 'Pending',
  ]);
  await expect(rows.first().locator('.approval-tag')).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)');
  await expect(rows.first().locator('.approval-tag')).toHaveCSS('border-top-width', '0px');
  const approvalLefts = await rows.locator('.approval-cell').evaluateAll((elements) =>
    elements.map((element) => element.getBoundingClientRect().left),
  );
  expect(new Set(approvalLefts).size).toBe(1);
  const rowHeight = await rows.first().evaluate((element) => element.getBoundingClientRect().height);
  expect(rowHeight).toBeLessThan(42);
});

test('page shells contain rendered content before JavaScript starts', async ({ request }) => {
  for (const [path, title] of [['/inbox', 'Inbox'], ['/settings/people/', 'People · Settings']]) {
    const response = await request.get(path);
    expect(response.ok()).toBeTruthy();
    const html = await response.text();
    expect(html).toContain(`<title>${title} · Forge</title>`);
    expect(html).toContain('Opening Forge…');
    expect(html).toContain('href="/_app/');
  }
});

test('native links navigate with history and keep the workspace mounted', async ({ page }) => {
  let meRequests = 0;
  page.on('request', (request) => {
    if (new URL(request.url()).pathname === '/api/me') meRequests++;
  });
  await page.goto('/inbox');
  await expect(page.getByRole('heading', { name: 'Inbox', exact: true })).toBeVisible();
  const link = page.locator('.sidebar').getByRole('link', { name: 'Assigned to me', exact: true });
  await expect(link).toHaveAttribute('href', '/assigned-to-me');
  const tasks = page.waitForRequest((request) => {
    const url = new URL(request.url());
    return url.pathname === '/api/tasks' && url.searchParams.get('assignee') === '7';
  });
  await link.click();
  await tasks;
  await expect(page).toHaveURL('/assigned-to-me');
  await expect(page.getByRole('heading', { name: 'Assigned to me', exact: false })).toBeVisible();
  expect(meRequests).toBe(1);
  await page.goBack();
  await expect(page.getByRole('heading', { name: 'Inbox', exact: true })).toBeVisible();
  await page.goForward();
  await expect(page).toHaveURL('/assigned-to-me');
  await page.reload();
  await expect(page.getByRole('heading', { name: 'Assigned to me', exact: false })).toBeVisible();
});

test('project links use the key and scope issue queries by project ID', async ({ page }) => {
  await page.goto('/board');
  await page.locator('.sidebar .project-nav').filter({ hasText: 'Sample project' }).click();
  await expect(page).toHaveURL('/projects/TEST/board');
  const projectTasks = page.waitForRequest((request) => {
    const url = new URL(request.url());
    return url.pathname === '/api/tasks' && url.searchParams.get('project') === '42';
  });
  await page.locator('.sidebar').getByRole('link', { name: 'All Issues', exact: true }).click();
  await projectTasks;
  await expect(page).toHaveURL('/projects/TEST/issues');
  const tasks = page.waitForRequest((request) => {
    const url = new URL(request.url());
    return url.pathname === '/api/tasks' && !url.searchParams.has('project');
  });
  await page.locator('.sidebar').getByRole('link', { name: 'All projects', exact: true }).click();
  await tasks;
  await expect(page).toHaveURL('/issues');
  await page.goBack();
  await expect(page).toHaveURL('/projects/TEST/issues');
  await expect(page.locator('.breadcrumb')).toContainText('Sample project');
});

test('settings use distinct file routes and survive refresh', async ({ page }) => {
  await page.route('**/.well-known/oauth-protected-resource/mcp', route =>
    route.fulfill({ json: { resource: 'https://forge.example/mcp' } }));
  await page.goto('/settings/account?project=42');
  await page.getByRole('link', { name: 'People', exact: true }).click();
  await expect(page).toHaveURL('/settings/people');
  await expect(page.getByRole('heading', { name: 'People', exact: true })).toBeVisible();
  await page.reload();
  await expect(page.getByRole('heading', { name: 'People', exact: true })).toBeVisible();
  await page.getByRole('link', { name: 'MCP connections', exact: true }).click();
  await expect(page).toHaveURL('/settings/mcp-connections');
  await expect(page.getByRole('heading', { name: 'MCP connections', exact: true })).toBeVisible();
});

test('MCP connections can be created from their settings tab', async ({ page }) => {
  await page.route('**/.well-known/oauth-protected-resource/mcp', route =>
    route.fulfill({ json: { resource: 'https://forge.example/mcp' } }));
  await page.route('**/api/mcp-connections', async (route) => {
    expect(route.request().method()).toBe('POST');
    expect(route.request().postDataJSON()).toEqual({ account: 7, projects: [42] });
    await route.fulfill({ json: { token: 'example-test-token' } });
  });
  await page.goto('/settings/account');
  await expect(page.getByRole('heading', { name: 'Appearance' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Connect using a token' })).toHaveCount(0);
  await page.getByRole('link', { name: 'MCP connections' }).click();
  await expect(page.getByRole('button', { name: 'Copy MCP URL' })).toBeEnabled();
  await page.getByRole('button', { name: 'Connect using a token' }).click();
  await expect(page.getByRole('textbox', { name: 'MCP bearer token' })).toHaveValue('example-test-token');
});

test('project keys follow the project name until manually edited', async ({ page }) => {
  await page.goto('/projects');
  await page.getByRole('button', { name: 'Create project', exact: true }).click();
  const name = page.getByRole('textbox', { name: 'Project name', exact: true });
  const key = page.getByRole('textbox', { name: 'Permanent key', exact: true });
  await name.fill('Forge');
  await expect(key).toHaveValue('FORGE');
  await name.fill('Forge Project Tracker');
  await expect(key).toHaveValue('FPT');
  await key.fill('CUSTOM');
  await name.fill('New project name');
  await expect(key).toHaveValue('CUSTOM');
});

test('numeric project settings URLs redirect to the project key and survive refresh', async ({ page }) => {
  await page.goto('/projects/42/settings?from=bookmark#details');
  await expect(page).toHaveURL('/projects/TEST/settings?from=bookmark#details');
  await expect(page.getByRole('heading', { name: 'Project details', exact: true })).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Name', exact: true })).toHaveValue('Sample project');
  await page.reload();
  await expect(page.getByRole('textbox', { name: 'Name', exact: true })).toHaveValue('Sample project');
});

test('a project outside the project list opens by ID or key without loading other project contexts', async ({ page }) => {
  const unlisted = { id: 77, key: 'OFFLIST', name: 'Unlisted project', description: '', repository: '' };
  const contexts: string[] = [];
  await page.route(/\/api\/projects\/(77|OFFLIST)$/, route =>
    route.fulfill({ json: { project: unlisted, participants: [] } }));
  await page.route('**/api/projects/77/roles', route => route.fulfill({ json: [] }));
  await page.route('**/api/projects/77/invitations', route => route.fulfill({ json: [] }));
  page.on('request', request => {
    const path = new URL(request.url()).pathname;
    if (/^\/api\/projects\/[^/]+$/.test(path)) contexts.push(path);
  });
  await page.goto('/projects/77/settings?from=bookmark#details');
  await expect(page).toHaveURL('/projects/OFFLIST/settings?from=bookmark#details');
  await expect(page.getByRole('textbox', { name: 'Name', exact: true })).toHaveValue('Unlisted project');
  await page.reload();
  await expect(page.getByRole('textbox', { name: 'Name', exact: true })).toHaveValue('Unlisted project');
  expect(new Set(contexts)).toEqual(new Set(['/api/projects/77', '/api/projects/OFFLIST']));
});

test('invitation fragments lead to the accepted project through native navigation', async ({ page }) => {
  await page.goto('/#invite=test-invitation');
  await expect(page.getByRole('heading', { name: 'Join a project' })).toBeVisible();
  await page.getByRole('button', { name: 'Accept invitation' }).click();
  await expect(page).toHaveURL('/projects/TEST/issues');
  await expect(page.locator('.breadcrumb')).toContainText('Sample project');
  await page.reload();
  await expect(page.getByRole('heading', { name: 'All Issues', exact: false })).toBeVisible();
});

test('task fragments open and close without changing the page or project', async ({ page }) => {
  await page.goto('/my-issues?project=42&from=bookmark#task=TEST-1');
  await expect(page.getByRole('heading', { name: 'Deep-linked issue', exact: true })).toBeVisible();
  await expect(page).toHaveURL('/projects/TEST/assigned-to-me?from=bookmark#task=TEST-1');
  await page.getByRole('button', { name: 'Close issue', exact: true }).click();
  await expect(page).toHaveURL('/projects/TEST/assigned-to-me?from=bookmark');
  await expect(page.getByRole('heading', { name: 'Deep-linked issue', exact: true })).toHaveCount(0);
  await expect(page.getByRole('heading', { name: 'Assigned to me', exact: false })).toBeVisible();
  await page.reload();
  await expect(page.locator('.breadcrumb')).toContainText('Sample project');
});

test('system appearance follows browser changes until explicitly overridden', async ({ page }) => {
  await page.route('**/.well-known/oauth-protected-resource/mcp', route =>
    route.fulfill({ json: { resource: 'https://forge.example/mcp' } }));
  await page.emulateMedia({ colorScheme: 'light' });
  await page.goto('/settings/account');
  const root = page.locator('html');
  const system = page.getByRole('button', { name: 'System', exact: true });
  await expect(system).toHaveAttribute('aria-pressed', 'true');
  await expect(root).toHaveAttribute('data-theme', 'light');
  await page.emulateMedia({ colorScheme: 'dark' });
  await expect(root).toHaveAttribute('data-theme', 'dark');
  await page.getByRole('button', { name: 'Light', exact: true }).click();
  await expect(root).toHaveAttribute('data-theme', 'light');
  await page.reload();
  await expect(root).toHaveAttribute('data-theme', 'light');
  await system.click();
  await expect(root).toHaveAttribute('data-theme', 'dark');
});

test('browsing history preserves revisions and saving an edit creates a new one', async ({ page }) => {
  let saves = 0;
  await page.route('**/api/tasks/TEST-1', route => {
    if (route.request().method() === 'PUT') {
      expect(route.request().postDataJSON()).toMatchObject({
        version: 24,
        task: { title: 'Old requirements', description: 'Updated historical requirements', priority: 'MEDIUM' },
      });
      saves++;
      return route.fulfill({ json: {} });
    }
    return route.fulfill({ json: {
      task: {
        id: 1, projectId: 42, identifier: 'TEST-1', title: saves ? 'Old requirements' : 'Latest requirements',
        description: saves ? 'Updated historical requirements' : 'The live description', type: 'FEATURE', priority: 'MEDIUM',
        status: 'BACKLOG', approval: 'PENDING', creatorId: 7, assigneeId: null, category: '', labels: '[]',
        subscribed: false, archived: false, version: 24 + saves, revision: 24 + saves,
        createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-01T00:00:00Z',
      },
      revisionNavigation: { previousRevision: 23 + saves },
      subscribed: false, attachments: [], links: [], approvals: [],
    } });
  });
  await page.route('**/api/tasks/TEST-1/revisions?page=*', route => {
    const pageNumber = new URL(route.request().url()).searchParams.get('page');
    const revisions = pageNumber === '0' ? Array.from({ length: 20 }, (_, index) => 24 - index) : [4, 3, 2, 1];
    return route.fulfill({ json: revisions.map(revision => ({
      revision, title: revision === 1 ? 'Old requirements' : `Requirements ${revision}`,
      author: 'Demo author', created_at: '2026-01-01T00:00:00Z',
    })) });
  });
  await page.route('**/api/tasks/TEST-1/revisions/1', route => route.fulfill({
    json: {
      revision: 1, title: 'Old requirements', type: 'FEATURE', category: '', description: 'An older description',
      previous_revision: null, next_revision: 2,
    },
  }));
  await page.goto('/issues#task=TEST-1');
  await page.getByRole('button', { name: 'Browse revisions' }).click();
  const history = page.getByRole('list', { name: 'Saved revisions' });
  await expect(history.getByRole('button', { name: /^Revision 24 · Current/ })).toHaveAttribute('aria-pressed', 'true');
  await page.getByRole('button', { name: 'Load older revisions' }).click();
  const oldest = history.getByRole('button', { name: /^Revision 1 Old requirements/ });
  await oldest.click();
  await expect(oldest).toHaveAttribute('aria-pressed', 'true');
  await expect(page.getByText('An older description')).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Latest requirements', exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Edit this revision' }).click();
  await page.getByRole('button', { name: 'Save changes', exact: true }).click();
  await expect(oldest).toHaveAttribute('aria-pressed', 'true');
  expect(saves).toBe(0);
  const current = history.getByRole('button', { name: /^Revision 24 · Current/ });
  await current.click();
  await expect(current).toHaveAttribute('aria-pressed', 'true');
  await oldest.click();
  await page.getByRole('button', { name: 'Edit this revision' }).click();
  await page.getByRole('textbox', { name: 'Description', exact: true }).fill('Updated historical requirements');
  await page.getByRole('button', { name: 'Save changes', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Old requirements', exact: true })).toBeVisible();
  expect(saves).toBe(1);
});

test('arrow keys navigate the list without switching an open issue', async ({ page }) => {
  const first = {
    id: 1, projectId: 42, identifier: 'TEST-1', title: 'Deep-linked issue',
    description: '', type: 'FEATURE', priority: 'MEDIUM', effort: null, status: 'BACKLOG',
    approval: 'APPROVED', creatorId: 7, assigneeId: null, category: '', labels: '[]',
    subscribed: false, archived: false, version: 1, revision: 1,
    createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-01T00:00:00Z',
  };
  const second = { ...first, id: 2, identifier: 'TEST-2', title: 'Next issue' };
  const emptyPage = { items: [], total: 0, page: 0, size: 50 };
  await page.route('**/api/tasks?*', route =>
    route.fulfill({ json: { ...emptyPage, items: [first, second], total: 2 } }));
  await page.route('**/api/tasks/TEST-2', route =>
    route.fulfill({ json: { task: second, subscribed: false, attachments: [], links: [], approvals: [] } }));
  await page.route(/\/api\/tasks\/TEST-2\/(comments|activity)\?/, route =>
    route.fulfill({ json: emptyPage }));
  await page.goto('/issues#task=TEST-1');
  await expect(page.getByRole('heading', { name: first.title, exact: true })).toBeVisible();
  await page.getByRole('button', { name: /^Open TEST-1:/ }).focus();
  await page.keyboard.press('ArrowDown');
  await expect(page).toHaveURL('/issues#task=TEST-1');
  await expect(page.getByRole('heading', { name: first.title, exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: /^Open TEST-1:/ })).toBeFocused();
  await page.getByRole('textbox', { name: 'Search issues' }).press('ArrowUp');
  await expect(page).toHaveURL('/issues#task=TEST-1');
  await page.getByRole('button', { name: 'Edit', exact: true }).click();
  const title = page.getByRole('textbox', { name: 'Title', exact: true });
  await title.fill('Unsaved title');
  await page.getByRole('button', { name: 'Save changes' }).press('ArrowUp');
  await expect(title).toHaveValue('Unsaved title');
  await expect(page).toHaveURL('/issues#task=TEST-1');
  await page.getByRole('button', { name: 'Cancel', exact: true }).click();
  await page.getByRole('button', { name: 'Close issue', exact: true }).click();
  await page.getByRole('button', { name: /^Open TEST-1:/ }).focus();
  await page.keyboard.press('ArrowDown');
  await expect(page.getByRole('button', { name: /^Open TEST-2:/ })).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(page).toHaveURL('/issues#task=TEST-2');
});

test('sidebar links support opening a page in a new tab', async ({ page, context }) => {
  await page.goto('/inbox');
  const opened = context.waitForEvent('page');
  await page.locator('.sidebar').getByRole('link', { name: 'Created by me', exact: true })
    .click({ modifiers: ['ControlOrMeta'] });
  const tab = await opened;
  await expect(tab).toHaveURL('/created-by-me');
  await expect(tab.getByRole('heading', { name: 'Created by me', exact: false })).toBeVisible();
  await expect(page).toHaveURL('/inbox');
});
