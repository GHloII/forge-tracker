import type { PageLoad } from './$types';

// Project keys are runtime data; Spring Boot serves the client fallback for these URLs.
export const prerender = false;

export const load: PageLoad = () => ({ view: 'Project settings', section: 'Account' });
