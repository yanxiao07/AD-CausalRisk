import request from './request.js'

export const listResearchProjects = () =>
  request.get('/research/projects', { silent: true })

export const listCohortVersions = projectCode =>
  request.get(`/research/projects/${encodeURIComponent(projectCode)}/cohorts`, { silent: true })

export const previewCohort = (projectCode, data) =>
  request.post(`/research/projects/${encodeURIComponent(projectCode)}/cohorts/preview`, data, { silent: true })

export const createCohortDraft = (projectCode, data) =>
  request.post(`/research/projects/${encodeURIComponent(projectCode)}/cohorts`, data, { silent: true })

export const updateCohortDraft = (projectCode, cohortId, data) =>
  request.put(`/research/projects/${encodeURIComponent(projectCode)}/cohorts/${cohortId}`, data, { silent: true })

export const freezeCohort = (projectCode, cohortId) =>
  request.post(`/research/projects/${encodeURIComponent(projectCode)}/cohorts/${cohortId}/freeze`, null, { silent: true })

export const getCohortCompleteness = (projectCode, cohortId) =>
  request.get(`/research/projects/${encodeURIComponent(projectCode)}/completeness`, {
    params: cohortId ? { cohortId } : undefined,
    silent: true
  })
