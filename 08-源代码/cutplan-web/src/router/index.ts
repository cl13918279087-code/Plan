import { createRouter, createWebHashHistory, type RouteRecordRaw } from 'vue-router'
import PlanListView from '@/views/PlanListView.vue'

/**
 * 路由（T-S3-01）。
 *
 * <p>用 hash 模式：部署产物是静态文件，hash 模式不需要服务端配合做 history 回退，
 * 少一个「刷新 404」的坑。投产系统部署在网关后面，回退规则不统一，hash 更稳。
 */
const routes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'plan-list',
    component: PlanListView,
  },
  {
    // 套用模板建计划向导（S-20c2）：独立路由，成功后由向导自己跳 gantt
    path: '/plans/from-template',
    name: 'template-wizard',
    component: () => import('@/views/TemplateWizardView.vue'),
  },
  {
    path: '/plans/:planId/gantt',
    name: 'gantt',
    component: () => import('@/views/GanttView.vue'),
    props: true,
  },
  {
    // 日历视图（S-21）：与甘特同源（taskStore.loadPlan），按计划时区归格
    path: '/plans/:planId/calendar',
    name: 'calendar',
    component: () => import('@/views/CalendarView.vue'),
    props: true,
  },
  {
    // 时间线视图（S-22）：里程碑视图，只画里程碑与阶段起止，可导出图片
    path: '/plans/:planId/timeline',
    name: 'timeline',
    component: () => import('@/views/TimelineView.vue'),
    props: true,
  },
  {
    // 网络图视图（S-23）：节点-连线自动分层，超阈值聚合，关键路径标红
    path: '/plans/:planId/network',
    name: 'network',
    component: () => import('@/views/NetworkView.vue'),
    props: true,
  },
  {
    // 用户姓名维护页（4.15.1，S-39b）：列表 + 改名，无新建/删除
    path: '/users',
    name: 'users',
    component: () => import('@/views/UserListView.vue'),
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: () => import('@/views/NotFoundView.vue'),
  },
]

export const router = createRouter({
  history: createWebHashHistory(),
  routes,
})
