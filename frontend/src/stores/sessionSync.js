import { fetchCurrentUser } from '../api/auth.js'
import { resetCsrfToken } from '../api/request.js'
import { USER_STORAGE_KEY } from './user.js'

function identity(user) {
  if (!user?.username) return ''
  const roles = Array.isArray(user.roles) ? [...user.roles].sort() : []
  return JSON.stringify([user.id, user.username, roles])
}

function persistedIdentity(value) {
  try {
    return identity(JSON.parse(value))
  } catch {
    return ''
  }
}

export function startSessionSync(router, user) {
  let pending = null
  let restarting = false

  function restart() {
    if (restarting) return
    restarting = true
    resetCsrfToken()
    // A route change alone can keep old component or request state mounted.
    if (['EvidenceReplay', 'Login'].includes(router.currentRoute.value.name)) {
      window.location.reload()
    } else {
      window.location.replace(router.resolve({ name: 'Login' }).href)
    }
  }

  async function reconcile(initialRoute) {
    const currentRoute = initialRoute ?? router.currentRoute.value
    if (restarting || pending || !user.isLoggedIn || currentRoute.name === 'EvidenceReplay') return
    const previous = identity(user)
    pending = fetchCurrentUser()
    let current
    try {
      current = await pending
      if (!Number.isSafeInteger(current?.id) || !current?.username || !Array.isArray(current?.roles)) return
    } catch (error) {
      if (error?.httpStatus !== 401) return
      current = null
    } finally {
      pending = null
    }
    // Do not replace a newer sign-in or sign-out from this tab with a late probe.
    if (restarting || identity(user) !== previous) return

    const changed = identity(current) !== previous
    if (current) user.setUser(current)
    else user.clear()
    if (!changed) return

    if (!initialRoute) return restart()
    resetCsrfToken()
    if (current && initialRoute.name !== 'Login') {
      router.options.history.replace(user.homePath)
    }
  }

  function startWatching() {
    window.addEventListener('storage', event => {
      if (event.storageArea !== window.localStorage) return
      if (event.key !== USER_STORAGE_KEY && event.key !== null) return
      if (persistedIdentity(event.newValue) !== identity(user)) restart()
    })
    function onForeground() {
      if (document.visibilityState === 'visible') void reconcile()
    }
    window.addEventListener('focus', onForeground)
    document.addEventListener('visibilitychange', onForeground)
    window.addEventListener('pageshow', event => {
      if (event.persisted) onForeground()
    })
  }

  return { reconcile, startWatching }
}
