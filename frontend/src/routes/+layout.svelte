<script lang="ts">
  import '../style.css';
  import { page } from '$app/state';
  import Workspace from '#lib/Workspace.svelte';
  import { onMount, type Snippet } from 'svelte';

  let { children }: { children: Snippet } = $props();
  let theme = $state<'system' | 'dark' | 'light'>('system');
  let systemDark = $state(false);

  function setTheme(value: typeof theme) {
    theme = value;
    if (value === 'system') localStorage.removeItem('forge-theme');
    else localStorage.setItem('forge-theme', value);
  }

  $effect(() => {
    document.documentElement.dataset.theme = theme === 'system' ? (systemDark ? 'dark' : 'light') : theme;
  });

  onMount(() => {
    const stored = localStorage.getItem('forge-theme');
    if (stored === 'dark' || stored === 'light') theme = stored;
    const preference = matchMedia('(prefers-color-scheme: dark)');
    function updateSystemTheme() {
      systemDark = preference.matches;
    }
    updateSystemTheme();
    preference.addEventListener('change', updateSystemTheme);
    return () => preference.removeEventListener('change', updateSystemTheme);
  });
</script>

{#if page.route.id === '/oauth/approved' || page.route.id === '/oauth/consent'}
  {@render children()}
{:else}
  <Workspace view={page.data.view ?? 'All Issues'} section={page.data.section ?? 'Account'} {theme} {setTheme}>
    {@render children()}
  </Workspace>
{/if}
