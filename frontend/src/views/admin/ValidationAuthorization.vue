<template>
  <div class="authorization-page">
    <PageHeader back title="验证资料授权" subtitle="先维护研究项目与成员，再按项目登记病例访问范围。" />
    <ValidationWorkflowTodos compact />
    <ResearchProjectPanel compact />
    <ExpiringApprovals />
    <ValidationCohort />
  </div>
</template>

<script setup>
import PageHeader from '@/components/common/PageHeader.vue'
import ResearchProjectPanel from '@/components/assessment/ResearchProjectPanel.vue'
import ValidationCohort from '@/components/assessment/ValidationCohort.vue'
import ValidationWorkflowTodos from '@/components/assessment/ValidationWorkflowTodos.vue'
import ExpiringApprovals from '@/components/assessment/ExpiringApprovals.vue'
</script>

<style scoped>
.authorization-page { display: grid; gap: 16px; }
</style>
