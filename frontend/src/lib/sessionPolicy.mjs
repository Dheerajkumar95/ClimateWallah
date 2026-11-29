export function roleHome(role) {
  return ({admin:'/admin',client:'/portal/dashboard',reviewer:'/reviewer/dashboard'})[role] || '/portal/login';
}
export function roleAllows(role, path) {
  const base = ({admin:'/admin',client:'/portal',reviewer:'/reviewer'})[role];
  return !!base && typeof path === 'string' && (path === base || path.startsWith(base + '/')) && !['/admin/login','/portal/login','/portal/register','/portal/reviewer-register','/portal/forgot-password'].includes(path);
}
export function loginDestination(role, from) {
  return roleAllows(role, from) ? from : roleHome(role);
}
