export type SiteExample = {
  title: string
  prompt: string
  kind?: string
}

/** 前四个放在按钮上，其余在输入框里轮换。空输入回车时创建当前轮到的那条。 */
export const featuredExamples: SiteExample[] = [
  {
    kind: '官网',
    title: '山间咖啡馆',
    prompt: '做一家咖啡馆的官网，店名叫山岚，首屏放一张横版门店照片，再放菜单、营业时间和门店环境，菜单可以按咖啡、茶、甜点切换。整体温暖安静，适合手机浏览。',
  },
  {
    kind: '幻灯片',
    title: '复仇者联盟',
    prompt: '做一份介绍复仇者联盟系列电影的幻灯片网页，深色电影感，支持按钮和键盘翻页，包含封面、四部影片介绍和系列总结。每页信息清楚，过渡简洁，资料要可核对并写明来源。',
  },
  {
    kind: '小游戏',
    title: '霓虹贪吃蛇',
    prompt: '生成一个霓虹风格的贪吃蛇小游戏，打开就能玩。要有开始、暂停、重置，显示得分和最高分；电脑用方向键，手机用屏幕方向按钮。吃到食物后蛇变长，撞墙或撞到自己则结束。',
  },
  {
    kind: '说明',
    title: '智能音箱手册',
    prompt: '写一份智能音箱 Aura Mini 的使用说明网页，做成正式产品手册：顶部标题、可跳转目录、快速上手步骤、功能说明、按键表格、可展开的故障排查和规格参数。排版清晰，适合手机阅读。',
  },
]

export const rotatingExamples: SiteExample[] = [
  {
    title: '社区花店',
    prompt: '做一个花店官网，店名叫半夏，有花束展示、节日推荐和预约表单，整体清新自然。',
  },
  {
    title: '航天任务科普',
    prompt: '做一个介绍神舟二十号载人飞行任务的科普网站，发射时间、乘组成员和任务内容要用可核对的公开资料，并写明来源。',
  },
  {
    title: '番茄专注计时',
    prompt: '做一个番茄专注计时器，可以开始、暂停、重置，并显示剩余时间。',
  },
  {
    title: '婚礼邀请函',
    prompt: '做一张婚礼邀请函，写明新人、日期、地点和当天流程。',
  },
  {
    title: '个人简历',
    prompt: '做一份个人简历展示页，包含简介、经历、技能和联系方式。',
  },
  {
    title: '独立书店',
    prompt: '做一个独立书店官网，店名叫晚灯，展示本月选书、店内活动和营业时间，可以按文学、艺术、生活切换书单。',
  },
]

export function rotatingAt(index: number): SiteExample {
  return rotatingExamples[index % rotatingExamples.length] ?? rotatingExamples[0]!
}

export function placeholderFor(example: SiteExample) {
  return `描述你想做的内容，我会按网页来做，比如：${example.title} ……`
}

/** 有输入就用输入；空输入回车时用当前轮换到的示例。 */
export function promptToCreate(input: string, current: SiteExample) {
  const text = input.trim()
  return text || current.prompt
}
