<script setup lang="ts">
import { useRouter } from 'vue-router'

const router = useRouter()
</script>

<template>
  <section>
    <h2>页面不存在</h2>
    <p class="muted">地址可能已失效或尚未实现。</p>
    <button @click="router.push('/')">回到计划列表</button>
  </section>
</template>
