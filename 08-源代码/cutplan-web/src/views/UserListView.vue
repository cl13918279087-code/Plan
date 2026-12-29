<script setup lang="ts">
/**
 * 用户姓名维护页（需求 4.15.1，切片 S-39b）。
 *
 * <p>姓名只来自「请求头透传自动落库」与「本页改名」两条路，所以这里**没有新建、
 * 没有删除**——多一个新建按钮就等于允许凭空造一个从未出现过的人。
 *
 * <p>改名一旦成功即 `source='MANUAL'`，此后网关再透传旧姓名也盖不回去：
 * 界面要显式提示这一点，别让用户以为是「改了没生效」。
 */
import { onMounted, ref } from 'vue'
import { fetchUsers, renameUser, type UserItem } from '@/api/user'
import { pageCount, renameError, sourceText } from '@/utils/userView'

const PAGE_SIZE = 50

const items = ref<UserItem[]>([])
const total = ref(0)
const page = ref(1)
const loading = ref(false)
const error = ref('')
const notice = ref('')
const editingId = ref<number | null>(null)
const draft = ref('')
const saving = ref(false)
const rowError = ref('')
/** 请求序号：翻页太快时旧响应不得覆盖新页的数据。 */
let seq = 0

function messageOf(e: unknown, fallback: string): string {
  return e instanceof Error && e.message ? e.message : fallback
}

async function load(): Promise<void> {
  const mine = ++seq
  loading.value = true
  error.value = ''
  try {
    const res = await fetchUsers(page.value, PAGE_SIZE)
    if (mine !== seq) {
      return
    }
    items.value = res.items ?? []
    total.value = res.total ?? 0
  } catch (e) {
    if (mine !== seq) {
      return
    }
    // 失败不能留着上一页的名单：那会让人以为库里就是这些人
    items.value = []
    total.value = 0
    error.value = messageOf(e, '取用户列表失败')
  } finally {
    if (mine === seq) {
      loading.value = false
    }
  }
}

onMounted(load)

const maxPage = (): number => pageCount(total.value, PAGE_SIZE)

function changePage(next: number): void {
  if (next < 1 || next > maxPage() || next === page.value) {
    return
  }
  editingId.value = null
  rowError.value = ''
  notice.value = ''
  page.value = next
  void load()
}

function startEdit(row: UserItem): void {
  editingId.value = row.userId
  draft.value = row.userName
  rowError.value = ''
  notice.value = ''
}

function cancelEdit(): void {
  editingId.value = null
  draft.value = ''
  rowError.value = ''
}

/**
 * 保存改名。
 *
 * <p>「同名且已是人工改名」直接收起不请求：服务端本来就不写库不记审计，但发一次
 * 请求会让用户以为改成功了（其实什么都没变）。
 */
async function save(row: UserItem): Promise<void> {
  if (saving.value) {
    return
  }
  const bad = renameError(draft.value)
  if (bad) {
    rowError.value = bad
    return
  }
  const name = draft.value.trim()
  if (name === row.userName && row.source === 'MANUAL') {
    editingId.value = null
    notice.value = '姓名未改动'
    return
  }
  saving.value = true
  rowError.value = ''
  try {
    const saved = await renameUser(row.userId, name)
    editingId.value = null
    notice.value = `已改名：${saved?.userName ?? name}`
    await load()
  } catch (e) {
    rowError.value = messageOf(e, '改名失败')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <section>
    <h2>用户姓名</h2>
    <p class="muted">
      姓名由请求头透传自动记录，本页可人工改名；人工改名后不再被网关透传覆盖。
    </p>
    <p v-if="notice" class="notice" data-test="user-notice">{{ notice }}</p>
    <p v-if="loading" class="muted">加载中…</p>
    <p v-else-if="error" class="error" data-test="user-error">{{ error }}</p>
    <template v-else>
      <p v-if="items.length === 0" class="muted" data-test="user-empty">暂无用户姓名记录</p>
      <table v-else data-test="user-table">
        <thead>
          <tr>
            <th>编号</th>
            <th>姓名</th>
            <th>来源</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in items" :key="row.userId" data-test="user-row">
            <td data-test="user-id">{{ row.userId }}</td>
            <template v-if="editingId === row.userId">
              <td>
                <input v-model="draft" data-test="user-name-input" maxlength="64" />
              </td>
              <td>{{ sourceText('MANUAL') }}</td>
              <td>
                <button class="btn" type="button" data-test="user-save" :disabled="saving"
                  @click="save(row)">保存</button>
                <button class="btn btn--ghost" type="button" data-test="user-cancel"
                  :disabled="saving" @click="cancelEdit">取消</button>
              </td>
            </template>
            <template v-else>
              <td data-test="user-name">{{ row.userName }}</td>
              <td data-test="user-source">{{ sourceText(row.source) }}</td>
              <td>
                <button class="btn btn--ghost" type="button" data-test="user-edit"
                  @click="startEdit(row)">改名</button>
              </td>
            </template>
          </tr>
        </tbody>
      </table>
      <p v-if="rowError" class="error" data-test="user-row-error">{{ rowError }}</p>
      <p class="muted" data-test="user-pager">
        共 {{ total }} 条 · 第 {{ page }} / {{ maxPage() }} 页
        <button class="btn btn--ghost" type="button" data-test="user-prev"
          :disabled="page <= 1" @click="changePage(page - 1)">上一页</button>
        <button class="btn btn--ghost" type="button" data-test="user-next"
          :disabled="page >= maxPage()" @click="changePage(page + 1)">下一页</button>
      </p>
    </template>
  </section>
</template>
