export function loginDestination(router, redirect, user, fallback = user.homePath) {
  if (typeof redirect !== 'string' || !redirect.startsWith('/') || redirect.startsWith('//') || redirect.includes('\\')) {
    return fallback
  }
  const target = router.resolve(redirect)
  if (!target.name || target.meta.public || !user.hasRole(target.meta.roles)) return fallback
  return target.fullPath
}
