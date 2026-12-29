<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import type { TableColumnType, TableProps } from 'ant-design-vue'
import dayjs from 'dayjs'

import UserAvatar from '@/components/UserAvatar.vue'
import { deleteUser, listUserVoByPage } from '@/api/adminUserController'

const data = ref<API.UserVO[]>([])
const total = ref(0)
const loading = ref(false)

const searchParams = reactive({
  pageNum: 1,
  pageSize: 10,
  userAccount: '',
  userName: '',
})

const columns: TableColumnType<API.UserVO>[] = [
  { title: 'ID', dataIndex: 'id', key: 'id', width: 156, ellipsis: true },
  { title: '账号', dataIndex: 'userAccount', key: 'userAccount', ellipsis: true },
  { title: '用户名', dataIndex: 'userName', key: 'userName', ellipsis: true },
  { title: '头像', key: 'userAvatar', width: 88 },
  { title: '简介', dataIndex: 'userProfile', key: 'userProfile', ellipsis: true },
  { title: '角色', key: 'userRole', width: 100 },
  { title: '注册时间', key: 'createTime', width: 180 },
  { title: '操作', key: 'action', width: 100, fixed: 'right' },
]

const pagination = computed<TableProps['pagination']>(() => ({
  current: searchParams.pageNum,
  pageSize: searchParams.pageSize,
  total: total.value,
  showSizeChanger: true,
  showTotal: (t: number) => `共 ${t} 条`,
}))

const formatTime = (v?: string) => {
  if (!v) return '—'
  const d = dayjs(v)
  return d.isValid() ? d.format('YYYY-MM-DD HH:mm:ss') : v
}

const getErrorMessage = (err: unknown): string => {
  if (typeof err === 'object' && err !== null) {
    const maybe = err as Record<string, unknown>
    const msg = maybe.message
    if (typeof msg === 'string') return msg
  }
  return '请求失败'
}

const fetchData = async () => {
  try {
    loading.value = true
    const account = searchParams.userAccount.trim()
    const name = searchParams.userName.trim()
    const res = await listUserVoByPage({
      pageNum: searchParams.pageNum,
      pageSize: searchParams.pageSize,
      userAccount: account || undefined,
      userName: name || undefined,
    })
    const page = res.data?.data
    data.value = page?.records ?? []
    total.value = page?.totalRow ?? 0
  } catch (err) {
    message.error(getErrorMessage(err))
  } finally {
    loading.value = false
  }
}

const doSearch = () => {
  searchParams.pageNum = 1
  void fetchData()
}

const doTableChange: TableProps['onChange'] = (pag) => {
  searchParams.pageNum = pag.current ?? 1
  searchParams.pageSize = pag.pageSize ?? searchParams.pageSize
  void fetchData()
}

const onCardPageChange = (page: number, pageSize: number) => {
  searchParams.pageNum = page
  searchParams.pageSize = pageSize
  void fetchData()
}

const doDelete = async (id: number | undefined) => {
  if (id === undefined) return
  try {
    await deleteUser({ id })
    message.success('删除成功')
    await fetchData()
  } catch (err) {
    message.error(getErrorMessage(err))
  }
}

onMounted(() => {
  void fetchData()
})
</script>

