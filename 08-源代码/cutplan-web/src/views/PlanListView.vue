<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { usePlanStore } from '@/stores/planStore'
import SaveTemplateDialog from '@/components/common/SaveTemplateDialog.vue'
import type { SavedVersion } from '@/api/planTemplate'
import type { PlanVO } from '@/types'

/**
 * 计划列表（T-S3-01 骨架页）。
 *
 * <p>本阶段只做「能列出计划并跳进甘特」，甘特本体在 T-S3-03 之后才有内容。
 */
const planStore = usePlanStore()
const router = useRouter()
const loading = ref(false)
const error = ref('')

onMounted(async () => {
  loading.value = true
  try {
    await planStore.loadPlans()
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
})

async function open(planId: number): Promise<void> {
  await planStore.select(planId)
  await router.push({ name: 'gantt', params: { planId: String(planId) } })
}

/** 存为模板（S-80）：模板是某个计划的骨架快照，入口挂行上——必须先有源计划。 */
const savingPlan = ref<PlanVO | null>(null)
const savedMessage = ref('')

function openSave(plan: PlanVO): void {
  savedMessage.value = ''
  savingPlan.value = plan
}

function onSaved(saved: SavedVersion): void {
  savingPlan.value = null
  savedMessage.value = `已保存模板「${saved.templateName}」第 ${saved.version} 版（${saved.templateKey}），可在「从模板建计划」中选用`
}

/** 套用模板建计划（S-20c2）：向导独立成页，建完直接进新计划的甘特。 */
function fromTemplate(): void {
  void router.push({ name: 'template-wizard' })
}

/** 用户姓名维护页（4.15.1，S-39b）：入口放计划列表，不另做导航栏。 */
function openUsers(): void {
  void router.push({ name: 'users' })
}

/**
 * 后端给的是 ISO 8601 UTC（`2027-01-04T12:00:00Z`），直接摆到表里像技术字段，
 * 用户要的是「什么时候割接」。统一按本地时区显示到分钟。
 */
function fmt(iso: string): string {
  if (!iso) return ''
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

/**
 * 「我的角色」四种计划角色（PlanRole：OWNER/EDITOR/VIEWER/AUDITOR）。
 *
 * <p>只翻 EDITOR/VIEWER 是不够的：计划负责人看到的会是英文 `OWNER`，审计人看到 `AUDITOR`，
 * 同一列里中英混排，用户会以为那是另一种东西（角色口径见手册 2.1：按 plan_member 授予，
 * 无全局管理员）。未知值仍原样显示，不写死成「查看」。
 */
const ROLE_TEXT: Record<string, string> = {
  OWNER: '所有者',
  EDITOR: '编辑',
  VIEWER: '查看',
  AUDITOR: '审计',
}
function roleText(role?: string): string {
  if (!role) return '—'
  return ROLE_TEXT[role] ?? role
}

/**
 * 计划生命周期状态（PlanStatus：DRAFT/REVIEW/APPROVED/ARCHIVED）。
 *
 * <p>后端原样下发枚举名，照摆就是英文列（「状态」一栏写着 APPROVED，用户读不出是已批复）。
 * 取值为「草稿 / 评审中 / 已审批 / 已归档」，与手册 2.1「只有草稿与评审中可改结构」同一套词；
 * 未知值原样显示，不猜成某一个状态。
 */
const STATUS_TEXT: Record<string, string> = {
  DRAFT: '草稿',
  REVIEW: '评审中',
  APPROVED: '已审批',
  ARCHIVED: '已归档',
}
function statusText(status?: string): string {
  if (!status) return '—'
  return STATUS_TEXT[status] ?? status
}
</script>

<template>
  <section>
    <h2>计划列表</h2>
    <p>
      <button @click="fromTemplate">从模板建计划</button>
      <button data-test="open-users" @click="openUsers">用户姓名</button>
    </p>
    <p v-if="savedMessage" class="success" data-test="template-saved">{{ savedMessage }}</p>
    <SaveTemplateDialog
      v-if="savingPlan"
      :plan-id="savingPlan.id"
      :plan-label="`${savingPlan.planCode} ${savingPlan.planName}`"
      @saved="onSaved"
      @close="savingPlan = null"
    />
    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="error" class="error">{{ error }}</p>
    <template v-else>
      <p class="muted">共 {{ planStore.total }} 个计划（仅显示你参与的计划）</p>
      <table>
        <thead>
          <tr>
            <th>计划编码</th>
            <th>计划名称</th>
            <th>批次</th>
            <th>状态</th>
            <th>我的角色</th>
            <th>割接窗口</th>
            <th></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="plan in planStore.plans" :key="plan.id">
            <td>{{ plan.planCode }}</td>
            <td>{{ plan.planName }}</td>
            <td>{{ plan.batchNo }}</td>
            <td data-test="plan-status">{{ statusText(plan.status) }}</td>
            <td>{{ roleText(plan.role) }}</td>
            <td class="muted">{{ fmt(plan.cutoverStart) }} ~ {{ fmt(plan.cutoverFinish) }}</td>
            <td>
              <button @click="open(plan.id)">打开甘特</button>
              <button data-test="save-template" @click="openSave(plan)">存为模板</button>
            </td>
          </tr>
          <tr v-if="planStore.plans.length === 0">
            <td colspan="7" class="muted">暂无计划（你尚未被加入任何计划）</td>
          </tr>
        </tbody>
      </table>
    </template>
  </section>
</template>
