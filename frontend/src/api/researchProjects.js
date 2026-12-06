import request from './request.js'

export const listResearchProjects = () =>
  request.get('/admin/research-projects', { silent: true })

export const createResearchProject = data =>
  request.post('/admin/research-projects', data, { silent: true })

export const updateResearchProject = (code, data) =>
  request.put(`/admin/research-projects/${encodeURIComponent(code)}`, data, { silent: true })

export const setResearchProjectMember = (code, data) =>
  request.put(`/admin/research-projects/${encodeURIComponent(code)}/members`, data, { silent: true })

export const revalidateResearchProject = code =>
  request.post(`/admin/research-projects/${encodeURIComponent(code)}/revalidate`, {}, { silent: true })

export const listExpiringResearchProjects = (days = 30) =>
  request.get('/admin/research-projects/expiring', { params: { days }, silent: true })