<template>
  <div class="user-manage">
    <a-card title="用户管理" :bordered="false">
      <a-form :model="searchParams" layout="inline" class="user-manage__search" @finish="doSearch">
        <a-form-item label="账号" name="userAccount">
          <a-input
            v-model:value="searchParams.userAccount"
            allow-clear
            placeholder="账号"
            class="user-manage__control"
            @press-enter="doSearch"
          />
        </a-form-item>
        <a-form-item label="用户名" name="userName">
          <a-input
            v-model:value="searchParams.userName"
            allow-clear
            placeholder="用户名"
            class="user-manage__control"
            @press-enter="doSearch"
          />
        </a-form-item>
        <a-form-item>
          <a-button type="primary" html-type="submit" class="user-manage__submit">搜索</a-button>
        </a-form-item>
      </a-form>

      <div class="user-manage__spin">
        <a-spin :spinning="loading">
        <div class="user-manage__cards">
          <article v-for="record in data" :key="String(record.id ?? record.userAccount)" class="user-manage__card">
            <div class="user-manage__card-top">
              <UserAvatar
                :size="44"
                :src="record.userAvatar"
                :name="record.userName"
                :account="record.userAccount"
              />
              <div class="user-manage__card-id">
                <h3 class="user-manage__card-name">{{ record.userName || record.userAccount || '未命名用户' }}</h3>
                <p class="user-manage__card-account">{{ record.userAccount || '—' }}</p>
              </div>
              <a-tag v-if="record.userRole === 'admin'" color="green">admin</a-tag>
              <a-tag v-else-if="record.userRole === 'user'" color="blue">user</a-tag>
              <a-tag v-else>{{ record.userRole || '—' }}</a-tag>
            </div>
            <p class="user-manage__card-meta">ID {{ record.id ?? '—' }}</p>
            <p class="user-manage__card-profile">{{ record.userProfile || '暂无简介' }}</p>
            <p class="user-manage__card-meta">注册于 {{ formatTime(record.createTime) }}</p>
            <div class="user-manage__card-actions">
              <a-popconfirm
                title="确定删除该用户？"
                ok-text="确定"
                cancel-text="取消"
                @confirm="doDelete(record.id)"
              >
                <a-button danger>删除</a-button>
              </a-popconfirm>
            </div>
          </article>
          <a-empty v-if="!loading && data.length === 0" description="暂无数据" />
        </div>
        <div v-if="total > 0" class="user-manage__pager">
          <a-pagination
            :current="searchParams.pageNum"
            :page-size="searchParams.pageSize"
            :total="total"
            :show-size-changer="true"
            :show-total="(t: number) => `共 ${t} 条`"
            @change="onCardPageChange"
          />
        </div>
        </a-spin>
      </div>

      <a-table
        class="user-manage__table"
        row-key="id"
        :columns="columns"
        :data-source="data"
        :loading="loading"
        :pagination="pagination"
        :scroll="{ x: 1100 }"
        :locale="{ emptyText: '暂无数据' }"
        @change="doTableChange"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'userAvatar'">
            <UserAvatar
              :size="40"
              :src="record.userAvatar"
              :name="record.userName"
              :account="record.userAccount"
            />
          </template>
          <template v-else-if="column.key === 'userRole'">
            <a-tag v-if="record.userRole === 'admin'" color="green">admin</a-tag>
            <a-tag v-else-if="record.userRole === 'user'" color="blue">user</a-tag>
            <a-tag v-else>{{ record.userRole || '—' }}</a-tag>
          </template>
          <template v-else-if="column.key === 'createTime'">
            {{ formatTime(record.createTime) }}
          </template>
          <template v-else-if="column.key === 'action'">
            <a-popconfirm title="确定删除该用户？" ok-text="确定" cancel-text="取消" @confirm="doDelete(record.id)">
              <a-button type="link" danger size="small">删除</a-button>
            </a-popconfirm>
          </template>
        </template>
      </a-table>
    </a-card>
  </div>
</template>

<style scoped>
.user-manage {
  padding: 0;
  max-width: 1400px;
  margin: 0 auto;
}

.user-manage__search {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 0;
  margin-bottom: 16px;
}

.user-manage__control {
  width: 180px;
}

.user-manage__spin {
  display: none;
}

.user-manage__card {
  padding: 16px;
  border: 1px solid rgba(15, 30, 60, 0.06);
  border-radius: 16px;
  background: #fff;
  box-shadow: 0 10px 26px rgba(15, 30, 60, 0.06);
  transition:
    transform 0.28s cubic-bezier(0.2, 0.8, 0.2, 1),
    box-shadow 0.28s ease;
}

@media (hover: hover) {
  .user-manage__card:hover {
    transform: translateY(-4px);
    box-shadow: 0 18px 36px rgba(15, 30, 60, 0.1);
  }
}

.user-manage__card-top {
  display: flex;
  align-items: flex-start;
  gap: 12px;
}

.user-manage__card-id {
  flex: 1;
  min-width: 0;
}

.user-manage__card-name {
  margin: 0;
  font-size: 16px;
  line-height: 1.4;
  overflow-wrap: anywhere;
}

.user-manage__card-account,
.user-manage__card-meta {
  margin: 4px 0 0;
  color: rgba(0, 0, 0, 0.45);
  font-size: 13px;
}

.user-manage__card-profile {
  margin: 10px 0 0;
  color: rgba(0, 0, 0, 0.72);
  font-size: 14px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}

.user-manage__card-actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}

.user-manage__card-actions :deep(.ant-btn) {
  min-height: 36px;
}

@media (max-width: 1200px) {
  .user-manage__table {
    display: none;
  }

  .user-manage__spin {
    display: block;
  }

  .user-manage__cards {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 14px;
  }

  .user-manage__pager {
    display: flex;
    justify-content: flex-end;
    margin-top: 20px;
  }
}

@media (max-width: 768px) {
  .user-manage__search {
    display: flex;
    flex-direction: column;
  }

  .user-manage__search :deep(.ant-form-item) {
    margin-inline-end: 0;
    margin-bottom: 12px;
  }

  .user-manage__search :deep(.ant-form-item-row) {
    flex-direction: column;
    align-items: stretch;
  }

  .user-manage__control {
    width: 100% !important;
  }

  .user-manage__submit {
    width: 100%;
    min-height: 40px;
  }

  .user-manage__cards {
    grid-template-columns: 1fr;
  }

  .user-manage__pager {
    justify-content: center;
  }

  .user-manage__pager :deep(.ant-pagination-options),
  .user-manage__pager :deep(.ant-pagination-total-text) {
    display: none;
  }
}

@media (prefers-reduced-motion: reduce) {
  .user-manage__card {
    transition: none;
  }

  .user-manage__card:hover {
    transform: none;
  }
}
</style>
