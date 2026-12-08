<template>
  <div ref="board" class="route-map" :data-trace="tracing ? 'playing' : 'idle'">
    <canvas ref="canvas" aria-hidden="true"></canvas>
    <canvas ref="traceCanvas" aria-hidden="true"></canvas>
    <div class="route-map__group" v-for="group in groups" :key="group.title"
      :style="{ left: `${group.x}%` }">{{ group.title }}</div>
    <button v-for="node in placedNodes" :key="node.feature" type="button" class="route-map__node"
      :class="{ 'is-endpoint': focusedRoute && [focusedRoute.source, focusedRoute.target].includes(node.feature), 'is-unknown': node.status !== 'AVAILABLE_BEFORE_INDEX' }"
      :style="{ left: `${node.x}%`, top: `${node.y}%` }"
      :aria-label="node.label" :aria-pressed="node.feature === selected"
      :data-feature="node.feature" @click="$emit('select', node.feature)">
      {{ node.short }}
    </button>
  </div>
</template>

<script setup>
import { computed, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { gsap } from 'gsap'

const props = defineProps({
  nodes: { type: Array, required: true },
  edges: { type: Array, required: true },
  selected: { type: String, required: true },
  focusedRoute: { type: Object, default: null }
})
defineEmits(['select'])

const groups = [
  { title: '基础资料', x: 16, features: [
    ['age_years', '年龄', 30], ['education_years', '教育年限', 51], ['apoe4_count', 'APOE ε4', 72]
  ] },
  { title: '影像', x: 50, features: [
    ['mri_left_hippocampus_volume', '左海马', 34], ['mri_right_hippocampus_volume', '右海马', 64]
  ] },
  { title: '量表与功能', x: 84, features: [
    ['mmse', 'MMSE', 21], ['cdr_sb', 'CDR-SB', 38], ['cdr_global', 'CDR 总体', 55],
    ['adas__total13', 'ADAS-Cog', 72], ['faq__faqtotal', 'FAQ', 89]
  ] }
]
const board = ref(null)
const canvas = ref(null)
const traceCanvas = ref(null)
const tracing = ref(false)
const placedNodes = computed(() => groups.flatMap(group => group.features.flatMap(([feature, short, y]) => {
  const node = props.nodes.find(item => item.feature === feature)
  return node ? [{ ...node, short, x: group.x, y }] : []
})))
let resize
let intersection
let motion
let tween
let settingsPermitMotion = false
let inView = false
let traceContext
let traceColor
let dimensions = { width: 0, height: 0 }
let activeRoutes = []

function sizeCanvas(element, width, height, scale) {
  element.width = Math.round(width * scale)
  element.height = Math.round(height * scale)
  const context = element.getContext('2d')
  context?.setTransform(scale, 0, 0, scale, 0, 0)
  return context
}

function draw() {
  if (!board.value || !canvas.value || !traceCanvas.value) return
  const { width, height } = board.value.getBoundingClientRect()
  if (!width || !height) return
  const scale = Math.min(window.devicePixelRatio || 1, 2)
  dimensions = { width, height }
  const context = sizeCanvas(canvas.value, width, height, scale)
  traceContext = sizeCanvas(traceCanvas.value, width, height, scale)
  activeRoutes = []
  if (!context) return
  const nodes = new Map(placedNodes.value.map(node => [node.feature, node]))
  const focus = props.focusedRoute
  const emphasized = edge => focus
    ? edge.source === focus.source && edge.target === focus.target
    : edge.source === props.selected || edge.target === props.selected
  const palette = getComputedStyle(board.value)
  const color = name => palette.getPropertyValue(name).trim()
  traceColor = color('--brand-600')
  for (const edge of [...props.edges.filter(edge => !emphasized(edge)), ...props.edges.filter(emphasized)]) {
    const source = nodes.get(edge.source), target = nodes.get(edge.target)
    if (!source || !target) continue
    const used = edge.status === 'USED', active = emphasized(edge)
    const pad = Math.min(56, width * .132) + 4
    const x = width * source.x / 100 + pad, y = height * source.y / 100
    const end = width * target.x / 100 - pad, endY = height * target.y / 100
    const mid = (x + end) / 2
    if (used && active) activeRoutes.push({ x, y, mid, end, endY })
    context.strokeStyle = used ? color(active ? '--brand-700' : '--brand-600') : color('--ink-700')
    context.globalAlpha = active ? 1 : (focus ? .13 : .42)
    context.lineWidth = active ? (focus ? 3 : 2) : 1
    context.setLineDash(used ? [] : [4, 4])
    context.beginPath()
    context.moveTo(x, y)
    context.bezierCurveTo(mid, y, mid, endY, end, endY)
    context.stroke()
    context.setLineDash([])
    context.beginPath()
    context.moveTo(end - 5, endY - 3)
    context.lineTo(end, endY)
    context.lineTo(end - 5, endY + 3)
    context.stroke()
  }
}

function clearTrace() {
  traceContext?.clearRect(0, 0, dimensions.width, dimensions.height)
}

function stopTrace() {
  tween?.kill()
  tween = null
  tracing.value = false
  clearTrace()
}

function pointOnRoute(route, t) {
  const remaining = 1 - t
  return {
    x: remaining ** 3 * route.x + 3 * remaining * t * route.mid + t ** 3 * route.end,
    y: (remaining ** 3 + 3 * remaining ** 2 * t) * route.y +
       (3 * remaining * t ** 2 + t ** 3) * route.endY
  }
}

function paintTrace(progress) {
  clearTrace()
  traceContext.lineCap = 'round'
  traceContext.strokeStyle = traceColor
  traceContext.fillStyle = traceColor
  traceContext.lineWidth = 2.5
  traceContext.globalAlpha = Math.min(1, progress * 9, (1 - progress) * 8)
  for (const route of activeRoutes) {
    traceContext.beginPath()
    for (let step = 0; step <= 7; step++) {
      const point = pointOnRoute(route, Math.max(0, progress - (7 - step) * 0.016))
      if (step === 0) traceContext.moveTo(point.x, point.y)
      else traceContext.lineTo(point.x, point.y)
    }
    traceContext.stroke()
    const point = pointOnRoute(route, progress)
    traceContext.beginPath()
    traceContext.arc(point.x, point.y, 2.7, 0, Math.PI * 2)
    traceContext.fill()
  }
}

function playTrace() {
  stopTrace()
  if (!settingsPermitMotion || !inView || document.hidden || !traceContext || !activeRoutes.length) return
  tracing.value = true
  const phase = { progress: 0 }
  tween = gsap.to(phase, {
    progress: 1, duration: .76, ease: 'power1.inOut',
    onUpdate: () => paintTrace(phase.progress),
    onComplete: stopTrace
  })
}

onMounted(() => {
  resize = new ResizeObserver(() => { stopTrace(); draw() })
  resize.observe(board.value)
  draw()
  motion = gsap.matchMedia()
  motion.add('(prefers-reduced-motion: no-preference)', () => {
    settingsPermitMotion = true
    return () => { settingsPermitMotion = false; stopTrace() }
  })
  intersection = new IntersectionObserver(([entry]) => {
    inView = entry.intersectionRatio >= .25
    if (inView) playTrace()
    else stopTrace()
  }, { threshold: .25 })
  intersection.observe(board.value)
})
onBeforeUnmount(() => {
  intersection?.disconnect()
  resize?.disconnect()
  motion?.revert()
  stopTrace()
})
watch(() => [props.edges, props.selected, props.focusedRoute, placedNodes.value], () => { draw(); playTrace() }, { flush: 'post' })
</script>

<style scoped>
.route-map {
  position: relative;
  height: clamp(276px, 23vw, 315px);
  background: linear-gradient(90deg, transparent 32.9%, var(--line) 33%, transparent 33.15%,
    transparent 66.8%, var(--line) 67%, transparent 67.15%), var(--bg-soft);
  border: 1px solid var(--line);
  border-radius: 7px;
}
.route-map canvas { position: absolute; inset: 0; width: 100%; height: 100%; pointer-events: none; }
.route-map__group {
  position: absolute; top: 0; transform: translateX(-50%); width: 31%; text-align: center;
  padding-block: 7px; border-bottom: 1px solid var(--line);
  color: var(--ink-700); font-size: .83rem; font-weight: 650; white-space: nowrap;
}
.route-map__node {
  position: absolute; transform: translate(-50%, -50%); width: min(112px, 26.4%);
  min-height: 44px; padding: 0 2px; border: 1px solid var(--line-strong); border-radius: 6px;
  color: var(--ink); background: var(--surface); font: inherit; font-size: .8rem; font-weight: 650;
  white-space: nowrap; cursor: pointer;
  transition: background-color var(--dur-fast), border-color var(--dur-fast);
}
.route-map__node:hover, .route-map__node[aria-pressed=true] { border-color: var(--brand-600); }
.route-map__node.is-endpoint { border-color: var(--brand-600); }
.route-map__node[aria-pressed=true] { color: var(--brand-700); background: var(--brand-50); }
.route-map__node.is-unknown {
  border-style: dashed; border-color: var(--warning);
  color: var(--replay-warning-ink); background: var(--warning-soft);
}
.route-map__node.is-unknown[aria-pressed=true] { outline: 1px solid var(--warning); outline-offset: 2px; }
.route-map__node:focus-visible { outline: 2px solid var(--brand-700); outline-offset: 3px; }
@media (prefers-reduced-motion: reduce) {
  .route-map__node { transition: none; }
}
</style>
