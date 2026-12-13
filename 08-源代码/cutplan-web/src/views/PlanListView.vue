<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { usePlanStore } from '@/stores/planStore'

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
</script>

<template>
  <section>
    <h2>计划列表</h2>
    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="error" class="error">{{ error }}</p>
    <table v-else>
      <thead>
        <tr>
          <th>计划编码</th>
          <th>计划名称</th>
          <th>批次</th>
          <th>状态</th>
          <th>割接窗口</th>
          <th></th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="plan in planStore.plans" :key="plan.id">
          <td>{{ plan.planCode }}</td>
          <td>{{ plan.planName }}</td>
          <td>{{ plan.batchNo }}</td>
          <td>{{ plan.status }}</td>
          <td class="muted">{{ plan.cutoverStart }} ~ {{ plan.cutoverFinish }}</td>
          <td>
            <button @click="open(plan.id)">打开甘特</button>
          </td>
        </tr>
        <tr v-if="planStore.plans.length === 0">
          <td colspan="6" class="muted">暂无计划</td>
        </tr>
      </tbody>
    </table>
  </section>
</template>
