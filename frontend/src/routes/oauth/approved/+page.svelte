<script lang="ts">
  import AuthCard from '#lib/AuthCard.svelte';
  import LoadingIndicator from '#lib/LoadingIndicator.svelte';
</script>

<svelte:head>
  <title>Access approved · Forge</title>
</svelte:head>

<AuthCard>
  <h1>Access approved</h1>
  <p class="muted">You approved access to the selected projects.</p>
  <LoadingIndicator label="Returning to Codex…" />
</AuthCard>
