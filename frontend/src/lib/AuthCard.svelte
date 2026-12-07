<script lang="ts">
  import type { Snippet } from 'svelte';

  let { children }: { children: Snippet } = $props();
</script>

<main class="login">
  <div class="invitation-card">
    <div class="brand-mark">f</div>
    {@render children()}
  </div>
</main>
