import type {Role} from "./principal";
export function roleHome(role: Role) {
  return ({admin:'/admin',client:'/portal/dashboard',reviewer:'/reviewer/dashboard',auditor:'/auditor'} as Record<string, string>)[role] || '/portal/login';
}
export function roleAllows(role: Role, path: unknown) {
  const base = ({admin:'/admin',client:'/portal',reviewer:'/reviewer',auditor:'/auditor'} as Record<string, string>)[role];
  return !!base && typeof path === 'string' && (path === base || path.startsWith(base + '/')) && !['/admin/login','/portal/login','/portal/register','/portal/reviewer-register','/portal/auditor-register','/portal/forgot-password'].includes(path);
}
export function loginDestination(role: Role, from: unknown) {
  return roleAllows(role, from) ? from as string : roleHome(role);
}
