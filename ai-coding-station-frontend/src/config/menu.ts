export type AppMenuItem = {
  key: string
  label: string
  path: string
}

export const appMenu: AppMenuItem[] = [
  { key: 'home', label: '首页', path: '/project' },
  { key: 'about', label: '关于', path: '/about' },
  { key: 'app', label: '应用工坊', path: '/app' },
  { key: 'app-manage', label: '应用管理', path: '/app/manage' },
  { key: 'agents', label: '智能体', path: '/agents' },
  { key: 'mc', label: '基岩世界', path: '/mc' },
  { key: 'admin-mc', label: '基岩服', path: '/admin/mc' },
  { key: 'admin-user', label: '用户管理', path: '/admin/userManage' },
  { key: 'admin-stats', label: '访问统计', path: '/admin/stats' },
]

