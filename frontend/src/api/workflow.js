import request from './request.js'

export const listWorkflowTodos = () =>
  request.get('/research/validation-cohort/workflow/todos', { silent: true })

export const getValidationWorkflow = enrollmentId =>
  request.get(`/research/validation-cohort/${enrollmentId}/workflow`, { silent: true })

export const transitionValidationWorkflow = (enrollmentId, data) =>
  request.post(`/research/validation-cohort/${enrollmentId}/workflow`, data, { silent: true })
