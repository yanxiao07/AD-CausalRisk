import request from './request.js'

/** GET /api/notifications 当前账号的站内消息与未读数。 */
export function listNotifications(limit = 20) {
  return request.get('/notifications', { params: { limit } })
}

/** GET /api/notifications/unread-count 未读消息数。 */
export function getUnreadNotificationCount() {
  return request.get('/notifications/unread-count')
}

/** POST /api/notifications/{id}/read 标记单条已读。 */
export function markNotificationRead(id) {
  return request.post(`/notifications/${id}/read`)
}

/** POST /api/notifications/read-all 标记全部已读。 */
export function markAllNotificationsRead() {
  return request.post('/notifications/read-all')
}
