<script lang="ts">
  import { onMount, onDestroy, tick, untrack, type Snippet } from 'svelte';
  import { setWorkspaceViews } from './workspace-views';
  import { afterNavigate, goto, replaceState } from '$app/navigation';
  import { page as currentPage } from '$app/state';
  import { pageUrl } from './navigation';

  let { view, section = 'Account', theme, setTheme, children }: {
    view: string;
    section?: string;
    theme: 'system' | 'dark' | 'light';
    setTheme: (theme: 'system' | 'dark' | 'light') => void;
    children: Snippet;
  } = $props();
  setWorkspaceViews({
    get issues() { return issues; },
    get inbox() { return inbox; },
    get projectsPage() { return projectsPage; },
    get projectSettings() { return projectSettings; },
    get settings() { return settings; },
  });
  import Icon from './Icon.svelte';
  import AuthCard from './AuthCard.svelte';
  import LoadingIndicator from './LoadingIndicator.svelte';
  import Markdown from './Markdown.svelte';
  import DescriptionEditor from './DescriptionEditor.svelte';
  import { DescriptionImages } from './description-images';
  import ProjectSettings from './ProjectSettings.svelte';
  import {
    api,
    ApiError,
    refreshCsrf,
    statuses,
    priorities,
    effortLevels,
    types,
    label,
    type Actor,
    type Project,
    type Person,
    type Task,
    type Page,
    type Entry,
  } from './api';

  let me = $state<Actor | null>(null),
    loading = $state(true),
    error = $state(''),
    busy = $state(false);
  const descriptionImages = new DescriptionImages();
  onDestroy(() => descriptionImages.dispose());
  function pasteDescription(event: ClipboardEvent): string {
    if (busy) return '';
    try {
      return descriptionImages.paste(event);
    } catch (failure) {
      error = (failure as Error).message;
      return '';
    }
  }
  let pending = $state({ page: 0, tasks: 0, notifications: 0, settings: 0, detail: 0, discussion: 0 });
  async function withLoading(key: keyof typeof pending, action: () => Promise<void>) {
    pending[key]++;
    try {
      await action();
    } finally {
      pending[key]--;
    }
  }
  let invitationToken = $state('');
  let inviteSignIn = $state(false);
  let registrationName = $state(''),
    confirmation = $state('');
  let username = $state(''),
    password = $state('');
  let project = $state(''),
    projects = $state<Project[]>([]),
    scopedProject = $state<Project | null>(null),
    people = $state<Person[]>([]);
  type ProjectContext = { project: Project; participants: Person[] };
  let projectPeople = $state<Record<number, Person[]>>({});
  let tasks = $state<Task[]>([]),
    total = $state(0),
    page = $state(0),
    query = $state(''),
    statusFilter = $state(''),
    priorityFilter = $state(''),
    sort = $state('updated'),
    showArchived = $state(false),
    subscribed = $state(false);
  let selected = $state<Set<string>>(new Set()),
    focusIndex = $state(0),
    searchInput = $state<HTMLInputElement>();
  let rowReview = $state<{ identifier: string; decision: string } | null>(null);
  let rowFeedback = $state('');
  type RevisionSummary = { revision: number; title: string; author: string; created_at: string };
  type RevisionPreview = {
    revision: number; title: string; type: string; category: string; description: string;
    previous_revision: number | null; next_revision: number | null;
  };
  let revisionHistory = $state<{ items: RevisionSummary[]; nextPage: number | null } | null>(null);
  let revisionPreview = $state<RevisionPreview | null>(null);
  let detail = $state<Entry | null>(null),
    task = $derived<Task | null>(detail?.task ?? null),
    editing = $state(false),
    draft = $state({
      title: '',
      description: '',
      type: 'FEATURE',
      priority: 'MEDIUM',
      effort: 'NONE',
      category: '',
      labels: '',
    }),
    preview = $state(false);
  let previousRevision = $derived<number | null>(detail?.revisionNavigation?.previousRevision ?? null);
  let comments = $state<Entry[]>([]),
    activity = $state<Entry[]>([]),
    commentPage = $state(0),
    commentTotal = $state(0),
    activityPage = $state(0),
    activityTotal = $state(0),
    tab = $state('Comments'),
    comment = $state(''),
    feedback = $state('');
  let editBase: { version: number; values: typeof draft; initial: typeof draft } | null = null;
  let editSourceRevision = $state<number | null>(null);
  const requirementFields = ['title', 'description', 'type', 'category'] as const;
  let linkKind = $state('PR'),
    linkUrl = $state('');
  let createOpen = $state(false),
    createProject = $state(''),
    newTask = $state({
      title: '',
      description: '',
      type: 'FEATURE',
      priority: 'MEDIUM',
      effort: 'NONE',
      category: '',
      labels: '',
    });
  let notifications = $state<Entry[]>([]),
    notificationPage = $state(0),
    notificationTotal = $state(0),
    unread = $state(0);
  let settingsTab = $state(untrack(() => section)),
    allUsers = $state<Person[]>([]),
    tokens = $state<Entry[]>([]),
    audit = $state<Entry[]>([]),
    auditPage = $state(0);
  let userForm = $state({ username: '', displayName: '', kind: 'DEVELOPER', password: '', account: '' });
  let freshToken = $state(''), mcpAccountName = $state(''), mcpProjects = $state<number[] | null>(null),
    mcpUrl = $state('');
  let projectForm = $state({ key: '', name: '', description: '', repository: '' }),
    projectEditId = $state<number | null>(null),
    projectKeyEdited = $state(false),
    projectFormOpen = $state(false);
  let importOpen = $state(false),
    importProject = $state(''),
    importSource = $state('TODO.md'),
    importMarkdown = $state(''),
    importPreview = $state<Entry[] | null>(null);
  let passwordForm = $state({ current: '', replacement: '' }),
    shortcuts = $state(false),
    toast = $state('');
  const navigation = [
    { name: 'Inbox', icon: 'M18 9a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9 M10 22h4' },
    { name: 'Assigned to me', icon: 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8 M5 21a7 7 0 0 1 14 0' },
    { name: 'Created by me', icon: 'M4 4h11v16H4z M8 9h3 M8 13h3 M8 17h3 M18 7h4 M20 5v4' },
    { name: 'Approvals', icon: 'M3 12l6 6L21 5' },
    { name: 'All Issues', icon: 'M9 6h11 M9 12h11 M9 18h11 M4 6h.01 M4 12h.01 M4 18h.01' },
    { name: 'Board', icon: 'M3 4h18v16H3z M9 4v16 M15 4v16' },
    { name: 'Projects', icon: 'M3 6h7l2 2h9v11H3z' },
  ];
  const colors: Record<string, string> = {
    BACKLOG: '#85868f',
    READY: '#bbc0cc',
    IN_PROGRESS: '#eab957',
    IN_REVIEW: '#b49af3',
    DONE: '#80bca5',
    CANCELLED: '#777780',
  };
  let currentProject = $derived(scopedProject ?? projects.find((p) => String(p.id) === project));
  let issueProjects = $derived(scopedProject && !projects.some(p => p.id === scopedProject?.id)
    ? [...projects, scopedProject] : projects);
  let owner = $derived(me?.kind === 'OWNER');
  let isIssueList = $derived(['All Issues', 'Assigned to me', 'Created by me', 'Approvals'].includes(view));
  let isTaskView = $derived(isIssueList || view === 'Board');
  let canManage = $derived(managesProject(task?.projectId ?? Number(project)));
  let canWrite = $derived(
    writesProject(task?.projectId ?? Number(project)),
  );
  let canEdit = $derived(
    canWrite && (canManage || task?.creatorId === me?.id || task?.assigneeId === me?.id),
  );

  function managesProject(id: number) {
    return owner || projectPeople[id]?.find((p) => p.id === me?.id)?.permission === 'MANAGE';
  }
  function canMarkDone(issue: Task) {
    return me?.kind !== 'AGENT' && managesProject(issue.projectId)
      && issue.approval === 'APPROVED' && !issue.archived;
  }
  function writesProject(id: number) {
    return owner || ['WRITE', 'MANAGE'].includes(projectPeople[id]?.find((p) => p.id === me?.id)?.permission ?? '');
  }
  function assignablePeople(id: number) {
    return (projectPeople[id] ?? []).filter((p) => p.kind === 'OWNER' || ['WRITE', 'MANAGE'].includes(p.permission ?? ''));
  }
  function canAssignRow(item: Task) {
    return !item.archived && (managesProject(item.projectId) ||
      (writesProject(item.projectId) && !item.assigneeId && item.approval === 'APPROVED'));
  }
  async function assignRow(item: Task, assignee: string) {
    await run(async () => {
      try {
        await api(`/tasks/${item.identifier}/assign`, 'POST', { version: item.version, assignee: assignee ? Number(assignee) : null });
      } finally {
        await loadTasks();
        if (task?.identifier === item.identifier) detail = await api(`/tasks/${item.identifier}`);
      }
      notify(assignee ? 'Assignee updated' : 'Issue unassigned');
    });
  }
  async function run(action: () => Promise<void>) {
    if (busy) return;
    busy = true;
    error = '';
    try {
      await action();
    } catch (e) {
      error = (e as Error).message;
    } finally {
      busy = false;
    }
  }
  function notify(text: string) {
    toast = text;
    setTimeout(() => (toast = ''), 3500);
  }
  function name(id: number | null) {
    return (people.find((p) => p.id === id) ?? Object.values(projectPeople).flat().find((p) => p.id === id))?.display_name ?? (id ? `User ${id}` : 'Unassigned');
  }
  function date(value: string) {
    return new Date(value).toLocaleDateString(undefined, { month: 'short', day: 'numeric' });
  }
  function labels(value: string): string[] {
    try {
      return JSON.parse(value);
    } catch {
      return [];
    }
  }
  function input(value: typeof draft) {
    return {
      ...value,
      labels: value.labels
        .split(',')
        .map((l) => l.trim())
        .filter(Boolean),
    };
  }
  async function initialize() {
    me = await api<Actor>('/me');
    projects = await api<Project[]>('/projects');
    await Promise.all([
      loadPageData(),
      ...(view !== 'Inbox' ? [loadNotifications()] : []),
    ]);
  }
  async function login(event: SubmitEvent) {
    event.preventDefault();
    await run(async () => {
      let invitedProject: number | undefined;
      if (invitationToken && !inviteSignIn) {
        if (password !== confirmation) throw new Error('Passwords do not match.');
        const result = await api<Entry>('/register', 'POST', {
          token: invitationToken,
          username,
          displayName: registrationName,
          password,
        });
        invitedProject = result.project_id;
        invitationToken = '';
        confirmation = '';
        replaceState(currentPage.url.pathname + currentPage.url.search, currentPage.state);
        notify('Account created');
      }
      await api('/login', 'POST', new URLSearchParams({ username, password }));
      password = '';
      await refreshCsrf();
      if (invitationToken && inviteSignIn) {
        const result = await api<Entry>('/invitations/accept', 'POST', { token: invitationToken });
        invitedProject = result.project_id;
        invitationToken = '';
        replaceState(currentPage.url.pathname + currentPage.url.search, currentPage.state);
      }
      if (invitedProject) {
        await goto(href('All Issues', String(invitedProject)), { replaceState: true });
      }
      await initialize();
    });
  }
  async function logout() {
    await run(async () => {
      await api('/logout', 'POST');
      me = null;
      detail = null;
      password = '';
      freshToken = '';
      tokens = [];
      allUsers = [];
      audit = [];
      people = [];
      projectPeople = {};
      projects = [];
      scopedProject = null;
      tasks = [];
      notifications = [];
      unread = 0;
      project = '';
      settingsTab = 'Account';
      passwordForm = { current: '', replacement: '' };
      userForm = { username: '', displayName: '', kind: 'DEVELOPER', password: '', account: '' };
      selected = new Set();
      comments = [];
      activity = [];
      createOpen = false;
      projectFormOpen = false;
      importOpen = false;
      importMarkdown = '';
      importPreview = null;
      routeSequence++;
      detailSequence++;
      loadSequence++;
      if (!invitationToken) replaceState(currentPage.url.pathname + currentPage.url.search, currentPage.state);
      await refreshCsrf();
    });
  }
  async function loadPeople(context?: ProjectContext | null) {
    const actorId = me?.id;
    const selectedProject = project;
    if (selectedProject) {
      const data = context ?? await api<ProjectContext>(`/projects/${selectedProject}`);
      if (me?.id !== actorId || project !== selectedProject) return;
      scopedProject = data.project;
      projectPeople[Number(selectedProject)] = data.participants;
      people = data.participants;
    } else {
      const contexts = await Promise.all(projects.map((p) => api<Entry>(`/projects/${p.id}`)));
      if (me?.id !== actorId || project !== selectedProject) return;
      projectPeople = Object.fromEntries(contexts.map((c) => [c.project.id, c.participants]));
      people = [
        ...new Map(contexts.flatMap((c) => c.participants).map((p: Person) => [p.id, p])).values(),
      ] as Person[];
    }
  }
  let loadSequence = 0;
  async function loadTasks() {
    await withLoading('tasks', async () => {
      const sequence = ++loadSequence;
      const params = new URLSearchParams({
        page: String(page),
        size: '50',
        sort,
        archived: String(showArchived),
        subscribed: String(subscribed),
      });
      if (project) params.set('project', project);
      if (query) params.set('q', query);
      if (statusFilter) params.set('status', statusFilter);
      if (priorityFilter) params.set('priority', priorityFilter);
      if (view === 'Assigned to me' && me) params.set('assignee', String(me.id));
      if (view === 'Created by me' && me) params.set('creator', String(me.id));
      if (view === 'Approvals') params.set('approval', 'PENDING');
      const result = await api<Page<Task>>('/tasks?' + params);
      if (sequence !== loadSequence) return;
      tasks = result.items;
      total = result.total;
      selected = new Set();
      rowReview = null;
      focusIndex = task ? tasks.findIndex((item) => item.identifier === task?.identifier) : 0;
    });
  }
  async function loadNotifications() {
    await withLoading('notifications', async () => {
      if (!me) return;
      const actorId = me.id;
      const data = await api<Entry>(`/notifications?page=${notificationPage}`);
      if (me?.id !== actorId) return;
      notifications = data.items;
      notificationTotal = data.total;
      unread = data.unread;
    });
  }
  function href(next: string, selectedProject = project, section = settingsTab) {
    const key = issueProjects.find(item => String(item.id) === selectedProject)?.key;
    return pageUrl(next, key ?? selectedProject, section);
  }
  async function loadPageData() {
    await withLoading('page', async () => {
      const url = currentPage.url;
      const sequence = ++routeSequence;
      loadedPage = url.pathname + url.search;
      const legacyProject = url.searchParams.get('project');
      const routeProject = currentPage.params.projectRef ?? '';
      const taskView = isTaskView;
      const legacyMyIssues = currentPage.route.id?.endsWith('/my-issues');
      const projectRef = routeProject || (taskView ? legacyProject : null);
      clearTimeout(searchTimer);
      project = '';
      scopedProject = null;
      settingsTab = !owner && ['People', 'Audit log'].includes(section) ? 'Account' : section;
      page = 0;
      showArchived = false;
      statusFilter = '';
      priorityFilter = '';
      query = '';
      subscribed = false;
      selected = new Set();
      loadSequence++;
      tasks = [];
      total = 0;
      detailSequence++;
      detail = null;
      editing = false;
      error = '';
      const listedProject = projects.find(item =>
        item.key === projectRef?.toUpperCase() || String(item.id) === projectRef);
      const context = projectRef
        ? await api<ProjectContext>(`/projects/${encodeURIComponent(listedProject?.id ?? projectRef)}`)
          .catch(failure => {
            if (sequence === routeSequence) throw failure;
            return null;
          })
        : null;
      if (sequence !== routeSequence) return;
      const matchedProject = context?.project;
      if (legacyMyIssues || legacyProject || (matchedProject && routeProject !== matchedProject.key)) {
        const params = new URLSearchParams(url.search);
        params.delete('project');
        const search = params.toString();
        await goto(pageUrl(view, matchedProject?.key ?? '', section) + (search ? `?${search}` : '') + currentPage.url.hash, { replace: true });
        if (loading) await loadPageData();
        return;
      }
      project = matchedProject ? String(matchedProject.id) : '';
      await loadPeople(context);
      if (sequence !== routeSequence) return;
      if (view === 'Settings') await loadSettings();
      else if (view === 'Inbox') await loadNotifications();
      else if (taskView) await loadTasks();
      if (sequence !== routeSequence) return;
      await syncTaskFragment();
    });
  }
  let routeSequence = 0;
  let loadedPage = $state('');
  async function syncTaskFragment() {
    const id = new URLSearchParams(currentPage.url.hash.slice(1)).get('task');
    if (id && id !== task?.identifier) await openTask(id);
    else if (!id && detail) closeTask();
  }
  afterNavigate(() => {
    if (!me || loading) return;
    const url = currentPage.url;
    const work = loadedPage !== url.pathname + url.search ? loadPageData : syncTaskFragment;
    void work().catch((failure) => { error = (failure as Error).message; });
  });
  async function navigate(next: string) {
    await goto(href(next));
  }
  async function changeProject() {
    await goto(href(view === 'Project settings' ? 'All Issues' : view));
  }
  function projectHref(id: string) {
    return href(['Settings', 'Projects', 'Inbox', 'Project settings'].includes(view) ? 'All Issues' : view, id);
  }
  async function projectSettingsUpdated() {
    projects = await api<Project[]>('/projects');
    await loadPeople();
  }
  async function acceptInvitation() {
    await run(async () => {
      const result = await api<Entry>('/invitations/accept', 'POST', { token: invitationToken });
      invitationToken = '';
      inviteSignIn = false;
      await goto(href('All Issues', String(result.project_id ?? '')), { replaceState: true });
      await initialize();
      notify('Invitation accepted');
    });
  }
  let searchTimer: ReturnType<typeof setTimeout>;
  function search() {
    clearTimeout(searchTimer);
    searchTimer = setTimeout(() => {
      page = 0;
      void run(loadTasks);
    }, 250);
  }
  let detailSequence = 0;
  async function openTask(id: string) {
    focusIndex = tasks.findIndex((item) => item.identifier === id);
    await withLoading('detail', async () => {
      const sequence = ++detailSequence;
      const actorId = me?.id;
      error = '';
      closeRevisionHistory();
      try {
        const data = await api<Entry>(`/tasks/${encodeURIComponent(id)}`);
        if (me?.id !== actorId || sequence !== detailSequence) return;
        detail = data;
        comments = [];
        activity = [];
        editing = false;
        preview = false;
        feedback = '';
        comment = '';
        commentPage = 0;
        activityPage = 0;
        const context = await api<Entry>(`/projects/${data.task.projectId}`);
        if (me?.id !== actorId || sequence !== detailSequence) return;
        projectPeople[data.task.projectId] = context.participants;
        people = context.participants;
        await loadDiscussion();
        if (sequence !== detailSequence) return;
        replaceState(`${currentPage.url.pathname}${currentPage.url.search}#task=${encodeURIComponent(id)}`, currentPage.state);
      } catch (e) {
        if (me?.id === actorId && sequence === detailSequence) error = (e as Error).message;
      }
    });
  }
  async function focusSearch() {
    if (!isTaskView)
      await navigate('All Issues');
    await tick();
    searchInput?.focus();
  }
  function closeTask() {
    detailSequence++;
    detail = null;
    editing = false;
    replaceState(currentPage.url.pathname + currentPage.url.search, currentPage.state);
    void loadPeople().catch((e) => (error = e.message));
  }
  async function loadDiscussion() {
    await withLoading('discussion', async () => {
      if (!task) return;
      const id = task.identifier;
      const [c, a] = await Promise.all([
        api<Page<Entry>>(`/tasks/${id}/comments?page=${commentPage}`),
        api<Page<Entry>>(`/tasks/${id}/activity?page=${activityPage}`),
      ]);
      if (task?.identifier !== id) return;
      comments = c.items;
      commentTotal = c.total;
      activity = a.items;
      activityTotal = a.total;
    });
  }
  async function refreshTask() {
    if (task) detail = await api(`/tasks/${task.identifier}`);
    await Promise.all([loadDiscussion(), loadTasks(), loadNotifications()]);
  }
  function editableValues(issue: Task): typeof draft {
    return {
      title: issue.title,
      description: issue.description,
      type: issue.type,
      priority: issue.priority,
      effort: issue.effort ?? 'NONE',
      category: issue.category,
      labels: labels(issue.labels).join(', '),
    };
  }
  function editTask(revision: RevisionPreview | null = null) {
    if (!task) return;
    const values = editableValues(task);
    draft = revision
      ? { ...values, title: revision.title, description: revision.description, type: revision.type, category: revision.category }
      : { ...values };
    editBase = { version: task.version, values, initial: { ...draft } };
    editSourceRevision = revision?.revision ?? null;
    editing = true;
    preview = false;
  }
  async function saveTask(event: SubmitEvent) {
    event.preventDefault();
    await run(async () => {
      if (!task || !editBase) return;
      const identifier = task.identifier;
      const endpoint = `/tasks/${identifier}`;
      const sequence = detailSequence;
      const base = editBase;
      const fromHistory = editSourceRevision !== null;
      if (fromHistory && requirementFields.every(field =>
        (field === 'title' ? draft.title.trim() : draft[field]) === base.initial[field])) {
        editing = false;
        return;
      }
      const values = { ...draft, description: await descriptionImages.upload(draft.description, identifier) };
      if (sequence !== detailSequence) return;
      draft = values;
      const save = (version: number) => api(endpoint, 'PUT', { version, task: input(values) });
      try {
        await save(base.version);
      } catch (failure) {
        if (!(failure instanceof ApiError) || failure.status !== 409) throw failure;
        const latest = await api<Entry>(endpoint);
        if (sequence !== detailSequence) return;
        detail = latest;
        if (latest.task.archived) {
          editing = false;
          throw new Error('This issue was archived while you were editing.');
        }
        if (latest.task.version === base.version) throw failure;
        const current = editableValues(latest.task);
        const conflicts: string[] = [];
        const fields = [...requirementFields, 'priority', 'effort', 'labels'] as const;
        for (const field of fields) {
          const historicalRequirement = fromHistory && requirementFields.some(requirement => requirement === field);
          if (!historicalRequirement && values[field] === base.values[field]) values[field] = current[field];
          else if (current[field] !== base.values[field] && current[field] !== values[field]) conflicts.push(field);
        }
        draft = { ...values };
        editBase = { ...base, version: latest.task.version, values: current };
        if (conflicts.length)
          throw new Error(`Another edit changed ${conflicts.join(', ')}. Review your draft and save again to apply your values.`);
        try {
          await save(latest.task.version);
        } catch (retryFailure) {
          if (retryFailure instanceof ApiError && retryFailure.status === 409)
            throw new Error('The issue changed again. Save again to retry with your current draft.');
          throw retryFailure;
        }
      }
      if (sequence !== detailSequence) return;
      editing = false;
      closeRevisionHistory();
      await refreshTask();
    });
  }
  function closeRevisionHistory() {
    revisionHistory = null;
    revisionPreview = null;
  }
  async function loadRevisions(page: number) {
    if (!task) return;
    const identifier = task.identifier;
    await run(async () => {
      const sequence = detailSequence;
      const items = await api<RevisionSummary[]>(`/tasks/${identifier}/revisions?page=${page}`);
      if (sequence !== detailSequence) return;
      const existing = page ? revisionHistory?.items ?? [] : [];
      const seen = new Set(existing.map(item => item.revision));
      revisionHistory = {
        items: [...existing, ...items.filter(item => !seen.has(item.revision))],
        nextPage: items.length === 20 ? page + 1 : null,
      };
    });
  }
  async function showRevision(revision: number) {
    if (!task) return;
    if (revision === task.revision) {
      revisionPreview = null;
      return;
    }
    await run(async () => {
      const sequence = detailSequence;
      const result = await api<RevisionPreview>(
        `/tasks/${task!.identifier}/revisions/${revision}`);
      if (sequence === detailSequence) revisionPreview = result;
    });
  }
  async function taskAction(action: string, body: Entry) {
    await run(async () => {
      const identifier = task!.identifier;
      const sequence = detailSequence;
      try {
        await api(`/tasks/${identifier}/${action}`, 'POST', {
          version: task!.version,
          ...body,
        });
        if (sequence !== detailSequence) return;
        await refreshTask();
      } catch (failure) {
        if (sequence !== detailSequence) return;
        const latest = await api<Entry>(`/tasks/${identifier}`);
        if (sequence !== detailSequence) return;
        detail = latest;
        throw failure;
      }
    });
  }
  async function moveTask(item: Task, status: string) {
    if (status === 'DONE' && !canMarkDone(item)) return;
    await run(async () => {
      await api(`/tasks/${item.identifier}/status`, 'POST', { version: item.version, status });
      await loadTasks();
      if (task?.identifier === item.identifier) await refreshTask();
    });
  }
  async function reviewRow(item: Task, decision: string) {
    await run(async () => {
      try {
        await api(`/tasks/${item.identifier}/approval`, 'POST', {
          version: item.version, decision, comment: rowFeedback,
        });
      } catch (failure) {
        await loadTasks();
        throw failure;
      }
      rowReview = null;
      rowFeedback = '';
      await Promise.all([loadTasks(), loadNotifications()]);
      if (task?.identifier === item.identifier) await refreshTask();
      notify(decision === 'APPROVED' ? 'Proposal approved' : decision === 'REJECTED' ? 'Proposal rejected' : 'Changes requested');
    });
  }
  async function followRow(item: Task) {
    await run(async () => {
      await api(`/tasks/${item.identifier}/subscription`, 'POST', { subscribed: !item.subscribed });
      await loadTasks();
      if (task?.identifier === item.identifier) detail = await api(`/tasks/${item.identifier}`);
      notify(item.subscribed ? 'Issue notifications off' : 'Issue notifications on');
    });
  }
  async function startRowReview(item: Task, decision: string) {
    rowReview = { identifier: item.identifier, decision };
    rowFeedback = '';
    await tick();
    document.getElementById(`feedback-${item.id}`)?.focus();
  }
  function openCreate() {
    createProject = project || String(projects[0]?.id ?? '');
    newTask = {
      title: '',
      description: '',
      type: 'FEATURE',
      priority: 'MEDIUM',
      effort: 'NONE',
      category: '',
      labels: '',
    };
    createOpen = true;
  }
  async function create(event: SubmitEvent) {
    event.preventDefault();
    await run(async () => {
      const created = await api<Task>('/tasks', 'POST', {
        project: Number(createProject),
        task: input({ ...newTask, description: descriptionImages.withoutPending(newTask.description) }),
      });
      createOpen = false;
      await loadTasks();
      await openTask(created.identifier);
      if (descriptionImages.hasPending(newTask.description)) {
        editTask();
        draft.description = newTask.description;
        draft.description = await descriptionImages.upload(draft.description, created.identifier);
        await api(`/tasks/${created.identifier}`, 'PUT', {
          version: task!.version,
          task: input(draft),
        });
        editing = false;
        await refreshTask();
      }
    });
  }
  async function sendComment(event: SubmitEvent) {
    event.preventDefault();
    await run(async () => {
      await api(`/tasks/${task!.identifier}/comments`, 'POST', { body: comment });
      comment = '';
      commentPage = 0;
      await refreshTask();
    });
  }
  async function upload(event: Event) {
    const file = (event.target as HTMLInputElement).files?.[0];
    if (!file) return;
    await run(async () => {
      const body = new FormData();
      body.append('file', file);
      await api(`/tasks/${task!.identifier}/attachments`, 'POST', body);
      await refreshTask();
    });
    (event.target as HTMLInputElement).value = '';
  }
  async function addLink(event: SubmitEvent) {
    event.preventDefault();
    await run(async () => {
      await api(`/tasks/${task!.identifier}/links`, 'POST', { kind: linkKind, url: linkUrl });
      linkUrl = '';
      await refreshTask();
    });
  }
  function toggleSelect(id: string) {
    const next = new Set(selected);
    if (next.has(id)) next.delete(id);
    else next.add(id);
    selected = next;
  }
  async function archiveRow(item: Task) {
    await run(async () => {
      await api(`/tasks/${item.identifier}/archive`, 'POST', {
        version: item.version, archived: !item.archived,
      });
      selected = new Set([...selected].filter((id) => id !== item.identifier));
      await loadTasks();
      notify(item.archived ? 'Issue restored' : 'Issue archived');
    });
  }
  async function bulkArchive() {
    await run(async () => {
      for (const item of tasks.filter((t) => selected.has(t.identifier)))
        await api(`/tasks/${item.identifier}/archive`, 'POST', {
          version: item.version,
          archived: !showArchived,
        });
      await loadTasks();
    });
  }
  async function loadSettings() {
    await withLoading('settings', async () => {
      const endpoint = mcpUrl ? Promise.resolve() : loadMcpUrl();
      if (!owner) {
        [tokens] = await Promise.all([api<Entry[]>('/tokens'), endpoint]);
        return;
      }
      [allUsers, tokens, audit] = await Promise.all([
        api<Person[]>('/users'),
        api<Entry[]>('/tokens'),
        api<Entry[]>(`/audit?page=${auditPage}`),
        endpoint,
      ]);
    });
  }
  async function loadMcpUrl() {
    const response = await fetch('/.well-known/oauth-protected-resource/mcp').catch(() => null);
    if (!response?.ok) return;
    const metadata = await response.json().catch(() => null);
    if (typeof metadata?.resource === 'string') mcpUrl = metadata.resource;
  }
  async function createUser(event: SubmitEvent) {
    event.preventDefault();
    await run(async () => {
      await api('/users', 'POST', { ...userForm, account: userForm.account ? Number(userForm.account) : null });
      userForm = { username: '', displayName: '', kind: 'DEVELOPER', password: '', account: '' };
      await loadSettings();
      notify('Participant created');
    });
  }
  function selectedMcpProjects(): number[] {
    return mcpProjects ?? (project ? [Number(project)] : projects[0] ? [projects[0].id] : []);
  }
  async function updateMcpProjects(id: number, selected: number[]) {
    await run(async () => {
      await api(`/mcp-connections/${id}/projects`, 'PUT', { projects: selected });
      await loadSettings();
    });
  }
  async function connectMcp(account: number, name: string) {
    await run(async () => {
      const result = await api<Entry>('/mcp-connections', 'POST', { account, projects: selectedMcpProjects() });
      freshToken = result.token;
      mcpAccountName = name;
      await loadSettings();
    });
  }
  function projectKeyFromName(name: string) {
    const words = name.normalize('NFKD').replace(/\p{Mark}/gu, '').toUpperCase().match(/[A-Z0-9]+/g) ?? [];
    const compact = words.join('');
    if (!compact) return 'PR';
    const initials = words.map(word => word[0]).join('');
    let key = compact.length > 10 && initials.length >= 2 ? initials : compact;
    if (!/^[A-Z]/.test(key)) key = 'P' + key;
    return key.padEnd(2, '1').slice(0, 10);
  }
  function projectEditor(item?: Project) {
    projectEditId = item?.id ?? null;
    projectKeyEdited = false;
    projectForm = item
      ? {
          key: item.key,
          name: item.name,
          description: item.description,
          repository: item.repository,
        }
      : { key: '', name: '', description: '', repository: '' };
    projectFormOpen = true;
  }
  async function saveProject(event: SubmitEvent) {
    event.preventDefault();
    await run(async () => {
      await api(
        projectEditId ? `/projects/${projectEditId}` : '/projects',
        projectEditId ? 'PUT' : 'POST',
        projectForm,
      );
      projects = await api('/projects');
      projectFormOpen = false;
      await loadPeople();
    });
  }
  async function importFile(event: Event) {
    const file = (event.target as HTMLInputElement).files?.[0];
    if (file) {
      importSource = file.name;
      importMarkdown = await file.text();
      importPreview = null;
    }
  }
  async function previewImport(event: SubmitEvent) {
    event.preventDefault();
    await run(async () => {
      importPreview = await api(`/projects/${importProject}/import/preview`, 'POST', {
        source: importSource,
        markdown: importMarkdown,
      });
    });
  }
  async function applyImport() {
    await run(async () => {
      const data = await api<Entry>(`/projects/${importProject}/import`, 'POST', {
        source: importSource,
        markdown: importMarkdown,
      });
      importOpen = false;
      importPreview = null;
      await loadTasks();
      notify(`Imported ${data.created.length} tasks · skipped ${data.skipped} duplicates`);
    });
  }
  function trapFocus(node: HTMLElement) {
    const previous = document.activeElement as HTMLElement | null;
    const focusable = () =>
      Array.from(
        node.querySelectorAll<HTMLElement>(
          'button:not(:disabled),input:not(:disabled),select:not(:disabled),textarea:not(:disabled),[contenteditable="true"],a[href]',
        ),
      );
    queueMicrotask(() => focusable()[0]?.focus());
    function trap(event: KeyboardEvent) {
      if (event.key !== 'Tab') return;
      const elements = focusable();
      const first = elements[0],
        last = elements.at(-1);
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault();
        last?.focus();
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault();
        first?.focus();
      }
    }
    node.addEventListener('keydown', trap);
    return {
      destroy() {
        node.removeEventListener('keydown', trap);
        previous?.focus();
      },
    };
  }
  function keyboard(event: KeyboardEvent) {
    if (event.defaultPrevented || event.isComposing || event.altKey || event.ctrlKey || event.metaKey) return;
    if (event.key === 'Escape') {
      if (createOpen) {
        if (!busy) createOpen = false;
        return;
      }
      if (rowReview) { rowReview = null; return; }
      shortcuts = false;
      projectFormOpen = false;
      importOpen = false;
      closeTask();
      return;
    }
    if (!(event.target instanceof Element) || event.target.closest('input,textarea,select,[contenteditable]')) return;
    if (createOpen || projectFormOpen || importOpen || shortcuts) return;
    if (event.key === '/') {
      event.preventDefault();
      void focusSearch();
    }
    if (event.key === 'c' && me) openCreate();
    if (event.key === '?') shortcuts = true;
    if (!isIssueList || !tasks.length || pending.tasks ||
      busy || editing || rowReview || comment || feedback || linkUrl) return;
    const next = event.key === 'j' || event.key === 'ArrowDown';
    const previous = event.key === 'k' || event.key === 'ArrowUp';
    if (next || previous) {
      if (detail || pending.detail) return;
      event.preventDefault();
      const rowButton = event.target.closest('.row-open');
      const focusedRow = rowButton?.closest('.issue-row');
      const index = focusedRow ? Number(focusedRow.id.slice('row-'.length)) : focusIndex;
      const adjacent = index < 0 ? (next ? 0 : tasks.length - 1) : index + (next ? 1 : -1);
      const item = tasks[adjacent];
      if (!item) return;
      focusIndex = adjacent;
      const row = document.getElementById(`row-${adjacent}`);
      row?.scrollIntoView({ block: 'nearest' });
      if (rowButton) row?.querySelector<HTMLButtonElement>('.row-open')?.focus({ preventScroll: true });
      return;
    }
    if (event.key === 'Enter' && !event.target.closest('button,a') && tasks[focusIndex] && !detail)
      void openTask(tasks[focusIndex].identifier);
  }
  onMount(() => {
    invitationToken = new URLSearchParams(location.hash.slice(1)).get('invite') ?? '';
    let alive = true;
    initialize()
      .catch((failure) => {
        if (me) error = (failure as Error).message;
      })
      .finally(() => {
        if (alive) loading = false;
      });
    const poll = setInterval(() => {
      if (me && !document.hidden) void loadNotifications().catch(() => {});
    }, 60000);
    return () => {
      alive = false;
      routeSequence++;
      detailSequence++;
      loadSequence++;
      clearInterval(poll);
      clearTimeout(searchTimer);
    };
  });
