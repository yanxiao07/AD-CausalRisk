import request from './request.js'

/** GET /api/workbench/failures —— 旧规则/研究验证失败任务统一分页。 */
export function listFailureQueue(params = {}) {
  return request.get('/workbench/failures', { params })
}
