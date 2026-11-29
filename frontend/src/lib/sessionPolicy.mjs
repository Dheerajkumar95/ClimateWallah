export function roleHome(role) {
  return ({admin:'/admin',client:'/portal/dashboard',reviewer:'/reviewer/dashboard',auditor:'/auditor'})[role] || '/portal/login';
}
export function roleAllows(role, path) {
  const base = ({admin:'/admin',client:'/portal',reviewer:'/reviewer',auditor:'/auditor'})[role];
  return !!base && typeof path === 'string' && (path === base || path.startsWith(base + '/')) && !['/admin/login','/portal/login','/portal/register','/portal/reviewer-register','/portal/auditor-register','/portal/forgot-password'].includes(path);
}
export function loginDestination(role, from) {
  return roleAllows(role, from) ? from : roleHome(role);
}