</script>

{#snippet issues()}
        <div class:issue-list-layout={view !== 'Board'}>
        <div class="filters">
          <div class="search-field">
            <svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><circle cx="11" cy="11" r="7" /><path d="m16 16 4 4" /></svg><input
              bind:this={searchInput}
              bind:value={query}
              oninput={search}
              placeholder="Search issues…"
              aria-label="Search issues"
            /><kbd>/</kbd>
          </div>
          <select
            aria-label="Status filter"
            bind:value={statusFilter}
            onchange={() => {
              page = 0;
              void run(loadTasks);
            }}
            ><option value="">All statuses</option>{#each statuses as s}<option value={s}
                >{label(s)}</option
              >{/each}</select
          >
          <select
            aria-label="Priority filter"
            bind:value={priorityFilter}
            onchange={() => {
              page = 0;
              void run(loadTasks);
            }}
            ><option value="">All priorities</option>{#each priorities as p}<option>{p}</option
              >{/each}</select
          >
          <select aria-label="Sort" bind:value={sort} onchange={() => run(loadTasks)}
            ><option value="updated">Updated</option><option value="created">Newest</option><option
              value="priority">Priority</option
            ><option value="title">Title</option></select
          >
          <label class="check-filter"
            ><input
              type="checkbox"
              bind:checked={subscribed}
              onchange={() => {
                page = 0;
                void run(loadTasks);
              }}
            />Notifications</label
          ><label class="check-filter"
            ><input
              type="checkbox"
              bind:checked={showArchived}
              onchange={() => {
                page = 0;
                void run(loadTasks);
              }}
            />Archived</label
          >
        </div>
        {#snippet archiveIcon(archived: boolean)}
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" aria-hidden="true"><path d="M4 9v11h16V9M3 4h18v5H3z"/>{#if archived}<path d="m9 14 3-3 3 3m-3-3v6"/>{:else}<path d="M9 13h6"/>{/if}</svg>
        {/snippet}
        {#if owner && view !== 'Board'}
          <div class="bulk-bar">
            <button disabled={busy || pending.tasks > 0 || !selected.size} onclick={bulkArchive}>
              {@render archiveIcon(showArchived)} {showArchived ? 'Restore' : 'Archive'} selected
            </button>
            <button disabled={pending.tasks > 0 || !selected.size} onclick={() => (selected = new Set())}>
              <Icon name="close" /> Clear
            </button>
            <span>{selected.size} selected</span>
          </div>
        {/if}
        {#if pending.tasks}
          <LoadingIndicator label="Loading issues…" />
        {:else}
        {#if view === 'Board'}
          <div class="board">
            {#each statuses as status}<section
                class="board-column"
                ondragover={(e) => e.preventDefault()}
                ondrop={(e) => {
                  e.preventDefault();
                  const id = e.dataTransfer?.getData('text/plain');
                  const item = tasks.find((t) => t.identifier === id);
                  if (item && item.status !== status) void moveTask(item, status);
                }}
                aria-label={label(status)}
              >
                <h2>
                  <span class="status-dot" style:background={colors[status]}></span>{label(
                    status,
                  )}<span>{tasks.filter((t) => t.status === status).length}</span>
                </h2>
                {#each tasks.filter((t) => t.status === status) as item}<button
                    class="board-card"
                    draggable={!busy}
                    ondragstart={(e) => e.dataTransfer?.setData('text/plain', item.identifier)}
                    onclick={() => openTask(item.identifier)}
                    ><div class="card-meta">
                      <span>{item.identifier}</span><span
                        class="priority"
                        data-priority={item.priority}
                        title={`Priority: ${label(item.priority)}`}
                        aria-label={`Priority: ${label(item.priority)}`}></span
                      >
                    </div>
                    <strong>{item.title}</strong>
                    <div class="card-footer">
                      {#if item.approval === 'REJECTED'}<span class="rejected-tag"><Icon name="dot" /> Rejected</span>{:else if item.approval === 'PENDING'}<span class="approval-tag"><Icon name="diamond" /> Pending</span
                        >{:else}<span class="muted">{label(item.type)}</span>{/if}<span
                        class="avatar tiny"
                        title={name(item.assigneeId)}
                        >{item.assigneeId ? name(item.assigneeId).slice(0, 2) : '–'}</span
                      >
                    </div></button
                  >{/each}
              </section>{/each}
          </div>
        {:else if tasks.length}
          <div class="issue-table compact-issues">
            <div class="table-head">
              <span></span><span>Pri</span><span>Issue</span><span>Title</span>
              <span>Approval</span><span>Status</span><span>Author</span><span>Assignee</span>
              <span>{view === 'Approvals' ? 'Submitted' : 'Updated'}</span><span>Actions</span>
            </div>
            {#each tasks as item, i (item.identifier)}
              <div class="issue-row" class:done={item.status === 'DONE'} class:focused={focusIndex === i} class:selected={selected.has(item.identifier)} id={`row-${i}`}>
                <div class="select-cell"><input type="checkbox" aria-label={`Select ${item.identifier}`} checked={selected.has(item.identifier)} onchange={() => toggleSelect(item.identifier)} /></div>
                <button class="row-open" onclick={() => openTask(item.identifier)} aria-current={task?.identifier === item.identifier ? 'true' : undefined} aria-label={`Open ${item.identifier}: ${item.title}, priority ${label(item.priority)}`}>
                  <span class="priority" data-priority={item.priority} title={`Priority: ${label(item.priority)}`}></span>
                  <span class="issue-id">{item.identifier}</span>
                  <span class="issue-title" title={item.title}><strong>{item.title}</strong>
                    {#each labels(item.labels).slice(0, 1) as tag}<span class="tag">{tag}</span>{/each}
                  </span>
                  <span class="approval-cell"><span class="approval-tag" data-approval={item.approval}>{#if item.approval === 'PENDING'}<span aria-hidden="true"><Icon name="diamond" /></span>{' '}{:else if item.approval === 'REJECTED'}<span aria-hidden="true"><Icon name="dot" /></span>{' '}{/if}{label(item.approval)}</span></span>
                  <span class="status-cell"><span class="status-dot" style:background={colors[item.status]}></span><span>{label(item.status)}</span></span>
                  <span class="person-cell creator-cell" title={`Author: ${name(item.creatorId)}`}><span class="avatar tiny">{name(item.creatorId).slice(0, 2)}</span><span>{name(item.creatorId)}</span></span>
                  <span class="row-date">{date(view === 'Approvals' ? item.createdAt : item.updatedAt)}</span>
                </button>
                <div class="person-cell row-assignee">
                  <select aria-label={`Assign ${item.identifier}`} title={`Assignee: ${name(item.assigneeId)}`}
                    disabled={busy || !canAssignRow(item)} value={item.assigneeId == null ? '' : String(item.assigneeId)}
                    onchange={(event) => assignRow(item, event.currentTarget.value)}>
                    <option value="">Unassigned</option>
                    {#each assignablePeople(item.projectId).filter((p) => managesProject(item.projectId) || p.id === me?.id || p.id === item.assigneeId) as person}
                      <option value={String(person.id)}>{person.display_name}{person.kind === 'AGENT' ? ' · Agent' : ''}</option>
                    {/each}
                  </select>
                </div>
                <div class="row-actions">
                  {#if canMarkDone(item) && item.status !== 'DONE'}
                    <button class="quick-done" disabled={busy} aria-label={`Mark ${item.identifier} done`} onclick={() => moveTask(item, 'DONE')}><Icon name="check" /> Done</button>
                  {/if}
                  {#if managesProject(item.projectId)}
                    <button disabled={busy} title={item.archived ? 'Restore issue' : 'Archive issue'} aria-label={`${item.archived ? 'Restore' : 'Archive'} ${item.identifier}`} onclick={() => archiveRow(item)}>
                      {@render archiveIcon(item.archived)}
                    </button>
                  {/if}

                  {#if item.approval === 'PENDING' && managesProject(item.projectId) && !item.archived}
                    <button class="quick-approve" disabled={busy} title={`Approve ${item.identifier}`} aria-label={`Approve ${item.identifier}`} onclick={() => { rowFeedback = ''; void reviewRow(item, 'APPROVED'); }}><Icon name="check" /> <span>Approve</span></button>
                    <button disabled={busy} title={`Request changes to ${item.identifier}`} aria-label={`Request changes to ${item.identifier}`} onclick={() => startRowReview(item, 'CHANGES_REQUESTED')}><Icon name="refresh" /></button>
                    <button class="danger-text" disabled={busy} title={`Reject ${item.identifier}`} aria-label={`Reject ${item.identifier}`} onclick={() => startRowReview(item, 'REJECTED')}><Icon name="close" /></button>
                  {/if}
                  <button class:following={item.subscribed} disabled={busy} aria-pressed={item.subscribed} title={item.subscribed ? 'Stop notifications for this issue' : 'Get progress and completion notifications'} aria-label={`${item.subscribed ? 'Stop notifications for' : 'Notify me about'} ${item.identifier}`} onclick={() => followRow(item)}><Icon name={item.subscribed ? "bellOn" : "bell"} /></button>
                </div>
              </div>
              {#if rowReview?.identifier === item.identifier}
                <form class="row-review" onsubmit={(event) => { event.preventDefault(); void reviewRow(item, rowReview!.decision); }}>
                  <label for={`feedback-${item.id}`}>{rowReview.decision === 'REJECTED' ? 'Reject proposal' : 'Request changes'} · {item.identifier}</label>
                  <input id={`feedback-${item.id}`} bind:value={rowFeedback} maxlength="10000" placeholder="Feedback for the author (optional)" disabled={busy} />
                  <button type="button" disabled={busy} onclick={() => (rowReview = null)}>Cancel</button>
                  <button class="primary" disabled={busy}>{rowReview.decision === 'REJECTED' ? 'Reject' : 'Request changes'}</button>
                </form>
              {/if}
            {/each}
          </div>
        {/if}
        {#if !tasks.length}<div class="empty">
            <div class="empty-symbol"><Icon name={view === "Approvals" ? "diamond" : "list"} /></div>
            <h2>{view === 'Approvals' ? 'No proposals waiting' : 'No issues here yet'}</h2>
            <p>
              {query || statusFilter || priorityFilter
                ? 'Try adjusting your search or filters.'
                : view === 'Approvals'
                  ? 'New proposals will appear here for review.'
                  : 'Create an issue to give your team a clear next step.'}
            </p>
            {#if view !== 'Approvals' && issueProjects.length}<button onclick={openCreate}
                ><Icon name="plus" /> Create issue</button
              >{/if}
          </div>{/if}
        <footer class="list-footer">
          <span
            >{total
              ? `${page * 50 + 1}–${Math.min((page + 1) * 50, total)} of ${total} issues`
              : '0 issues'}{view === 'Board' ? ' · Board shows this page only' : ''}</span
          >
          <div>
            <button
              disabled={page === 0 || busy}
              onclick={() => {
                page--;
                void run(loadTasks);
              }}><Icon name="left" /> Previous</button
            ><button
              disabled={(page + 1) * 50 >= total || busy}
              onclick={() => {
                page++;
                void run(loadTasks);
              }}>Next <Icon name="right" /></button
            >
          </div>
          <span class="key-hint"><kbd>J</kbd><kbd>K</kbd> navigate <kbd>↵</kbd> open</span>
        </footer>
        {/if}
        </div>
{/snippet}

{#snippet inbox()}
{#if pending.notifications}<LoadingIndicator label="Loading notifications…" />{:else}
        <div class="inbox-list">
        <div class="section-toolbar inbox-toolbar">
          <span>{unread} unread notifications</span><button
            disabled={!unread || busy}
            onclick={() =>
              run(async () => {
                await api('/notifications/read-all', 'POST');
                await loadNotifications();
              })}>Mark all as read</button
          >
        </div>
        {#if notifications.length}
        <div class="notifications compact-inbox">
          <div class="inbox-head" aria-hidden="true"><span></span><span>Issue</span><span>Title</span><span>Update</span><span>Date</span></div>
          {#each notifications as n}<button
              class="notification"
              class:unread={n.unread}
              aria-label={`${n.message}: ${n.title}`}
              onclick={() =>
                run(async () => {
                  await api(`/notifications/${n.id}/read`, 'POST');
                  await loadNotifications();
                  await openTask(n.identifier);
                })}
              ><span class="notification-dot"></span>
              <span class="inbox-identifier">{n.identifier}</span>
              <strong class="inbox-title">{n.title}</strong>
              <span class="inbox-event">{n.message.replace(n.identifier + ' · ', '')}</span>
              <time>{date(n.created_at)}</time></button
            >{/each}
        </div>
        {/if}
        {#if !notifications.length}<div class="empty">
            <div class="empty-symbol"><Icon name="inbox" /></div>
            <h2>You're all caught up</h2>
            <p>Turn on issue notifications to receive updates here.</p>
          </div>{/if}
        <div class="pagination inbox-pagination">
          <button
            disabled={!notificationPage}
            onclick={() => {
              notificationPage--;
              void run(loadNotifications);
            }}><Icon name="left" /> Previous</button
          ><span>{notificationTotal} notifications</span><button
            disabled={(notificationPage + 1) * 40 >= notificationTotal}
            onclick={() => {
              notificationPage++;
              void run(loadNotifications);
            }}>Next <Icon name="right" /></button
          >
        </div>
        </div>
{/if}
{/snippet}

{#snippet projectsPage()}
        <div class="section-toolbar">
          <span>{projects.length} projects</span>{#if owner}<div>
              <button
                onclick={() => {
                  importProject = project || String(projects[0]?.id ?? '');
                  importPreview = null;
                  importOpen = true;
                }}
                disabled={!projects.length}>Import TODO.md</button
              ><button class="primary" onclick={() => projectEditor()}><Icon name="plus" /> New project</button>
            </div>{/if}
        </div>
        <div class="project-list">
          {#each projects as p}<article>
              <span class="project-icon">{p.key.slice(0, 1)}</span>
              <div class="grow">
                <h2>
                  <a class="text-button" href={href('All Issues', String(p.id))}>{p.name}</a
                  ><span class="tag">{p.key}</span>
                </h2>
                <p>{p.description || 'No project description yet.'}</p>
                {#if p.repository}<a href={p.repository} target="_blank" rel="noreferrer"
                    >{p.repository.replace('https://github.com/', '')} <Icon name="external" /></a
                  >{/if}
              </div>
              {#if owner}<a class="project-settings-link" href={href('Project settings', String(p.id))}>Project settings</a
                >{/if}
            </article>{/each}
        </div>
        {#if !projects.length}<div class="empty">
            <div class="empty-symbol"><Icon name="grid" /></div>
            <h2>A home for your team's work</h2>
            <p>
              {owner
                ? 'Create your first project, then add people and proposals.'
                : 'Ask the owner for project access.'}
            </p>
            {#if owner}<button class="primary" onclick={() => projectEditor()}
                >Create project</button
              >{/if}
          </div>{/if}
{/snippet}

{#snippet projectSettings()}
{#if currentProject && owner}
        {#key currentProject.id}<ProjectSettings
            project={currentProject}
            onUpdated={projectSettingsUpdated}
          />{/key}
{/if}
{/snippet}

{#snippet settings()}
{#if pending.settings}<LoadingIndicator label="Loading settings…" />{:else}
        <div class="settings-tabs">
          {#each owner ? ['Account', 'People', 'MCP connections', 'Audit log'] : ['Account', 'MCP connections'] as section}<a href={href('Settings', project, section)}
              class:active={settingsTab === section}
              aria-current={settingsTab === section ? 'page' : undefined}>{section}</a
            >{/each}
        </div>
        <div class="settings-content">
          {#if freshToken}
            <div class="token-reveal mcp-result">
              <strong>MCP · {mcpAccountName}</strong>
              <p class="muted">Copy this token now. It is shown only once.</p>
              <label>Server URL<input readonly value={mcpUrl || location.origin + '/mcp'} /></label>
              <label>Bearer token<textarea readonly value={freshToken} aria-label="MCP bearer token"></textarea></label>
              <div><button onclick={() => run(async () => { await navigator.clipboard.writeText(freshToken); notify('Token copied'); })}>Copy token</button><button class="text-button" onclick={() => freshToken = ''}>Done</button></div>
            </div>
          {/if}
          {#snippet projectTags(ids: number[], change: (ids: number[]) => void, locked = false)}
            <div class="mcp-project-tags" aria-label="Allowed projects">
              {#each ids as id}
                <span class="mcp-project-tag">{projects.find(p => p.id === id)?.name ?? 'Project ' + id}
                  <button class="tag-remove" aria-label={'Remove project ' + (projects.find(p => p.id === id)?.name ?? id)} disabled={busy || locked} onclick={() => change(ids.filter(value => value !== id))}><Icon name="close" /></button>
                </span>
              {/each}
              {#if !locked && projects.some(p => !ids.includes(p.id))}
                <details class="project-add"><summary aria-label="Add project"><Icon name="plus" /></summary>
                  <div class="project-add-menu">{#each projects.filter(p => !ids.includes(p.id)) as p}<button disabled={busy} onclick={() => change([...ids, p.id])}><Icon name="plus" /> {p.name}</button>{/each}</div>
                </details>
              {/if}
              {#if !ids.length}<span class="muted">No project access</span>{/if}
            </div>
          {/snippet}
          {#snippet mcpProjectPicker()}
            {@render projectTags(selectedMcpProjects(), ids => mcpProjects = ids)}
          {/snippet}
          {#if settingsTab === 'Account'}<section>
              <h2>Appearance</h2>
              <p class="muted">Choose how Forge looks on this device.</p>
              <div class="theme-options">
                <button class:active={theme === 'system'} aria-pressed={theme === 'system'} onclick={() => setTheme('system')}>System</button>
                <button class:active={theme === 'dark'} aria-pressed={theme === 'dark'} onclick={() => setTheme('dark')}
                  ><Icon name="moon" /> Dark</button
                ><button class:active={theme === 'light'} aria-pressed={theme === 'light'} onclick={() => setTheme('light')}
                  ><Icon name="sun" /> Light</button
                >
              </div>
            </section>
            <section>
              <h2>Change password</h2>
              <form
                class="settings-form"
                onsubmit={(e) => {
                  e.preventDefault();
                  void run(async () => {
                    await api('/password', 'POST', passwordForm);
                    passwordForm = { current: '', replacement: '' };
                    notify('Password updated');
                  });
                }}
              >
                <label
                  >Current password<input
                    type="password"
                    bind:value={passwordForm.current}
                    required
                    autocomplete="current-password"
                  /></label
                ><label
                  >New password<input
                    type="password"
                    bind:value={passwordForm.replacement}
                    required
                    minlength="12"
                    maxlength="72"
                    autocomplete="new-password"
                  /></label
                ><button disabled={busy}>Update password</button>
              </form>
            </section>
          {:else if settingsTab === 'People'}<section>
              <div class="mcp-toolbar"><h2>People</h2>{@render mcpProjectPicker()}</div>
              <div class="member-list">
                {#each allUsers.filter(u => u.kind !== 'AGENT') as user}<div>
                    <span class="avatar">{user.display_name.slice(0, 2)}</span><strong
                      >{user.display_name}</strong
                    ><span class="muted">@{user.username}</span><span class="tag"
                      >{label(user.kind)}</span
                    ><button class="connect-mcp" disabled={busy || !user.enabled || !selectedMcpProjects().length} onclick={() => connectMcp(user.id, user.display_name)}>Connect using a token</button><button
                      disabled={busy || user.id === me?.id}
                      onclick={() =>
                        run(async () => {
                          await api(`/users/${user.id}`, 'PUT', { enabled: !user.enabled });
                          await loadSettings();
                        })}>{user.enabled ? 'Disable' : 'Enable'}</button
                    >
                  </div>{/each}
              </div>
            </section>
            <section>
              <details class="add-person"><summary>Add person</summary>
              <form class="settings-form participant-form" onsubmit={createUser}>
                <label
                  >Username<input
                    bind:value={userForm.username}
                    pattern={'[A-Za-z0-9_.-]{1,40}'}
                    required
                  /></label
                ><label
                  >Display name<input
                    bind:value={userForm.displayName}
                    maxlength="100"
                    required
                  /></label
                ><label
                  >Role<select bind:value={userForm.kind}
                    ><option value="DEVELOPER">Developer</option><option value="OWNER"
                      >Owner / Reviewer</option
                    ></select
                  ></label
                >{#if userForm.kind !== 'AGENT'}<label
                    >Initial password<input
                      type="password"
                      bind:value={userForm.password}
                      minlength="12"
                      maxlength="72"
                      required
                      autocomplete="new-password"
                    /></label
                  >{/if}<button disabled={busy}>Create participant</button>
              </form></details>
            </section>
          {:else if settingsTab === 'MCP connections'}<section>
              <div class="mcp-toolbar">
                <h2>MCP connections</h2>
                {@render mcpProjectPicker()}
                <button disabled={busy || !selectedMcpProjects().length} onclick={() => me && connectMcp(me.id, me.username)}>Connect using a token</button>
              </div>
              <button disabled={busy || !mcpUrl} aria-describedby="mcp-login-help" onclick={() => run(async () => {
                await navigator.clipboard.writeText(mcpUrl);
                notify('MCP URL copied');
              })}>Copy MCP URL</button>
              <p class="muted" id="mcp-login-help">Signing in with the MCP URL uses the Forge account in your browser.</p>
              <div class="member-list">
                {#each tokens as token}<div>
                    <strong>{token.account_name ?? token.name}</strong>
                    {@render projectTags((token.projects ?? []).map((p: Entry) => Number(p.id)), ids => updateMcpProjects(Number(token.id), ids), !!token.revoked)}<small>{token.expires_at ? date(token.expires_at) : 'No expiry'}</small><button
                      disabled={token.revoked || busy}
                      onclick={() =>
                        run(async () => {
                          await api(`/tokens/${token.id}`, 'DELETE');
                          await loadSettings();
                        })}>{token.revoked ? 'Revoked' : 'Revoke'}</button
                    >
                  </div>{/each}
              </div>
            </section>
          {:else if settingsTab === 'Audit log'}<section>
              <h2>Audit history</h2>
              <div class="audit-list">
                {#each audit as event}<div>
                    <time>{new Date(event.created_at).toLocaleString()}</time><strong
                      >{event.username}</strong
                    ><span>{event.action}</span><code>{event.target}</code>
                  </div>{/each}
              </div>
              <div class="pagination">
                <button
                  disabled={!auditPage}
                  onclick={() => {
                    auditPage--;
                    void run(loadSettings);
                  }}>Previous</button
                ><span>Page {auditPage + 1}</span><button
                  disabled={audit.length < 50}
                  onclick={() => {
                    auditPage++;
                    void run(loadSettings);
                  }}>Next</button
                >
              </div>
            </section>{/if}
        </div>
{/if}
{/snippet}

<svelte:head>
  <title>{view === 'Settings' ? settingsTab + ' · Settings' : view} · Forge</title>
</svelte:head>

<svelte:window onkeydown={keyboard} />

{#if loading}<div class="startup">
    <div class="brand-mark">f</div>
    <LoadingIndicator label="Opening Forge…" />
  </div>
{:else if !me}
  <main class="login">
    <form onsubmit={login}>
      <div class="brand-mark">f</div>
      <h1>{invitationToken && !inviteSignIn ? 'Join Forge' : 'Welcome to Forge'}</h1>
      <p class="muted">A clear path from proposal to shipped.</p>
      {#if invitationToken && !inviteSignIn}<label
          >Display name<input bind:value={registrationName} maxlength="100" required /></label
        >{/if}
      <label
        >Username<input
          bind:value={username}
          autocomplete="username"
          pattern={'[A-Za-z0-9_.-]{1,40}'}
          required
        /></label
      ><label
        >Password<input
          bind:value={password}
          type="password"
          autocomplete={invitationToken && !inviteSignIn ? 'new-password' : 'current-password'}
          minlength={invitationToken && !inviteSignIn ? 12 : undefined}
          required
        /></label
      >
      {#if invitationToken && !inviteSignIn}<label
          >Confirm password<input
            type="password"
            bind:value={confirmation}
            autocomplete="new-password"
            required
          /></label
        >{/if}
      {#if error}<div class="error">{error}</div>{/if}<button class="primary" disabled={busy}
        >{invitationToken
          ? inviteSignIn
            ? 'Sign in & accept invitation'
            : 'Create account & join'
          : 'Sign in'} <Icon name="right" /></button
      >
      <p class="fine">
        {invitationToken
          ? 'Single-use invitation. Project access is granted when you join.'
          : 'Ask the owner for an invitation to create an account.'}
      </p>
      {#if invitationToken}<button
          type="button"
          onclick={() => {
            inviteSignIn = !inviteSignIn;
            error = '';
            password = '';
            confirmation = '';
          }}
          >{inviteSignIn
            ? 'Create a new account instead'
            : 'Already have an account? Sign in'}</button
        >
        <button
          type="button"
          onclick={() => {
            invitationToken = '';
            inviteSignIn = false;
            replaceState(currentPage.url.pathname + currentPage.url.search, currentPage.state);
            error = '';
          }}>Back to sign in</button
        >{/if}
    </form>
  </main>
{:else if invitationToken}
  <AuthCard>
      <h1>Join a project</h1>
      <p class="muted">
        Accept this invitation as @{me.username}. Your role applies to the invited project only. If
        you already belong to it, your current role is kept.
      </p>
      {#if error}<div class="error" role="alert">{error}</div>{/if}
      <button class="primary" disabled={busy} onclick={acceptInvitation}>Accept invitation</button>
      <button disabled={busy} onclick={logout}>Use a different account</button>
      <button
        disabled={busy}
        onclick={() => {
          invitationToken = '';
          replaceState(currentPage.url.pathname + currentPage.url.search, currentPage.state);
          error = '';
        }}>Back to Forge</button
      >
  </AuthCard>
{:else}
  <div class="app-shell">
    <aside class="sidebar">
      <div class="sidebar-top">
      <div class="sidebar-group">
      <div class="workspace">
        <div class="brand-mark">f</div>
        <strong>Forge</strong>
      </div>
      </div>
      <div class="sidebar-group">
      <div class="sidebar-projects">
      <div class="sidebar-heading">
        projects {#if owner}<button
            class="icon-button"
            aria-label="Create project"
            onclick={() => projectEditor()}><Icon name="plus" /></button
          >{/if}
      </div>
      <a href={projectHref('')} class="sidebar-item project-nav" class:chosen={!project}
        aria-current={!project && isTaskView ? 'page' : undefined}
        ><span class="project-glyph"><Icon name="grid" /></span>All projects</a>
      {#each projects as item}<div class="project-nav-row" class:chosen={project === String(item.id)}>
          <a href={projectHref(String(item.id))} class="sidebar-item project-nav"
            class:chosen={project === String(item.id)}
            aria-current={project === String(item.id) && isTaskView ? 'page' : undefined}
            ><span class="project-glyph">{item.key.slice(0, 1)}</span>{item.name}</a>
          {#if owner}<a href={href('Project settings', String(item.id))}
              class="project-settings-button icon-button"
              class:active={project === String(item.id) && view === 'Project settings'}
              aria-current={project === String(item.id) && view === 'Project settings' ? 'page' : undefined}
              aria-label={`Settings for ${item.name}`} title={`Settings for ${item.name}`}><Icon name="settings" /></a>{/if}
        </div>{/each}
      </div>
      </div>
      <div class="sidebar-group">
      <nav>
        {#each navigation as item}<a
            href={href(item.name)}
            class="sidebar-item"
            aria-current={view === item.name ? 'page' : undefined}
            class:active={view === item.name}
            ><span class="nav-icon"><svg aria-hidden="true" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d={item.icon} /></svg></span
            ><span>{item.name}</span>{#if item.name === 'Inbox' && unread}<span class="counter">{unread}</span
              >{/if}{#if item.name === 'Approvals'}<span class="nav-dot"></span>{/if}</a
          >{/each}
      </nav>
      </div>
      </div>
      <div class="sidebar-bottom">
        <a href={href('Settings')} aria-current={view === 'Settings' ? 'page' : undefined} class:active={view === 'Settings'}
          ><span class="nav-icon"><svg aria-hidden="true" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="3" /><path d="M10 2h4l.6 2.5 1.5.6 2.2-1.3 2.8 2.8-1.3 2.2.6 1.5 2.6.7v4l-2.6.6-.6 1.5 1.3 2.2-2.8 2.8-2.2-1.3-1.5.6L14 23h-4l-.6-2.6-1.5-.6-2.2 1.3-2.8-2.8 1.3-2.2-.6-1.5L1 14v-4l2.6-.6.6-1.5-1.3-2.2 2.8-2.8 2.2 1.3 1.5-.6L10 2Z" /></svg></span><span>Settings</span></a
        ><button onclick={() => (shortcuts = true)}
          ><span class="nav-icon"><svg aria-hidden="true" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><circle cx="12" cy="12" r="9" /><path d="M9.5 9a2.5 2.5 0 1 1 4 2c-1 .7-1.5 1.2-1.5 2.5 M12 17h.01" /></svg></span><span>Keyboard shortcuts</span><kbd>?</kbd></button
        >
        <div class="profile">
          <span class="avatar">{me.username.slice(0, 2).toUpperCase()}</span>
          <div><strong>{me.username}</strong><small>{label(me.kind)}</small></div>
          <button class="icon-button" aria-label="Sign out" onclick={logout}><Icon name="logout" /></button>
        </div>
      </div>
    </aside>
    <main class="main">
      <header class="topbar">
        <div class="breadcrumb">
          <strong>{currentProject?.name ?? 'All projects'}</strong><span
            >/</span
          >{view}
        </div>
        <button class="primary small" onclick={openCreate} disabled={!issueProjects.length}
          ><Icon name="plus" /> New issue <kbd>C</kbd></button
        >
      </header>
      {#if error}<div role="alert" class="error global-error">
          <span>{error}</span><button
            class="icon-button"
            aria-label="Dismiss error"
            onclick={() => (error = '')}><Icon name="close" /></button
          >
        </div>{/if}
      <div class="view-heading">
        <div>
          <h1>
            {view}<span class="heading-count"
              >{!pending.page && !pending.tasks && loadedPage === currentPage.url.pathname + currentPage.url.search && isTaskView ? total : ''}</span
            >
          </h1>
          {#if view !== 'Assigned to me' && view !== 'Created by me'}
            <p>
              {view === 'Approvals'
                ? 'Good work starts with a clear decision. Review proposed changes.'
                : view === 'Inbox'
                  ? 'The updates that need your attention.'
                  : view === 'Projects'
                    ? 'Keep the work connected to its context.'
                    : view === 'Settings'
                      ? 'Your account, people and integrations.'
                      : view === 'Project settings'
                        ? 'Manage this project, its members, invitations and roles.'
                        : 'Everything your team is moving forward.'}
            </p>
          {/if}
        </div>
      </div>
      {#if pending.page || loadedPage !== currentPage.url.pathname + currentPage.url.search}
        <LoadingIndicator label="Loading content…" />
      {:else}
        {@render children()}
      {/if}
    </main>
  </div>

  {#if pending.detail}
    <aside class="detail-panel" aria-label="Loading issue">
      <header class="panel-header"><span>Issue</span></header>
      <LoadingIndicator label="Loading issue…" />
    </aside>
  {:else if task}
    <aside class="detail-panel" aria-label={`Issue ${task.identifier}`}>
      <header class="panel-header">
        <span
          ><span class="muted">{issueProjects.find((p) => p.id === task!.projectId)?.name}</span><span
            class="slash">/</span
          >{task.identifier}</span
        ><button class="icon-button" aria-label="Close issue" onclick={closeTask}><Icon name="close" /></button>
      </header>
      <div class="panel-scroll">
        <div class="detail-actions">
          <span class="tag">{label(task.type)}</span><button
            disabled={busy}
            onclick={() => taskAction('subscription', { subscribed: !detail!.subscribed })}
            ><Icon name={detail!.subscribed ? "bellOn" : "bell"} /> {detail!.subscribed ? "Notifications on" : "Notify me"}</button
          >{#if canManage}<button
              disabled={busy}
              onclick={() => taskAction('archive', { archived: !task!.archived })}
              >{task.archived ? 'Restore' : 'Archive'}</button
            >{/if}{#if canEdit && !task.archived && !editing && !revisionPreview}
              <button disabled={busy} onclick={() => editTask()}>Edit</button>
            {/if}
        </div>
        {#if task.archived}<div class="notice">
            This issue is archived. Its identifier is preserved.
          </div>{/if}
        {#if editing}
          {@render issueForm(draft, false, editSourceRevision)}
        {:else}<h1 class="detail-title">{task.title}</h1>
          <div class="properties">
            <span>Status</span><select
              aria-label="Issue status"
              disabled={busy || task.archived || !canWrite}
              value={task.status}
              onchange={(e) => taskAction('status', { status: e.currentTarget.value })}
              ><option value={task.status}>{label(task.status)}</option
              >{#each statuses.filter((s) => s !== task!.status && (s !== 'DONE' || canMarkDone(task!))) as s}<option value={s}>{label(s)}</option
                >{/each}</select
            ><span>Priority</span><strong class="priority-text" data-priority={task.priority}
              >{label(task.priority)}</strong
            ><span>Estimated effort</span><span>{task.effort ? label(task.effort) : 'Not estimated'}</span
            ><span>Assignee</span><select
              aria-label="Issue assignee"
              disabled={busy || task.archived || !canManage}
              value={task.assigneeId == null ? '' : String(task.assigneeId)}
              onchange={(e) =>
                taskAction('assign', {
                  assignee: e.currentTarget.value ? Number(e.currentTarget.value) : null,
                })}
              ><option value="">Unassigned</option
              >{#each people.filter((p) => p.kind === 'OWNER' || ['WRITE', 'MANAGE'].includes(p.permission ?? '')) as p}<option
                  value={String(p.id)}>{p.display_name}{p.kind === 'AGENT' ? ' · Agent' : ''}</option
                >{/each}</select
            >{#if !task.assigneeId && task.approval === 'APPROVED' && canWrite}<span></span><button
                disabled={busy}
                onclick={() => taskAction('assign', { assignee: me!.id })}>Assign to me</button
              >{/if}<span>Approval</span><strong class="approval-state" data-state={task.approval}
              ><Icon name="diamond" /> {label(task.approval)} <small>rev {task.revision}</small></strong
            ><span>Category</span><span>{task.category || '—'}</span><span>Labels</span>
            <div>
              {#each labels(task.labels) as tag}<span class="tag">{tag}</span>{:else}—{/each}
            </div>
            <span>Created by</span><span>{name(task.creatorId)} · {date(task.createdAt)}</span>
          </div>
          <div class="description">
            {#if previousRevision}
              <div class="revision-toolbar">
                <span class="fine">Requirements · revision {task.revision}</span>
                <div class="revision-actions">
                  <button disabled={busy} aria-expanded={revisionHistory !== null} onclick={() => {
                    if (revisionHistory) revisionHistory = null;
                    else void loadRevisions(0);
                  }}>{revisionHistory ? 'Hide revision history' : 'Browse revisions'}</button>
                </div>
              </div>
              {#if revisionHistory}
                <ul class="revision-list" aria-label="Saved revisions">
                  {#each revisionHistory.items as revision (revision.revision)}
                    <li>
                      <button disabled={busy}
                        aria-pressed={(revisionPreview?.revision ?? task.revision) === revision.revision}
                        onclick={() => showRevision(revision.revision)}>
                        <span>Revision {revision.revision}{revision.revision === task.revision ? ' · Current' : ''}</span>
                        <strong>{revision.title}</strong>
                        <small>{revision.author} · {date(revision.created_at)}</small>
                      </button>
                    </li>
                  {/each}
                </ul>
                {#if revisionHistory.nextPage !== null}
                  <button class="revision-more" disabled={busy}
                    onclick={() => loadRevisions(revisionHistory!.nextPage!)}>Load older revisions</button>
                {/if}
              {/if}
              {#if revisionPreview}<div class="previous-revision">
                  <div class="revision-toolbar">
                    <h2>Revision {revisionPreview.revision}</h2>
                    <div class="revision-actions">
                      {#if revisionPreview.previous_revision}
                        <button disabled={busy} onclick={() => showRevision(revisionPreview!.previous_revision!)}>Older</button>
                      {/if}
                      {#if revisionPreview.next_revision}
                        <button disabled={busy} onclick={() => showRevision(revisionPreview!.next_revision!)}>Newer</button>
                      {/if}
                      <button disabled={busy} onclick={() => showRevision(task!.revision)}>Show current</button>
                      {#if canEdit && !task.archived}
                        <button disabled={busy} onclick={() => editTask(revisionPreview)}>Edit this revision</button>
                      {/if}
                    </div>
                  </div>
                  <strong>{revisionPreview.title}</strong>
                  <p class="fine">
                    {label(revisionPreview.type)} · {revisionPreview.category || 'No category'}
                  </p>
                  <Markdown content={revisionPreview.description} {openTask} />
                </div>
                <h2 class="current-revision-label">Current revision</h2>{/if}{/if}<Markdown
              content={task.description || '_No description provided._'}
              {openTask}
            />
          </div>
        {/if}
        {#if task.approval === 'PENDING' && canManage && !task.archived}<section class="approval-box">
            <h2>Review proposal <span class="muted">· revision {task.revision}</span></h2>
            <p>Review the scope above before allowing implementation.</p>
            <textarea
              bind:value={feedback}
              placeholder="Feedback for the author (optional)"
              maxlength="10000"
              aria-label="Approval feedback"></textarea>
            <div class="approval-buttons">
              <button
                class="approve"
                disabled={busy}
                onclick={() => taskAction('approval', { decision: 'APPROVED', comment: feedback })}
                ><Icon name="check" /> Approve</button
              ><button
                disabled={busy}
                onclick={() =>
                  taskAction('approval', { decision: 'CHANGES_REQUESTED', comment: feedback })}
                >Request changes</button
              ><button
                class="danger-text"
                disabled={busy}
                onclick={() => taskAction('approval', { decision: 'REJECTED', comment: feedback })}
                >Reject</button
              >
            </div>
          </section>{/if}
        {#if task.approval === 'CHANGES_REQUESTED' && canEdit && !task.archived}<div class="notice">
            Review the feedback below and revise the proposal.<button
              disabled={busy}
              onclick={() => taskAction('resubmit', {})}>Resubmit for approval</button
            >
          </div>{/if}
        {#if task.status === 'IN_REVIEW' && canMarkDone(task)}<section class="approval-box">
            <h2>Implementation review</h2>
            <p>A linked pull request does not complete the task. Accept the work or return it.</p>
            <div class="approval-buttons">
              <button
                class="approve"
                disabled={busy}
                onclick={() => taskAction('status', { status: 'DONE' })}>Accept & mark done</button
              ><button
                disabled={busy}
                onclick={() => taskAction('status', { status: 'IN_PROGRESS' })}
                >Request additional work</button
              >
            </div>
          </section>{/if}
        <section class="attachment-section">
          <div class="section-heading">
            <h2>Attachments <span>{detail!.attachments.length}</span></h2>
            {#if canWrite && !task.archived}<label class="upload-button"
                ><Icon name="plus" /> Add image<input
                  type="file"
                  accept="image/png,image/jpeg,image/gif"
                  onchange={upload}
                  disabled={busy}
                /></label
              >{/if}
          </div>
          {#if detail!.attachments.length}<div class="images">
              {#each detail!.attachments as attachment}<a
                  href={`/api/attachments/${attachment.id}`}
                  target="_blank"
                  rel="noreferrer"
                  ><img src={`/api/attachments/${attachment.id}`} alt={attachment.filename} /><span
                    >{attachment.filename}</span
                  ></a
                >{/each}
            </div>{/if}
        </section>
        <section>
          <div class="section-heading"><h2>Links <span>{detail!.links.length}</span></h2></div>
          {#each detail!.links as link}<div class="linked-resource">
              <span class="tag">{link.kind}</span>{#if link.kind === 'RELATED'}<button
                  class="text-button"
                  onclick={() => openTask(link.url)}>{link.url} <Icon name="right" /></button
                >{:else}<a href={link.url} target="_blank" rel="noreferrer"
                  >{link.url.replace('https://github.com/', '')} <Icon name="external" /></a
                >{/if}
            </div>{/each}{#if canEdit && !task.archived}<form class="link-form" onsubmit={addLink}>
              <select aria-label="Link type" bind:value={linkKind}
                ><option value="PR">Pull request</option><option value="COMMIT">Commit</option
                ><option value="RELATED">Related issue</option></select
              ><input
                aria-label="Link URL or task ID"
                bind:value={linkUrl}
                placeholder={linkKind === 'RELATED' ? 'GAME-42' : 'https://github.com/…'}
                required
                maxlength="500"
              /><button disabled={busy}>Add</button>
            </form>{/if}
        </section>
        {#if detail!.approvals.length}<section class="decision-history">
            <h2>Approval history</h2>
            {#each detail!.approvals as decision}<article>
                <strong class="approval-state" data-state={decision.decision}
                  >{label(decision.decision)}</strong
                ><small
                  >{decision.reviewer} · rev {decision.revision} · {date(
                    decision.created_at,
                  )}</small
                >{#if decision.comment}<Markdown content={decision.comment} {openTask} />{/if}
              </article>{/each}
          </section>{/if}
        <div class="discussion-tabs">
          <button class:active={tab === 'Comments'} onclick={() => (tab = 'Comments')}
            >Comments <span>{commentTotal}</span></button
          ><button class:active={tab === 'Activity'} onclick={() => (tab = 'Activity')}
            >Activity</button
          >
        </div>
        {#if pending.discussion}<LoadingIndicator label={tab === 'Comments' ? 'Loading comments…' : 'Loading activity…'} />
        {:else if tab === 'Comments'}<div class="comments">
            {#each comments as entry}<article>
                <div class="comment-heading">
                  <span class="avatar tiny">{entry.author.slice(0, 2)}</span><strong
                    >{entry.author}</strong
                  ><time>{date(entry.created_at)}</time>
                </div>
                <Markdown content={entry.body} {openTask} />
              </article>{/each}{#if !comments.length}<p class="muted fine">
                Start the conversation. Mention teammates with @username.
              </p>{/if}
          </div>
          {#if commentTotal > 30}<div class="pagination">
              <button
                disabled={!commentPage}
                onclick={() => {
                  commentPage--;
                  void run(loadDiscussion);
                }}>Newer</button
              ><span>Page {commentPage + 1}</span><button
                disabled={(commentPage + 1) * 30 >= commentTotal}
                onclick={() => {
                  commentPage++;
                  void run(loadDiscussion);
                }}>Older</button
              >
            </div>{/if}{#if canWrite && !task.archived}<form
              class="comment-form"
              onsubmit={sendComment}
            >
              <textarea
                bind:value={comment}
                placeholder="Leave a comment…"
                required
                maxlength="20000"
                aria-label="Comment"></textarea><button
                disabled={busy || !comment.trim()}
                class="primary">Post comment</button
              >
            </form>{/if}
        {:else}<div class="activity">
            {#each activity as entry}<div>
                <span class="activity-dot"></span>
                <div>
                  <strong>{entry.author}</strong>
                  {label(entry.event)}
                  <p>{entry.detail}</p>
                </div>
                <time>{date(entry.created_at)}</time>
              </div>{/each}
          </div>
          {#if activityTotal > 30}<div class="pagination">
              <button
                disabled={!activityPage}
                onclick={() => {
                  activityPage--;
                  void run(loadDiscussion);
                }}>Newer</button
              ><span>Page {activityPage + 1}</span><button
                disabled={(activityPage + 1) * 30 >= activityTotal}
                onclick={() => {
                  activityPage++;
                  void run(loadDiscussion);
                }}>Older</button
              >
            </div>{/if}{/if}
      </div>
      <footer class="panel-footer">
        {task.identifier}
        <span>Version {task.version} · Updated {new Date(task.updatedAt).toLocaleString()}</span>
      </footer>
    </aside>
  {/if}
{/if}

{#snippet issueForm(values: typeof draft, creating: boolean, sourceRevision: number | null = null)}
  <form class="edit-form" onsubmit={creating ? create : saveTask}>
    {#if sourceRevision}<h2>Editing revision {sourceRevision}</h2>{/if}
    {#if creating}
      <label>
        Project
        <select bind:value={createProject} required disabled={busy}>
          <option value="">Select project</option>
          {#each issueProjects as item}<option value={String(item.id)}>{item.name}</option>{/each}
        </select>
      </label>
    {/if}
    <label>
      {creating ? 'Issue title' : 'Title'}
      <input class="title-input" bind:value={values.title} required maxlength="240" readonly={busy} />
    </label>
    <div class="properties issue-form-properties">
      <label><span>Type</span><select bind:value={values.type} disabled={busy}>
        {#each types as type}<option value={type}>{label(type)}</option>{/each}
      </select></label>
      {#if !sourceRevision}
        <label><span>Priority</span><select bind:value={values.priority} disabled={busy}>
          {#each priorities as priority}<option value={priority}>{label(priority)}</option>{/each}
        </select></label>
        <label><span>Estimated effort</span><select bind:value={values.effort} disabled={busy}>
          <option value="NONE">Not estimated</option>
          {#each effortLevels as level}<option value={level}>{label(level)}</option>{/each}
        </select></label>
      {/if}
      <label><span>Category</span><input bind:value={values.category} maxlength="120" readonly={busy} /></label>
      {#if !sourceRevision}
        <label><span>Labels</span><input bind:value={values.labels} placeholder="Comma separated" readonly={busy} /></label>
      {/if}
    </div>
    <div class="description-label">
      Description
      <DescriptionEditor bind:value={values.description} pasteImage={pasteDescription} readonly={busy} />
    </div>
    {#if !creating}
      <button type="button" class="text-button" onclick={() => (preview = !preview)}>
        {preview ? 'Hide preview' : 'Preview Markdown'}
      </button>
      {#if preview}<Markdown content={values.description} {openTask} />{/if}
    {/if}
    <p class="fine">
      {creating
        ? 'New issues start in Backlog and require human approval before work can begin.'
        : 'Title, description, type and category changes require a new approval.'}
    </p>
    <div class="form-actions">
      <button type="button" disabled={busy} onclick={() => {
        if (creating) createOpen = false;
        else editing = false;
      }}>Cancel</button>
      <button class="primary" disabled={busy || (creating && !createProject)}>
        {creating ? 'Create issue' : 'Save changes'}
      </button>
    </div>
  </form>
{/snippet}

{#if createOpen}
  <div class="modal-backdrop">
    <div use:trapFocus class="detail-panel" role="dialog" aria-modal="true" aria-label="Create issue" tabindex="-1">
      <header class="panel-header">
        <span>New issue</span>
        <button class="icon-button" aria-label="Close" disabled={busy} onclick={() => (createOpen = false)}>
          <Icon name="close" />
        </button>
      </header>
      <div class="panel-scroll">
        {@render issueForm(newTask, true)}
      </div>
    </div>
  </div>
{/if}
{#if projectFormOpen}<div class="modal-backdrop">
    <div
      use:trapFocus
      class="modal"
      role="dialog"
      aria-modal="true"
      aria-label="Project"
      tabindex="-1"
    >
      <header>
        <h2>{projectEditId ? 'Edit project' : 'New project'}</h2>
        <button class="icon-button" aria-label="Close" onclick={() => (projectFormOpen = false)}
          ><Icon name="close" /></button
        >
      </header>
      <form onsubmit={saveProject}>
        <div class="form-grid">
          <label>Project name<input
              bind:value={projectForm.name}
              oninput={(event) => {
                if (!projectEditId && !projectKeyEdited) {
                  const name = event.currentTarget.value;
                  projectForm.key = name.trim() ? projectKeyFromName(name) : '';
                }
              }}
              required
              maxlength="100"
            /></label
          ><label
            >Permanent key<input
              bind:value={projectForm.key}
              oninput={() => (projectKeyEdited = true)}
              disabled={!!projectEditId}
              placeholder="GAME"
              pattern={'[A-Z][A-Z0-9]{1,9}'}
              required
            /></label
          >
        </div>
        <label
          >Project context<textarea
            bind:value={projectForm.description}
            maxlength="20000"
            placeholder="Goals, conventions and useful context for your team and agents."
          ></textarea></label
        ><label
          >GitHub repository<input
            type="url"
            bind:value={projectForm.repository}
            placeholder="https://github.com/team/repository"
          /></label
        >
        <footer>
          <button type="button" onclick={() => (projectFormOpen = false)}>Cancel</button><button
            class="primary"
            disabled={busy}>Save project</button
          >
        </footer>
      </form>
    </div>
  </div>{/if}
{#if importOpen}<div class="modal-backdrop">
    <div
      use:trapFocus
      class="modal"
      role="dialog"
      aria-modal="true"
      aria-label="Import Markdown"
      tabindex="-1"
    >
      <header>
        <h2>Import Markdown tasks</h2>
        <button class="icon-button" aria-label="Close" onclick={() => (importOpen = false)}
          ><Icon name="close" /></button
        >
      </header>
      <form onsubmit={previewImport}>
        <label
          >Project<select
            bind:value={importProject}
            onchange={() => (importPreview = null)}
            required
            ><option value="">Select project</option>{#each projects as p}<option value={String(p.id)}
                >{p.name}</option
              >{/each}</select
          ></label
        ><label
          >Source name<input
            bind:value={importSource}
            oninput={() => (importPreview = null)}
            required
            maxlength="200"
          /></label
        ><label
          >Markdown file<input
            type="file"
            accept=".md,.markdown,.txt"
            onchange={importFile}
          /></label
        ><textarea
          class="description-input"
          bind:value={importMarkdown}
          oninput={() => (importPreview = null)}
          placeholder="# Category&#10;- [ ] A new task&#10;- [x] Completed task"
          required
          aria-label="Markdown source"></textarea>
        <p class="fine">
          Headings become categories. Checked tasks are imported as approved and done by you.
          Matching source, category and title are skipped on repeat imports.
        </p>
        {#if importPreview}<div class="import-preview">
            {#each importPreview as entry}<div>
                <span>{entry.duplicate ? 'Skip' : entry.completed ? 'Done' : 'New'}</span><strong
                  >{entry.title}</strong
                ><small>{entry.category}</small>
              </div>{/each}
            <p>
              {importPreview.filter((e) => !e.duplicate).length} new · {importPreview.filter(
                (e) => e.duplicate,
              ).length} duplicates
            </p>
          </div>{/if}
        <footer>
          <button type="submit" disabled={busy}>Preview import</button><button
            type="button"
            class="primary"
            disabled={busy || !importPreview?.some((e) => !e.duplicate)}
            onclick={applyImport}>Import tasks</button
          >
        </footer>
      </form>
    </div>
  </div>{/if}
{#if shortcuts}<div class="modal-backdrop">
    <div
      use:trapFocus
      class="modal shortcuts"
      role="dialog"
      aria-modal="true"
      aria-label="Keyboard shortcuts"
      tabindex="-1"
    >
      <header>
        <h2>Keyboard shortcuts</h2>
        <button class="icon-button" aria-label="Close" onclick={() => (shortcuts = false)}><Icon name="close" /></button
        >
      </header>
      {#each [['/', 'Search issues'], ['C', 'Create issue'], ['J / ↓', 'Next issue'], ['K / ↑', 'Previous issue'], ['Enter', 'Open selected issue'], ['Esc', 'Close panel or dialog'], ['?', 'Show shortcuts']] as shortcut}<div
        >
          <span>{shortcut[1]}</span><kbd>{shortcut[0]}</kbd>
        </div>{/each}
    </div>
  </div>{/if}
{#if error && (createOpen || projectFormOpen || importOpen || task)}<div
    class="floating-error"
    role="alert"
  >
    {error}<button class="icon-button" aria-label="Dismiss" onclick={() => (error = '')}><Icon name="close" /></button>
  </div>{/if}
{#if toast}<div class="toast" role="status"><Icon name="check" /> {toast}</div>{/if}
