<script lang="ts">
  import AuthCard from '#lib/AuthCard.svelte';
  import Icon from '#lib/Icon.svelte';
</script>

<svelte:head>
  <title>Connect Codex to Forge</title>
</svelte:head>

<AuthCard>
  <h1>Connect Codex to Forge</h1>
  <p class="muted">Signed in as <strong><template id="forge-oauth-account"></template></strong></p>
  <form method="post" action="/oauth/authorize">
    <template id="forge-oauth-fields"></template>
    <fieldset class="project-options">
      <legend>Projects Codex can access</legend>
      <template id="forge-oauth-projects"></template>
    </fieldset>
    <p class="fine">Codex can work on tasks within your permissions for the selected projects.</p>
    <button class="primary" name="decision" value="allow" data-oauth-approve="yes">
      Connect Codex <Icon name="right" />
    </button>
    <button name="decision" value="deny">Cancel</button>
  </form>
</AuthCard>

<style>
  .project-options {
    display: grid;
    gap: 10px;
    min-width: 0;
    margin: 0;
    padding: 0;
    border: 0;
  }
  .project-options legend {
    margin-bottom: 10px;
    padding: 0;
    font-weight: 550;
  }
  .project-options :global(label) {
    flex-direction: row;
    align-items: center;
    color: var(--text);
  }
</style>
