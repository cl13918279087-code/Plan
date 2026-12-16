<script setup lang="ts">
/**
 * 导出弹窗（A-15 / A-16，设计 §5.9.1）。
 *
 * <p>导出是异步任务：点一下只是「发起」，之后要轮询进度。界面必须把
 * PENDING / RENDERING / SUCCEEDED / FAILED 四态显示清楚——只显示「导出中」
 * 会让用户不知道是在跑还是已经卡死，最后反复点击生成一堆重复任务。
 *
 * <p>失败不给「重试」按钮：导出失败基本是模板或数据的问题（比如某列字段缺失），
 * 原样重试还是同样的错，不如把 errorMessage 原封不动摆出来让人去改。
 */
import { onBeforeUnmount, ref } from 'vue'
import { downloadExport, startExport, waitForExport, type ExportJob } from '@/api/io'

const props = defineProps<{ planId: number }>()
const emit = defineEmits<{ (e: 'close'): void }>()

const job = ref<ExportJob | null>(null)
const busy = ref(false)
const downloading = ref(false)
const error = ref('')
const saved = ref('')

const STATUS_TEXT: Record<string, string> = {
  PENDING: '排队中…',
  RENDERING: '渲染中…',
  SUCCEEDED: '已完成',
  FAILED: '失败',
}

/** 卸载标志：轮询还没结束用户就关了弹窗，不能再往已卸载的组件写状态。 */
let disposed = false

onBeforeUnmount(() => {
  disposed = true
})

async function doExport(): Promise<void> {
  busy.value = true
  error.value = ''
  saved.value = ''
  try {
    job.value = await startExport(props.planId)
    const done = await waitForExport(job.value.jobId, {
      onProgress: (j) => {
        if (!disposed) {
          job.value = j
        }
      },
    })
    if (disposed) {
      return
    }
    job.value = done
    if (done.status === 'FAILED') {
      error.value = done.errorMessage ?? '导出失败（后端未给出原因）'
    } else if (done.status !== 'SUCCEEDED') {
      // 轮询到超时仍是 PENDING/RENDERING：任务没失败，只是没跑完。
      // 说清「还在跑」而不是报错，用户过一会儿重新查询还能接着下载。
      error.value = '任务仍在后台执行，稍后重新打开本窗口查询即可'
    }
  } catch (e) {
    error.value = e instanceof Error ? e.message : '发起导出失败'
  } finally {
    busy.value = false
  }
}

async function doDownload(): Promise<void> {
  if (!job.value) {
    return
  }
  downloading.value = true
  error.value = ''
  try {
    const blob = await downloadExport(job.value.jobId)
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `export-${job.value.jobId}.xlsx`
    a.click()
    // 不撤销会一直占着这份内存，导出几次之后标签页能涨到几百兆
    URL.revokeObjectURL(url)
    saved.value = `已下载 export-${job.value.jobId}.xlsx（${Math.round(blob.size / 1024)} KB）`
  } catch (e) {
    error.value = e instanceof Error ? e.message : '下载失败'
  } finally {
    downloading.value = false
  }
}
</script>

<template>
  <div class="dialog-mask">
    <div class="dialog" data-test="export-dialog">
      <h3>导出计划</h3>
      <p class="muted">导出为 xlsx，列与模板一致；行数多时后台渲染，需要等一会儿。</p>

      <p v-if="job" data-test="export-status">
        任务 {{ job.jobId }}：<b>{{ STATUS_TEXT[job.status] ?? job.status }}</b>
        <template v-if="job.totalRows !== null">（{{ job.totalRows }} 行）</template>
      </p>
      <p v-if="error" class="error" data-test="export-error">{{ error }}</p>
      <p v-if="saved" class="ok" data-test="export-saved">{{ saved }}</p>

      <div class="actions">
        <button data-test="export-start" :disabled="busy || downloading" @click="doExport">
          {{ busy ? '处理中…' : '发起导出' }}
        </button>
        <button data-test="export-download" :disabled="downloading || job?.status !== 'SUCCEEDED'"
          @click="doDownload">
          {{ downloading ? '下载中…' : '下载' }}
        </button>
        <button class="secondary" @click="emit('close')">关闭</button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.dialog-mask {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.35);
  display: flex;
  align-items: center;
  justify-content: center;
}
.dialog {
  background: #fff;
  border-radius: 8px;
  padding: 16px 20px;
  min-width: 380px;
  max-width: 560px;
}
.muted { color: #888; font-size: 12px; }
.error { color: #c0392b; }
.ok { color: #1e8449; }
.actions { display: flex; gap: 8px; justify-content: flex-end; margin-top: 12px; }
</style>
