import { defineParams } from '@sveltejs/kit/params';

export const params = defineParams({
  project: (param) => /^(?:[A-Za-z][A-Za-z0-9]{1,9}|\d+)$/.test(param) ? param : undefined,
});
